package com.jrb.routes

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.jrb.db.UserIdentitiesTable
import com.jrb.db.UsersTable
import com.jrb.services.GoogleClient
import com.jrb.services.GoogleSignIn
import com.jrb.services.MediaService
import com.jrb.support.*
import com.jrb.workers.AccountCleanupWorker
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.server.testing.ApplicationTestBuilder
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import kotlin.test.*
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/** The part of Google: gives the token of [email] to whoever brings the right code, secret and proof. */
private class FakeGoogle : AutoCloseable {
    var subject = "g-1"; var email = "Ana@Gmail.com"; var name = "Ana Gil"; var picture: String? = null; var isVerified = true; var audience = ID; var issuer = "https://accounts.google.com"
    var lives = 60_000L; var changesNonce = false
    lateinit var asked: Map<String, String>
    private var nonce = ""; private var challenge = ""

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/token") { call ->
            asked = fields(call.requestBody.readBytes().decodeToString())
            val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(asked["code_verifier"].orEmpty().toByteArray()))
            val isFine = asked["code"] == "good" && asked["client_secret"] == SECRET && proof == challenge && asked["redirect_uri"] == "http://localhost:8080/users/google/back"
            val token = JWT.create().withIssuer(issuer).withSubject(subject).withAudience(audience).withExpiresAt(Date(System.currentTimeMillis() + lives)).withClaim("nonce", if (changesNonce) "other" else nonce)
                .withClaim("email", email).withClaim("email_verified", isVerified).withClaim("name", name).withClaim("picture", picture).sign(Algorithm.HMAC256("whatever"))
            val answer = (if (isFine) """{"id_token":"$token"}""" else """{"error":"invalid_grant"}""").toByteArray()
            call.sendResponseHeaders(if (isFine) 200 else 400, answer.size.toLong()); call.responseBody.use { it.write(answer) }
        }
        start()
    }
    val client get() = GoogleClient(ID, SECRET, "http://127.0.0.1:${server.address.port}/token")

    /** The person chooses their account. Returns the state that the browser brings back. */
    fun visit(url: String): String {
        assertTrue(url.startsWith("https://accounts.google.com/o/oauth2/v2/auth?"))
        val sent = fields(url.substringAfter('?')); nonce = sent.getValue("nonce"); challenge = sent.getValue("code_challenge")
        assertEquals(listOf(ID, "code", "S256", "openid email profile"), listOf("client_id", "response_type", "code_challenge_method", "scope").map { sent[it] })
        return sent.getValue("state")
    }

    private fun fields(text: String) = text.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
    override fun close() = server.stop(0)

    companion object { const val ID = "our-id"; const val SECRET = "our-secret" }
}

class GoogleSignInTest {
    private val google = FakeGoogle()
    @AfterTest fun stop() { google.close(); GoogleSignIn.photos = null; MediaService.standIn = null }

    private fun runWithGoogle(block: suspend ApplicationTestBuilder.() -> Unit) = google.client.let { runTestApp(mapOf("google.id" to it.id, "google.secret" to it.secret, "google.tokenUrl" to it.tokenUrl), block) }

    private suspend fun ApplicationTestBuilder.start(returnTo: String = GoogleSignIn.APP_ADDRESS): JsonElement =
        api(HttpMethod.Post, "/users/google/start", body = """{"returnTo":"$returnTo"}""").bodyAsText().toJson()

    private suspend fun ApplicationTestBuilder.back(state: String, code: String? = "good"): HttpResponse =
        createClient { followRedirects = false }.get("/users/google/back?state=$state" + (code?.let { "&code=$it" } ?: "&error=access_denied"))

    /** Up to the app opening again. Returns the ticket and the code. */
    private suspend fun ApplicationTestBuilder.choose(): Pair<String, String> {
        val started = start(); val page = back(google.visit(started.field("url")!!)); assertEquals(HttpStatusCode.OK, page.status, page.bodyAsText())
        return started.field("ticket")!! to assertNotNull(page.headers["Refresh"]).substringAfter("url=divishare://google?code=")
    }

    private suspend fun ApplicationTestBuilder.finish(with: Pair<String, String>, password: String? = null): HttpResponse =
        api(HttpMethod.Post, "/users/google/finish", body = """{"ticket":"${with.first}","code":"${with.second}","deviceId":"d1"${password?.let { ""","password":"$it"""" }.orEmpty()}}""", lang = "es")

    private suspend fun ApplicationTestBuilder.me(answer: JsonElement) = api(HttpMethod.Get, "/users/me", Session("", answer.field("token")!!)).bodyAsText().toJson()

    @Test
    fun `without the keys of Google it is not offered`() = runTestApp {
        assertEquals("false", api(HttpMethod.Get, "/users/google").bodyAsText().toJson().field("enabled"))
        assertEquals(HttpStatusCode.NotFound, api(HttpMethod.Post, "/users/google/start", body = """{"returnTo":"divishare://google"}""").status)
    }

    @Test
    fun `the first time makes the account and the next ones open it, whatever the email is then`() = runWithGoogle {
        assertEquals("true", api(HttpMethod.Get, "/users/google").bodyAsText().toJson().field("enabled"))
        val first = finish(choose()).bodyAsText().toJson()
        assertEquals("ana@gmail.com", first.field("email")); assertEquals("Ana Gil", me(first).field("name"))
        google.email = "ana.gil@gmail.com"
        val second = finish(choose()).bodyAsText().toJson()
        assertEquals(first.field("userId"), second.field("userId")); assertEquals("ana@gmail.com", second.field("email"))
        // The session is renewed like any other
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Post, "/users/refresh", body = """{"email":"ana@gmail.com","deviceId":"d1","refreshToken":"${second.field("refreshToken")}"}""").status)
        // Someone else with the address that is free now is another person
        google.subject = "g-2"; assertNotEquals(first.field("userId"), finish(choose()).bodyAsText().toJson().field("userId"))
    }

    @Test
    fun `whoever has no photo gets the one of Google, and keeps their own`() = runWithGoogle {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0)
        val asked = mutableListOf<String>(); var uploads = 0
        suspend fun photoAfterComingIn() = me(finish(choose()).bodyAsText().toJson()).field("avatarUrl")
        MediaService.standIn = { folder, id -> "https://photos/$folder/$id/${++uploads}" }
        // Anywhere else is not asked for, and what is not a picture is not kept. They come in anyway
        GoogleSignIn.photos = { asked += it; "<html>".toByteArray() }
        google.picture = "https://localhost/photo"; assertNull(photoAfterComingIn()); assertEquals(0, asked.size)
        google.picture = "https://lh3.googleusercontent.com/a/x=s96-c"; assertNull(photoAfterComingIn()); assertEquals(1, asked.size)
        GoogleSignIn.photos = { jpeg }
        assertTrue(photoAfterComingIn()!!.startsWith("https://photos/avatars/")); assertEquals(1, uploads)
        assertTrue(photoAfterComingIn()!!.endsWith("/1")); assertEquals(1, uploads)
    }

    @Test
    fun `an account that exists asks for its password once`() = runWithGoogle {
        val before = registerAndLogin(email = "ana@gmail.com")
        val chosen = choose()
        val asked = finish(chosen).bodyAsText().toJson()
        assertEquals(listOf("false", "true", null), listOf("success", "needsPassword", "token").map { asked.field(it) })
        assertEquals(HttpStatusCode.Unauthorized, finish(chosen, "Wrong123!").status)
        assertEquals(before.userId, finish(chosen, "Passw0rd!").bodyAsText().toJson().field("userId"))
        // The code is over once it has been used
        assertEquals(HttpStatusCode.UnprocessableEntity, finish(chosen, "Passw0rd!").status)
        assertEquals(before.userId, finish(choose()).bodyAsText().toJson().field("userId"))
        // The password is still good, and guessing it from here has the same limit
        registerAndLogin(email = "ana@gmail.com")
        google.subject = "g-2"; val other = choose()
        assertEquals(HttpStatusCode.TooManyRequests, (1..11).map { finish(other, "Wrong123!").status }.last())
    }

    @Test
    fun `an account of Google can have a password afterwards`() = runWithGoogle {
        val id = finish(choose()).bodyAsText().toJson().field("userId")
        suspend fun login() = api(HttpMethod.Post, "/users/login", body = """{"email":"ana@gmail.com","password":"Passw0rd!","deviceId":"d2"}""", lang = "es")
        login().let { assertEquals(HttpStatusCode.BadRequest, it.status); assertTrue("Google" in it.bodyAsText()) }
        api(HttpMethod.Post, "/users/recover-password", body = """{"email":"ana@gmail.com"}""")
        val pin = transaction { UsersTable.selectAll().single()[UsersTable.resetPin] }
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Post, "/users/reset-password", body = """{"email":"ana@gmail.com","pin":"$pin","newPassword":"Passw0rd!"}""").status)
        assertEquals(id, login().bodyAsText().toJson().field("userId")); assertEquals(id, finish(choose()).bodyAsText().toJson().field("userId"))
    }

    @Test
    fun `the code is no use without the ticket, nor the other way round`() = runWithGoogle {
        val mine = choose(); val other = start().field("ticket")!!
        listOf(other to mine.second, mine.first to "made-up", mine.first to "").forEach { assertEquals(HttpStatusCode.UnprocessableEntity, finish(it).status) }
        // Loading the page again does not give another code
        val started = start(); val state = google.visit(started.field("url")!!)
        assertEquals(HttpStatusCode.OK, back(state).status); assertEquals(HttpStatusCode.Gone, back(state).status); assertEquals(HttpStatusCode.Gone, back("made-up").status)
        assertEquals(HttpStatusCode.OK, finish(mine).status)
    }

    @Test
    fun `it only goes back to our own apps`() = runWithGoogle {
        listOf("https://bad.example/", "http://127.0.0.1:80@bad.example/", "http://127.0.0.1:5000/other", "divishare://google.bad", "http://localhost:8081/other.html", "").forEach {
            assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/users/google/start", body = """{"returnTo":"$it"}""").status, it)
        }
        listOf("http://127.0.0.1:50123/", "http://localhost:8080/google.html").forEach { address ->
            val done = back(google.visit(start(address).field("url")!!))
            assertEquals(HttpStatusCode.Found, done.status); assertTrue(done.headers[HttpHeaders.Location]!!.startsWith("$address?code="))
        }
        val left = back(google.visit(start().field("url")!!), code = null); assertEquals("0; url=divishare://google?error=cancelled", left.headers["Refresh"])
    }

    @Test
    fun `what Google says is checked`() = runWithGoogle {
        suspend fun fails(change: FakeGoogle.() -> Unit, undo: FakeGoogle.() -> Unit) {
            google.change(); val page = back(google.visit(start().field("url")!!)); google.undo()
            assertEquals("0; url=divishare://google?error=failed", page.headers["Refresh"])
        }
        fails({ isVerified = false }, { isVerified = true }); fails({ audience = "another" }, { audience = FakeGoogle.ID }); fails({ issuer = "https://bad.example" }, { issuer = "accounts.google.com" })
        fails({ lives = -1 }, { lives = 60_000 }); fails({ changesNonce = true }, { changesNonce = false }); fails({ email = "" }, { email = "ana@gmail.com" })
        assertEquals("0; url=divishare://google?error=failed", back(google.visit(start().field("url")!!), "bad").headers["Refresh"])
        assertEquals(HttpStatusCode.OK, finish(choose()).status)
    }

    @Test
    fun `an account that is deleted is not opened by Google, and at the end nothing of it is left`() = runWithGoogle {
        val session = finish(choose()).bodyAsText().toJson()
        api(HttpMethod.Delete, "/users", Session("", session.field("token")!!))
        assertEquals(HttpStatusCode.Forbidden, finish(choose()).status)
        transaction { UsersTable.update { it[deletedAt] = 1L } }
        AccountCleanupWorker(removeAvatar = {}).runOnce()
        assertEquals(0, transaction { UserIdentitiesTable.selectAll().count() })
        assertNotEquals(session.field("userId"), finish(choose()).bodyAsText().toJson().field("userId"))
    }
}

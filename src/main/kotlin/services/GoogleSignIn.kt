package com.jrb.services

import com.auth0.jwt.JWT
import com.auth0.jwt.exceptions.JWTDecodeException
import com.jrb.utils.AppConfig
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import com.jrb.utils.CredentialPolicy
import com.jrb.utils.ImageValidation
import com.jrb.utils.rejectBadRequest
import com.jrb.utils.rejectNotFound
import com.jrb.utils.rejectUnprocessable
import io.ktor.server.config.ApplicationConfig
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val TAG = "GoogleSignIn"
private const val SIGN_IN_URL = "https://accounts.google.com/o/oauth2/v2/auth"
private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
private const val ATTEMPT_MS = 10 * 60_000L
private const val SECRET_BYTES = 32
private const val MAX_NAME = 60
private val issuers = setOf("https://accounts.google.com", "accounts.google.com")
private val computer = Regex("http://127\\.0\\.0\\.1:\\d{1,5}/")

/** The program registered with Google (docs/GOOGLE.md). Without it nobody is offered this way in. */
class GoogleClient(val id: String, val secret: String, val tokenUrl: String = TOKEN_URL) {
    val isKnown get() = id.isNotBlank() && secret.isNotBlank()

    companion object {
        /** The tests give their own in the configuration of the application. */
        fun of(config: ApplicationConfig): GoogleClient {
            fun setting(name: String, default: String) = config.propertyOrNull("google.$name")?.getString() ?: default
            return GoogleClient(setting("id", AppConfig.googleClientId), setting("secret", AppConfig.googleClientSecret), setting("tokenUrl", TOKEN_URL))
        }
    }
}

/** Who Google says that they are. [subject] never changes; the email can. */
class GooglePerson(val subject: String, val email: String, val name: String, /** Where their photo is, if they have one. */ val photo: String? = null)

/** Where the browser is sent, and what the app has to keep to ask for the session afterwards. */
class GoogleStart(val url: String, val ticket: String)

/**
 * Signing in with Google, the same for every device: the app opens the browser, the person chooses their account there, Google sends the browser
 * back to this server and this one back to the app, with a code that is good once.
 *
 * The session needs two things that never travel together: the ticket, that only the app that started has, and the code, that only reaches the
 * device where the person is. So a link sent to somebody else does not open a session for whoever sent it, and an app that caught the code
 * could do nothing with it.
 *
 * In memory, like LiveTickets: they live a few minutes.
 */
class GoogleSignIn(private val client: GoogleClient) {

    private class Attempt(val ticket: String, val returnTo: String, val nonce: String, val verifier: String, val expiresAt: Long) {
        @Volatile var code: String? = null
        @Volatile var person: GooglePerson? = null
    }

    private val random = SecureRandom()
    private val attempts = ConcurrentHashMap<String, Attempt>()

    val isOn: Boolean get() = client.isKnown

    fun start(returnTo: String, now: Long = System.currentTimeMillis()): GoogleStart {
        if (!isOn) rejectNotFound(Constants.Messages.GOOGLE_OFF)
        // Only to our own apps: anywhere else, the code would be given to a stranger
        if (!isOurs(returnTo)) rejectBadRequest()
        attempts.entries.removeIf { it.value.expiresAt < now }
        val state = secret()
        val attempt = Attempt(secret(), returnTo, secret(), secret(), now + ATTEMPT_MS)
        attempts[state] = attempt
        val url = SIGN_IN_URL + "?" + form(
            "client_id" to client.id, "response_type" to "code", "scope" to "openid email profile", "redirect_uri" to redirect, "state" to state, "nonce" to attempt.nonce,
            "code_challenge" to encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(attempt.verifier.toByteArray())), "code_challenge_method" to "S256",
            // On a shared device it always asks who it is
            "prompt" to "select_account"
        )
        return GoogleStart(url, attempt.ticket)
    }

    /** The browser is back from Google. Where to send it now, or null when nobody was waiting for it. */
    suspend fun back(state: String?, code: String?, now: Long = System.currentTimeMillis()): String? {
        val attempt = state?.let(attempts::get)?.takeIf { it.expiresAt >= now && it.code == null } ?: return null
        fun to(name: String, value: String) = "${attempt.returnTo}?$name=$value"
        if (code == null) return to("error", "cancelled").also { attempts.remove(state) }
        return try {
            attempt.person = personOf(tokenFor(code, attempt.verifier), attempt.nonce, now)
            to("code", secret().also { attempt.code = it })
        } catch (e: Exception) {
            attempts.remove(state)
            AppLogger.error(TAG, "Google did not say who it was", e)
            to("error", "failed")
        }
    }

    /** Who it was. It can be asked again with the same two until [close]: they may have to type their password. */
    fun personFor(ticket: String, code: String, now: Long = System.currentTimeMillis()): GooglePerson =
        attempts.values.firstOrNull { same(it.ticket, ticket) && it.expiresAt >= now && same(it.code, code) }?.person ?: rejectUnprocessable(Constants.Messages.GOOGLE_EXPIRED)

    /** The photo itself, or null when there is none or it does not come: nobody is left outside for a photo. */
    suspend fun photoOf(person: GooglePerson): ByteArray? {
        val address = person.photo?.takeIf(::isPhoto) ?: return null
        return try {
            val bytes = photos?.invoke(address) ?: withContext(Dispatchers.IO) {
                // It comes in 96 dots unless a size is asked for
                val request = HttpRequest.newBuilder(URI.create(address.replace(photoSize, "=s$PHOTO_DOTS-c"))).timeout(PHOTO_WAIT).build()
                val response = HttpClient.newBuilder().connectTimeout(PHOTO_WAIT).build().use { it.send(request, HttpResponse.BodyHandlers.ofByteArray()) }
                response.body().takeIf { response.statusCode() == 200 }
            }
            bytes?.takeIf(ImageValidation::isAccepted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.error(TAG, "The photo of Google did not come", e)
            null
        }
    }

    fun close(ticket: String) { attempts.values.removeIf { same(it.ticket, ticket) } }

    private fun isOurs(address: String) = address == APP_ADDRESS || computer.matches(address) || (AppConfig.corsAllowedOrigins + AppConfig.publicUrl).any { address == "${it.trimEnd('/')}/google.html" }

    private suspend fun tokenFor(code: String, verifier: String): String = withContext(Dispatchers.IO) {
        val request = HttpRequest.newBuilder(URI.create(client.tokenUrl)).timeout(Duration.ofSeconds(20)).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form("code" to code, "client_id" to client.id, "client_secret" to client.secret, "redirect_uri" to redirect, "grant_type" to "authorization_code", "code_verifier" to verifier))).build()
        val response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().use { it.send(request, HttpResponse.BodyHandlers.ofString()) }
        // What it answers has no secrets, but it does have the reason: a wrong secret, or an address that is not registered
        check(response.statusCode() == 200) { "Google answered ${response.statusCode()}: ${response.body().take(300)}" }
        Json.parseToJsonElement(response.body()).jsonObject.getValue("id_token").jsonPrimitive.content
    }

    /** It comes straight from Google over https, asked for with our secret, so its signature adds nothing (OpenID Connect Core, 3.1.3.7). The rest is checked. */
    private fun personOf(token: String, nonce: String, now: Long): GooglePerson {
        val said = try { JWT.decode(token) } catch (e: JWTDecodeException) { throw IllegalStateException("Not a token", e) }
        check(said.issuer in issuers) { "Issued by ${said.issuer}" }
        check(client.id in said.audience.orEmpty()) { "For another program" }
        check((said.expiresAt?.time ?: 0) > now) { "Expired" }
        check(said.getClaim("nonce").asString() == nonce) { "Of another attempt" }
        check(said.getClaim("email_verified").let { it.asBoolean() == true || it.asString() == "true" }) { "Email not verified" }
        val email = CredentialPolicy.normalizeEmail(said.getClaim("email").asString().orEmpty())
        check(CredentialPolicy.isValidEmail(email) && !said.subject.isNullOrBlank()) { "Without an email" }
        val name = said.getClaim("name").asString().orEmpty().filterNot { it.isISOControl() || it == '(' || it == ')' }.trim().take(MAX_NAME)
        return GooglePerson(said.subject, email, name.ifEmpty { email.substringBefore('@').take(MAX_NAME) }, said.getClaim("picture").asString())
    }

    private fun secret(): String = encoder.encodeToString(ByteArray(SECRET_BYTES).also(random::nextBytes))

    private fun same(one: String?, other: String): Boolean = one != null && MessageDigest.isEqual(one.toByteArray(), other.toByteArray())

    companion object {
        /** The phones open the app with it (androidApp/src/main/AndroidManifest.xml). */
        const val APP_ADDRESS = "divishare://google"

        /** Only for the tests: what is at the address of a photo. */
        @Volatile internal var photos: ((address: String) -> ByteArray?)? = null
        private val photoSize = Regex("=s\\d+-c$")
        private const val PHOTO_DOTS = 400
        private val PHOTO_WAIT = Duration.ofSeconds(4)

        // Only from where Google keeps them: this server asks for nothing else on behalf of anyone
        private fun isPhoto(address: String): Boolean = runCatching { URI(address) }.getOrNull()?.let { it.scheme == "https" && it.host?.endsWith(".googleusercontent.com") == true } == true

        private val encoder = Base64.getUrlEncoder().withoutPadding()

        /** It has to be written exactly like this in the console of Google. */
        private val redirect get() = "${AppConfig.publicUrl}/users/google/back"

        private fun form(vararg values: Pair<String, String>) = values.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, Charsets.UTF_8)}" }
    }
}

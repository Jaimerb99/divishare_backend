package com.jrb.notifications

import com.jrb.support.*
import com.sun.net.httpserver.HttpServer
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val PHONE = "fcm:dQw4w9WgXcQ:APA91bEexampleexampleexample_-1"

class FirebaseChannelTest {
    private fun file(): String {
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded
        val pem = "-----BEGIN PRIVATE KEY-----\\n" + Base64.getEncoder().encodeToString(key).chunked(64).joinToString("\\n") + "\\n-----END PRIVATE KEY-----\\n"
        return Base64.getEncoder().encodeToString("""{"project_id":"divi","private_key_id":"k1","client_email":"a@divi.iam","private_key":"$pem"}""".toByteArray())
    }

    /** A Google of our own: how many passes it has given, what it has been sent and what it answers. */
    private class Google : AutoCloseable {
        var passes = 0
        val sent = mutableListOf<String>()
        var status = 200
        var answer = "{}"
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { call ->
                val body = call.requestBody.readBytes().decodeToString()
                val isPass = call.requestURI.path == "/token"
                if (isPass) passes++ else sent += "${call.requestURI.path} ${call.requestHeaders.getFirst("Authorization")} $body"
                val text = (if (isPass) """{"access_token":"pass$passes","expires_in":3600}""" else answer).toByteArray()
                call.sendResponseHeaders(if (isPass) 200 else status, text.size.toLong())
                call.responseBody.use { it.write(text) }
            }
            start()
        }
        val address = "http://127.0.0.1:${server.address.port}"
        override fun close() = server.stop(0)
    }

    private val message = PushMessage("Viaje secreto", "Ana ha añadido Cena: 86,40 €", "./", "g")

    @Test
    fun `it only wakes the phone up, without saying what has happened`() = Google().use { google ->
        val channel = FirebaseChannel(assertNotNull(FirebaseAccount.of(file())), "${google.address}/token", google.address)
        repeat(2) { assertEquals(PushResult.SENT, channel.send(PushAddress(PHONE, "", ""), message)) }
        assertEquals(1, google.passes)
        val said = google.sent.first()
        assertContains(said, "/v1/projects/divi/messages:send Bearer pass1")
        assertContains(said, "\"token\":\"${PHONE.removePrefix("fcm:")}\"")
        assertContains(said, "\"priority\":\"HIGH\"")
        listOf("Viaje", "Ana", "86,40").forEach { assertFalse(said.contains(it), said) }
    }

    @Test
    fun `it knows a phone that is gone from a service that fails`() = Google().use { google ->
        val channel = FirebaseChannel(assertNotNull(FirebaseAccount.of(file())), "${google.address}/token", google.address)
        fun answer(status: Int, body: String): PushResult { google.status = status; google.answer = body; return channel.send(PushAddress(PHONE, "", ""), message) }
        assertEquals(PushResult.GONE, answer(404, """{"error":{"status":"NOT_FOUND","details":[{"@type":"x","errorCode":"UNREGISTERED"}]}}"""))
        assertEquals(PushResult.FAILED, answer(404, """{"error":{"status":"NOT_FOUND"}}"""))
        assertEquals(PushResult.FAILED, answer(400, """{"error":{"status":"INVALID_ARGUMENT"}}"""))
        assertEquals(PushResult.RETRY, answer(503, "busy"))
        assertEquals(PushResult.RETRY, answer(401, """{"error":{"status":"UNAUTHENTICATED"}}"""))
        answer(200, "{}")
        assertEquals(2, google.passes)
    }

    @Test
    fun `a missing or broken key turns it off without stopping the server`() {
        listOf("", " ", "nonsense", Base64.getEncoder().encodeToString("{}".toByteArray())).forEach { assertNull(FirebaseAccount.of(it)) }
    }

    @Test
    fun `each device goes through its own service`() {
        val used = mutableListOf<String>()
        val both = PushChannels({ _, _ -> used += "browser"; PushResult.SENT }, { _, _ -> used += "phone"; PushResult.SENT })
        both.send(PushAddress(PHONE, "", ""), message)
        both.send(PushAddress("https://fcm.googleapis.com/x", "k", "s"), message)
        assertEquals(listOf("phone", "browser"), used)
        assertEquals(PushResult.FAILED, PushChannels({ _, _ -> PushResult.SENT }, null).send(PushAddress(PHONE, "", ""), message))
    }

    @Test
    fun `a phone is registered without keys and told like the rest`() = runTestApp {
        val w = newWorld()
        val sent = mutableListOf<String>()
        val dispatcher = NoticeDispatcher { PushChannel { to, _ -> sent += to.address; PushResult.SENT } }
        suspend fun register(address: String) = api(HttpMethod.Put, "/notifications/device", w.member, """{"deviceId":"device-member","address":"$address"}""").status
        assertEquals(HttpStatusCode.NoContent, register(PHONE))
        listOf("fcm:", "fcm:short", "fcm:../../../../../../../../../../x", "https://fcm.googleapis.com/x").forEach { assertEquals(HttpStatusCode.BadRequest, register(it), it) }
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        dispatcher.runOnce()
        assertEquals(listOf(PHONE), sent)
        assertContains(api(HttpMethod.Get, "/notifications/key", w.member).bodyAsText(), "\"publicKey\"")
    }

    @Test
    fun `the first page says what it is and links to the legal ones`() = runTestApp {
        val es = api(HttpMethod.Get, "/", lang = "es").bodyAsText()
        assertContains(es, "quién debe a quién")
        listOf("/legal/privacidad", "/legal/terminos", "/legal/eliminar-cuenta", "http://localhost:8081").forEach { assertContains(es, it) }
        assertContains(api(HttpMethod.Get, "/", lang = "en").bodyAsText(), "who owes whom")
        assertFalse(es.contains("home_page_"))
    }
}

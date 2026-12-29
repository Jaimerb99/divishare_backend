package com.jrb.notifications

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.jrb.utils.AppLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.util.Base64

private const val TAG = "FirebaseChannel"

/** The key file that Firebase gives for a server (docs/AVISOS.md). */
class FirebaseAccount(val project: String, val email: String, val keyId: String, val key: RSAPrivateKey) {
    // Never the key
    override fun toString() = "FirebaseAccount($project)"

    companion object {
        /** [encoded] is the whole file in base64. Null when there is none or it cannot be read: then Android goes on asking by itself. */
        fun of(encoded: String): FirebaseAccount? {
            if (encoded.isBlank()) return null
            return try {
                val file = Json.parseToJsonElement(String(Base64.getMimeDecoder().decode(encoded))).jsonObject
                fun value(name: String) = file.getValue(name).jsonPrimitive.content
                val key = value("private_key").lines().filterNot { it.startsWith("-----") }.joinToString("")
                FirebaseAccount(
                    value("project_id"), value("client_email"), value("private_key_id"),
                    KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(key))) as RSAPrivateKey
                )
            } catch (e: Exception) {
                // Only the kind of error: the message could carry a piece of the key
                AppLogger.warn(TAG, "FIREBASE_ACCOUNT cannot be read (${e.javaClass.simpleName}): Android will not be told at once")
                null
            }
        }
    }
}

/**
 * Wakes up the Android app with Firebase. It carries nothing of what has happened: the app asks this server for it
 * (GET /notifications?after=), so Google sees neither names nor amounts, and nothing is ever told twice.
 */
class FirebaseChannel(
    private val account: FirebaseAccount,
    private val tokenUrl: String = "https://oauth2.googleapis.com/token",
    private val service: String = "https://fcm.googleapis.com"
) : PushChannel {
    private class Pass(val value: String, val renewAt: Instant)

    private val client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
    private var pass: Pass? = null

    override fun send(to: PushAddress, message: PushMessage): PushResult {
        val body = buildJsonObject {
            putJsonObject("message") {
                put("token", to.address.removePrefix(PREFIX))
                putJsonObject("data") { put("news", "1") }
                putJsonObject("android") {
                    // Without it a sleeping phone would keep it for later
                    put("priority", "HIGH")
                    put("ttl", "${LIFE.seconds}s")
                    // One is enough for a phone that was off: it asks for everything
                    put("collapse_key", "news")
                }
            }
        }
        val request = HttpRequest.newBuilder(URI("$service/v1/projects/${account.project}/messages:send")).timeout(TIMEOUT)
            .header("Authorization", "Bearer ${currentPass()}").header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        val status = response.statusCode()
        if (status in 200..299) return PushResult.SENT
        val reason = reasonOf(response.body())
        AppLogger.warn(TAG, "Firebase answered $status $reason")
        return when {
            // Uninstalled, or an address of another project
            reason == "UNREGISTERED" || reason == "SENDER_ID_MISMATCH" -> PushResult.GONE
            status == 401 -> PushResult.RETRY.also { forgetPass() }
            status == 429 || status >= 500 -> PushResult.RETRY
            else -> PushResult.FAILED
        }
    }

    private fun reasonOf(body: String): String = runCatching {
        val error = Json.parseToJsonElement(body).jsonObject.getValue("error").jsonObject
        val details = error["details"] as? kotlinx.serialization.json.JsonArray
        details?.firstNotNullOfOrNull { (it as? JsonObject)?.get("errorCode")?.jsonPrimitive?.content } ?: error.getValue("status").jsonPrimitive.content
    }.getOrDefault("")

    @Synchronized private fun forgetPass() { pass = null }

    /** Lasts an hour, so it is asked for once and kept. */
    @Synchronized private fun currentPass(): String {
        val now = Instant.now()
        pass?.takeIf { now < it.renewAt }?.let { return it.value }
        val signed = JWT.create().withKeyId(account.keyId).withIssuer(account.email).withAudience(tokenUrl)
            .withClaim("scope", "https://www.googleapis.com/auth/firebase.messaging")
            .withIssuedAt(now).withExpiresAt(now + Duration.ofHours(1)).sign(Algorithm.RSA256(null, account.key))
        val form = "grant_type=${URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", Charsets.UTF_8)}&assertion=$signed"
        val request = HttpRequest.newBuilder(URI(tokenUrl)).timeout(TIMEOUT).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Google does not accept the account of Firebase: ${response.statusCode()} ${response.body().take(200)}" }
        val answer = Json.parseToJsonElement(response.body()).jsonObject
        val seconds = answer.getValue("expires_in").jsonPrimitive.int.toLong()
        return answer.getValue("access_token").jsonPrimitive.content.also { pass = Pass(it, now.plusSeconds(seconds - 300)) }
    }

    companion object {
        /** What comes before the address that Firebase gives to a phone, to tell it from that of a browser. */
        const val PREFIX = "fcm:"
        private val TIMEOUT: Duration = Duration.ofSeconds(10)
        private val LIFE: Duration = Duration.ofDays(1)
        private val token = Regex("[A-Za-z0-9_:.\\-]{20,1000}")

        fun isAddress(address: String) = address.startsWith(PREFIX) && token.matches(address.removePrefix(PREFIX))
    }
}

/** Each device through its own service. Without [phones] the Android ones are left alone. */
class PushChannels(private val browsers: PushChannel, private val phones: PushChannel?) : PushChannel {
    override fun send(to: PushAddress, message: PushMessage): PushResult =
        if (to.address.startsWith(FirebaseChannel.PREFIX)) phones?.send(to, message) ?: PushResult.FAILED else browsers.send(to, message)
}

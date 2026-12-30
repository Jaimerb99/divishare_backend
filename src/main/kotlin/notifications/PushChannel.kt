package com.jrb.notifications

import com.jrb.db.ServerKeysTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.utils.AppConfig
import com.jrb.utils.AppLogger
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** [url] is what opens when it is tapped, from the address of the web app. */
@Serializable
data class PushMessage(val title: String, val body: String, val url: String, val tag: String)

class PushAddress(val address: String, val publicKey: String, val authSecret: String)

/** GONE: that browser is no longer there and is forgotten. RETRY: it may work later. */
enum class PushResult { SENT, GONE, RETRY, FAILED }

fun interface PushChannel {
    /** Blocks while it talks to the push service. */
    fun send(to: PushAddress, message: PushMessage): PushResult
}

class PushKeys(val publicKey: String, val privateKey: String) {
    companion object {
        private const val NAME = "web_push"
        @Volatile private var kept: PushKeys? = null

        /** Always the same pair: with another one, every browser would have to be asked for permission again. */
        suspend fun get(): PushKeys = kept ?: dbQuery {
            fun saved() = ServerKeysTable.selectAll().where { ServerKeysTable.name eq NAME }.singleOrNull()
                ?.let { PushKeys(it[ServerKeysTable.publicKey], it[ServerKeysTable.privateKey]) }
            saved() ?: run {
                val pair = WebPushCrypto.newKeys()
                ServerKeysTable.insertIgnore {
                    it[name] = NAME
                    it[publicKey] = WebPushCrypto.encode(pair.public as ECPublicKey)
                    it[privateKey] = WebPushCrypto.encode(pair.private as ECPrivateKey)
                }
                checkNotNull(saved())
            }
        }.also { kept = it }
    }
}

class WebPushChannel(private val keys: PushKeys) : PushChannel {
    private class Signature(val value: String, val renewAt: Instant)

    private val client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
    // Apple asks not to sign more than once an hour
    private val signatures = ConcurrentHashMap<String, Signature>()

    override fun send(to: PushAddress, message: PushMessage): PushResult {
        if (!isAllowed(to.address)) return PushResult.GONE
        val uri = URI(to.address)
        val body = WebPushCrypto.encrypt(Json.encodeToString(PushMessage.serializer(), message).toByteArray(), to.publicKey, to.authSecret)
        val request = HttpRequest.newBuilder(uri).timeout(TIMEOUT)
            .header("Authorization", "vapid t=${signatureFor("${uri.scheme}://${uri.authority}")}, k=${keys.publicKey}")
            .header("Content-Encoding", "aes128gcm")
            .header("Content-Type", "application/octet-stream")
            .header("TTL", LIFE.seconds.toString())
            .header("Urgency", "normal")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        // The address identifies the device, so it is not written down
        if (response.statusCode() !in 200..299) AppLogger.warn(TAG, "${uri.host} answered ${response.statusCode()}: ${response.body().take(200)}")
        return when (response.statusCode()) {
            in 200..299 -> PushResult.SENT
            404, 410 -> PushResult.GONE
            429, in 500..599 -> PushResult.RETRY
            else -> PushResult.FAILED
        }
    }

    private fun signatureFor(audience: String): String {
        val now = Instant.now()
        return signatures.compute(audience) { _, current ->
            if (current != null && now < current.renewAt) current
            else Signature(
                WebPushCrypto.signature(audience, AppConfig.publicUrl, keys.publicKey, keys.privateKey, now + Duration.ofHours(12)),
                now + Duration.ofHours(6)
            )
        }!!.value
    }

    companion object {
        private const val TAG = "WebPushChannel"
        private val TIMEOUT: Duration = Duration.ofSeconds(10)
        private val LIFE: Duration = Duration.ofDays(1)
        private val services = listOf("googleapis.com", "google.com", "push.services.mozilla.com", "push.apple.com", "notify.windows.com")

        /**
         * The address comes from the device, and this server will call it: only the push services of the browsers are
         * accepted, or anybody could make it knock on doors of its own network.
         */
        fun isAllowed(address: String): Boolean {
            val uri = runCatching { URI(address) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return uri.scheme == "https" && uri.port == -1 && uri.userInfo == null && services.any { host == it || host.endsWith(".$it") }
        }
    }
}

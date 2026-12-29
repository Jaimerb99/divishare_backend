package com.jrb.notifications

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.security.KeyPair
import java.security.interfaces.ECPublicKey
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebPushCryptoTest {

    // The example of RFC 8291, appendix A
    private val browserKey = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"
    private val senderPublic = "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8"
    private val senderPrivate = "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw"

    @Test
    fun `it encrypts exactly like the example of the standard`() {
        val body = WebPushCrypto.encrypt(
            message = "When I grow up, I want to be a watermelon".toByteArray(), browserKey = browserKey, browserSecret = "BTBZMqHH6r4Tts7J_aSIgg",
            ephemeral = KeyPair(WebPushCrypto.publicKey(senderPublic), WebPushCrypto.privateKey(senderPrivate)), salt = WebPushCrypto.decode("DGv6ra1nlYgDCS1FRnbzlw")
        )
        assertEquals(
            "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
            WebPushCrypto.encode(body)
        )
    }

    @Test
    fun `the signature is checked with the public key and says for whom it is`() {
        val token = WebPushCrypto.signature("https://web.push.apple.com", "mailto:a@test.com", senderPublic, senderPrivate, Instant.now().plusSeconds(3600))
        val read = JWT.require(Algorithm.ECDSA256(WebPushCrypto.publicKey(senderPublic), null)).withAudience("https://web.push.apple.com").build().verify(token)
        assertEquals("mailto:a@test.com", read.subject)
    }

    @Test
    fun `keys come back the same and made-up ones are refused`() {
        repeat(50) {
            val key = WebPushCrypto.encode(WebPushCrypto.newKeys().public as ECPublicKey)
            assertEquals(key, WebPushCrypto.encode(WebPushCrypto.publicKey(key)))
        }
        assertFails { WebPushCrypto.publicKey(browserKey.replace("BCV", "BCW")) }
        assertFails { WebPushCrypto.publicKey("AAAA") }
    }

    @Test
    fun `only the push services of the browsers are called`() {
        listOf("https://fcm.googleapis.com/fcm/send/a", "https://web.push.apple.com/a", "https://updates.push.services.mozilla.com/wpush/v2/a").forEach { assertTrue(WebPushChannel.isAllowed(it), it) }
        listOf(
            "http://fcm.googleapis.com/a", "https://localhost/a", "https://169.254.169.254/latest", "https://evilgoogle.com/a", "https://google.com.evil.com/a",
            "https://google.com:8443/a", "https://google.com@10.0.0.1/a", "https://db:5432", "nothing"
        ).forEach { assertFalse(WebPushChannel.isAllowed(it), it) }
    }
}

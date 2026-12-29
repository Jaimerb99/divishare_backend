package com.jrb.notifications

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The two pieces of cryptography of Web Push, with nothing but what Java brings: encrypting the message for one browser
 * (RFC 8291 and 8188) and signing who sends it (VAPID, RFC 8292). Keys travel as the browser gives them: base64url of
 * the uncompressed point (65 bytes) or of the private number (32 bytes).
 */
object WebPushCrypto {
    private const val COORDINATE_BYTES = 32
    private const val POINT_BYTES = 65
    private const val AUTH_BYTES = 16
    private const val RECORD_SIZE = 4096
    private const val UNCOMPRESSED: Byte = 4
    private const val LAST_RECORD: Byte = 2

    private val curve: ECParameterSpec =
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)

    fun newKeys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun decode(text: String): ByteArray = Base64.getUrlDecoder().decode(text.trimEnd('='))

    fun encode(key: ECPublicKey): String = encode(pointOf(key))
    fun encode(key: ECPrivateKey): String = encode(key.s.toFixedBytes())

    /** Fails when it is not a point of the curve, which is also what keeps a made-up key out. */
    fun publicKey(text: String): ECPublicKey {
        val bytes = decode(text)
        require(bytes.size == POINT_BYTES && bytes[0] == UNCOMPRESSED) { "Not an uncompressed P-256 point" }
        val x = BigInteger(1, bytes.copyOfRange(1, 1 + COORDINATE_BYTES))
        val y = BigInteger(1, bytes.copyOfRange(1 + COORDINATE_BYTES, POINT_BYTES))
        val prime = (curve.curve.field as java.security.spec.ECFieldFp).p
        require((y * y).mod(prime) == (x.pow(3) + curve.curve.a * x + curve.curve.b).mod(prime)) { "Not on the curve" }
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve)) as ECPublicKey
    }

    fun privateKey(text: String): ECPrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, decode(text)), curve)) as ECPrivateKey

    fun isValidSecret(text: String): Boolean = runCatching { decode(text).size == AUTH_BYTES }.getOrDefault(false)

    /** The body of the request, in the aes128gcm encoding. [ephemeral] and [salt] are only given by the tests. */
    fun encrypt(
        message: ByteArray, browserKey: String, browserSecret: String,
        ephemeral: KeyPair = newKeys(), salt: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }
    ): ByteArray {
        val receiver = publicKey(browserKey)
        val senderPoint = pointOf(ephemeral.public as ECPublicKey)
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(ephemeral.private)
            doPhase(receiver, true)
            generateSecret()
        }
        val keyInfo = "WebPush: info\u0000".toByteArray() + pointOf(receiver) + senderPoint
        val secret = expand(hmac(decode(browserSecret), shared), keyInfo, 32)
        val pseudoRandom = hmac(salt, secret)
        val key = expand(pseudoRandom, "Content-Encoding: aes128gcm\u0000".toByteArray(), 16)
        val nonce = expand(pseudoRandom, "Content-Encoding: nonce\u0000".toByteArray(), 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)) }
        val encrypted = cipher.doFinal(message + LAST_RECORD)
        return ByteBuffer.allocate(salt.size + 4 + 1 + senderPoint.size + encrypted.size)
            .put(salt).putInt(RECORD_SIZE).put(senderPoint.size.toByte()).put(senderPoint).put(encrypted).array()
    }

    /** Proves to the push service of [audience] (scheme and host) that the message comes from this server. */
    fun signature(audience: String, contact: String, publicKey: String, privateKey: String, expiresAt: Instant): String = JWT.create()
        .withAudience(audience).withSubject(contact).withExpiresAt(expiresAt)
        .sign(Algorithm.ECDSA256(publicKey(publicKey), privateKey(privateKey)))

    private fun pointOf(key: ECPublicKey): ByteArray = byteArrayOf(UNCOMPRESSED) + key.w.affineX.toFixedBytes() + key.w.affineY.toFixedBytes()

    // BigInteger drops the zeros on the left and may add one for the sign
    private fun BigInteger.toFixedBytes(): ByteArray {
        val bytes = toByteArray()
        return if (bytes.size >= COORDINATE_BYTES) bytes.copyOfRange(bytes.size - COORDINATE_BYTES, bytes.size)
        else ByteArray(COORDINATE_BYTES - bytes.size) + bytes
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    // HKDF-Expand with a single block, enough for up to 32 bytes
    private fun expand(key: ByteArray, info: ByteArray, length: Int): ByteArray = hmac(key, info + 1.toByte()).copyOf(length)
}

package com.jrb.utils

import io.ktor.http.HttpStatusCode
import java.util.Base64

// Checks an uploaded image before it is sent to the storage: size first (without decoding it), then its real format
object ImageValidation {

    private const val MAX_BASE64_LENGTH = ((Constants.Validation.IMAGE_MAX_BYTES + 2) / 3) * 4

    fun decodeOrReject(base64Image: String): ByteArray {
        if (base64Image.length > MAX_BASE64_LENGTH) tooLarge()

        val bytes = try {
            Base64.getDecoder().decode(base64Image)
        } catch (e: IllegalArgumentException) {
            rejectBadRequest(Constants.Messages.ERROR_BAD_REQUEST)
        }

        if (bytes.size > Constants.Validation.IMAGE_MAX_BYTES) tooLarge()
        if (!isSupportedImage(bytes)) {
            throw RequestRejectedException(HttpStatusCode.UnsupportedMediaType, Constants.Messages.IMAGE_UNSUPPORTED)
        }
        return bytes
    }

    /** For a picture that did not come from the app (the photo of a Google account). */
    fun isAccepted(bytes: ByteArray): Boolean = bytes.size <= Constants.Validation.IMAGE_MAX_BYTES && isSupportedImage(bytes)

    // JPEG, PNG and WebP, recognised by their signature and not by what the client claims
    private fun isSupportedImage(b: ByteArray): Boolean {
        fun startsWith(vararg prefix: Int) =
            b.size >= prefix.size && prefix.indices.all { b[it] == prefix[it].toByte() }

        val isJpeg = startsWith(0xFF, 0xD8, 0xFF)
        val isPng = startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val isWebp = b.size >= 12 &&
                String(b, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(b, 8, 4, Charsets.US_ASCII) == "WEBP"
        return isJpeg || isPng || isWebp
    }

    private fun tooLarge(): Nothing =
        throw RequestRejectedException(HttpStatusCode.PayloadTooLarge, Constants.Messages.IMAGE_TOO_LARGE)
}

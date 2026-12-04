package com.jrb.utils

import java.nio.charset.StandardCharsets

// Rules for emails, names and passwords. The mobile app mirrors the password rules so users see them before submitting.
object CredentialPolicy {

    const val PASSWORD_MIN_LENGTH = 8

    // BCrypt only looks at the first 72 bytes, so longer passwords would be silently truncated
    const val PASSWORD_MAX_BYTES = 72

    private val emailRegex = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    fun normalizeEmail(email: String): String = email.trim().lowercase()

    fun isValidEmail(normalizedEmail: String): Boolean =
        normalizedEmail.length <= Constants.Validation.EMAIL_MAX_LENGTH && emailRegex.matches(normalizedEmail)

    fun isStrongPassword(password: String): Boolean =
        password.length >= PASSWORD_MIN_LENGTH &&
                password.toByteArray(StandardCharsets.UTF_8).size <= PASSWORD_MAX_BYTES &&
                password.any { it.isLowerCase() } &&
                password.any { it.isUpperCase() } &&
                password.any { it.isDigit() } &&
                password.any { !it.isLetterOrDigit() && !it.isWhitespace() }

    fun requireStrongPassword(password: String) {
        if (!isStrongPassword(password)) rejectBadRequest(Constants.Messages.WEAK_PASSWORD)
    }

    fun requireValidRegistration(normalizedEmail: String, name: String, password: String, normalizedPhone: String?) {
        if (!isValidEmail(normalizedEmail)) rejectBadRequest(Constants.Messages.INVALID_EMAIL)
        RequestValidation.requireValidPersonName(name, Constants.Validation.USER_NAME_MAX_LENGTH, Constants.Messages.INVALID_NAME)
        requireStrongPassword(password)
        ProfilePolicy.requireValidPhone(normalizedPhone)
    }
}

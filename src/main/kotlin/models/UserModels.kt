package com.jrb.models

import com.jrb.utils.CredentialPolicy
import kotlinx.serialization.Serializable

// What client sends
@Serializable
data class RegisterRequest(
    val email: String,
    val name: String,
    val password: String
)

// Public profile of the authenticated user
@Serializable
data class UserDto(
    val id: String,
    val email: String,
    val name: String
)

// Server response
@Serializable
data class GenericResponse(
    val success: Boolean,
    val message: String
)

// Request sent by the client to log in
@Serializable
data class LoginRequest(
    val email: String,
    val password: String,
    val deviceId: String,
)

// Response sent by the server upon successful login (will include JWT token later)
@Serializable
data class AuthResponse(
    val success: Boolean,
    val message: String,
    val userId: String? = null,
    val token: String? = null,
    val refreshToken: String? = null
)

// Request sent by the client to get a new JWT
@Serializable
data class LogoutRequest(
    val deviceId: String
)

@Serializable
data class RefreshTokenRequest(
    val email: String,
    val refreshToken: String,
    val deviceId: String
)

@Serializable
data class RecoverPasswordRequest(
    val email: String
)

@Serializable
data class VerifyPinRequest(
    val email: String,
    val pin: String
)

@Serializable
data class ResetPasswordRequest(
    val email: String,
    val pin: String,
    val newPassword: String
)

sealed class LoginResult {
    data class Success(val userId: String) : LoginResult()
    object InvalidCredentials : LoginResult()
    object DeactivatedReactivateNeeded : LoginResult()
    object PermanentlyDeleted : LoginResult()
    object WrongAuthProvider : LoginResult()
}

// Emails are compared in lower case, so every request that carries one is normalized on arrival
fun RegisterRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email), name = name.trim())
fun LoginRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun RefreshTokenRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun RecoverPasswordRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun VerifyPinRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun ResetPasswordRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))

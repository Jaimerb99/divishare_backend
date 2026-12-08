package com.jrb.models

import com.jrb.utils.CredentialPolicy
import com.jrb.utils.ProfilePolicy
import kotlinx.serialization.Serializable

// What client sends
@Serializable
data class RegisterRequest(
    val email: String,
    val name: String,
    val password: String,
    val phone: String? = null, // International format, e.g. +34666666666
    val birthDate: String? = null // ISO yyyy-MM-dd
)

// Second step of the sign-up: the code that was sent to the email creates the account
@Serializable
data class ConfirmRegistrationRequest(
    val email: String,
    val pin: String
)

sealed class RegistrationResult {
    data class Created(val name: String) : RegistrationResult()
    object EmailTaken : RegistrationResult()
    object InvalidPin : RegistrationResult()
    object Failed : RegistrationResult()
}

// Public profile of the authenticated user
@Serializable
data class UserDto(
    val id: String,
    val email: String,
    val name: String,
    val phone: String? = null,
    val avatarUrl: String? = null,
    val birthDate: String? = null, // ISO yyyy-MM-dd
    val gender: String? = null // MALE, FEMALE, OTHER or PREFER_NOT_TO_SAY
)

// Replaces the editable profile data: a null field clears the stored value. The email is not editable.
@Serializable
data class UpdateProfileRequest(
    val name: String,
    val phone: String? = null,
    val birthDate: String? = null,
    val gender: String? = null
)

// Phones (international format) and emails taken from the contacts of the device, to find who already uses the app
@Serializable
data class MatchContactsRequest(
    val keys: List<String>
)

// One per matched key, so the client can tell which of its contacts it belongs to
@Serializable
data class ContactMatchDto(
    val key: String,
    val userId: String,
    val name: String,
    val avatarUrl: String? = null
)

@Serializable
data class ContactMatchesDto(
    val matches: List<ContactMatchDto>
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
fun RegisterRequest.normalized() = copy(
    email = CredentialPolicy.normalizeEmail(email),
    name = name.trim(),
    phone = ProfilePolicy.normalizePhone(phone),
    birthDate = ProfilePolicy.normalizeText(birthDate)
)
fun ConfirmRegistrationRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email), pin = pin.trim())
fun UpdateProfileRequest.normalized() = copy(
    name = name.trim(),
    phone = ProfilePolicy.normalizePhone(phone),
    birthDate = ProfilePolicy.normalizeText(birthDate),
    gender = ProfilePolicy.normalizeGender(gender)
)
fun LoginRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun RefreshTokenRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun RecoverPasswordRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun VerifyPinRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))
fun ResetPasswordRequest.normalized() = copy(email = CredentialPolicy.normalizeEmail(email))

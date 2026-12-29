package com.jrb.routes

import com.jrb.models.AuthResponse
import com.jrb.models.ConfirmRegistrationRequest
import com.jrb.models.ContactMatchesDto
import com.jrb.models.GenericResponse
import com.jrb.models.GoogleFinishDto
import com.jrb.models.GoogleFinishRequest
import com.jrb.models.GoogleStartDto
import com.jrb.models.GoogleStartRequest
import com.jrb.models.GoogleStatusDto
import com.jrb.models.LoginRequest
import com.jrb.models.LoginResult
import com.jrb.models.LogoutRequest
import com.jrb.models.MatchContactsRequest
import com.jrb.models.RecoverPasswordRequest
import com.jrb.models.RefreshTokenRequest
import com.jrb.models.RegisterRequest
import com.jrb.models.RegistrationResult
import com.jrb.models.ResetPasswordRequest
import com.jrb.models.UpdateProfileRequest
import com.jrb.models.VerifyPinRequest
import com.jrb.models.normalized
import com.jrb.services.GooglePage
import com.jrb.services.GoogleSignIn
import com.jrb.services.MediaService
import com.jrb.services.UserService
import com.jrb.utils.AccountLimits
import com.jrb.utils.Constants
import com.jrb.utils.Messages
import com.jrb.utils.TokenManager
import com.jrb.utils.clientAddress
import com.jrb.utils.getLanguage
import io.ktor.http.*
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import java.util.UUID

fun Route.userRoutes(userService: UserService, google: GoogleSignIn, media: MediaService) {
    route("/users") {

        // First step: sends the code to the email. Nothing is created until it is entered in /register
        post("/register-code") {
            val request = call.receive<RegisterRequest>().normalized()
            val lang = call.getLanguage()
            AccountLimits.requireCodeAllowed(call.clientAddress())

            if (userService.requestRegistrationCode(request, lang)) {
                call.respond(
                    HttpStatusCode.OK,
                    GenericResponse(
                        success = true,
                        message = Messages.get(Constants.Messages.EMAIL_VERIFICATION_SENT, lang)
                    )
                )
            } else {
                call.respond(
                    HttpStatusCode.Conflict,
                    GenericResponse(
                        success = false,
                        message = Messages.get(Constants.Messages.REGISTER_CONFLICT, lang)
                    )
                )
            }
        }

        // Second step: the code creates the account
        post("/register") {
            val request = call.receive<ConfirmRegistrationRequest>().normalized()
            val lang = call.getLanguage()

            when (val result = userService.registerUser(request)) {
                is RegistrationResult.Created -> call.respond(
                    HttpStatusCode.Created,
                    GenericResponse(
                        success = true,
                        message = Messages.get(Constants.Messages.REGISTER_SUCCESS, lang, result.name)
                    )
                )
                RegistrationResult.EmailTaken -> call.respond(
                    HttpStatusCode.Conflict,
                    GenericResponse(success = false, message = Messages.get(Constants.Messages.REGISTER_CONFLICT, lang))
                )
                RegistrationResult.InvalidPin -> call.respond(
                    HttpStatusCode.Unauthorized,
                    GenericResponse(success = false, message = Messages.get(Constants.Messages.PIN_INVALID, lang))
                )
                RegistrationResult.Failed -> call.respond(
                    HttpStatusCode.InternalServerError,
                    GenericResponse(success = false, message = Messages.get(Constants.Messages.ERROR_INTERNAL_SERVER, lang))
                )
            }
        }

        post("/login") {
            val request = call.receive<LoginRequest>().normalized()

            val address = call.clientAddress()
            AccountLimits.requireLoginAllowed(request.email, address)
            call.respondLogin(userService, userService.loginUser(request), request.email, request.deviceId) {
                AccountLimits.loginSucceeded(request.email, address)
            }
        }

        // Whether the app has to show the button (docs/GOOGLE.md)
        get("/google") { call.respond(GoogleStatusDto(google.isOn)) }

        post("/google/start") {
            val request = call.receive<GoogleStartRequest>()
            AccountLimits.requireGoogleAllowed(call.clientAddress())
            val start = google.start(request.returnTo)
            call.respond(GoogleStartDto(start.url, start.ticket))
        }

        // Here Google sends the browser of the person, not the app
        get("/google/back") {
            val query = call.request.queryParameters
            val address = google.back(query["state"], query["code"])
            call.response.header("Referrer-Policy", "no-referrer")
            call.response.header(HttpHeaders.CacheControl, "no-store")
            // A computer or a browser follow it by themselves. A phone only opens an app from a page, and some want a tap
            if (address != null && !address.startsWith(GoogleSignIn.APP_ADDRESS)) return@get call.respondRedirect(address)
            call.response.header("Content-Security-Policy", GooglePage.SECURITY_POLICY)
            if (address != null) call.response.header("Refresh", "0; url=$address")
            call.respondText(
                GooglePage.back(call.getLanguage(), address), ContentType.Text.Html,
                if (address == null) HttpStatusCode.Gone else HttpStatusCode.OK
            )
        }

        post("/google/finish") {
            val request = call.receive<GoogleFinishRequest>()
            val person = google.personFor(request.ticket, request.code)
            val address = call.clientAddress()
            // Asking for a password is guessing it, as in the other way in
            if (request.password != null) AccountLimits.requireLoginAllowed(person.email, address)
            val (result, email) = userService.loginWithGoogle(person, request.password)
            if (result == LoginResult.PasswordNeeded) {
                val message = Messages.get(Constants.Messages.GOOGLE_NEEDS_PASSWORD, call.getLanguage())
                return@post call.respond(GoogleFinishDto(false, message, email, needsPassword = true))
            }
            // Before answering, because the app asks for the profile next. The one that they have chosen here is never changed
            if (result is LoginResult.Success) {
                val id = UUID.fromString(result.userId)
                if (!userService.hasAvatar(id)) {
                    google.photoOf(person)
                        ?.let { media.uploadImage(it, Constants.CloudinaryConfig.FOLDER_AVATARS, result.userId) }
                        ?.let { userService.updateAvatarUrl(id, it) }
                }
            }
            call.respondLogin(userService, result, email, request.deviceId, isGoogle = true) {
                google.close(request.ticket)
                if (request.password != null) AccountLimits.loginSucceeded(person.email, address)
            }
        }

        post("/refresh") {
            val request = call.receive<RefreshTokenRequest>().normalized()
            val lang = call.getLanguage()

            // The account is looked up first: renewing the token and failing afterwards would waste it
            val userId = userService.getUserIdByEmail(request.email)
            val newRefreshToken = userId?.let {
                userService.renewRefreshToken(request.email, request.deviceId, request.refreshToken)
            }

            if (userId != null && newRefreshToken != null) {
                call.respond(
                    HttpStatusCode.OK,
                    AuthResponse(
                        success = true,
                        message = Messages.get(Constants.Messages.REFRESH_SUCCESS, lang),
                        token = TokenManager.generateToken(request.email, userId),
                        refreshToken = newRefreshToken
                    )
                )
            } else {
                call.respond(
                    HttpStatusCode.Unauthorized,
                    AuthResponse(
                        success = false,
                        message = Messages.get(Constants.Messages.REFRESH_ERROR, lang)
                    )
                )
            }
        }

        // 1. Request Recovery (Generates PIN and sends email)
        post("/recover-password") {
            val request = call.receive<RecoverPasswordRequest>().normalized()
            val lang = call.getLanguage()
            AccountLimits.requireCodeAllowed(call.clientAddress())

            val isValidForRecovery = userService.recoverPassword(request.email, lang)

            if (isValidForRecovery) {
                call.respond(
                    HttpStatusCode.OK,
                    GenericResponse(
                        success = true,
                        message = Messages.get(Constants.Messages.RECOVERY_EMAIL_SENT, lang)
                    )
                )
            } else {
                call.respond(
                    HttpStatusCode.BadRequest,
                    GenericResponse(
                        success = false,
                        message = Messages.get(Constants.Messages.RECOVERY_INVALID, lang)
                    )
                )
            }
        }

        // 2. Verify PIN (Client app calls this to validate the PIN before showing the new password screen)
        post("/verify-pin") {
            val request = call.receive<VerifyPinRequest>().normalized()
            val lang = call.getLanguage()

            val isPinValid = userService.verifyPin(request.email, request.pin)

            if (isPinValid) {
                call.respond(
                    HttpStatusCode.OK,
                    GenericResponse(
                        success = true,
                        message = Messages.get(Constants.Messages.PIN_VALID, lang)
                    )
                )
            } else {
                call.respond(
                    HttpStatusCode.Unauthorized,
                    GenericResponse(
                        success = false,
                        message = Messages.get(Constants.Messages.PIN_INVALID, lang)
                    )
                )
            }
        }

        // 3. Reset Password (Saves the new encrypted password and clears the PIN from DB)
        post("/reset-password") {
            val request = call.receive<ResetPasswordRequest>().normalized()
            val lang = call.getLanguage()

            val isResetSuccessful = userService.resetPassword(request)

            if (isResetSuccessful) {
                call.respond(
                    HttpStatusCode.OK,
                    GenericResponse(
                        success = true,
                        message = Messages.get(Constants.Messages.PASSWORD_RESET_SUCCESS, lang)
                    )
                )
            } else {
                call.respond(
                    HttpStatusCode.BadRequest,
                    GenericResponse(
                        success = false,
                        message = Messages.get(Constants.Messages.PASSWORD_RESET_ERROR, lang)
                    )
                )
            }
        }

        // PROTECTED ROUTE: Only users with a valid JWT token
        authenticate(Constants.Security.AUTH_JWT_NAME) {
            post("/logout") {
                val request = call.receive<LogoutRequest>()
                val lang = call.getLanguage()
                val userEmail = call.principal<JWTPrincipal>()
                    ?.payload?.getClaim(Constants.Security.CLAIM_EMAIL)?.asString()

                if (userEmail != null) {
                    userService.revokeRefreshToken(userEmail, request.deviceId)
                }

                call.respond(
                    HttpStatusCode.OK,
                    GenericResponse(
                        success = true,
                        message = Messages.get(Constants.Messages.LOGOUT_SUCCESS, lang)
                    )
                )
            }

            get("/me") {
                val lang = call.getLanguage()
                val userId = call.principal<JWTPrincipal>()
                    ?.payload?.getClaim(Constants.Security.CLAIM_USER_ID)?.asString()
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                val user = userId?.let { userService.getUserById(it) }

                if (user != null) {
                    call.respond(HttpStatusCode.OK, user)
                } else {
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        GenericResponse(
                            success = false,
                            message = Messages.get(Constants.Messages.UNAUTHORIZED_ACCESS, lang)
                        )
                    )
                }
            }

            put("/me") {
                val lang = call.getLanguage()
                val userId = call.principal<JWTPrincipal>()
                    ?.payload?.getClaim(Constants.Security.CLAIM_USER_ID)?.asString()
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                val request = call.receive<UpdateProfileRequest>().normalized()
                val updated = userId?.let { userService.updateProfile(it, request) }

                if (updated != null) {
                    call.respond(HttpStatusCode.OK, updated)
                } else {
                    call.respond(
                        HttpStatusCode.InternalServerError,
                        GenericResponse(
                            success = false,
                            message = Messages.get(Constants.Messages.PROFILE_UPDATE_FAILED, lang)
                        )
                    )
                }
            }

            post("/match-contacts") {
                val lang = call.getLanguage()
                val userId = call.principal<JWTPrincipal>()
                    ?.payload?.getClaim(Constants.Security.CLAIM_USER_ID)?.asString()
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                val request = call.receive<MatchContactsRequest>()
                val matches = userId?.let { userService.matchContacts(it, request.keys) }

                if (matches != null) {
                    call.respond(HttpStatusCode.OK, ContactMatchesDto(matches))
                } else {
                    call.respond(
                        HttpStatusCode.InternalServerError,
                        GenericResponse(
                            success = false,
                            message = Messages.get(Constants.Messages.CONTACTS_MATCH_FAILED, lang)
                        )
                    )
                }
            }

            delete {
                val lang = call.getLanguage()

                // Extract the email directly from the verified JWT Token using constants
                val principal = call.principal<JWTPrincipal>()
                val userEmail = principal?.payload?.getClaim(Constants.Security.CLAIM_EMAIL)?.asString()

                if (userEmail != null) {
                    val isDeleted = userService.deleteUser(userEmail)

                    if (isDeleted) {
                        call.respond(
                            HttpStatusCode.OK,
                            GenericResponse(
                                success = true,
                                message = Messages.get(Constants.Messages.DELETE_SUCCESS, lang)
                            )
                        )
                        return@delete
                    }
                }

                call.respond(
                    HttpStatusCode.InternalServerError,
                    GenericResponse(
                        success = false,
                        message = Messages.get(Constants.Messages.DELETE_ERROR, lang)
                    )
                )
            }
        }
    }
}

/** The session that is opened, or why not. The same whatever way they came in. */
private suspend fun ApplicationCall.respondLogin(
    users: UserService,
    result: LoginResult,
    email: String,
    deviceId: String,
    isGoogle: Boolean = false,
    onSuccess: () -> Unit
) {
    val lang = getLanguage()
    suspend fun refuse(status: HttpStatusCode, key: String) =
        respond(status, AuthResponse(success = false, message = Messages.get(key, lang)))

    when (result) {
        is LoginResult.Success -> {
            onSuccess()
            val accessToken = TokenManager.generateToken(email, result.userId)
            val refreshToken = TokenManager.generateRefreshToken()
            users.saveRefreshToken(email, deviceId, refreshToken)
            val message = Messages.get(Constants.Messages.LOGIN_SUCCESS, lang)
            if (isGoogle) {
                respond(GoogleFinishDto(true, message, email, userId = result.userId, token = accessToken, refreshToken = refreshToken))
            } else {
                respond(AuthResponse(true, message, userId = result.userId, token = accessToken, refreshToken = refreshToken))
            }
        }
        LoginResult.DeactivatedReactivateNeeded -> refuse(HttpStatusCode.Forbidden, Constants.Messages.LOGIN_ERROR_REACTIVATE)
        LoginResult.PermanentlyDeleted -> refuse(HttpStatusCode.Forbidden, Constants.Messages.LOGIN_ERROR_PERMANENTLY_DELETED)
        LoginResult.InvalidCredentials, LoginResult.PasswordNeeded ->
            refuse(HttpStatusCode.Unauthorized, Constants.Messages.LOGIN_ERROR)
        // They have no password: only Google, until they ask for one
        LoginResult.WrongAuthProvider -> refuse(HttpStatusCode.BadRequest, Constants.Messages.LOGIN_ERROR_WRONG_PROVIDER)
    }
}

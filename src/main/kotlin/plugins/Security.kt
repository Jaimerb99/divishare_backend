package com.jrb.plugins

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.jrb.models.GenericResponse
import com.jrb.utils.AppConfig
import com.jrb.utils.Constants
import com.jrb.utils.Messages
import com.jrb.utils.SecurityUtils
import com.jrb.utils.getLanguage
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.response.*
import java.util.UUID

fun Application.configureSecurity() {
    authentication {
        // IMPORTANT: We set the configuration name using our constant so the routes know which auth scheme to use
        jwt(Constants.Security.AUTH_JWT_NAME) {

            // Replace default generated literals with our Constants
            realm = AppConfig.jwtAudience

            verifier(
                JWT
                    .require(Algorithm.HMAC256(AppConfig.jwtSecret))
                    .withAudience(AppConfig.jwtAudience)
                    .withIssuer(AppConfig.jwtIssuer)
                    .build()
            )

            // Keep original audience validation but also ensure the email claim exists and is not empty
            // and that the account behind it has not been deleted since the token was issued
            validate { credential ->
                val userId = credential.payload.getClaim(Constants.Security.CLAIM_USER_ID).asString()
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }

                if (credential.payload.audience.contains(AppConfig.jwtAudience) &&
                    credential.payload.getClaim(Constants.Security.CLAIM_EMAIL).asString().isNotEmpty() &&
                    userId != null && SecurityUtils.isAccountActive(userId)
                ) {
                    JWTPrincipal(credential.payload)
                } else {
                    null
                }
            }

            // Add the challenge block to prevent Ktor from returning a default plain-text error,
            // responding instead with a structured and localized JSON response
            challenge { defaultScheme, realm ->
                val lang = call.getLanguage()
                call.respond(
                    HttpStatusCode.Unauthorized,
                    GenericResponse(
                        success = false,
                        message = Messages.get(Constants.Messages.UNAUTHORIZED_ACCESS, lang)
                    )
                )
            }
        }
    }
}
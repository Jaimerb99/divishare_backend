package com.jrb.utils

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.security.SecureRandom
import java.util.Base64
import java.util.Date

object TokenManager {

    // Generates a short-lived JWT token (Access Token)
    fun generateToken(email: String, userId: String): String {
        return JWT.create()
            .withAudience(AppConfig.jwtAudience)
            .withIssuer(AppConfig.jwtIssuer)
            .withClaim(Constants.Security.CLAIM_EMAIL, email)
            .withClaim(Constants.Security.CLAIM_USER_ID, userId)
            .withExpiresAt(Date(System.currentTimeMillis() + Constants.Security.JWT_EXPIRATION_MS))
            .sign(Algorithm.HMAC256(AppConfig.jwtSecret))
    }

    fun refreshTokenExpiresAt(now: Long = System.currentTimeMillis()): Long =
        now + Constants.Security.REFRESH_TOKEN_EXPIRATION_DAYS * Constants.Time.MILLIS_PER_DAY

    // Generates a long-lived secure random string (Refresh Token)
    fun generateRefreshToken(): String {
        val random = ByteArray(32)
        SecureRandom().nextBytes(random)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random)
    }
}
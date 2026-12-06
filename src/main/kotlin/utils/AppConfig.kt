package com.jrb.utils

/**
 * Central access point for environment-based configuration.
 * Values come from environment variables, with development defaults for local runs.
 */
object AppConfig {
    private val isProduction = System.getenv("APP_ENV") == "production"

    private fun env(name: String, default: String = ""): String =
        System.getenv(name)?.takeIf { it.isNotBlank() } ?: default

    // In production a missing secret aborts startup, so a development default is never used by accident
    private fun secret(name: String, devDefault: String): String {
        val value = System.getenv(name)?.takeIf { it.isNotBlank() }
        if (value == null && isProduction) error("Missing required env var: $name")
        return value ?: devDefault
    }

    // Database
    val dbUrl = env("DB_URL", "jdbc:postgresql://localhost:5432/divishare")
    val dbUser = env("DB_USER", "admin")
    val dbPassword = secret("DB_PASSWORD", "admin")

    // JWT
    val jwtSecret = secret("JWT_SECRET", "dev-only-secret-change-me")
    val jwtIssuer = env("JWT_ISSUER", "http://localhost:8080/")
    val jwtAudience = env("JWT_AUDIENCE", "divishare-users")

    // Refuses sign-ups whose email domain has no mail server (turn off with CHECK_EMAIL_DOMAINS=false)
    val checkEmailDomains = env("CHECK_EMAIL_DOMAINS", "true") != "false"

    // Mail
    val mailHost = env("MAIL_HOST", "smtp.gmail.com")
    val mailPort = env("MAIL_PORT", "587")
    val mailSender = env("MAIL_SENDER")
    val mailPassword = env("MAIL_PASSWORD")

    // Cloudinary
    val cloudinaryCloudName = env("CLOUDINARY_CLOUD_NAME")
    val cloudinaryApiKey = env("CLOUDINARY_API_KEY")
    val cloudinaryApiSecret = env("CLOUDINARY_API_SECRET")
}
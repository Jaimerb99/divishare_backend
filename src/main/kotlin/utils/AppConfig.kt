package com.jrb.utils

/**
 * Central access point for environment-based configuration.
 * Values come from environment variables, with development defaults for local runs.
 */
object AppConfig {
    val isProduction = System.getenv("APP_ENV") == "production"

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

    // Address of this server as people see it, without the final slash. Google sends the browser back to it
    val publicUrl = env("PUBLIC_URL", if (isProduction) "https://divishare.duckdns.org" else "http://localhost:8080").trimEnd('/')

    // Web pages allowed to call the API from a browser (CORS), separated by commas, each as scheme://host[:port].
    // In production nothing is allowed until it is set
    val corsAllowedOrigins: List<String> = env("CORS_ALLOWED_ORIGINS", if (isProduction) "" else "http://localhost:8081")
        .split(',').map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }

    // Page of the app in Google Play, for the invitation links. Empty while it is not open to everybody
    val storeUrl = env("STORE_URL")

    // Behind Caddy every request seems to come from the same place: the real address is in X-Forwarded-For
    val trustProxy = env("TRUST_PROXY", isProduction.toString()) == "true"

    // Signing in with Google (docs/GOOGLE.md). Without them the button is not shown
    val googleClientId = env("GOOGLE_CLIENT_ID")
    val googleClientSecret = env("GOOGLE_CLIENT_SECRET")

    // Telling the Android app at once (docs/AVISOS.md): the key file of Firebase in base64. Without it the app asks every so often
    val firebaseAccount = env("FIREBASE_ACCOUNT")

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
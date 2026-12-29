package com.jrb.plugins

import com.jrb.utils.AppConfig
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.cors.routing.CORS

/**
 * Lets the web version of the app (a page served from another address than this API) call it from the browser.
 * Mobile and desktop apps are not browsers and do not need it. The allowed pages are CORS_ALLOWED_ORIGINS in AppConfig.
 */
fun Application.configureCors() {
    if (AppConfig.corsAllowedOrigins.isEmpty()) return
    // Its own pages too: behind the proxy the server cannot tell by itself that they are its own
    val origins = (AppConfig.corsAllowedOrigins + AppConfig.publicUrl).distinct()

    install(CORS) {
        origins.forEach { origin ->
            val scheme = origin.substringBefore("://", missingDelimiterValue = "")
            val host = origin.substringAfter("://", missingDelimiterValue = "")
            require(scheme in setOf("http", "https") && host.isNotEmpty()) {
                "CORS_ALLOWED_ORIGINS: '$origin' must look like https://example.com or http://localhost:8081"
            }
            allowHost(host, schemes = listOf(scheme))
        }
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        allowNonSimpleContentTypes = true
        maxAgeInSeconds = 3600
    }
}

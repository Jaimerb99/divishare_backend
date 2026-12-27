package com.jrb.routes

import io.ktor.http.ContentType
import io.ktor.http.withCharset
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

// Public pages that Google Play and the app link to. The files are in resources/legal
private val LEGAL_PAGES = listOf("privacidad", "terminos", "eliminar-cuenta")

fun Route.legalRoutes() {
    LEGAL_PAGES.forEach { page ->
        val html = checkNotNull(object {}.javaClass.getResource("/legal/$page.html")) {
            "Missing legal page: $page"
        }.readBytes()

        get("/legal/$page") { call.respondBytes(html, ContentType.Text.Html.withCharset(Charsets.UTF_8)) }
    }
}

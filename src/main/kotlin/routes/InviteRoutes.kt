package com.jrb.routes

import com.jrb.services.CopyPage
import com.jrb.services.HomePage
import com.jrb.services.InvitePage
import com.jrb.utils.AppConfig
import com.jrb.utils.AppLanguage
import com.jrb.utils.getLanguage
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/** The page of an invitation link. It does not say whether the code is still good: the app does, once signed in. */
fun Route.inviteRoutes() {
    get("/i/{code}") {
        val code = InvitePage.codeOf(call.parameters["code"].orEmpty())
        if (code == null) {
            call.respond(HttpStatusCode.NotFound)
            return@get
        }
        call.response.header("Content-Security-Policy", InvitePage.SECURITY_POLICY)
        call.response.header("Referrer-Policy", "no-referrer")
        call.response.header(HttpHeaders.CacheControl, "no-store")
        val page = InvitePage.of(call.getLanguage(), code, AppConfig.corsAllowedOrigins.firstOrNull(), AppConfig.storeUrl.ifEmpty { null })
        call.respondText(page, ContentType.Text.Html)
    }
}

fun Route.homeRoute() {
    get("/") {
        call.response.header("Content-Security-Policy", InvitePage.SECURITY_POLICY)
        call.respondText(HomePage.of(call.getLanguage(), AppConfig.corsAllowedOrigins.firstOrNull(), AppConfig.storeUrl.ifEmpty { null }), ContentType.Text.Html)
    }
}

fun Route.copyRoute() {
    get(CopyPage.PATH) {
        // The one of the email: the browser may be in another language
        val lang = AppLanguage.entries.firstOrNull { it.code == call.request.queryParameters["lang"] } ?: call.getLanguage()
        call.response.header("Content-Security-Policy", CopyPage.SECURITY_POLICY)
        call.response.header("Referrer-Policy", "no-referrer")
        call.respondText(CopyPage.of(lang), ContentType.Text.Html)
    }
}

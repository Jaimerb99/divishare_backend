package com.jrb.routes

import com.jrb.support.api
import com.jrb.support.runTestApp
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CorsTest {

    private val webApp = "http://localhost:8081"

    @Test
    fun `the web app can call the API from a browser`() = runTestApp {
        // The browser asks first with an OPTIONS request (preflight) and only then sends the real one
        val response = api(HttpMethod.Options, "/groups") {
            header(HttpHeaders.Origin, webApp)
            header(HttpHeaders.AccessControlRequestMethod, "PUT")
            header(HttpHeaders.AccessControlRequestHeaders, "authorization,content-type")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(webApp, response.headers[HttpHeaders.AccessControlAllowOrigin])
    }

    @Test
    fun `another web page is not allowed`() = runTestApp {
        val response = api(HttpMethod.Options, "/groups") {
            header(HttpHeaders.Origin, "https://evil.example")
            header(HttpHeaders.AccessControlRequestMethod, "GET")
        }
        assertNull(response.headers[HttpHeaders.AccessControlAllowOrigin])
    }

    @Test
    fun `the web app can read why something is refused`() = runTestApp {
        // Without the permission the browser hides the answer, and it looks like there is no connection
        val unknown = api(HttpMethod.Get, "/groups") { header(HttpHeaders.Origin, webApp) }
        assertEquals(HttpStatusCode.Unauthorized, unknown.status)
        assertEquals(webApp, unknown.headers[HttpHeaders.AccessControlAllowOrigin])
    }
}

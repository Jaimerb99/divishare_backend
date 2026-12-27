package com.jrb.routes

import com.jrb.support.api
import com.jrb.support.runTestApp
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LegalRoutesTest {

    @Test
    fun `the legal pages are public`() = runTestApp {
        listOf("privacidad", "terminos", "eliminar-cuenta").forEach { page ->
            val res = api(HttpMethod.Get, "/legal/$page")

            assertEquals(HttpStatusCode.OK, res.status)
            assertEquals(ContentType.Text.Html, res.contentType()?.withoutParameters())
            assertTrue(res.bodyAsText().contains("DiviShare"))
        }
    }
}

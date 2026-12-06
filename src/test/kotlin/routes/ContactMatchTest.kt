package com.jrb.routes

import com.jrb.support.Fixtures
import com.jrb.support.Session
import com.jrb.support.api
import com.jrb.support.arrayField
import com.jrb.support.field
import com.jrb.support.runTestApp
import com.jrb.support.registerViaApi
import com.jrb.support.toJson
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContactMatchTest {

    private val password = "Passw0rd!"

    private suspend fun ApplicationTestBuilder.signUp(name: String, email: String, phone: String? = null): Session {
        registerViaApi(body = Fixtures.registerBody(name, email, password, phone))
        val json = api(HttpMethod.Post, "/users/login", body = Fixtures.loginBody(email, password)).bodyAsText().toJson()
        return Session(json.field("userId")!!, json.field("token")!!)
    }

    private suspend fun ApplicationTestBuilder.match(session: Session, vararg keys: String) =
        api(HttpMethod.Post, "/users/match-contacts", session, Fixtures.matchContactsBody(*keys))

    private suspend fun ApplicationTestBuilder.matches(session: Session, vararg keys: String) =
        match(session, *keys).bodyAsText().toJson().arrayField("matches")

    @Test
    fun `a contact is found by phone or by email and the key is echoed back`() = runTestApp {
        val me = signUp("Me", "me@test.com")
        signUp("Ana", "ana@test.com", "+34611111111")
        signUp("Bea", "bea@test.com")

        val found = matches(me, "+34611111111", "bea@test.com", "nobody@test.com")

        assertEquals(setOf("+34611111111", "bea@test.com"), found.map { it.field("key") }.toSet())
        assertEquals("Ana", found.single { it.field("key") == "+34611111111" }.field("name"))
        assertEquals("Bea", found.single { it.field("key") == "bea@test.com" }.field("name"))
    }

    @Test
    fun `phones with separators and emails in capitals are normalized`() = runTestApp {
        val me = signUp("Me", "me@test.com")
        signUp("Ana", "ana@test.com", "+34611111111")

        val found = matches(me, "+34 611-111 111", "ANA@Test.com")

        assertEquals(setOf("+34611111111", "ana@test.com"), found.map { it.field("key") }.toSet())
    }

    @Test
    fun `a contact that has both a phone and an email gives one match per key`() = runTestApp {
        val me = signUp("Me", "me@test.com")
        signUp("Ana", "ana@test.com", "+34611111111")

        val found = matches(me, "+34611111111", "ana@test.com")

        assertEquals(2, found.size)
        assertEquals(1, found.map { it.field("userId") }.toSet().size)
    }

    @Test
    fun `the caller is never returned`() = runTestApp {
        val me = signUp("Me", "me@test.com", "+34600000000")

        assertTrue(matches(me, "+34600000000", "me@test.com").isEmpty())
    }

    @Test
    fun `deleted accounts are not returned`() = runTestApp {
        val me = signUp("Me", "me@test.com")
        val gone = signUp("Gone", "gone@test.com", "+34622222222")
        api(HttpMethod.Delete, "/users", gone)

        assertTrue(matches(me, "+34622222222", "gone@test.com").isEmpty())
    }

    @Test
    fun `keys that are neither a valid phone nor an email are ignored`() = runTestApp {
        val me = signUp("Me", "me@test.com")
        signUp("Ana", "ana@test.com", "+34611111111")

        val res = match(me, "611111111", "abc", "", "+0123456789")

        assertEquals(HttpStatusCode.OK, res.status)
        assertTrue(res.bodyAsText().toJson().arrayField("matches").isEmpty())
    }

    @Test
    fun `an empty list returns no matches`() = runTestApp {
        val me = signUp("Me", "me@test.com")

        assertTrue(matches(me).isEmpty())
    }

    @Test
    fun `more than 500 keys are rejected`() = runTestApp {
        val me = signUp("Me", "me@test.com")
        val keys = Array(501) { "user$it@test.com" }

        assertEquals(HttpStatusCode.BadRequest, match(me, *keys).status)
        assertEquals(HttpStatusCode.OK, match(me, *keys.copyOf(500).requireNoNulls()).status)
    }

    @Test
    fun `matching contacts requires a token`() = runTestApp {
        assertEquals(
            HttpStatusCode.Unauthorized,
            api(HttpMethod.Post, "/users/match-contacts", body = Fixtures.matchContactsBody("a@test.com")).status
        )
    }
}

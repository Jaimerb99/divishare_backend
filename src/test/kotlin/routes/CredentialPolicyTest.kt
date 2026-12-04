package com.jrb.routes

import com.jrb.support.Fixtures
import com.jrb.support.api
import com.jrb.support.runTestApp
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CredentialPolicyTest {

    private val validPassword = "Passw0rd!"

    @Test
    fun `weak passwords are rejected with 400`() = runTestApp {
        val weak = listOf(
            "Sh0rt!",                // fewer than 8 characters
            "alllowercase1!",        // no uppercase
            "ALLUPPERCASE1!",        // no lowercase
            "NoDigitsHere!",         // no digit
            "NoSpecial123",          // no special character
            "A1!" + "a".repeat(80),  // longer than 72 bytes
        )
        weak.forEachIndexed { i, pw ->
            val res = api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody("User", "weak$i@test.com", pw))
            assertEquals(HttpStatusCode.BadRequest, res.status, "Password '$pw' should be rejected")
        }
    }

    @Test
    fun `a strong password is accepted`() = runTestApp {
        val res = api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody("User", "strong@test.com", validPassword))
        assertEquals(HttpStatusCode.Created, res.status)
    }

    @Test
    fun `the weak password message is localized`() = runTestApp {
        val res = api(
            HttpMethod.Post, "/users/register",
            body = Fixtures.registerBody("User", "lang@test.com", "weak"),
            lang = "es",
        )
        assertEquals(HttpStatusCode.BadRequest, res.status)
        assertTrue(res.bodyAsText().contains("mayúscula", ignoreCase = true))
    }

    @Test
    fun `invalid emails are rejected with 400`() = runTestApp {
        listOf("plainaddress", "@no-user.com", "no-domain@", "spaces in@test.com", "a@b").forEach { email ->
            val res = api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody("User", email, validPassword))
            assertEquals(HttpStatusCode.BadRequest, res.status, "Email '$email' should be rejected")
        }
    }

    @Test
    fun `a blank name is rejected with 400`() = runTestApp {
        val res = api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody("   ", "blank@test.com", validPassword))
        assertEquals(HttpStatusCode.BadRequest, res.status)
    }

    @Test
    fun `a name with parentheses is rejected with 400`() = runTestApp {
        listOf("Ana (Anita)", "(Ana", "Ana)").forEachIndexed { i, name ->
            val res = api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody(name, "paren$i@test.com", validPassword))
            assertEquals(HttpStatusCode.BadRequest, res.status, "Name '$name' should be rejected")
        }
    }

    @Test
    fun `email is case insensitive and trimmed on register and login`() = runTestApp {
        api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody("User", "  Mixed.Case@Test.com ", validPassword))

        val login = api(HttpMethod.Post, "/users/login", body = Fixtures.loginBody("mixed.case@TEST.com", validPassword))
        assertEquals(HttpStatusCode.OK, login.status)

        val duplicate = api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody("User", "MIXED.CASE@test.com", validPassword))
        assertEquals(HttpStatusCode.Conflict, duplicate.status)
    }
}

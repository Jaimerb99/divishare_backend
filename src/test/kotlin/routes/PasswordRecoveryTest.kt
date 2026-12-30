package com.jrb.routes

import com.jrb.db.UsersTable
import com.jrb.support.Fixtures
import com.jrb.support.api
import com.jrb.support.runTestApp
import com.jrb.support.registerViaApi
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

// The PIN is written straight into the database so no email is ever sent
class PasswordRecoveryTest {

    private val email = "recover@test.com"
    private val oldPassword = "Passw0rd!"
    private val newPassword = "N3wPassw0rd!"
    private val pin = "123456"

    private suspend fun ApplicationTestBuilder.registerWithPin(
        expiresAt: Long = System.currentTimeMillis() + 600_000,
        attempts: Int = 0,
    ) {
        registerViaApi(body = Fixtures.registerBody("Recover User", email, oldPassword))
        transaction {
            UsersTable.update({ UsersTable.email eq email }) {
                it[resetPin] = pin
                it[resetPinExpiresAt] = expiresAt
                it[resetPinAttempts] = attempts
            }
        }
    }

    private fun attempts(): Int = transaction {
        UsersTable.selectAll().where { UsersTable.email eq email }.single()[UsersTable.resetPinAttempts]
    }

    private suspend fun ApplicationTestBuilder.verify(p: String): HttpResponse =
        api(HttpMethod.Post, "/users/verify-pin", body = Fixtures.verifyPinBody(email, p))

    private suspend fun ApplicationTestBuilder.reset(p: String, password: String): HttpResponse =
        api(HttpMethod.Post, "/users/reset-password", body = Fixtures.resetPasswordBody(email, p, password))

    private suspend fun ApplicationTestBuilder.login(password: String): HttpResponse =
        api(HttpMethod.Post, "/users/login", body = Fixtures.loginBody(email, password))

    @Test
    fun `a valid pin is accepted`() = runTestApp {
        registerWithPin()
        assertEquals(HttpStatusCode.OK, verify(pin).status)
    }

    @Test
    fun `a wrong pin is rejected and counted`() = runTestApp {
        registerWithPin()
        assertEquals(HttpStatusCode.Unauthorized, verify("000000").status)
        assertEquals(1, attempts())
    }

    @Test
    fun `an expired pin is rejected`() = runTestApp {
        registerWithPin(expiresAt = System.currentTimeMillis() - 1_000)
        assertEquals(HttpStatusCode.Unauthorized, verify(pin).status)
    }

    @Test
    fun `after five wrong attempts even the right pin is locked with 429`() = runTestApp {
        registerWithPin()
        repeat(5) { assertEquals(HttpStatusCode.Unauthorized, verify("000000").status) }
        assertEquals(HttpStatusCode.TooManyRequests, verify("000000").status)
        assertEquals(HttpStatusCode.TooManyRequests, verify(pin).status)
    }

    @Test
    fun `recovering again right after a pin was sent returns 429 without sending an email`() = runTestApp {
        // The stored expiry is 15 minutes ahead, so the pin was generated less than a minute ago
        registerWithPin(expiresAt = System.currentTimeMillis() + 15 * 60_000L - 1_000)
        assertEquals(HttpStatusCode.TooManyRequests, api(HttpMethod.Post, "/users/recover-password", body = Fixtures.recoverBody(email)).status)
    }

    @Test
    fun `reset with the right pin changes the password and clears the pin`() = runTestApp {
        registerWithPin()

        assertEquals(HttpStatusCode.OK, reset(pin, newPassword).status)

        assertEquals(HttpStatusCode.OK, login(newPassword).status)
        assertEquals(HttpStatusCode.Unauthorized, login(oldPassword).status)
        assertEquals(HttpStatusCode.BadRequest, reset(pin, "An0therPass!").status, "The pin cannot be reused")
        assertEquals(0, attempts())
    }

    @Test
    fun `reset with a weak password returns 400 and does not consume the pin`() = runTestApp {
        registerWithPin()

        assertEquals(HttpStatusCode.BadRequest, reset(pin, "weak").status)

        assertEquals(0, attempts())
        assertEquals(HttpStatusCode.OK, reset(pin, newPassword).status)
    }

    @Test
    fun `reset with a wrong pin keeps the old password`() = runTestApp {
        registerWithPin()

        assertEquals(HttpStatusCode.BadRequest, reset("000000", newPassword).status)

        assertEquals(HttpStatusCode.OK, login(oldPassword).status)
    }
}

package com.jrb.routes

import com.jrb.db.PendingRegistrationsTable
import com.jrb.db.UsersTable
import com.jrb.support.Fixtures
import com.jrb.support.TEST_PIN
import com.jrb.support.api
import com.jrb.support.runTestApp
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

// Sign-up in two steps: the code is written straight into the database so no email is ever sent
class EmailVerificationTest {

    private val email = "signup@test.com"
    private val password = "Passw0rd!"

    private suspend fun ApplicationTestBuilder.requestCode(name: String = "New User", pw: String = password): HttpResponse =
        api(HttpMethod.Post, "/users/register-code", body = Fixtures.registerBody(name, email, pw))

    private suspend fun ApplicationTestBuilder.confirm(pin: String = TEST_PIN): HttpResponse =
        api(HttpMethod.Post, "/users/register", body = """{"email":"$email","pin":"$pin"}""")

    private suspend fun ApplicationTestBuilder.login(pw: String = password): HttpResponse =
        api(HttpMethod.Post, "/users/login", body = Fixtures.loginBody(email, pw))

    private fun setPin(expiresAt: Long = System.currentTimeMillis() + 600_000, attempts: Int = 0) {
        transaction {
            PendingRegistrationsTable.update({ PendingRegistrationsTable.email eq email }) {
                it[pin] = TEST_PIN
                it[PendingRegistrationsTable.expiresAt] = expiresAt
                it[PendingRegistrationsTable.attempts] = attempts
            }
        }
    }

    private fun pendingCount(): Long = transaction { PendingRegistrationsTable.selectAll().count() }

    private fun userCount(): Long = transaction { UsersTable.selectAll().where { UsersTable.email eq email }.count() }

    private fun attempts(): Int = transaction {
        PendingRegistrationsTable.selectAll().where { PendingRegistrationsTable.email eq email }.single()[PendingRegistrationsTable.attempts]
    }

    @Test
    fun `asking for the code creates no account`() = runTestApp {
        assertEquals(HttpStatusCode.OK, requestCode().status)
        assertEquals(1, pendingCount())
        assertEquals(0, userCount())
        assertEquals(HttpStatusCode.Unauthorized, login().status)
    }

    @Test
    fun `the right code creates the account and the login works`() = runTestApp {
        requestCode()
        setPin()
        assertEquals(HttpStatusCode.Created, confirm().status)
        assertEquals(1, userCount())
        assertEquals(0, pendingCount())
        assertEquals(HttpStatusCode.OK, login().status)
    }

    @Test
    fun `phone and birth date given at sign-up end up in the profile`() = runTestApp {
        api(HttpMethod.Post, "/users/register-code", body = Fixtures.registerBody("New User", email, password, "+34600111222", "1990-05-17"))
        setPin()
        assertEquals(HttpStatusCode.Created, confirm().status)
        val row = transaction { UsersTable.selectAll().where { UsersTable.email eq email }.single() }
        assertEquals("+34600111222", row[UsersTable.phone])
        assertEquals("1990-05-17", row[UsersTable.birthDate])
    }

    @Test
    fun `an invalid birth date is refused before any code is sent`() = runTestApp {
        val response = api(HttpMethod.Post, "/users/register-code", body = Fixtures.registerBody("New User", email, password, null, "2999-01-01"))
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(0, pendingCount())
    }

    @Test
    fun `a wrong code is rejected and counted`() = runTestApp {
        requestCode()
        setPin()
        assertEquals(HttpStatusCode.Unauthorized, confirm("000000").status)
        assertEquals(1, attempts())
        assertEquals(0, userCount())
    }

    @Test
    fun `an expired code is rejected`() = runTestApp {
        requestCode()
        setPin(expiresAt = System.currentTimeMillis() - 1_000)
        assertEquals(HttpStatusCode.Unauthorized, confirm().status)
        assertEquals(0, userCount())
    }

    @Test
    fun `after five wrong attempts even the right code is locked with 429`() = runTestApp {
        requestCode()
        setPin()
        repeat(5) { assertEquals(HttpStatusCode.Unauthorized, confirm("000000").status) }
        assertEquals(HttpStatusCode.TooManyRequests, confirm().status)
    }

    @Test
    fun `confirming without asking for a code is rejected`() = runTestApp {
        assertEquals(HttpStatusCode.Unauthorized, confirm().status)
    }

    @Test
    fun `an email that already has an account cannot ask for a code`() = runTestApp {
        requestCode()
        setPin()
        confirm()
        assertEquals(HttpStatusCode.Conflict, requestCode().status)
    }

    @Test
    fun `asking again right after a code was sent returns 429`() = runTestApp {
        requestCode()
        assertEquals(HttpStatusCode.TooManyRequests, requestCode().status)
    }

    @Test
    fun `asking again later replaces the data of the earlier attempt`() = runTestApp {
        requestCode(name = "Squatter", pw = "Squatt3r!Pass")
        setPin(expiresAt = System.currentTimeMillis() - 1_000)
        assertEquals(HttpStatusCode.OK, requestCode(name = "Real Owner").status)
        assertEquals(1, pendingCount())

        setPin()
        assertEquals(HttpStatusCode.Created, confirm().status)
        assertEquals(HttpStatusCode.OK, login().status)
        assertEquals(HttpStatusCode.Unauthorized, login("Squatt3r!Pass").status)
    }

    @Test
    fun `a weak password is refused before any code is sent`() = runTestApp {
        assertEquals(HttpStatusCode.BadRequest, requestCode(pw = "weak").status)
        assertEquals(0, pendingCount())
    }

    @Test
    fun `an email domain without a mail server is refused and nothing is stored`() = runTestApp {
        com.jrb.utils.EmailDomainCheck.hasMailServer = { false }
        assertEquals(HttpStatusCode.BadRequest, requestCode().status)
        assertEquals(0, pendingCount())
    }
}

package com.jrb.routes

import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.RefreshTokensTable
import com.jrb.db.UsersTable
import com.jrb.support.Fixtures
import com.jrb.support.addMembers
import com.jrb.support.api
import com.jrb.support.arrayField
import com.jrb.support.createGroup
import com.jrb.support.field
import com.jrb.support.items
import com.jrb.support.newUser
import com.jrb.support.runTestApp
import com.jrb.support.registerViaApi
import com.jrb.support.toJson
import com.jrb.utils.Constants
import com.jrb.utils.TokenManager
import com.jrb.workers.AccountCleanupWorker
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountLifecycleTest {

    private val password = "Passw0rd!"

    private val removedAvatars = mutableListOf<UUID>()
    private val worker = AccountCleanupWorker(removeAvatar = { removedAvatars += it })

    private fun daysAgo(days: Long) = System.currentTimeMillis() - days * Constants.Time.MILLIS_PER_DAY

    private fun userRow(email: String): ResultRow? = transaction {
        UsersTable.selectAll().where { UsersTable.email eq email }.singleOrNull()
    }

    private fun setDeletedAt(email: String, deletedAt: Long) = transaction {
        UsersTable.update({ UsersTable.email eq email }) { it[UsersTable.deletedAt] = deletedAt }
    }

    private fun refreshRows(email: String): List<ResultRow> = transaction {
        RefreshTokensTable.selectAll().where { RefreshTokensTable.email eq email }.toList()
    }

    private fun setRefreshExpiry(email: String, deviceId: String, expiresAt: Long) = transaction {
        RefreshTokensTable.update({
            (RefreshTokensTable.email eq email) and (RefreshTokensTable.deviceId eq deviceId)
        }) { it[RefreshTokensTable.expiresAt] = expiresAt }
    }

    private suspend fun ApplicationTestBuilder.login(email: String, deviceId: String = "device-1", lang: String? = null) =
        api(HttpMethod.Post, "/users/login", body = Fixtures.loginBody(email, password, deviceId), lang = lang)

    private suspend fun ApplicationTestBuilder.refresh(email: String, deviceId: String, token: String): HttpResponse =
        api(HttpMethod.Post, "/users/refresh", body = Fixtures.refreshBody(email, deviceId, token))

    // ------------------------------------------------------------ refresh token expiry

    @Test
    fun `login stores a refresh token that expires in about 90 days`() = runTestApp {
        newUser("expiry")

        val expiresAt = refreshRows("expiry@test.com").single()[RefreshTokensTable.expiresAt]
        val expected = TokenManager.refreshTokenExpiresAt()

        assertTrue(expiresAt in (expected - 60_000)..expected, "Unexpected expiry: $expiresAt vs $expected")
    }

    @Test
    fun `an expired refresh token is rejected`() = runTestApp {
        newUser("expired")
        val token = login("expired@test.com", "device-expired").bodyAsText().toJson().field("refreshToken")!!
        setRefreshExpiry("expired@test.com", "device-expired", System.currentTimeMillis() - 1)

        assertEquals(HttpStatusCode.Unauthorized, refresh("expired@test.com", "device-expired", token).status)
    }

    @Test
    fun `refreshing renews the expiry`() = runTestApp {
        newUser("renew")
        val token = login("renew@test.com", "device-renew").bodyAsText().toJson().field("refreshToken")!!
        setRefreshExpiry("renew@test.com", "device-renew", System.currentTimeMillis() + Constants.Time.MILLIS_PER_DAY)

        assertEquals(HttpStatusCode.OK, refresh("renew@test.com", "device-renew", token).status)

        val renewed = refreshRows("renew@test.com").single()[RefreshTokensTable.expiresAt]
        assertTrue(renewed > System.currentTimeMillis() + 89 * Constants.Time.MILLIS_PER_DAY)
    }

    @Test
    fun `the previous refresh token is rejected after 72 hours`() = runTestApp {
        newUser("previous")
        val token = login("previous@test.com", "device-previous").bodyAsText().toJson().field("refreshToken")!!
        assertEquals(HttpStatusCode.OK, refresh("previous@test.com", "device-previous", token).status)

        transaction {
            RefreshTokensTable.update({ RefreshTokensTable.email eq "previous@test.com" }) {
                it[renewedAt] = System.currentTimeMillis() - Constants.Security.PREVIOUS_REFRESH_TOKEN_TTL_MS - 1
            }
        }

        assertEquals(HttpStatusCode.Unauthorized, refresh("previous@test.com", "device-previous", token).status)
    }

    @Test
    fun `only the hash of a refresh token is stored`() = runTestApp {
        newUser("hashed")
        val token = login("hashed@test.com", "device-hashed").bodyAsText().toJson().field("refreshToken")!!

        assertEquals(TokenManager.hashed(token), refreshRows("hashed@test.com").single()[RefreshTokensTable.token])
    }

    // ------------------------------------------------------------------- grace period

    @Test
    fun `login within the grace period asks to reactivate the account`() = runTestApp {
        val session = newUser("grace")
        api(HttpMethod.Delete, "/users", session)
        setDeletedAt("grace@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS - 1L))

        val res = login("grace@test.com", "device-grace", lang = "en")

        assertEquals(HttpStatusCode.Forbidden, res.status)
        assertTrue(res.bodyAsText().toJson().field("message")!!.contains("deactivated"))
    }

    @Test
    fun `login after the grace period reports the account as permanently deleted`() = runTestApp {
        val session = newUser("late")
        api(HttpMethod.Delete, "/users", session)
        setDeletedAt("late@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS + 1L))

        val res = login("late@test.com", "device-late", lang = "en")

        assertEquals(HttpStatusCode.Forbidden, res.status)
        assertTrue(res.bodyAsText().toJson().field("message")!!.contains("permanently"))
    }

    @Test
    fun `password recovery is refused after the grace period`() = runTestApp {
        val session = newUser("norecover")
        api(HttpMethod.Delete, "/users", session)
        setDeletedAt("norecover@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS + 1L))

        val res = api(HttpMethod.Post, "/users/recover-password", body = Fixtures.recoverBody("norecover@test.com"))

        assertEquals(HttpStatusCode.BadRequest, res.status)
        assertNull(userRow("norecover@test.com")!![UsersTable.resetPin])
    }

    // ------------------------------------------------------------------ cleanup worker

    @Test
    fun `the worker removes expired refresh tokens and keeps the valid ones`() = runTestApp {
        newUser("tokens")
        login("tokens@test.com", "device-b")
        setRefreshExpiry("tokens@test.com", "device-tokens", System.currentTimeMillis() - 1)

        worker.runOnce()

        val remaining = refreshRows("tokens@test.com")
        assertEquals(listOf("device-b"), remaining.map { it[RefreshTokensTable.deviceId] })
    }

    @Test
    fun `the worker anonymizes accounts past the grace period`() = runTestApp {
        val owner = newUser("owner")
        val leaver = newUser("leaver")
        val groupId = createGroup(owner)
        addMembers(owner, groupId, leaver)
        val before = System.currentTimeMillis()

        api(HttpMethod.Delete, "/users", leaver)
        setDeletedAt("leaver@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS + 1L))

        worker.runOnce()

        // The account keeps its row but loses every personal detail and credential
        val anonymized = transaction {
            UsersTable.selectAll().where { UsersTable.id eq UUID.fromString(leaver.userId) }.single()
        }
        assertTrue(anonymized[UsersTable.email].startsWith(Constants.User.DELETED_EMAIL_PREFIX))
        assertTrue(anonymized[UsersTable.email].endsWith(Constants.User.DELETED_EMAIL_DOMAIN))
        assertEquals(Constants.User.DELETED_NAME, anonymized[UsersTable.name])
        assertNull(anonymized[UsersTable.passwordHash])
        assertNull(userRow("leaver@test.com"))

        // The member stays in the group (balances are kept) under the anonymous name
        val members = api(HttpMethod.Get, "/groups", owner).bodyAsText().toJson().items()
            .first { it.field("id") == groupId }.arrayField("members")
        assertEquals(2, members.size)
        val former = members.single { it.field("userId") == leaver.userId }
        assertEquals(Constants.User.DELETED_NAME, former.field("name"))
        assertEquals("true", former.field("accountDeleted"))
        assertEquals("false", members.single { it.field("userId") == owner.userId }.field("accountDeleted"))

        // Incremental sync must see the change: the group and the member are touched
        val groupUpdatedAt = transaction {
            GroupsTable.selectAll().where { GroupsTable.id eq UUID.fromString(groupId) }.single()[GroupsTable.updatedAt]
        }
        val memberUpdatedAt = transaction {
            GroupMembersTable.selectAll().where { GroupMembersTable.userId eq UUID.fromString(leaver.userId) }
                .single()[GroupMembersTable.updatedAt]
        }
        assertTrue(groupUpdatedAt >= before && memberUpdatedAt >= before)

        // The email can be registered again
        assertEquals(
            HttpStatusCode.Created,
            registerViaApi(body = Fixtures.registerBody("Leaver", "leaver@test.com", password)).status,
        )
    }

    @Test
    fun `the worker leaves accounts within the grace period and active accounts alone`() = runTestApp {
        val active = newUser("active")
        val recent = newUser("recent")
        api(HttpMethod.Delete, "/users", recent)
        setDeletedAt("recent@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS - 1L))

        worker.runOnce()

        assertNotNull(userRow("active@test.com"))
        assertEquals("active", userRow("active@test.com")!![UsersTable.name])
        assertNotNull(userRow("recent@test.com"))
        assertEquals("recent", userRow("recent@test.com")!![UsersTable.name])
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Get, "/users/me", active).status)
    }

    @Test
    fun `anonymizing an account clears its profile data and frees the phone`() = runTestApp {
        val leaver = newUser("leaver")
        transaction {
            UsersTable.update({ UsersTable.id eq UUID.fromString(leaver.userId) }) {
                it[phone] = "+34666666666"
                it[avatarUrl] = "https://example.com/leaver.jpg"
                it[birthDate] = "1990-05-17"
                it[gender] = "MALE"
            }
        }

        api(HttpMethod.Delete, "/users", leaver)
        setDeletedAt("leaver@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS + 1L))
        worker.runOnce()

        val anonymized = transaction {
            UsersTable.selectAll().where { UsersTable.id eq UUID.fromString(leaver.userId) }.single()
        }
        assertNull(anonymized[UsersTable.phone])
        assertNull(anonymized[UsersTable.avatarUrl])
        assertNull(anonymized[UsersTable.birthDate])
        assertNull(anonymized[UsersTable.gender])

        val reuse = registerViaApi(body = Fixtures.registerBody("New", "new@test.com", password, "+34666666666"),
        )
        assertEquals(HttpStatusCode.Created, reuse.status)
    }

    @Test
    fun `running the worker twice does not change an anonymized account again`() = runTestApp {
        val gone = newUser("gone")
        api(HttpMethod.Delete, "/users", gone)
        setDeletedAt("gone@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS + 1L))

        worker.runOnce()
        val firstEmail = transaction {
            UsersTable.selectAll().where { UsersTable.id eq UUID.fromString(gone.userId) }.single()[UsersTable.email]
        }
        worker.runOnce()
        val secondEmail = transaction {
            UsersTable.selectAll().where { UsersTable.id eq UUID.fromString(gone.userId) }.single()[UsersTable.email]
        }

        assertEquals(firstEmail, secondEmail)
        assertNotEquals("gone@test.com", secondEmail)
    }

    @Test
    fun `the worker removes the avatar only of the accounts it anonymizes`() = runTestApp {
        val gone = newUser("avatargone")
        val recent = newUser("avatarrecent")
        api(HttpMethod.Delete, "/users", gone)
        api(HttpMethod.Delete, "/users", recent)
        setDeletedAt("avatargone@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS + 1L))
        setDeletedAt("avatarrecent@test.com", daysAgo(1))

        worker.runOnce()
        worker.runOnce()

        assertEquals(listOf(UUID.fromString(gone.userId)), removedAvatars)
    }

    @Test
    fun `a failure removing the avatar does not stop the anonymization`() = runTestApp {
        val gone = newUser("noavatar")
        api(HttpMethod.Delete, "/users", gone)
        setDeletedAt("noavatar@test.com", daysAgo(Constants.User.GRACE_PERIOD_DAYS + 1L))

        AccountCleanupWorker(removeAvatar = { error("Cloudinary is down") }).runOnce()

        assertNull(userRow("noavatar@test.com"))
    }

    // ------------------------------------------------------------ access tokens

    @Test
    fun `an access token of a deleted account stops working at once`() = runTestApp {
        val session = newUser("revoked")
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Get, "/groups", session).status)

        api(HttpMethod.Delete, "/users", session)

        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Get, "/groups", session).status)
    }
}

package com.jrb.routes

import com.jrb.db.UsersTable
import com.jrb.support.Fixtures
import com.jrb.support.Session
import com.jrb.support.api
import com.jrb.support.arrayField
import com.jrb.support.field
import com.jrb.support.items
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import com.jrb.support.toJson
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProfileRoutesTest {

    private val password = "Passw0rd!"

    private suspend fun ApplicationTestBuilder.register(email: String, phone: String? = null): HttpResponse =
        api(HttpMethod.Post, "/users/register", body = Fixtures.registerBody("Test User", email, password, phone))

    private suspend fun ApplicationTestBuilder.loginAs(email: String): Session {
        val json = api(HttpMethod.Post, "/users/login", body = Fixtures.loginBody(email, password)).bodyAsText().toJson()
        return Session(json.field("userId")!!, json.field("token")!!)
    }

    private suspend fun ApplicationTestBuilder.me(session: Session) =
        api(HttpMethod.Get, "/users/me", session).bodyAsText().toJson()

    // ---------------------------------------------------------------- phone at sign up

    @Test
    fun `a phone is stored normalized and returned by users me`() = runTestApp {
        assertEquals(HttpStatusCode.Created, register("ana@test.com", "+34 666-666 666").status)

        val user = me(loginAs("ana@test.com"))

        assertEquals("+34666666666", user.field("phone"))
    }

    @Test
    fun `a phone can only belong to one account`() = runTestApp {
        register("first@test.com", "+34666666666")

        // Same number written differently
        assertEquals(HttpStatusCode.Conflict, register("second@test.com", "+34 666 666 666").status)
    }

    @Test
    fun `the phone is optional and several accounts can have none`() = runTestApp {
        assertEquals(HttpStatusCode.Created, register("one@test.com").status)
        assertEquals(HttpStatusCode.Created, register("two@test.com").status)
        assertNull(me(loginAs("one@test.com")).field("phone"))
    }

    @Test
    fun `a phone that is not in international format is rejected`() = runTestApp {
        listOf("666666666", "abc", "+0123456789", "+34", "+3466666666666666").forEachIndexed { i, phone ->
            assertEquals(HttpStatusCode.BadRequest, register("bad$i@test.com", phone).status, "Phone '$phone' should be rejected")
        }
    }

    @Test
    fun `the duplicate phone message is localized`() = runTestApp {
        register("first@test.com", "+34666666666")

        val res = api(
            HttpMethod.Post, "/users/register",
            body = Fixtures.registerBody("Other", "second@test.com", password, "+34666666666"),
            lang = "es",
        )

        assertEquals(HttpStatusCode.Conflict, res.status)
        assertEquals(true, res.bodyAsText().contains("teléfono"))
    }

    // ------------------------------------------------------------------- edit profile

    @Test
    fun `update profile changes every field and returns the new profile`() = runTestApp {
        register("ana@test.com")
        val session = loginAs("ana@test.com")

        val res = api(
            HttpMethod.Put, "/users/me", session,
            Fixtures.updateProfileBody("Ana Perez", "+34611111111", "1990-05-17", "FEMALE"),
        )

        assertEquals(HttpStatusCode.OK, res.status)
        val user = me(session)
        assertEquals("Ana Perez", user.field("name"))
        assertEquals("+34611111111", user.field("phone"))
        assertEquals("1990-05-17", user.field("birthDate"))
        assertEquals("FEMALE", user.field("gender"))
        assertEquals("ana@test.com", user.field("email"), "The email is not editable")
    }

    @Test
    fun `update profile clears the optional fields that are not sent`() = runTestApp {
        register("ana@test.com", "+34666666666")
        val session = loginAs("ana@test.com")
        api(HttpMethod.Put, "/users/me", session, Fixtures.updateProfileBody("Ana", "+34666666666", "1990-05-17", "MALE"))

        api(HttpMethod.Put, "/users/me", session, Fixtures.updateProfileBody("Ana"))

        val user = me(session)
        assertNull(user.field("phone"))
        assertNull(user.field("birthDate"))
        assertNull(user.field("gender"))
    }

    @Test
    fun `update profile rejects invalid data with 400`() = runTestApp {
        register("ana@test.com")
        val session = loginAs("ana@test.com")
        val invalid = listOf(
            Fixtures.updateProfileBody("   "),
            Fixtures.updateProfileBody("Ana (Anita)"),
            Fixtures.updateProfileBody("Ana", phone = "12345"),
            Fixtures.updateProfileBody("Ana", birthDate = "1990-13-45"),
            Fixtures.updateProfileBody("Ana", birthDate = "17/05/1990"),
            Fixtures.updateProfileBody("Ana", birthDate = "2999-01-01"),
            Fixtures.updateProfileBody("Ana", birthDate = "1800-01-01"),
            Fixtures.updateProfileBody("Ana", gender = "ROBOT"),
        )

        invalid.forEach { body ->
            assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Put, "/users/me", session, body).status, body)
        }
    }

    @Test
    fun `update profile accepts the gender in lower case and keeps it normalized`() = runTestApp {
        register("ana@test.com")
        val session = loginAs("ana@test.com")

        api(HttpMethod.Put, "/users/me", session, Fixtures.updateProfileBody("Ana", gender = "prefer_not_to_say"))

        assertEquals("PREFER_NOT_TO_SAY", me(session).field("gender"))
    }

    @Test
    fun `update profile cannot take the phone of another account but can keep its own`() = runTestApp {
        register("first@test.com", "+34666666666")
        register("second@test.com")
        val first = loginAs("first@test.com")
        val second = loginAs("second@test.com")

        assertEquals(HttpStatusCode.Conflict, api(HttpMethod.Put, "/users/me", second, Fixtures.updateProfileBody("Second", "+34666666666")).status)
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Put, "/users/me", first, Fixtures.updateProfileBody("First", "+34666666666")).status)
    }

    @Test
    fun `update profile without a token returns 401`() = runTestApp {
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Put, "/users/me", body = Fixtures.updateProfileBody("Ana")).status)
    }

    // -------------------------------------------------------------- name in the groups

    @Test
    fun `renaming the account renames the members that showed the account name`() = runTestApp {
        val w = newWorld()

        api(HttpMethod.Put, "/users/me", w.owner, Fixtures.updateProfileBody("Owner Renamed"))

        val members = api(HttpMethod.Get, "/groups", w.member).bodyAsText().toJson().items().single().arrayField("members")
        assertEquals("Owner Renamed", members.single { it.field("userId") == w.owner.userId }.field("name"))
    }

    @Test
    fun `renaming the account leaves members that have another name untouched`() = runTestApp {
        val w = newWorld()
        // The member row of w.member was created with a name different from the account name
        val before = api(HttpMethod.Get, "/groups", w.owner).bodyAsText().toJson().items().single().arrayField("members")
            .single { it.field("userId") == w.member.userId }.field("name")

        api(HttpMethod.Put, "/users/me", w.member, Fixtures.updateProfileBody("Member Renamed"))

        val after = api(HttpMethod.Get, "/groups", w.owner).bodyAsText().toJson().items().single().arrayField("members")
            .single { it.field("userId") == w.member.userId }.field("name")
        assertEquals(before, after)
    }

    @Test
    fun `renaming the account touches the group so clients sync it`() = runTestApp {
        val w = newWorld()
        val since = System.currentTimeMillis()

        api(HttpMethod.Put, "/users/me", w.owner, Fixtures.updateProfileBody("Owner Renamed"))

        val group = api(HttpMethod.Get, "/groups", w.member).bodyAsText().toJson().items().single()
        assertEquals(true, group.field("updatedAt")!!.toLong() >= since)
    }

    // ------------------------------------------------------------------------ avatar

    @Test
    fun `members of a group expose the avatar url of registered users only`() = runTestApp {
        val w = newWorld()
        transaction {
            UsersTable.update({ UsersTable.id eq UUID.fromString(w.owner.userId) }) {
                it[avatarUrl] = "https://example.com/owner.jpg"
            }
        }

        val groups = api(HttpMethod.Get, "/groups", w.member).bodyAsText().toJson().items()
        val members = groups.single().arrayField("members")

        val owner = members.single { it.field("userId") == w.owner.userId }
        val member = members.single { it.field("userId") == w.member.userId }
        assertEquals("https://example.com/owner.jpg", owner.field("avatarUrl"))
        assertNull(member.field("avatarUrl"))
    }
}

package com.jrb.routes

import com.jrb.db.GroupInvitationsTable
import com.jrb.support.Fixtures
import com.jrb.support.Session
import com.jrb.support.api
import com.jrb.support.arrayField
import com.jrb.support.createExpense
import com.jrb.support.field
import com.jrb.support.items
import com.jrb.support.newUser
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupInvitationTest {

    private suspend fun ApplicationTestBuilder.invite(session: Session, groupId: String, maxUses: Int = 10): HttpResponse =
        api(HttpMethod.Post, "/groups/$groupId/invitation", session, """{"maxUses":$maxUses}""")

    private suspend fun ApplicationTestBuilder.inviteCode(session: Session, groupId: String, maxUses: Int = 10): String =
        invite(session, groupId, maxUses).bodyAsText().toJson().field("code")!!

    private suspend fun ApplicationTestBuilder.join(session: Session, code: String, claimMemberId: String? = null): HttpResponse {
        val claim = claimMemberId?.let { ""","claimMemberId":"$it"""" }.orEmpty()
        return api(HttpMethod.Post, "/groups/join", session, """{"code":"$code"$claim}""")
    }

    private suspend fun ApplicationTestBuilder.preview(session: Session, code: String): HttpResponse =
        api(HttpMethod.Get, "/groups/join/$code", session)

    private suspend fun ApplicationTestBuilder.addGhost(session: Session, groupId: String, name: String): String =
        api(HttpMethod.Post, "/groups/$groupId/members", session, Fixtures.addGhostMembersBody(name))
            .bodyAsText().toJson().items().single().field("id")!!

    private suspend fun ApplicationTestBuilder.members(viewer: Session, groupId: String) =
        api(HttpMethod.Get, "/groups", viewer).bodyAsText().toJson().items()
            .firstOrNull { it.field("id") == groupId }?.arrayField("members").orEmpty()

    // ------------------------------------------------------------------ invitation

    @Test
    fun `a member creates an invitation that expires in about 12 hours`() = runTestApp {
        val w = newWorld()

        val res = invite(w.member, w.groupId, maxUses = 5)

        assertEquals(HttpStatusCode.Created, res.status)
        val json = res.bodyAsText().toJson()
        assertEquals(8, json.field("code")!!.length)
        assertEquals(5, json.field("maxUses")!!.toInt())
        assertEquals(0, json.field("uses")!!.toInt())
        val ttl = json.field("expiresAt")!!.toLong() - System.currentTimeMillis()
        assertTrue(ttl in 11 * 3_600_000L..12 * 3_600_000L, "Unexpected time to live: $ttl")
    }

    @Test
    fun `an outsider cannot create an invitation`() = runTestApp {
        val w = newWorld()
        assertEquals(HttpStatusCode.Forbidden, invite(w.outsider, w.groupId).status)
    }

    @Test
    fun `an invitation needs a token and a valid group id`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Post, "/groups/${UUID.randomUUID()}/invitation").status)
        assertEquals(HttpStatusCode.BadRequest, invite(user, "not-a-uuid").status)
    }

    @Test
    fun `the creator chooses between 1 and 12 uses`() = runTestApp {
        val w = newWorld()

        assertEquals(HttpStatusCode.Created, invite(w.owner, w.groupId, maxUses = 1).status)
        assertEquals(HttpStatusCode.Created, invite(w.owner, w.groupId, maxUses = 12).status)
        assertEquals(HttpStatusCode.BadRequest, invite(w.owner, w.groupId, maxUses = 0).status)
        assertEquals(HttpStatusCode.BadRequest, invite(w.owner, w.groupId, maxUses = 13).status)
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/groups/${w.groupId}/invitation", w.owner).status)
    }

    @Test
    fun `the live invitation can be read to share it again`() = runTestApp {
        val w = newWorld()
        assertEquals(HttpStatusCode.NotFound, api(HttpMethod.Get, "/groups/${w.groupId}/invitation", w.owner).status)

        val code = inviteCode(w.owner, w.groupId, maxUses = 4)
        join(w.outsider, code)

        val res = api(HttpMethod.Get, "/groups/${w.groupId}/invitation", w.member)
        assertEquals(HttpStatusCode.OK, res.status)
        val json = res.bodyAsText().toJson()
        assertEquals(code, json.field("code"))
        assertEquals(4, json.field("maxUses")!!.toInt())
        assertEquals(1, json.field("uses")!!.toInt())
    }

    @Test
    fun `reading the invitation needs membership`() = runTestApp {
        val w = newWorld()
        inviteCode(w.owner, w.groupId)

        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Get, "/groups/${w.groupId}/invitation", w.outsider).status)
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Get, "/groups/${w.groupId}/invitation").status)
    }

    @Test
    fun `a new invitation replaces the previous one`() = runTestApp {
        val w = newWorld()
        val first = inviteCode(w.owner, w.groupId)
        val second = inviteCode(w.owner, w.groupId)

        assertNotEquals(first, second)
        assertEquals(HttpStatusCode.NotFound, join(w.outsider, first).status)
        assertEquals(HttpStatusCode.OK, join(w.outsider, second).status)
    }

    // ------------------------------------------------------------------------ join

    @Test
    fun `joining with a code adds the user as a member with their own name`() = runTestApp {
        val w = newWorld()
        val code = inviteCode(w.owner, w.groupId)

        val res = join(w.outsider, code)

        assertEquals(HttpStatusCode.OK, res.status)
        val joined = res.bodyAsText().toJson().arrayField("members").single { it.field("userId") == w.outsider.userId }
        assertEquals("outsider", joined.field("name"))
        // The group now shows up for the new member
        assertEquals(1, members(w.outsider, w.groupId).count { it.field("userId") == w.outsider.userId })
    }

    @Test
    fun `the code can be used by several people and in lower case`() = runTestApp {
        val w = newWorld()
        val extra = newUser("extra")
        val code = inviteCode(w.owner, w.groupId)

        assertEquals(HttpStatusCode.OK, join(w.outsider, code.lowercase()).status)
        assertEquals(HttpStatusCode.OK, join(extra, code).status)
    }

    @Test
    fun `joining twice returns 409`() = runTestApp {
        val w = newWorld()
        val code = inviteCode(w.owner, w.groupId)

        assertEquals(HttpStatusCode.Conflict, join(w.member, code).status)
    }

    @Test
    fun `an unknown code returns 404`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.NotFound, join(user, "ZZZZZZZZ").status)
    }

    @Test
    fun `an expired code returns 404`() = runTestApp {
        val w = newWorld()
        val code = inviteCode(w.owner, w.groupId)
        transaction {
            GroupInvitationsTable.update({ GroupInvitationsTable.code eq code }) {
                it[expiresAt] = System.currentTimeMillis() - 1_000
            }
        }

        assertEquals(HttpStatusCode.NotFound, join(w.outsider, code).status)
    }

    @Test
    fun `joining needs a token and a valid body`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Post, "/groups/join", body = """{"code":"ABCDEFGH"}""").status)
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/groups/join", user, "{ nope").status)
    }

    @Test
    fun `a user who was removed gets the old member back when joining again`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.member)
        api(HttpMethod.Delete, "/groups/${w.groupId}/members/${w.memberRef}", w.owner)
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Get, "/expenses/${w.groupId}", w.member).status)

        val code = inviteCode(w.owner, w.groupId)
        val res = join(w.member, code)

        assertEquals(HttpStatusCode.OK, res.status)
        val back = res.bodyAsText().toJson().arrayField("members").single { it.field("userId") == w.member.userId }
        assertEquals(w.memberRef, back.field("id"), "The previous records stay linked to the same member")
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Get, "/expenses/${w.groupId}", w.member).status)
    }

    @Test
    fun `a removed user can also be added again by a member`() = runTestApp {
        val w = newWorld()
        api(HttpMethod.Delete, "/groups/${w.groupId}/members/${w.memberRef}", w.owner)

        val res = api(HttpMethod.Post, "/groups/${w.groupId}/members", w.owner, Fixtures.addMembersBody(listOf(w.member.userId)))

        assertEquals(HttpStatusCode.Created, res.status)
    }

    // ------------------------------------------------------------------ usage limit

    @Test
    fun `a code admits only as many people as its creator chose`() = runTestApp {
        val w = newWorld()
        val code = inviteCode(w.owner, w.groupId, maxUses = 3)

        // Someone who is already a member does not use up the code
        assertEquals(HttpStatusCode.Conflict, join(w.member, code).status)
        repeat(3) { i ->
            assertEquals(HttpStatusCode.OK, join(newUser("guest$i"), code).status, "Guest $i should be able to join")
        }

        assertEquals(HttpStatusCode.NotFound, join(newUser("late"), code).status)
        assertEquals(HttpStatusCode.NotFound, preview(w.owner, code).status)
    }

    // ------------------------------------------------------------------------ preview

    @Test
    fun `the preview shows the group and the members that can be claimed`() = runTestApp {
        val w = newWorld()
        val ghostId = addGhost(w.owner, w.groupId, "Carlos")
        val code = inviteCode(w.owner, w.groupId)

        val res = preview(w.outsider, code)

        assertEquals(HttpStatusCode.OK, res.status)
        val json = res.bodyAsText().toJson()
        assertEquals("Trip", json.field("groupName"))
        assertEquals(3, json.field("memberCount")!!.toInt())
        val claimable = json.arrayField("claimableMembers").single()
        assertEquals(ghostId, claimable.field("id"))
        assertEquals("Carlos", claimable.field("name"))
    }

    @Test
    fun `the preview does not use up the code`() = runTestApp {
        val w = newWorld()
        val code = inviteCode(w.owner, w.groupId)

        repeat(12) { assertEquals(HttpStatusCode.OK, preview(w.outsider, code).status) }

        assertEquals(HttpStatusCode.OK, join(w.outsider, code).status)
    }

    @Test
    fun `the preview of an unknown code returns 404 and needs a token`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.NotFound, preview(user, "ZZZZZZZZ").status)
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Get, "/groups/join/ZZZZZZZZ").status)
    }

    // ------------------------------------------------------------------------ claiming

    @Test
    fun `a ghost member name cannot contain parentheses`() = runTestApp {
        val w = newWorld()

        val res = api(HttpMethod.Post, "/groups/${w.groupId}/members", w.owner, Fixtures.addGhostMembersBody("Carlos (jefe)"))

        assertEquals(HttpStatusCode.BadRequest, res.status)
    }

    @Test
    fun `joining can take over a ghost member with its name and records`() = runTestApp {
        val w = newWorld()
        val ghostId = addGhost(w.owner, w.groupId, "Carlos")
        val code = inviteCode(w.owner, w.groupId)

        val res = join(w.outsider, code, claimMemberId = ghostId)

        assertEquals(HttpStatusCode.OK, res.status)
        val members = res.bodyAsText().toJson().arrayField("members")
        assertEquals(3, members.size, "No new member is created")
        val claimed = members.single { it.field("id") == ghostId }
        assertEquals(w.outsider.userId, claimed.field("userId"))
        assertEquals("outsider (Carlos)", claimed.field("name"), "The account name comes first and the previous one stays in parentheses")
    }

    @Test
    fun `the previous name is not repeated when it is the same as the account name`() = runTestApp {
        val w = newWorld()
        val ghostId = addGhost(w.owner, w.groupId, "OUTSIDER")
        val code = inviteCode(w.owner, w.groupId)

        val res = join(w.outsider, code, claimMemberId = ghostId)

        val claimed = res.bodyAsText().toJson().arrayField("members").single { it.field("id") == ghostId }
        assertEquals("outsider", claimed.field("name"))
    }

    @Test
    fun `only a ghost member of that group can be claimed`() = runTestApp {
        val w = newWorld()
        val code = inviteCode(w.owner, w.groupId)

        assertEquals(HttpStatusCode.NotFound, join(w.outsider, code, claimMemberId = UUID.randomUUID().toString()).status)
        assertEquals(HttpStatusCode.NotFound, join(w.outsider, code, claimMemberId = w.memberRef).status)
        assertEquals(HttpStatusCode.BadRequest, join(w.outsider, code, claimMemberId = "not-a-uuid").status)

        // The failed attempts left nothing behind
        val res = join(w.outsider, code)
        assertEquals(HttpStatusCode.OK, res.status)
        assertEquals(3, res.bodyAsText().toJson().arrayField("members").size)
    }

    @Test
    fun `someone who left can take their old member back`() = runTestApp {
        val w = newWorld()
        api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.member)
        val code = inviteCode(w.owner, w.groupId)

        val res = join(w.member, code, claimMemberId = w.memberRef)

        assertEquals(HttpStatusCode.OK, res.status)
        val members = res.bodyAsText().toJson().arrayField("members")
        assertEquals(2, members.size)
        assertEquals(w.member.userId, members.single { it.field("id") == w.memberRef }.field("userId"))
    }

    @Test
    fun `a user who was removed can claim another ghost member`() = runTestApp {
        val w = newWorld()
        api(HttpMethod.Delete, "/groups/${w.groupId}/members/${w.memberRef}", w.owner)
        val ghostId = addGhost(w.owner, w.groupId, "Carlos")
        val code = inviteCode(w.owner, w.groupId)

        val res = join(w.member, code, claimMemberId = ghostId)

        assertEquals(HttpStatusCode.OK, res.status)
        val members = res.bodyAsText().toJson().arrayField("members")
        assertEquals(w.member.userId, members.single { it.field("id") == ghostId }.field("userId"))
    }

    // ------------------------------------------------------------------------ leave

    @Test
    fun `leaving keeps the member as a former member with the same name and records`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.member)
        val nameBefore = members(w.owner, w.groupId).single { it.field("id") == w.memberRef }.field("name")

        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.member).status)

        val former = members(w.owner, w.groupId).single { it.field("id") == w.memberRef }
        assertNull(former.field("userId"))
        assertEquals(nameBefore, former.field("name"))
        // The expense they paid is still there for the others
        assertEquals(1, api(HttpMethod.Get, "/expenses/${w.groupId}", w.owner).bodyAsText().toJson().items().size)
    }

    @Test
    fun `after leaving the user loses access to the group`() = runTestApp {
        val w = newWorld()

        api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.member)

        assertEquals(0, api(HttpMethod.Get, "/groups", w.member).bodyAsText().toJson().items().size)
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Get, "/expenses/${w.groupId}", w.member).status)
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.member).status)
    }

    @Test
    fun `the last registered member leaving deletes the group`() = runTestApp {
        val w = newWorld()
        api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.member)

        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.owner).status)
        assertEquals(0, api(HttpMethod.Get, "/groups", w.owner).bodyAsText().toJson().items().size)
    }

    @Test
    fun `a member who left is marked with leftAt`() = runTestApp {
        val w = newWorld()
        api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.member)

        assertEquals(1, members(w.owner, w.groupId).count { it.field("leftAt") != null })
    }

    @Test
    fun `an outsider cannot leave a group`() = runTestApp {
        val w = newWorld()
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.outsider).status)
    }

    @Test
    fun `a user who left can join again with a new code`() = runTestApp {
        val w = newWorld()
        api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.member)

        val res = join(w.member, inviteCode(w.owner, w.groupId))

        assertEquals(HttpStatusCode.OK, res.status)
        val members = res.bodyAsText().toJson().arrayField("members")
        // The former member row stays as it was and the user gets a new one
        assertEquals(1, members.count { it.field("id") == w.memberRef && it.field("userId") == null })
        assertEquals(1, members.count { it.field("userId") == w.member.userId })
    }
}

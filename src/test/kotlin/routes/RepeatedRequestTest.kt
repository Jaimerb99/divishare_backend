package com.jrb.routes

import com.jrb.db.ExpenseSplitsTable
import com.jrb.support.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The app sends a change again when its answer was lost. The second time has to end like the first one. */
class RepeatedRequestTest {

    @Test
    fun `an edit that arrives twice is saved once`() = runTestApp {
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        val edit = Fixtures.expenseBody(null, w.ownerRef, 40.0, "Edited", mapOf(w.ownerRef to 10.0, w.memberRef to 30.0))

        repeat(3) { assertEquals(HttpStatusCode.OK, api(HttpMethod.Put, "/expenses/$expenseId", w.owner, edit).status) }

        val alive = transaction { ExpenseSplitsTable.selectAll().filter { it[ExpenseSplitsTable.deletedAt] == null } }
        assertEquals(listOf(10.0, 30.0), alive.map { it[ExpenseSplitsTable.amount] }.sorted())
    }

    @Test
    fun `the shares of another expense cannot be taken`() = runTestApp {
        val w = newWorld()
        val split = UUID.randomUUID()
        fun body(id: String?) = """{${id?.let { """"id":"$it","groupId":"${w.groupId}","paidById":"${w.ownerRef}","createdAt":1,""" }.orEmpty()}
            "description":"Dinner","amount":10.0,"category":"general","splits":[{"id":"$split","owedById":"${w.memberRef}","amount":10.0,"percentage":100.0}]}"""
        assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/expenses", w.owner, body("${UUID.randomUUID()}")).status)
        val other = createExpense(w.owner, w.groupId, w.owner)
        assertEquals(HttpStatusCode.Conflict, api(HttpMethod.Put, "/expenses/$other", w.owner, body(null)).status)
    }

    @Test
    fun `people added twice are in the group once`() = runTestApp {
        val w = newWorld()
        val body = """{"members":[{"id":"${UUID.randomUUID()}","userId":null,"name":"Luis"},{"id":"${UUID.randomUUID()}","userId":"${w.outsider.userId}","name":"Eva"}]}"""

        repeat(2) { assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/groups/${w.groupId}/members", w.owner, body).status) }

        val members = api(HttpMethod.Get, "/groups", w.owner).bodyAsText().toJson().items().single().arrayField("members")
        assertEquals(4, members.size)
    }

    @Test
    fun `what does not fit is refused and not answered as a failure of the server`() = runTestApp {
        val w = newWorld()
        val shares = mapOf(w.ownerRef to 10.0)
        listOf("a".repeat(256), " ").forEach { description ->
            val res = api(HttpMethod.Post, "/expenses", w.owner, Fixtures.expenseBody(w.groupId, w.ownerRef, 10.0, description, shares))
            assertEquals(HttpStatusCode.BadRequest, res.status)
        }
        val group = """{"id":"${UUID.randomUUID()}","name":"Trip","currency":"EURO","createdAt":1,"initialMembers":[]}"""
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/groups", w.owner, group).status)
    }

    @Test
    fun `only who could register a payment can change it or take it back`() = runTestApp {
        val w = newWorld()
        val third = newUser("third")
        addMembers(w.owner, w.groupId, third)
        val payment = createSettlement(w.member, w.groupId, w.member, w.owner)

        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Delete, "/settlements/$payment", third).status)
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Put, "/settlements/$payment", third, """{"amount":1.0,"method":"PAID"}""").status)
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Delete, "/settlements/$payment", w.member).status)
    }

    @Test
    fun `guessing a password has a limit, and signing in does not count`() = runTestApp {
        registerAndLogin(email = "ana@test.com")
        suspend fun login(password: String) =
            api(HttpMethod.Post, "/users/login", body = """{"email":"ana@test.com","password":"$password","deviceId":"d"}""").status
        repeat(15) { assertEquals(HttpStatusCode.OK, login("Passw0rd!")) }
        val answers = (1..11).map { login("Wrong123!") }
        assertTrue(answers.take(10).all { it == HttpStatusCode.Unauthorized })
        assertEquals(HttpStatusCode.TooManyRequests, answers.last())
    }
}

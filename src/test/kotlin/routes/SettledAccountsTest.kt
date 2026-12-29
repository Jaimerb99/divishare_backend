package com.jrb.routes

import com.jrb.services.SettledAccounts
import com.jrb.support.Fixtures
import com.jrb.support.Session
import com.jrb.support.World
import com.jrb.support.addMembers
import com.jrb.support.api
import com.jrb.support.arrayField
import com.jrb.support.createExpense
import com.jrb.support.createSettlement
import com.jrb.support.field
import com.jrb.support.items
import com.jrb.support.memberRowId
import com.jrb.support.newUser
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import com.jrb.support.toJson
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What is paid in full is closed with its day, and whoever is paid can ask to confirm it first. */
class SettledAccountsTest {

    private suspend fun ApplicationTestBuilder.expenses(w: World) = api(HttpMethod.Get, "/expenses/${w.groupId}", w.owner).bodyAsText().toJson().items()
    private suspend fun ApplicationTestBuilder.payments(w: World) = api(HttpMethod.Get, "/settlements/${w.groupId}", w.owner).bodyAsText().toJson().items()
    private fun JsonElement.closedAt() = field("closedAt")?.takeIf { it != "null" }?.toLong()
    private fun JsonElement.isPending() = field("isPending") == "true"

    private suspend fun ApplicationTestBuilder.debts(w: World): Int =
        api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.owner).bodyAsText().toJson().arrayField("transfers").size

    private suspend fun ApplicationTestBuilder.review(w: World, who: Session, isOn: Boolean = true) =
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Put, "/groups/${w.groupId}/payment-review", who, """{"reviewsPayments":$isOn}""").status)

    private suspend fun ApplicationTestBuilder.confirm(who: Session, id: String) = api(HttpMethod.Post, "/settlements/$id/confirm", who).status
    private suspend fun ApplicationTestBuilder.undo(who: Session, id: String) = api(HttpMethod.Delete, "/settlements/$id", who).status
    private suspend fun ApplicationTestBuilder.news(who: Session) = api(HttpMethod.Get, "/notifications?after=0", who, lang = "es").bodyAsText()

    @Test
    fun `when the two who owe have paid everything is closed with the day of the last payment`() = runTestApp {
        val w = newWorld()
        val third = newUser("third")
        addMembers(w.owner, w.groupId, third)
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member, third), 30.0)
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member, third), 60.0)

        createSettlement(w.member, w.groupId, w.member, w.owner, 30.0)
        assertTrue(expenses(w).all { it.closedAt() == null })
        createSettlement(third, w.groupId, third, w.owner, 30.0)

        val days = (expenses(w) + payments(w)).map { it.closedAt() }
        assertEquals(4, days.size)
        assertEquals(payments(w).maxOf { it.field("createdAt")!!.toLong() }, assertNotNull(days.distinct().single()))
        assertEquals(0, debts(w))
    }

    @Test
    fun `what comes later is another account and taking back the payment opens the old one again`() = runTestApp {
        val w = newWorld()
        val old = createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        val payment = createSettlement(w.member, w.groupId, w.member, w.owner, 10.0)
        val new = createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 8.0)
        suspend fun closed() = expenses(w).filter { it.closedAt() != null }.map { it.field("id") }
        assertEquals(listOf<String?>(old), closed())
        createSettlement(w.member, w.groupId, w.member, w.owner, 4.0)
        assertEquals(setOf<String?>(old, new), closed().toSet())
        assertEquals(2, expenses(w).mapNotNull { it.closedAt() }.distinct().size)

        assertEquals(HttpStatusCode.NoContent, undo(w.member, payment))
        assertEquals(listOf<String?>(new), closed())
        assertEquals(1, debts(w))
    }

    @Test
    fun `a closed expense is not changed and those who have nothing to do with it do not hold it open`() = runTestApp {
        val w = newWorld()
        val third = newUser("third")
        val fourth = newUser("fourth")
        addMembers(w.owner, w.groupId, third, fourth)
        val paid = createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        val open = createExpense(third, w.groupId, third, listOf(fourth), 20.0)
        createSettlement(w.owner, w.groupId, w.member, w.owner, 10.0)
        assertEquals(mapOf<String?, Boolean>(paid to true, open to false), expenses(w).associate { it.field("id") to (it.closedAt() != null) })

        val edit = Fixtures.expenseBody(null, w.ownerRef, 50.0, "More", mapOf(w.ownerRef to 25.0, w.memberRef to 25.0))
        assertEquals(HttpStatusCode.Conflict, api(HttpMethod.Put, "/expenses/$paid", w.owner, edit).status)
        assertEquals(1, debts(w))
    }

    @Test
    fun `an expense that nobody has paid for is not closed though everybody is even`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        createExpense(w.member, w.groupId, w.member, listOf(w.owner), 20.0)
        assertEquals(0, debts(w))
        assertTrue(expenses(w).all { it.closedAt() == null })
    }

    @Test
    fun `last payments that arrive at once close the account`() = runTestApp {
        val w = newWorld()
        val others = List(4) { newUser("friend$it") }
        addMembers(w.owner, w.groupId, *others.toTypedArray())
        createExpense(w.owner, w.groupId, w.owner, others, 50.0)
        val bodies = others.map { it to Fixtures.settlementBody(w.groupId, memberRowId(w.owner, w.groupId, it.userId), w.ownerRef, 10.0, "PAID") }
        coroutineScope { bodies.map { (who, body) -> async { assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/settlements", who, body).status) } }.awaitAll() }
        assertEquals(1, (expenses(w) + payments(w)).map { it.closedAt() }.distinct().size)
        assertNotNull(expenses(w).single().closedAt())
    }

    @Test
    fun `whoever checks their payments has the last word`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        review(w, w.owner)

        val payment = createSettlement(w.member, w.groupId, w.member, w.owner, 10.0)
        assertTrue(payments(w).single().isPending())
        assertEquals(1, debts(w))
        assertNull(expenses(w).single().closedAt())
        assertContains(news(w.owner), "Entra a confirmarlo")

        // Neither the one who pays nor somebody from outside can say that the money has arrived
        assertEquals(HttpStatusCode.Forbidden, confirm(w.member, payment))
        assertEquals(HttpStatusCode.Forbidden, confirm(w.outsider, payment))
        assertEquals(HttpStatusCode.NoContent, confirm(w.owner, payment))
        assertEquals(HttpStatusCode.NoContent, confirm(w.owner, payment))
        assertFalse(payments(w).single().isPending())
        assertEquals(0, debts(w))
        assertNotNull(expenses(w).single().closedAt())
        assertContains(news(w.member), "ha confirmado tu pago")
    }

    @Test
    fun `a payment that has not arrived goes away and who said it is told`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        review(w, w.owner)
        val payment = createSettlement(w.member, w.groupId, w.member, w.owner, 10.0)
        assertEquals(HttpStatusCode.NoContent, undo(w.owner, payment))
        assertTrue(payments(w).isEmpty())
        assertEquals(1, debts(w))
        assertContains(news(w.member), "no ha recibido tu pago")
        assertEquals(HttpStatusCode.NotFound, confirm(w.owner, payment))
    }

    @Test
    fun `only the payments that others register have to be confirmed`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        review(w, w.owner)
        val own = createSettlement(w.owner, w.groupId, w.member, w.owner, 10.0)
        assertFalse(payments(w).single().isPending())
        undo(w.owner, own)

        review(w, w.owner, isOn = false)
        createSettlement(w.member, w.groupId, w.member, w.owner, 10.0)
        assertFalse(payments(w).single().isPending())
    }

    @Test
    fun `it can be chosen on joining`() = runTestApp {
        val w = newWorld()
        val code = api(HttpMethod.Post, "/groups/${w.groupId}/invitation", w.owner, """{"maxUses":5}""").bodyAsText().toJson().field("code")
        assertTrue(api(HttpMethod.Post, "/groups/join", w.outsider, """{"code":"$code","reviewsPayments":true}""").status.value in 200..299)
        val members = api(HttpMethod.Get, "/groups", w.owner).bodyAsText().toJson().items().single().arrayField("members")
        assertEquals(listOf<String?>(w.outsider.userId), members.filter { it.field("reviewsPayments") == "true" }.map { it.field("userId") })
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Put, "/groups/${w.groupId}/payment-review", newUser("nobody"), """{"reviewsPayments":true}""").status)
    }

    @Test
    fun `looking again at what is already closed changes nothing`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        createSettlement(w.member, w.groupId, w.member, w.owner, 10.0)
        val before = expenses(w)
        SettledAccounts.catchUp()
        assertEquals(before, expenses(w))
    }

    @Test
    fun `the log says who paid whom and how much even when it was undone`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 20.0)
        val id = createSettlement(w.member, w.groupId, w.member, w.owner, 7.5)
        undo(w.owner, id)
        val lines = api(HttpMethod.Get, "/activity-logs/${w.groupId}?entityId=$id", w.owner).bodyAsText().toJson().items()
        assertEquals(2, lines.size)
        lines.map { (it as JsonObject).getValue("payment") }.forEach {
            assertEquals(listOf<String?>(w.memberRef, w.ownerRef, "7.5"), listOf(it.field("payerId"), it.field("receiverId"), it.field("amount")))
        }
    }
}

package com.jrb.routes

import com.jrb.services.BalanceCalculator
import com.jrb.services.BalanceCalculator.ExpenseEntry
import com.jrb.services.BalanceCalculator.SettlementEntry
import com.jrb.support.api
import com.jrb.support.arrayField
import com.jrb.support.createExpense
import com.jrb.support.createSettlement
import com.jrb.support.field
import com.jrb.support.newUser
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import com.jrb.support.toJson
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BalanceTest {

    private fun id(n: Int) = UUID.fromString("00000000-0000-0000-0000-00000000000$n")

    // ----------------------------------------------------------- algorithm

    @Test
    fun `an equal split credits the payer with what the others owe`() {
        val result = BalanceCalculator.compute(
            listOf(ExpenseEntry(id(1), mapOf(id(1) to 1000L, id(2) to 1000L, id(3) to 1000L))),
            emptyList(),
        )

        assertEquals(mapOf(id(1) to 2000L, id(2) to -1000L, id(3) to -1000L), result.balances)
        assertEquals(0L, result.balances.values.sum())
    }

    @Test
    fun `a settlement reduces the debt of the payer`() {
        val result = BalanceCalculator.compute(
            listOf(ExpenseEntry(id(1), mapOf(id(1) to 1500L, id(2) to 1500L))),
            listOf(SettlementEntry(payerId = id(2), receiverId = id(1), cents = 1500L)),
        )

        assertEquals(mapOf(id(1) to 0L, id(2) to 0L), result.balances)
        assertTrue(result.transfers.isEmpty())
    }

    @Test
    fun `suggested transfers settle everybody with the fewest payments`() {
        // 1 paid 90 for 1, 2 and 3 (30 each): 2 and 3 pay 1
        val result = BalanceCalculator.compute(
            listOf(ExpenseEntry(id(1), mapOf(id(1) to 3000L, id(2) to 3000L, id(3) to 3000L))),
            emptyList(),
        )

        assertEquals(2, result.transfers.size)
        assertTrue(result.transfers.all { it.toId == id(1) && it.cents == 3000L })
    }

    @Test
    fun `the suggested transfers are deterministic and cover every balance`() {
        val expenses = listOf(
            ExpenseEntry(id(1), mapOf(id(1) to 2500L, id(2) to 2500L, id(3) to 2500L, id(4) to 2500L)),
            ExpenseEntry(id(2), mapOf(id(1) to 700L, id(3) to 1300L)),
        )

        val first = BalanceCalculator.compute(expenses, emptyList())
        val second = BalanceCalculator.compute(expenses.reversed(), emptyList())

        assertEquals(first.transfers, second.transfers)
        // Applying the transfers leaves everyone at zero
        val settled = first.balances.toMutableMap()
        first.transfers.forEach {
            settled[it.fromId] = settled.getValue(it.fromId) + it.cents
            settled[it.toId] = settled.getValue(it.toId) - it.cents
        }
        assertTrue(settled.values.all { it == 0L })
    }

    @Test
    fun `amounts are rounded to the nearest cent`() {
        assertEquals(1234L, BalanceCalculator.toCents(12.34))
        assertEquals(0L, BalanceCalculator.toCents(0.004))
        assertEquals(1L, BalanceCalculator.toCents(0.006))
        assertEquals(1999L, BalanceCalculator.toCents(19.99))
    }

    // --------------------------------------------------------------- route

    @Test
    fun `the balance of an empty group is empty`() = runTestApp {
        val w = newWorld()

        val res = api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.owner)

        assertEquals(HttpStatusCode.OK, res.status)
        val json = res.bodyAsText().toJson()
        assertTrue(json.arrayField("balances").isEmpty())
        assertTrue(json.arrayField("transfers").isEmpty())
    }

    @Test
    fun `the balance shows who owes whom`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), amount = 30.0)

        val json = api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.member).bodyAsText().toJson()

        val balances = json.arrayField("balances").associate { it.field("memberId") to it.field("amount")!!.toDouble() }
        assertEquals(15.0, balances[w.ownerRef])
        assertEquals(-15.0, balances[w.memberRef])
        val transfer = json.arrayField("transfers").single()
        assertEquals(w.memberRef, transfer.field("fromMemberId"))
        assertEquals(w.ownerRef, transfer.field("toMemberId"))
        assertEquals(15.0, transfer.field("amount")!!.toDouble())
    }

    @Test
    fun `a settlement is taken into account`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), amount = 30.0)
        createSettlement(w.owner, w.groupId, from = w.member, to = w.owner, amount = 15.0)

        val json = api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.owner).bodyAsText().toJson()

        assertTrue(json.arrayField("balances").all { it.field("amount")!!.toDouble() == 0.0 })
        assertTrue(json.arrayField("transfers").isEmpty())
    }

    @Test
    fun `a deleted expense no longer counts`() = runTestApp {
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner, listOf(w.member), amount = 30.0)
        api(HttpMethod.Delete, "/expenses/$expenseId", w.owner)

        val json = api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.owner).bodyAsText().toJson()

        assertTrue(json.arrayField("transfers").isEmpty())
    }

    @Test
    fun `an outsider cannot read the balance`() = runTestApp {
        val w = newWorld()
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.outsider).status)
    }

    @Test
    fun `the balance needs a token and a valid group id`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Get, "/groups/${UUID.randomUUID()}/balance").status)
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Get, "/groups/not-a-uuid/balance", user).status)
    }
}

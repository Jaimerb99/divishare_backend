package com.jrb.services

import com.jrb.services.ExpenseSettlement.Debt
import com.jrb.services.ExpenseSettlement.Payment
import com.jrb.services.ExpenseSettlement.Status
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class ExpenseSettlementTest {

    private val payer = UUID.randomUUID()
    private val ana = UUID.randomUUID()
    private val luis = UUID.randomUUID()

    private fun expense(at: Long, vararg owed: Pair<UUID, Long>) =
        Debt(UUID.randomUUID(), at, payer, owed.toMap())

    @Test
    fun `an expense nobody has paid is unsettled`() {
        val dinner = expense(1, ana to 1000, luis to 1000)
        assertEquals(Status.UNSETTLED, ExpenseSettlement.statusOf(dinner.expenseId, listOf(dinner), emptyList()))
    }

    @Test
    fun `an expense everybody has paid is settled`() {
        val dinner = expense(1, ana to 1000, luis to 1000)
        val payments = listOf(Payment(ana, payer, 1000), Payment(luis, payer, 1500))
        assertEquals(Status.SETTLED, ExpenseSettlement.statusOf(dinner.expenseId, listOf(dinner), payments))
    }

    @Test
    fun `an expense paid by some and not by others is partial`() {
        val dinner = expense(1, ana to 1000, luis to 1000)
        val payments = listOf(Payment(ana, payer, 1000))
        assertEquals(Status.PARTIAL, ExpenseSettlement.statusOf(dinner.expenseId, listOf(dinner), payments))
    }

    @Test
    fun `a payment that only covers part of a share is partial`() {
        val dinner = expense(1, ana to 1000)
        val payments = listOf(Payment(ana, payer, 400))
        assertEquals(Status.PARTIAL, ExpenseSettlement.statusOf(dinner.expenseId, listOf(dinner), payments))
    }

    @Test
    fun `payments cover the oldest expense first`() {
        val first = expense(1, ana to 1000)
        val second = expense(2, ana to 1000)
        val payments = listOf(Payment(ana, payer, 1000))
        val all = listOf(first, second)
        assertEquals(Status.SETTLED, ExpenseSettlement.statusOf(first.expenseId, all, payments))
        assertEquals(Status.UNSETTLED, ExpenseSettlement.statusOf(second.expenseId, all, payments))
    }

    @Test
    fun `an expense where the payer only owes themself is unsettled`() {
        val alone = expense(1, payer to 1000)
        assertEquals(Status.UNSETTLED, ExpenseSettlement.statusOf(alone.expenseId, listOf(alone), emptyList()))
    }

    @Test
    fun `a debt settled through somebody else is settled`() {
        // Ana owes the payer and the payer owes Luis the same: the app suggests that Ana pays Luis
        val dinner = expense(1, ana to 1000)
        val taxi = Debt(UUID.randomUUID(), 2, luis, mapOf(payer to 1000L))
        val payments = listOf(Payment(ana, luis, 1000, createdAt = 3))
        val all = listOf(dinner, taxi)
        assertEquals(Status.SETTLED, ExpenseSettlement.statusOf(dinner.expenseId, all, payments))
        assertEquals(Status.SETTLED, ExpenseSettlement.statusOf(taxi.expenseId, all, payments))
    }

    @Test
    fun `an expense that happens to leave everybody even without paying is not settled`() {
        val dinner = expense(5, ana to 1000)
        val back = Debt(UUID.randomUUID(), 6, ana, mapOf(payer to 1000L))
        assertEquals(Status.UNSETTLED, ExpenseSettlement.statusOf(dinner.expenseId, listOf(dinner, back), listOf(Payment(luis, payer, 0, createdAt = 1))))
    }
}

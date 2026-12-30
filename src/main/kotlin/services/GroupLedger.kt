package com.jrb.services

import com.jrb.db.ExpenseSplitsTable
import com.jrb.db.ExpensesTable
import com.jrb.db.SettlementsTable
import com.jrb.models.PayerShare
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID

/** What a group has spent and paid, with only what the accounts need. MUST be read inside a dbQuery block. */
object GroupLedger {
    class Spent(val id: UUID, val createdAt: Long, val entry: BalanceCalculator.ExpenseEntry, val closedAt: Long?)
    class Paid(val id: UUID, val fromId: UUID, val toId: UUID, val cents: Long, val createdAt: Long, val closedAt: Long?)

    fun expensesOf(groupId: UUID): List<Spent> = ExpensesTable
        .join(ExpenseSplitsTable, JoinType.LEFT, ExpensesTable.id, ExpenseSplitsTable.expenseId) { ExpenseSplitsTable.deletedAt.isNull() }
        .select(ExpensesTable.id, ExpensesTable.createdAt, ExpensesTable.paidById, ExpensesTable.payers, ExpensesTable.closedAt, ExpenseSplitsTable.owedById, ExpenseSplitsTable.amount)
        .where { (ExpensesTable.groupId eq groupId) and ExpensesTable.deletedAt.isNull() }
        .groupBy { it[ExpensesTable.id] }
        .map { (id, rows) ->
            // One with no share left comes in a single row, with nobody in it
            val shares = rows.filter { it.getOrNull(ExpenseSplitsTable.owedById) != null }
                .associate { it[ExpenseSplitsTable.owedById] to BalanceCalculator.toCents(it[ExpenseSplitsTable.amount]) }
            val expense = rows.first()
            Spent(id, expense[ExpensesTable.createdAt], entryOf(expense[ExpensesTable.paidById], ExpenseDetails.readPayers(expense[ExpensesTable.payers]), shares), expense[ExpensesTable.closedAt])
        }

    // What was paid is always what is owed: if the shares are some cents off, the main payer takes the difference
    private fun entryOf(mainPayer: UUID, payers: List<PayerShare>, shares: Map<UUID, Long>): BalanceCalculator.ExpenseEntry {
        if (payers.isEmpty()) return BalanceCalculator.ExpenseEntry(mainPayer, shares)
        val paid = payers.associate { UUID.fromString(it.memberId) to BalanceCalculator.toCents(it.amount) }.toMutableMap()
        paid[mainPayer] = (paid[mainPayer] ?: 0L) + shares.values.sum() - paid.values.sum()
        return BalanceCalculator.ExpenseEntry(paid, shares)
    }

    /** Only the ones that count: not those that whoever is paid still has to confirm. */
    fun paymentsOf(groupId: UUID): List<Paid> = SettlementsTable
        .select(
            SettlementsTable.id, SettlementsTable.payerId, SettlementsTable.receiverId, SettlementsTable.amount, SettlementsTable.createdAt, SettlementsTable.closedAt
        )
        .where { (SettlementsTable.groupId eq groupId) and SettlementsTable.deletedAt.isNull() and (SettlementsTable.isPending eq false) }
        .map {
            Paid(
                it[SettlementsTable.id], it[SettlementsTable.payerId], it[SettlementsTable.receiverId],
                BalanceCalculator.toCents(it[SettlementsTable.amount]), it[SettlementsTable.createdAt], it[SettlementsTable.closedAt]
            )
        }
}

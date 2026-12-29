package com.jrb.services

import java.util.UUID

// Decides whether an expense has been paid, so deleting it does not change what people owe.
//
// Payments are not tied to an expense, so they are given out in order: the payments one person made to another
// cover the oldest expenses between them first. The mobile app follows the same steps so both sides agree.
//
// - SETTLED: everyone who owed a share has paid it in full, to the payer or through somebody else.
// - UNSETTLED: nobody has paid anything of it (or nobody owed anything).
// - PARTIAL: some have paid and others have not.
object ExpenseSettlement {

    enum class Status { UNSETTLED, SETTLED, PARTIAL }

    data class Debt(val expenseId: UUID, val createdAt: Long, val entry: BalanceCalculator.ExpenseEntry) {
        constructor(expenseId: UUID, createdAt: Long, creditorId: UUID, owedCents: Map<UUID, Long>) :
                this(expenseId, createdAt, BalanceCalculator.ExpenseEntry(creditorId, owedCents))

        /** Who owes whom because of it: with one payer, each one their share to that person. */
        val transfers: List<BalanceCalculator.Transfer> by lazy { BalanceCalculator.suggestTransfers(entry.balances()) }
    }

    data class Payment(val fromId: UUID, val toId: UUID, val cents: Long, val createdAt: Long = 0L)

    fun statusOf(expenseId: UUID, debts: List<Debt>, payments: List<Payment>): Status {
        val target = debts.firstOrNull { it.expenseId == expenseId } ?: return Status.UNSETTLED
        val owing = target.transfers
        if (owing.isEmpty()) return Status.UNSETTLED

        val paid = mutableMapOf<Pair<UUID, UUID>, Long>()
        payments.forEach { paid.merge(it.fromId to it.toId, it.cents, Long::plus) }

        val covered = mutableMapOf<Pair<UUID, UUID>, Long>()
        debts.sortedWith(compareBy<Debt> { it.createdAt }.thenBy { it.expenseId.toString() }).forEach { debt ->
            debt.transfers.forEach { (from, to, owed) ->
                val used = minOf(paid[from to to] ?: 0L, owed)
                if (used > 0) paid.merge(from to to, -used, Long::plus)
                if (debt.expenseId == expenseId) covered[from to to] = used
            }
        }

        // The app suggests who pays whom so that there are as few payments as possible, so a debt can be settled through
        // somebody else. When everybody in the expense is even after a payment made later, it is paid too
        if (payments.any { it.createdAt >= target.createdAt && it.createdAt > 0L } && areEven(target, debts, payments)) return Status.SETTLED

        val fullyPaid = owing.count { (covered[it.fromId to it.toId] ?: 0L) >= it.cents }
        val unpaid = owing.count { (covered[it.fromId to it.toId] ?: 0L) == 0L }
        return when {
            fullyPaid == owing.size -> Status.SETTLED
            unpaid == owing.size -> Status.UNSETTLED
            else -> Status.PARTIAL
        }
    }

    private fun areEven(target: Debt, debts: List<Debt>, payments: List<Payment>): Boolean {
        val balances = BalanceCalculator.compute(
            debts.map { it.entry },
            payments.map { BalanceCalculator.SettlementEntry(it.fromId, it.toId, it.cents) }
        ).balances
        return target.entry.balances().keys.all { (balances[it] ?: 0L) == 0L }
    }
}

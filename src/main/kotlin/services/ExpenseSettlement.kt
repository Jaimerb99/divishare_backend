package com.jrb.services

import java.util.UUID

// Decides whether an expense has been paid, so deleting it does not change what people owe.
//
// Payments are not tied to an expense, so they are given out in order: the payments one person made to another
// cover the oldest expenses between them first. The mobile app follows the same steps so both sides agree.
//
// - SETTLED: everyone who owed a share has paid it in full.
// - UNSETTLED: nobody has paid anything of it (or nobody owed anything).
// - PARTIAL: some have paid and others have not.
object ExpenseSettlement {

    enum class Status { UNSETTLED, SETTLED, PARTIAL }

    data class Debt(val expenseId: UUID, val createdAt: Long, val creditorId: UUID, val owedCents: Map<UUID, Long>)
    data class Payment(val fromId: UUID, val toId: UUID, val cents: Long)

    fun statusOf(expenseId: UUID, debts: List<Debt>, payments: List<Payment>): Status {
        val target = debts.firstOrNull { it.expenseId == expenseId } ?: return Status.UNSETTLED
        val paid = mutableMapOf<Pair<UUID, UUID>, Long>()
        payments.forEach { paid.merge(it.fromId to it.toId, it.cents, Long::plus) }

        val covered = mutableMapOf<UUID, Long>()
        debts.filter { it.creditorId == target.creditorId }
            .sortedWith(compareBy<Debt> { it.createdAt }.thenBy { it.expenseId.toString() })
            .forEach { debt ->
                debt.owedCents.forEach { (debtorId, owed) ->
                    if (debtorId == debt.creditorId) return@forEach
                    val key = debtorId to debt.creditorId
                    val used = minOf(paid[key] ?: 0L, owed)
                    paid[key] = (paid[key] ?: 0L) - used
                    if (debt.expenseId == expenseId) covered[debtorId] = used
                }
            }

        val owing = target.owedCents.filter { (debtorId, owed) -> debtorId != target.creditorId && owed > 0 }
        if (owing.isEmpty()) return Status.UNSETTLED
        val fullyPaid = owing.count { (debtorId, owed) -> (covered[debtorId] ?: 0L) >= owed }
        val unpaid = owing.count { (debtorId, _) -> (covered[debtorId] ?: 0L) == 0L }
        return when {
            fullyPaid == owing.size -> Status.SETTLED
            unpaid == owing.size -> Status.UNSETTLED
            else -> Status.PARTIAL
        }
    }
}

package com.jrb.services

import java.util.UUID
import kotlin.math.roundToLong

// Pure balance algorithm. The mobile app follows the same steps so that both sides agree, even offline.
//
// 1. Every amount is converted to whole cents (rounding to the nearest cent).
// 2. For each expense the payer is credited with the sum of its shares (when there are several, each one with
//    what they put in) and every participant is debited with their own share, so an expense always adds up to exactly zero.
// 3. A settlement credits the payer and debits the receiver.
// 4. A positive balance means the group owes that member; a negative one means the member owes the group.
// 5. Suggested transfers: creditors and debtors are sorted by amount (largest first, then by id) and paired
//    in order, each transfer moving the smaller of the two remaining amounts.
object BalanceCalculator {

    data class ExpenseEntry(val paidCents: Map<UUID, Long>, val sharesCents: Map<UUID, Long>) {
        /** Paid by one person, who put in what the shares add up to. */
        constructor(paidById: UUID, sharesCents: Map<UUID, Long>) : this(mapOf(paidById to sharesCents.values.sum()), sharesCents)

        /** What each one is owed (positive) or owes (negative) for this expense alone. */
        fun balances(): Map<UUID, Long> = (paidCents.keys + sharesCents.keys).associateWith { (paidCents[it] ?: 0L) - (sharesCents[it] ?: 0L) }
    }
    data class SettlementEntry(val payerId: UUID, val receiverId: UUID, val cents: Long)
    data class Transfer(val fromId: UUID, val toId: UUID, val cents: Long)
    data class Result(val balances: Map<UUID, Long>, val transfers: List<Transfer>)

    fun toCents(amount: Double): Long = (amount * 100).roundToLong()

    fun compute(expenses: List<ExpenseEntry>, settlements: List<SettlementEntry>): Result {
        val balances = mutableMapOf<UUID, Long>()
        fun add(memberId: UUID, cents: Long) {
            balances[memberId] = (balances[memberId] ?: 0L) + cents
        }

        expenses.forEach { expense ->
            expense.balances().forEach { (memberId, cents) -> add(memberId, cents) }
        }
        settlements.forEach { settlement ->
            add(settlement.payerId, settlement.cents)
            add(settlement.receiverId, -settlement.cents)
        }

        return Result(balances, suggestTransfers(balances))
    }

    fun suggestTransfers(balances: Map<UUID, Long>): List<Transfer> {
        val order = compareByDescending<Pair<UUID, Long>> { it.second }.thenBy { it.first.toString() }
        val creditors = balances.filterValues { it > 0 }.toList().sortedWith(order).toMutableList()
        val debtors = balances.filterValues { it < 0 }.map { it.key to -it.value }.sortedWith(order).toMutableList()

        val transfers = mutableListOf<Transfer>()
        var c = 0
        var d = 0
        while (c < creditors.size && d < debtors.size) {
            val cents = minOf(creditors[c].second, debtors[d].second)
            transfers += Transfer(fromId = debtors[d].first, toId = creditors[c].first, cents = cents)
            creditors[c] = creditors[c].first to creditors[c].second - cents
            debtors[d] = debtors[d].first to debtors[d].second - cents
            if (creditors[c].second == 0L) c++
            if (debtors[d].second == 0L) d++
        }
        return transfers
    }
}

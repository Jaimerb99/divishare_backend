package com.jrb.services

import com.jrb.db.ExpensesTable
import com.jrb.db.GroupsTable
import com.jrb.db.SettlementsTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import java.util.UUID

/**
 * What has been paid in full is closed: its expenses and its payments keep the day it was finished and leave the list of
 * what is still open. All those closed at once share the same date, which tells them apart from the ones of other times.
 *
 * The balances go on counting them, because among themselves they add up to nothing. An expense that comes later, even
 * with an earlier day, does not open them again; taking back one of their payments does. The app follows the same steps.
 */
object SettledAccounts {

    /** Something that moves money between people: [balances] is what each one is owed (positive) or owes for it. */
    class Entry(val id: UUID, val createdAt: Long, val balances: Map<UUID, Long>, val isPayment: Boolean)

    /** The entries that are finished, in groups that have nobody in common: each one is even and somebody has paid in it. */
    fun finishedAmong(open: List<Entry>): List<List<Entry>> {
        val parent = mutableMapOf<UUID, UUID>()
        fun rootOf(id: UUID): UUID {
            var root = id
            while (true) root = parent.getOrPut(root) { root }.takeIf { it != root } ?: return root
        }
        open.forEach { entry -> entry.balances.keys.zipWithNext { a, b -> parent[rootOf(a)] = rootOf(b) } }
        return open.filter { it.balances.isNotEmpty() }.groupBy { rootOf(it.balances.keys.first()) }.values.filter { entries ->
            val total = mutableMapOf<UUID, Long>()
            entries.forEach { entry -> entry.balances.forEach { (id, cents) -> total.merge(id, cents, Long::plus) } }
            entries.any { it.isPayment } && total.values.all { it == 0L }
        }
    }

    /**
     * Whoever changes the accounts of a group waits for the one before, or two last payments at once would not see each
     * other. MUST be the first thing written in a dbQuery block.
     */
    fun lock(groupId: UUID) {
        GroupsTable.select(GroupsTable.id).where { GroupsTable.id eq groupId }.forUpdate(ForUpdateOption.PostgreSQL.ForNoKeyUpdate()).toList()
    }

    /** MUST be called inside a dbQuery block, after [lock]. */
    fun close(groupId: UUID, now: Long = System.currentTimeMillis()) {
        val payments = GroupLedger.paymentsOf(groupId).filter { it.closedAt == null }
        if (payments.isEmpty()) return
        val expenses = GroupLedger.expensesOf(groupId).filter { it.closedAt == null }
        val finished = finishedAmong(
            expenses.map { Entry(it.id, it.createdAt, it.entry.balances(), isPayment = false) } +
                    payments.map { Entry(it.id, it.createdAt, mapOf(it.fromId to it.cents, it.toId to -it.cents), isPayment = true) }
        )
        if (finished.isEmpty()) return
        val used = closedDatesOf(groupId)
        finished.forEach { entries ->
            var day = minOf(entries.maxOf { it.createdAt }, now)
            while (!used.add(day)) day++
            val (paid, spent) = entries.partition { it.isPayment }
            ExpensesTable.update({ ExpensesTable.id inList spent.map { it.id } }) { it[closedAt] = day; it[updatedAt] = now }
            SettlementsTable.update({ SettlementsTable.id inList paid.map { it.id } }) { it[closedAt] = day; it[updatedAt] = now }
        }
    }

    /** One of its payments is not so any more: everything that was closed with it is open again. */
    fun reopen(groupId: UUID, closedAt: Long, now: Long) {
        ExpensesTable.update({ (ExpensesTable.groupId eq groupId) and (ExpensesTable.closedAt eq closedAt) }) { it[ExpensesTable.closedAt] = null; it[updatedAt] = now }
        SettlementsTable.update({ (SettlementsTable.groupId eq groupId) and (SettlementsTable.closedAt eq closedAt) }) { it[SettlementsTable.closedAt] = null; it[updatedAt] = now }
    }

    /** Those that were already paid before this existed, or that the server itself has changed. */
    suspend fun catchUp() {
        val groups = dbQuery {
            SettlementsTable.select(SettlementsTable.groupId)
                .where { SettlementsTable.closedAt.isNull() and SettlementsTable.deletedAt.isNull() and (SettlementsTable.isPending eq false) }
                .withDistinct().map { it[SettlementsTable.groupId] }
        }
        groups.forEach { dbQuery { lock(it); close(it) } }
    }

    private fun closedDatesOf(groupId: UUID): MutableSet<Long> =
        SettlementsTable.select(SettlementsTable.closedAt).where { SettlementsTable.groupId eq groupId }.mapNotNull { it[SettlementsTable.closedAt] }.toMutableSet()
}

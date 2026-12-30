package com.jrb.services

import com.jrb.db.ExpenseSplitsTable
import com.jrb.db.ExpensesTable
import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.RecurringExpensesTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.CreateExpenseRequest
import com.jrb.models.RecurringExpenseDto
import com.jrb.models.RecurringShare
import com.jrb.models.RepeatPeriod
import com.jrb.notifications.NoticeEvent
import com.jrb.notifications.Notices
import com.jrb.utils.AppLogger
import com.jrb.utils.AuditUtils
import com.jrb.utils.Constants
import com.jrb.utils.LiveUpdates
import com.jrb.utils.SecurityUtils
import com.jrb.utils.rejectNotFound
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Expenses that are added again every week, month or year. The server does it, so it does not depend on anybody opening the app. */
class RecurringExpenseService {
    private val tag = "RecurringExpenses"

    suspend fun ofGroup(userId: UUID, groupId: UUID): List<RecurringExpenseDto> = dbQuery {
        SecurityUtils.ensureUserIsGroupMember(userId, groupId, tag)
        RecurringExpensesTable.selectAll().where { (RecurringExpensesTable.groupId eq groupId) and RecurringExpensesTable.stoppedAt.isNull() }
            .orderBy(RecurringExpensesTable.nextAt to SortOrder.ASC, RecurringExpensesTable.id to SortOrder.ASC)
            .map {
                RecurringExpenseDto(
                    id = it[RecurringExpensesTable.id].toString(),
                    paidById = it[RecurringExpensesTable.paidById].toString(),
                    description = it[RecurringExpensesTable.description],
                    amount = it[RecurringExpensesTable.amount],
                    category = it[RecurringExpensesTable.category],
                    period = RepeatPeriod.valueOf(it[RecurringExpensesTable.period]),
                    nextAt = it[RecurringExpensesTable.nextAt]
                )
            }
    }

    /** It is not repeated any more; the expenses already added stay. */
    suspend fun stop(userId: UUID, id: UUID) = dbQuery {
        val row = RecurringExpensesTable.selectAll().where { RecurringExpensesTable.id eq id }.singleOrNull() ?: rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)
        SecurityUtils.ensureUserIsGroupMember(userId, row[RecurringExpensesTable.groupId], tag)
        stop(row, System.currentTimeMillis())
    }

    private fun stop(row: ResultRow, now: Long) {
        if (row[RecurringExpensesTable.stoppedAt] != null) return
        RecurringExpensesTable.update({ RecurringExpensesTable.id eq row[RecurringExpensesTable.id] }) { it[stoppedAt] = now }
        LiveUpdates.groupChanged(row[RecurringExpensesTable.groupId])
    }

    /** Adds the expenses whose day has come. One that fails does not stop the others. */
    suspend fun addDue(now: Long = System.currentTimeMillis()) {
        val due = dbQuery {
            RecurringExpensesTable.selectAll().where { RecurringExpensesTable.stoppedAt.isNull() and (RecurringExpensesTable.nextAt lessEq now) }
                .map { it[RecurringExpensesTable.id] }
        }
        due.forEach { id ->
            try {
                // After a long stop there may be several to add
                repeat(MOST_AT_ONCE) { if (!dbQuery { addNext(id, now) }) return@forEach }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.error(tag, "The expense $id could not be repeated", e)
            }
        }
    }

    // False when there is nothing left to add
    private fun addNext(id: UUID, now: Long): Boolean {
        val row = RecurringExpensesTable.selectAll().where { RecurringExpensesTable.id eq id }.forUpdate().single()
        if (row[RecurringExpensesTable.stoppedAt] != null || row[RecurringExpensesTable.nextAt] > now) return false
        val groupId = row[RecurringExpensesTable.groupId]
        val payer = row[RecurringExpensesTable.paidById]
        val shares = json.decodeFromString(ListSerializer(RecurringShare.serializer()), row[RecurringExpensesTable.shares])
        val payers = ExpenseDetails.readPayers(row[RecurringExpensesTable.payers])
        val people = (shares.map { it.memberId } + payers.map { it.memberId }).mapTo(mutableSetOf(payer)) { UUID.fromString(it) }
        val isGroupAlive = GroupsTable.selectAll().where { (GroupsTable.id eq groupId) and GroupsTable.deletedAt.isNull() }.count() > 0
        // Whoever has left does not go on paying the rent: it is stopped and somebody has to share it out again
        val present = GroupMembersTable.selectAll().where {
            (GroupMembersTable.id inList people) and GroupMembersTable.deletedAt.isNull() and GroupMembersTable.leftAt.isNull() and (GroupMembersTable.accountDeleted eq false)
        }.count()
        if (!isGroupAlive || present != people.size.toLong()) {
            stop(row, now)
            if (isGroupAlive) {
                Notices.expense(groupId, null, payer, row[RecurringExpensesTable.description], row[RecurringExpensesTable.amount], emptyMap(), NoticeEvent.REPEAT_STOPPED)
            }
            return false
        }

        val number = row[RecurringExpensesTable.nextNumber]
        val expenseId = UUID.nameUUIDFromBytes("repeat:$id:$number".toByteArray())
        val description = row[RecurringExpensesTable.description]
        val amount = row[RecurringExpensesTable.amount]
        ExpensesTable.insert {
            it[this.id] = expenseId
            it[this.groupId] = groupId
            it[paidById] = payer
            it[this.description] = description
            it[this.amount] = amount
            it[category] = row[RecurringExpensesTable.category]
            it[this.payers] = row[RecurringExpensesTable.payers]
            it[createdAt] = row[RecurringExpensesTable.nextAt]
            it[updatedAt] = now
        }
        shares.forEach { share ->
            ExpenseSplitsTable.insert {
                it[this.id] = UUID.randomUUID()
                it[this.expenseId] = expenseId
                it[owedById] = UUID.fromString(share.memberId)
                it[this.amount] = share.amount
                it[percentage] = share.percentage
                it[updatedAt] = now
            }
        }
        val period = RepeatPeriod.valueOf(row[RecurringExpensesTable.period])
        RecurringExpensesTable.update({ RecurringExpensesTable.id eq id }) {
            it[nextNumber] = number + 1
            it[nextAt] = dateOf(row[RecurringExpensesTable.startAt], period, number + 1, ZoneId.of(row[RecurringExpensesTable.timeZone]))
        }
        AuditUtils.logAction(
            groupId = groupId, userId = row[RecurringExpensesTable.createdById], entityType = Constants.Audit.ENTITY_EXPENSE,
            entityId = expenseId, action = Constants.Audit.ACTION_CREATE, timestamp = now, changesSummary = description
        )
        Notices.expense(groupId, null, payer.takeIf { payers.isEmpty() }, description, amount, shares.associate { UUID.fromString(it.memberId) to it.amount }, NoticeEvent.REPEATED, period)
        return true
    }

    companion object {
        private const val MOST_AT_ONCE = 60
        private val json = Json { ignoreUnknownKeys = true }

        /** MUST be called inside a dbQuery block, with the expense already checked and added. */
        fun repeat(userId: UUID, expense: CreateExpenseRequest, period: RepeatPeriod) {
            val zone = expense.timeZone?.takeIf { it in ZoneId.getAvailableZoneIds() }?.let(ZoneId::of) ?: ZoneId.of("UTC")
            RecurringExpensesTable.insert {
                it[id] = UUID.fromString(expense.id)
                it[groupId] = UUID.fromString(expense.groupId)
                it[paidById] = UUID.fromString(expense.paidById)
                it[createdById] = userId
                it[description] = expense.description
                it[amount] = expense.amount
                it[category] = expense.category
                it[shares] = json.encodeToString(ListSerializer(RecurringShare.serializer()), expense.splits.map { s -> RecurringShare(s.owedById, s.amount, s.percentage) })
                it[payers] = ExpenseDetails.writePayers(expense.payers)
                it[this.period] = period.name
                it[startAt] = expense.createdAt
                it[timeZone] = zone.id
                it[nextNumber] = 1
                it[nextAt] = dateOf(expense.createdAt, period, 1, zone)
            }
        }

        fun dateOf(start: Long, period: RepeatPeriod, number: Int, zone: ZoneId): Long {
            val first = Instant.ofEpochMilli(start).atZone(zone)
            return when (period) {
                RepeatPeriod.WEEKLY -> first.plusWeeks(number.toLong())
                RepeatPeriod.MONTHLY -> first.plusMonths(number.toLong())
                RepeatPeriod.YEARLY -> first.plusYears(number.toLong())
            }.toInstant().toEpochMilli()
        }
    }
}

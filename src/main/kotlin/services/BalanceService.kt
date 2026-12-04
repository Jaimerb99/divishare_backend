package com.jrb.services

import com.jrb.db.ExpenseSplitsTable
import com.jrb.db.ExpensesTable
import com.jrb.db.GroupsTable
import com.jrb.db.SettlementsTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.BalanceDto
import com.jrb.models.MemberBalanceDto
import com.jrb.models.TransferDto
import com.jrb.services.BalanceCalculator.toCents
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import com.jrb.utils.SecurityUtils
import com.jrb.utils.rejectNotFound
import com.jrb.utils.rethrowIfExpected
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.select
import java.util.UUID

class BalanceService {

    private val tag = Constants.Logging.BALANCE_SERVICE_TAG

    suspend fun getGroupBalance(authenticatedUserId: UUID, targetGroupId: UUID): BalanceDto? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                val group = GroupsTable
                    .select { (GroupsTable.id eq targetGroupId) and GroupsTable.deletedAt.isNull() }
                    .singleOrNull() ?: rejectNotFound(Constants.Messages.GROUP_NOT_FOUND)

                val payerByExpense = ExpensesTable
                    .select { (ExpensesTable.groupId eq targetGroupId) and ExpensesTable.deletedAt.isNull() }
                    .associate { it[ExpensesTable.id] to it[ExpensesTable.paidById] }

                val sharesByExpense = if (payerByExpense.isEmpty()) {
                    emptyMap()
                } else {
                    ExpenseSplitsTable
                        .select {
                            (ExpenseSplitsTable.expenseId inList payerByExpense.keys.toList()) and
                                    ExpenseSplitsTable.deletedAt.isNull()
                        }
                        .groupBy(
                            { it[ExpenseSplitsTable.expenseId] },
                            { it[ExpenseSplitsTable.owedById] to toCents(it[ExpenseSplitsTable.amount]) }
                        )
                }

                val expenses = payerByExpense.map { (expenseId, payerId) ->
                    BalanceCalculator.ExpenseEntry(payerId, sharesByExpense[expenseId].orEmpty().toMap())
                }

                val settlements = SettlementsTable
                    .select { (SettlementsTable.groupId eq targetGroupId) and SettlementsTable.deletedAt.isNull() }
                    .map {
                        BalanceCalculator.SettlementEntry(
                            payerId = it[SettlementsTable.payerId],
                            receiverId = it[SettlementsTable.receiverId],
                            cents = toCents(it[SettlementsTable.amount])
                        )
                    }

                val result = BalanceCalculator.compute(expenses, settlements)

                BalanceDto(
                    groupId = targetGroupId.toString(),
                    currency = group[GroupsTable.currency],
                    computedAt = System.currentTimeMillis(),
                    balances = result.balances.entries
                        .sortedBy { it.key.toString() }
                        .map { MemberBalanceDto(it.key.toString(), it.value / 100.0) },
                    transfers = result.transfers.map {
                        TransferDto(it.fromId.toString(), it.toId.toString(), it.cents / 100.0)
                    }
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.BALANCE_ERROR.format(targetGroupId), e)
            null
        }
    }
}

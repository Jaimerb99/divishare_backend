package com.jrb.services

import com.jrb.db.GroupsTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.BalanceDto
import com.jrb.models.MemberBalanceDto
import com.jrb.models.TransferDto
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import com.jrb.utils.SecurityUtils
import com.jrb.utils.rejectNotFound
import com.jrb.utils.rethrowIfExpected
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID

class BalanceService {

    private val tag = Constants.Logging.BALANCE_SERVICE_TAG

    suspend fun getGroupBalance(authenticatedUserId: UUID, targetGroupId: UUID): BalanceDto? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                val group = GroupsTable
                    .selectAll().where { (GroupsTable.id eq targetGroupId) and GroupsTable.deletedAt.isNull() }
                    .singleOrNull() ?: rejectNotFound(Constants.Messages.GROUP_NOT_FOUND)

                val expenses = GroupLedger.expensesOf(targetGroupId).map { it.entry }
                val settlements = GroupLedger.paymentsOf(targetGroupId).map { BalanceCalculator.SettlementEntry(it.fromId, it.toId, it.cents) }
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

package com.jrb.services

import com.jrb.utils.rethrowIfExpected
import com.jrb.utils.rejectNotFound
import com.jrb.utils.RequestValidation.toUuidOrReject
import com.jrb.utils.RequestValidation
import com.jrb.db.ExpenseSplitsTable
import com.jrb.db.ExpensesTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.CreateExpenseRequest
import com.jrb.models.CreateExpenseSplitRequest
import com.jrb.models.ExpenseDto
import com.jrb.models.ExpenseSplitDto
import com.jrb.models.PaginatedResponse
import com.jrb.models.UpdateExpenseRequest
import com.jrb.utils.AppLogger
import com.jrb.utils.AuditUtils
import com.jrb.db.SettlementsTable
import com.jrb.utils.Constants
import com.jrb.utils.rejectConflict
import com.jrb.utils.DuplicateErrorCode
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.SecurityUtils
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greaterEq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.update
import java.util.UUID
import kotlin.math.ceil

class ExpenseService {

    private val tag = Constants.Logging.EXPENSE_SERVICE_TAG

    suspend fun createExpense(authenticatedUserId: UUID, request: CreateExpenseRequest): ExpenseDto? {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()
                val newExpenseId = request.id.toUuidOrReject()
                val targetGroupId = request.groupId.toUuidOrReject()
                val payerId = request.paidById.toUuidOrReject()
                val owedByIds = request.splits.map { it.owedById.toUuidOrReject() }

                // Authorization first, before any lookup that could reveal whether an id already exists
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                RequestValidation.requireValidAmount(request.amount)
                RequestValidation.requireValidSplits(request.amount, request.splits)
                RequestValidation.ensureActiveMembers(targetGroupId, owedByIds + payerId)

                // Verify if the expense ID already exists
                val exists = ExpensesTable.select { ExpensesTable.id eq newExpenseId }.count() > 0
                if (exists) {
                    throw DuplicateEntityException(DuplicateErrorCode.EXPENSE_ID_ALREADY_EXISTS)
                }

                // Extract all split IDs and verify if any of them already exists
                val splitIds = request.splits.map { it.id.toUuidOrReject() }
                val existingSplitsCount = ExpenseSplitsTable.select {
                    ExpenseSplitsTable.id inList splitIds
                }.count()

                if (existingSplitsCount > 0) {
                    throw DuplicateEntityException(DuplicateErrorCode.SPLIT_ID_ALREADY_EXISTS)
                }

                ExpensesTable.insert {
                    it[id] = newExpenseId
                    it[groupId] = targetGroupId
                    it[paidById] = payerId
                    it[description] = request.description
                    it[amount] = request.amount
                    it[category] = request.category
                    it[receiptUrl] = request.receiptUrl
                    it[createdAt] = request.createdAt
                    it[updatedAt] = now
                }

                val splitDtos = insertSplitsAndGetDtos(newExpenseId, request.splits, now)

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_EXPENSE,
                    entityId = newExpenseId,
                    action = Constants.Audit.ACTION_CREATE,
                    timestamp = now,
                    changesSummary = request.description
                )

                AppLogger.info(tag, Constants.Logging.LogMessages.EXPENSE_CREATE_SUCCESS.format(request.id))

                ExpenseDto(
                    id = request.id,
                    groupId = request.groupId,
                    paidById = request.paidById,
                    description = request.description,
                    amount = request.amount,
                    category = request.category,
                    receiptUrl = request.receiptUrl,
                    createdAt = request.createdAt,
                    updatedAt = now,
                    splits = splitDtos
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.EXPENSE_CREATE_ERROR.format(request.id), e)
            null
        }
    }

    suspend fun getExpensesForGroup(
        authenticatedUserId: UUID,
        targetGroupId: UUID,
        page: Int,
        limit: Int,
        includeDeleted: Boolean = false,
        since: Long = 0L
    ): PaginatedResponse<ExpenseDto>? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                val offset = ((page - 1) * limit).toLong()

                val buildCondition = {
                    var condition = (ExpensesTable.groupId eq targetGroupId) and (ExpensesTable.updatedAt greaterEq since)
                    if (!includeDeleted) {
                        condition = condition and ExpensesTable.deletedAt.isNull()
                    }
                    condition
                }

                val totalItems = ExpensesTable.select { buildCondition() }.count()

                val totalPages = ceil(totalItems.toDouble() / limit).toInt()

                if (totalItems == 0L) {
                    return@dbQuery PaginatedResponse(emptyList(), page, limit, 0, 0, false)
                }

                val expensesRows = ExpensesTable.select { buildCondition() }
                    .orderBy(ExpensesTable.createdAt to SortOrder.DESC)
                    .limit(n = limit, offset = offset)

                val expenseIds = expensesRows.map { it[ExpensesTable.id] }

                val allSplitsRows = ExpenseSplitsTable.select {
                    var splitCondition = (ExpenseSplitsTable.expenseId inList expenseIds) and (ExpenseSplitsTable.updatedAt greaterEq since)
                    if (!includeDeleted) {
                        splitCondition = splitCondition and ExpenseSplitsTable.deletedAt.isNull()
                    }
                    splitCondition
                }
                val splitsByExpense = allSplitsRows.groupBy { it[ExpenseSplitsTable.expenseId] }

                val items = expensesRows.map { expenseRow ->
                    val expenseId = expenseRow[ExpensesTable.id]

                    val splits = splitsByExpense[expenseId]?.map { splitRow ->
                        ExpenseSplitDto(
                            id = splitRow[ExpenseSplitsTable.id].toString(),
                            expenseId = expenseId.toString(),
                            owedById = splitRow[ExpenseSplitsTable.owedById].toString(),
                            amount = splitRow[ExpenseSplitsTable.amount],
                            percentage = splitRow[ExpenseSplitsTable.percentage],
                            updatedAt = splitRow[ExpenseSplitsTable.updatedAt],
                            deletedAt = splitRow[ExpenseSplitsTable.deletedAt]
                        )
                    } ?: emptyList()

                    ExpenseDto(
                        id = expenseId.toString(),
                        groupId = targetGroupId.toString(),
                        paidById = expenseRow[ExpensesTable.paidById].toString(),
                        description = expenseRow[ExpensesTable.description],
                        amount = expenseRow[ExpensesTable.amount],
                        category = expenseRow[ExpensesTable.category],
                        receiptUrl = expenseRow[ExpensesTable.receiptUrl],
                        createdAt = expenseRow[ExpensesTable.createdAt],
                        updatedAt = expenseRow[ExpensesTable.updatedAt],
                        deletedAt = expenseRow[ExpensesTable.deletedAt],
                        archivedAt = expenseRow[ExpensesTable.archivedAt],
                        splits = splits
                    )
                }

                PaginatedResponse(
                    items = items,
                    page = page,
                    limit = limit,
                    totalItems = totalItems,
                    totalPages = totalPages,
                    hasMore = page < totalPages
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.EXPENSE_FETCH_ERROR.format(targetGroupId), e)
            null
        }
    }

    suspend fun updateExpense(
        authenticatedUserId: UUID,
        targetExpenseId: UUID,
        request: UpdateExpenseRequest
    ): ExpenseDto? {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()

                val expenseRow = ExpensesTable.select {
                    (ExpensesTable.id eq targetExpenseId) and ExpensesTable.deletedAt.isNull()
                }.singleOrNull()

                if (expenseRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.EXPENSE_NOT_FOUND_LOG.format(targetExpenseId))
                    rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)
                }

                // A paid-off expense is closed: it is only kept for the balances
                if (expenseRow[ExpensesTable.archivedAt] != null) rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)

                val targetGroupId = expenseRow[ExpensesTable.groupId]
                val paidById = expenseRow[ExpensesTable.paidById]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                RequestValidation.requireValidAmount(request.amount)
                RequestValidation.requireValidSplits(request.amount, request.splits)
                RequestValidation.ensureActiveMembers(targetGroupId, request.splits.map { it.owedById.toUuidOrReject() })

                ExpensesTable.update({ ExpensesTable.id eq targetExpenseId }) {
                    it[description] = request.description
                    it[amount] = request.amount
                    it[category] = request.category
                    it[receiptUrl] = request.receiptUrl
                    it[updatedAt] = now
                }

                ExpenseSplitsTable.update({ ExpenseSplitsTable.expenseId eq targetExpenseId }) {
                    it[deletedAt] = now
                    it[updatedAt] = now
                }

                val splitDtos = insertSplitsAndGetDtos(targetExpenseId, request.splits, now)

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_EXPENSE,
                    entityId = targetExpenseId,
                    action = Constants.Audit.ACTION_UPDATE,
                    timestamp = now,
                    changesSummary = request.description
                )
                // Taking the picture off an expense is worth a line of its own
                if (expenseRow[ExpensesTable.receiptUrl] != null && request.receiptUrl == null) {
                    AuditUtils.logAction(
                        groupId = targetGroupId,
                        userId = authenticatedUserId,
                        entityType = Constants.Audit.ENTITY_RECEIPT,
                        entityId = targetExpenseId,
                        action = Constants.Audit.ACTION_DELETE,
                        timestamp = now,
                        changesSummary = request.description
                    )
                }

                AppLogger.info(tag, Constants.Logging.LogMessages.EXPENSE_UPDATE_SUCCESS.format(targetExpenseId))

                ExpenseDto(
                    id = targetExpenseId.toString(),
                    groupId = targetGroupId.toString(),
                    paidById = paidById.toString(),
                    description = request.description,
                    amount = request.amount,
                    category = request.category,
                    receiptUrl = request.receiptUrl,
                    createdAt = expenseRow[ExpensesTable.createdAt],
                    updatedAt = now,
                    splits = splitDtos
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.EXPENSE_UPDATE_ERROR.format(targetExpenseId), e)
            null
        }
    }

    /** Sets the address of the uploaded receipt; the expense is touched so the other devices pick the change up. */
    suspend fun setReceiptUrl(userId: UUID, expenseId: UUID, url: String) {
        dbQuery {
            val row = ExpensesTable.select { (ExpensesTable.id eq expenseId) and ExpensesTable.deletedAt.isNull() }
                .singleOrNull() ?: return@dbQuery
            val now = System.currentTimeMillis()
            ExpensesTable.update({ ExpensesTable.id eq expenseId }) {
                it[receiptUrl] = url
                it[updatedAt] = now
            }
            AuditUtils.logAction(
                groupId = row[ExpensesTable.groupId],
                userId = userId,
                entityType = Constants.Audit.ENTITY_RECEIPT,
                entityId = expenseId,
                action = if (row[ExpensesTable.receiptUrl] == null) Constants.Audit.ACTION_CREATE else Constants.Audit.ACTION_UPDATE,
                timestamp = now,
                changesSummary = row[ExpensesTable.description]
            )
        }
    }

    suspend fun deleteExpense(authenticatedUserId: UUID, targetExpenseId: UUID): Boolean {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()

                val expenseRow = ExpensesTable.select {
                    (ExpensesTable.id eq targetExpenseId) and ExpensesTable.deletedAt.isNull()
                }.singleOrNull()

                if (expenseRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.EXPENSE_NOT_FOUND_LOG.format(targetExpenseId))
                    return@dbQuery false
                }

                val targetGroupId = expenseRow[ExpensesTable.groupId]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                val status = settlementStatusOf(targetGroupId, targetExpenseId)
                if (status == ExpenseSettlement.Status.PARTIAL) rejectConflict(Constants.Messages.EXPENSE_PARTLY_SETTLED)

                // A paid-off expense only leaves the list: what it moved between people stays in the balances
                val updatedRows = if (status == ExpenseSettlement.Status.SETTLED) {
                    ExpensesTable.update({ ExpensesTable.id eq targetExpenseId }) {
                        it[archivedAt] = now
                        it[updatedAt] = now
                    }
                } else {
                    ExpensesTable.update({ ExpensesTable.id eq targetExpenseId }) {
                        it[deletedAt] = now
                        it[updatedAt] = now
                    }
                }

                if (updatedRows > 0) {
                    if (status != ExpenseSettlement.Status.SETTLED) {
                        ExpenseSplitsTable.update({ ExpenseSplitsTable.expenseId eq targetExpenseId }) {
                            it[deletedAt] = now
                            it[updatedAt] = now
                        }
                    }

                    AuditUtils.logAction(
                        groupId = targetGroupId,
                        userId = authenticatedUserId,
                        entityType = Constants.Audit.ENTITY_EXPENSE,
                        entityId = targetExpenseId,
                        action = Constants.Audit.ACTION_DELETE,
                        timestamp = now,
                        changesSummary = expenseRow[ExpensesTable.description]
                    )

                    AppLogger.info(tag, Constants.Logging.LogMessages.EXPENSE_DELETE_SUCCESS.format(targetExpenseId))
                    true
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.EXPENSE_DELETE_ERROR.format(targetExpenseId), e)
            false
        }
    }

    // MUST be called inside a dbQuery block
    private fun settlementStatusOf(groupId: UUID, expenseId: UUID): ExpenseSettlement.Status {
        val expenses = ExpensesTable
            .select { (ExpensesTable.groupId eq groupId) and ExpensesTable.deletedAt.isNull() }
            .toList()
        val sharesByExpense = ExpenseSplitsTable
            .select { (ExpenseSplitsTable.expenseId inList expenses.map { it[ExpensesTable.id] }) and ExpenseSplitsTable.deletedAt.isNull() }
            .groupBy { it[ExpenseSplitsTable.expenseId] }
        val debts = expenses.map { row ->
            ExpenseSettlement.Debt(
                expenseId = row[ExpensesTable.id],
                createdAt = row[ExpensesTable.createdAt],
                creditorId = row[ExpensesTable.paidById],
                owedCents = sharesByExpense[row[ExpensesTable.id]].orEmpty()
                    .associate { it[ExpenseSplitsTable.owedById] to BalanceCalculator.toCents(it[ExpenseSplitsTable.amount]) }
            )
        }
        val payments = SettlementsTable
            .select { (SettlementsTable.groupId eq groupId) and SettlementsTable.deletedAt.isNull() }
            .map {
                ExpenseSettlement.Payment(
                    it[SettlementsTable.payerId], it[SettlementsTable.receiverId],
                    BalanceCalculator.toCents(it[SettlementsTable.amount])
                )
            }
        return ExpenseSettlement.statusOf(expenseId, debts, payments)
    }

    private fun insertSplitsAndGetDtos(
        expenseId: UUID,
        splitRequests: List<CreateExpenseSplitRequest>,
        now: Long
    ): List<ExpenseSplitDto> {
        return splitRequests.map { splitReq ->
            val newSplitId = splitReq.id.toUuidOrReject()
            val owedById = splitReq.owedById.toUuidOrReject()

            ExpenseSplitsTable.insert {
                it[id] = newSplitId
                it[this.expenseId] = expenseId
                it[this.owedById] = owedById
                it[amount] = splitReq.amount
                it[percentage] = splitReq.percentage
                it[updatedAt] = now
            }

            ExpenseSplitDto(
                id = splitReq.id,
                expenseId = expenseId.toString(),
                owedById = splitReq.owedById,
                amount = splitReq.amount,
                percentage = splitReq.percentage,
                updatedAt = now
            )
        }
    }
}
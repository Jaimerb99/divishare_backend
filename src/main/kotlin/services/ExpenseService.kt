package com.jrb.services

import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.ResultRow
import com.jrb.models.PayerShare
import com.jrb.models.ChangeDto
import com.jrb.db.GroupMembersTable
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
import com.jrb.notifications.Notices
import com.jrb.utils.AppLogger
import com.jrb.utils.AuditUtils
import com.jrb.utils.Constants
import com.jrb.utils.rejectConflict
import com.jrb.utils.DuplicateErrorCode
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.SecurityUtils
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

// Enough to bring back what was deleted by mistake
private const val DELETED_SHOWN = 50

class ExpenseService {

    private val tag = Constants.Logging.EXPENSE_SERVICE_TAG

    suspend fun createExpense(authenticatedUserId: UUID, sent: CreateExpenseRequest): ExpenseDto? {
        val now = System.currentTimeMillis()
        val request = sent.copy(createdAt = RequestValidation.sensibleDate(sent.createdAt, now))
        return try {
            dbQuery {
                val newExpenseId = request.id.toUuidOrReject()
                val targetGroupId = request.groupId.toUuidOrReject()
                val payerId = request.paidById.toUuidOrReject()
                val owedByIds = request.splits.map { it.owedById.toUuidOrReject() }

                // Authorization first, before any lookup that could reveal whether an id already exists
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                RequestValidation.requireValidAmount(request.amount)
                RequestValidation.requireValidExpense(request.description, request.category, request.receiptUrl)
                RequestValidation.requireValidSplits(request.amount, request.splits)
                RequestValidation.requireValidPayers(request.amount, payerId, request.payers)
                RequestValidation.requireValidItems(request.items, owedByIds)
                RequestValidation.ensureActiveMembers(targetGroupId, owedByIds + payerId + request.payers.map { it.memberId.toUuidOrReject() })

                // Verify if the expense ID already exists
                val exists = ExpensesTable.selectAll().where { ExpensesTable.id eq newExpenseId }.count() > 0
                if (exists) {
                    throw DuplicateEntityException(DuplicateErrorCode.EXPENSE_ID_ALREADY_EXISTS)
                }

                SettledAccounts.lock(targetGroupId)
                ExpensesTable.insert {
                    it[id] = newExpenseId
                    it[groupId] = targetGroupId
                    it[paidById] = payerId
                    it[description] = request.description
                    it[amount] = request.amount
                    it[category] = request.category
                    it[receiptUrl] = request.receiptUrl
                    it[payers] = ExpenseDetails.writePayers(request.payers)
                    it[items] = ExpenseDetails.writeItems(request.items)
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
                // Somebody may have paid in advance
                SettledAccounts.close(targetGroupId, now)
                request.repeat?.let { RecurringExpenseService.repeat(authenticatedUserId, request, it) }
                Notices.expense(
                    targetGroupId, authenticatedUserId, payerId.takeIf { request.payers.isEmpty() }, request.description, request.amount,
                    request.splits.associate { UUID.fromString(it.owedById) to it.amount }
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
                    payers = request.payers,
                    items = request.items,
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

                val expensesRows = ExpensesTable.selectAll().where { buildCondition() }
                    .orderBy(ExpensesTable.createdAt to SortOrder.DESC, ExpensesTable.id to SortOrder.ASC)
                    .limit(limit).offset(offset)
                    // Read once: a query is asked again every time it is gone through
                    .toList()

                val (totalItems, totalPages) = pagesOf(page, limit, expensesRows.size) { ExpensesTable.selectAll().where { buildCondition() }.count() }

                val expenseIds = expensesRows.map { it[ExpensesTable.id] }

                val allSplitsRows = ExpenseSplitsTable.selectAll().where {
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

                    expenseRow.toDto(splits)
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
                // Locked: two people changing or deleting it at once would each work on what it was before the other
                lockGroupOf(targetExpenseId)
                val expenseRow = ExpensesTable.selectAll().where {
                    (ExpensesTable.id eq targetExpenseId) and ExpensesTable.deletedAt.isNull()
                }.forUpdate().singleOrNull()

                if (expenseRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.EXPENSE_NOT_FOUND_LOG.format(targetExpenseId))
                    rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)
                }

                val now = nextMoment(expenseRow)

                // A paid-off expense is closed: it is only kept for the balances
                if (expenseRow[ExpensesTable.archivedAt] != null) rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)

                val targetGroupId = expenseRow[ExpensesTable.groupId]
                val payerId = request.paidById?.toUuidOrReject() ?: expenseRow[ExpensesTable.paidById]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                // Everybody has paid it already: changing it would bring back a debt that is finished
                if (expenseRow[ExpensesTable.closedAt] != null) rejectConflict(Constants.Messages.EXPENSE_CLOSED)

                RequestValidation.requireValidAmount(request.amount)
                RequestValidation.requireValidExpense(request.description, request.category, request.receiptUrl)
                RequestValidation.requireValidSplits(request.amount, request.splits)
                val oldPayers = ExpenseDetails.readPayers(expenseRow[ExpensesTable.payers])
                // An app that does not know about several payers cannot take them away: they go on paying in the same proportion
                val newPayers = request.payers ?: if (request.paidById == null) ExpenseDetails.rescaled(oldPayers, request.amount) else emptyList()
                val newItems = request.items.orEmpty()
                val owedByIds = request.splits.map { it.owedById.toUuidOrReject() }
                RequestValidation.requireValidPayers(request.amount, payerId, newPayers)
                RequestValidation.requireValidItems(newItems, owedByIds)
                // Whoever already paid may have left since then
                val knownPayers = oldPayers.map { UUID.fromString(it.memberId) } + expenseRow[ExpensesTable.paidById]
                RequestValidation.ensureActiveMembers(targetGroupId, owedByIds + (newPayers.map { it.memberId.toUuidOrReject() } + payerId - knownPayers.toSet()))
                val date = request.createdAt?.let { RequestValidation.sensibleDate(it, now) } ?: expenseRow[ExpensesTable.createdAt]

                val changes = changesOf(expenseRow, request, payerId, oldPayers, newPayers, date)

                ExpensesTable.update({ ExpensesTable.id eq targetExpenseId }) {
                    it[paidById] = payerId
                    it[description] = request.description
                    it[amount] = request.amount
                    it[category] = request.category
                    it[receiptUrl] = request.receiptUrl
                    it[payers] = ExpenseDetails.writePayers(newPayers)
                    it[items] = ExpenseDetails.writeItems(newItems)
                    it[createdAt] = date
                    it[updatedAt] = now
                }

                ExpenseSplitsTable.update({ (ExpenseSplitsTable.expenseId eq targetExpenseId) and ExpenseSplitsTable.deletedAt.isNull() }) {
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
                    changesSummary = request.description,
                    changes = changes
                )
                SettledAccounts.close(targetGroupId, now)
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
                    paidById = payerId.toString(),
                    description = request.description,
                    amount = request.amount,
                    category = request.category,
                    receiptUrl = request.receiptUrl,
                    createdAt = date,
                    updatedAt = now,
                    payers = newPayers,
                    items = newItems,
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
            val row = ExpensesTable.selectAll().where { (ExpensesTable.id eq expenseId) and ExpensesTable.deletedAt.isNull() }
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
                // Locked: two people changing or deleting it at once would each work on what it was before the other
                lockGroupOf(targetExpenseId)
                val expenseRow = ExpensesTable.selectAll().where {
                    (ExpensesTable.id eq targetExpenseId) and ExpensesTable.deletedAt.isNull()
                }.forUpdate().singleOrNull()

                if (expenseRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.EXPENSE_NOT_FOUND_LOG.format(targetExpenseId))
                    return@dbQuery false
                }

                val now = nextMoment(expenseRow)

                val targetGroupId = expenseRow[ExpensesTable.groupId]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                // Already off the list: the same request again
                if (expenseRow[ExpensesTable.archivedAt] != null) return@dbQuery true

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
                        ExpenseSplitsTable.update({ (ExpenseSplitsTable.expenseId eq targetExpenseId) and ExpenseSplitsTable.deletedAt.isNull() }) {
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

                    SettledAccounts.close(targetGroupId, now)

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

    private fun ResultRow.toDto(splits: List<ExpenseSplitDto>) = ExpenseDto(
        id = this[ExpensesTable.id].toString(),
        groupId = this[ExpensesTable.groupId].toString(),
        paidById = this[ExpensesTable.paidById].toString(),
        description = this[ExpensesTable.description],
        amount = this[ExpensesTable.amount],
        category = this[ExpensesTable.category],
        receiptUrl = this[ExpensesTable.receiptUrl],
        createdAt = this[ExpensesTable.createdAt],
        updatedAt = this[ExpensesTable.updatedAt],
        deletedAt = this[ExpensesTable.deletedAt],
        archivedAt = this[ExpensesTable.archivedAt],
        closedAt = this[ExpensesTable.closedAt],
        payers = ExpenseDetails.readPayers(this[ExpensesTable.payers]),
        items = ExpenseDetails.readItems(this[ExpensesTable.items]),
        splits = splits
    )

    /** The last ones deleted or taken off the list for being paid, so they can be brought back. */
    suspend fun deletedOf(userId: UUID, groupId: UUID): List<ExpenseDto> = dbQuery {
        SecurityUtils.ensureUserIsGroupMember(userId, groupId, tag)
        ExpensesTable.selectAll().where { (ExpensesTable.groupId eq groupId) and (ExpensesTable.deletedAt.isNotNull() or ExpensesTable.archivedAt.isNotNull()) }
            .orderBy(ExpensesTable.updatedAt to SortOrder.DESC, ExpensesTable.id to SortOrder.ASC)
            .limit(DELETED_SHOWN)
            .toList()
            .let { rows ->
                val shares = lastSharesOf(rows)
                rows.filter { hasItsShares(it, shares[it[ExpensesTable.id]].orEmpty()) }.map { row ->
                    row.toDto(shares[row[ExpensesTable.id]].orEmpty().map { it.toSplitDto() })
                }
            }
    }

    // Those it had when it was deleted: the ones of before each edit are deleted too, earlier. MUST be called inside a dbQuery block
    private fun lastSharesOf(rows: List<ResultRow>): Map<UUID, List<ResultRow>> {
        val deletedAt = rows.associate { it[ExpensesTable.id] to it[ExpensesTable.deletedAt] }
        return ExpenseSplitsTable.selectAll().where { ExpenseSplitsTable.expenseId inList deletedAt.keys }
            .filter { it[ExpenseSplitsTable.deletedAt] == deletedAt[it[ExpenseSplitsTable.expenseId]] }
            .groupBy { it[ExpenseSplitsTable.expenseId] }
    }

    // Before this version deleting put the same date on the shares of every edit: which were the last ones is not known any more
    private fun hasItsShares(row: ResultRow, shares: List<ResultRow>): Boolean =
        shares.sumOf { BalanceCalculator.toCents(it[ExpenseSplitsTable.amount]) } == BalanceCalculator.toCents(row[ExpensesTable.amount])

    private fun ResultRow.toSplitDto() = ExpenseSplitDto(
        id = this[ExpenseSplitsTable.id].toString(),
        expenseId = this[ExpenseSplitsTable.expenseId].toString(),
        owedById = this[ExpenseSplitsTable.owedById].toString(),
        amount = this[ExpenseSplitsTable.amount],
        percentage = this[ExpenseSplitsTable.percentage],
        updatedAt = this[ExpenseSplitsTable.updatedAt],
        deletedAt = this[ExpenseSplitsTable.deletedAt]
    )

    // Always after the last change, even in the same millisecond: the shares of each version are told apart by when they were deleted
    private fun nextMoment(expense: ResultRow): Long = maxOf(System.currentTimeMillis(), expense[ExpensesTable.updatedAt] + 1)

    /** Back in the list and in the balances, as it was. Asking for one that is already there does nothing. */
    suspend fun restore(userId: UUID, expenseId: UUID) = dbQuery {
        lockGroupOf(expenseId)
        val row = ExpensesTable.selectAll().where { ExpensesTable.id eq expenseId }.forUpdate().singleOrNull() ?: rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)
        val groupId = row[ExpensesTable.groupId]
        SecurityUtils.ensureUserIsGroupMember(userId, groupId, tag)
        val deletedAt = row[ExpensesTable.deletedAt]
        if (deletedAt == null && row[ExpensesTable.archivedAt] == null) return@dbQuery
        val now = nextMoment(row)
        if (deletedAt != null) {
            val shares = lastSharesOf(listOf(row))[expenseId].orEmpty()
            if (!hasItsShares(row, shares)) rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)
            // It would leave a debt with somebody who is not in the group any more
            val payers = ExpenseDetails.readPayers(row[ExpensesTable.payers]).map { UUID.fromString(it.memberId) } + row[ExpensesTable.paidById]
            RequestValidation.ensureActiveMembers(groupId, payers + shares.map { it[ExpenseSplitsTable.owedById] })
            ExpenseSplitsTable.update({ ExpenseSplitsTable.id inList shares.map { it[ExpenseSplitsTable.id] } }) {
                it[ExpenseSplitsTable.deletedAt] = null
                it[updatedAt] = now
            }
        }
        ExpensesTable.update({ ExpensesTable.id eq expenseId }) {
            it[ExpensesTable.deletedAt] = null
            it[archivedAt] = null
            it[updatedAt] = now
        }
        AuditUtils.logAction(
            groupId = groupId, userId = userId, entityType = Constants.Audit.ENTITY_EXPENSE, entityId = expenseId,
            action = Constants.Audit.ACTION_RESTORE, timestamp = now, changesSummary = row[ExpensesTable.description]
        )
        SettledAccounts.close(groupId, now)
    }

    // What an edit does, to be told in the activity. MUST be called inside a dbQuery block, before the edit
    private fun changesOf(
        before: ResultRow, request: UpdateExpenseRequest, payerId: UUID, oldPayers: List<PayerShare>, newPayers: List<PayerShare>, date: Long
    ): List<ChangeDto> {
        val id = before[ExpensesTable.id]
        fun paid(mainPayer: UUID, amount: Double, payers: List<PayerShare>): Map<UUID, Long> =
            if (payers.isEmpty()) mapOf(mainPayer to BalanceCalculator.toCents(amount))
            else payers.associate { UUID.fromString(it.memberId) to BalanceCalculator.toCents(it.amount) }
        val oldPaid = paid(before[ExpensesTable.paidById], before[ExpensesTable.amount], oldPayers)
        val newPaid = paid(payerId, request.amount, newPayers)
        val isAmountSame = BalanceCalculator.toCents(before[ExpensesTable.amount]) == BalanceCalculator.toCents(request.amount)
        val hasOtherPayers = oldPaid.keys != newPaid.keys || (isAmountSame && oldPaid != newPaid)
        val names = if (!hasOtherPayers) emptyMap() else GroupMembersTable.select(GroupMembersTable.id, GroupMembersTable.name)
            .where { GroupMembersTable.id inList (oldPaid.keys + newPaid.keys) }.associate { it[GroupMembersTable.id] to it[GroupMembersTable.name] }
        fun namesOf(paid: Map<UUID, Long>) = paid.keys.joinToString(", ") { names[it].orEmpty() }
        val oldShares = ExpenseSplitsTable.selectAll().where { (ExpenseSplitsTable.expenseId eq id) and ExpenseSplitsTable.deletedAt.isNull() }
            .associate { it[ExpenseSplitsTable.owedById] to BalanceCalculator.toCents(it[ExpenseSplitsTable.amount]) }
        val newShares = request.splits.associate { UUID.fromString(it.owedById) to BalanceCalculator.toCents(it.amount) }
        // With another amount the shares always change: it is only worth saying when it is among other people
        val hasOtherShares = oldShares.keys != newShares.keys || (isAmountSame && oldShares != newShares)
        return listOfNotNull(
            ChangeDto("description", before[ExpensesTable.description], request.description).takeIf { it.before != it.after },
            ChangeDto("amount", before[ExpensesTable.amount].toString(), request.amount.toString()).takeIf { !isAmountSame },
            ChangeDto("payer", namesOf(oldPaid), namesOf(newPaid)).takeIf { hasOtherPayers },
            ChangeDto("date", before[ExpensesTable.createdAt].toString(), date.toString()).takeIf { it.before != it.after },
            ChangeDto("category", before[ExpensesTable.category], request.category).takeIf { it.before != it.after },
            ChangeDto("shares").takeIf { hasOtherShares }
        )
    }

    // MUST be called inside a dbQuery block
    private fun lockGroupOf(expenseId: UUID) {
        ExpensesTable.select(ExpensesTable.groupId).where { ExpensesTable.id eq expenseId }.singleOrNull()?.let { SettledAccounts.lock(it[ExpensesTable.groupId]) }
    }

    // What was closed is paid, and its payments say nothing about the rest. MUST be called inside a dbQuery block
    private fun settlementStatusOf(groupId: UUID, expenseId: UUID): ExpenseSettlement.Status {
        val expenses = GroupLedger.expensesOf(groupId)
        if (expenses.any { it.id == expenseId && it.closedAt != null }) return ExpenseSettlement.Status.SETTLED
        return ExpenseSettlement.statusOf(
            expenseId,
            expenses.filter { it.closedAt == null }.map { ExpenseSettlement.Debt(it.id, it.createdAt, it.entry) },
            GroupLedger.paymentsOf(groupId).filter { it.closedAt == null }.map { ExpenseSettlement.Payment(it.fromId, it.toId, it.cents, it.createdAt) }
        )
    }

    private fun insertSplitsAndGetDtos(
        expenseId: UUID,
        splitRequests: List<CreateExpenseSplitRequest>,
        now: Long
    ): List<ExpenseSplitDto> {
        // An edit whose answer was lost arrives again with the same shares: they are brought back instead of repeated,
        // or it would fail for ever and hold up everything the device has to send
        val existing = ExpenseSplitsTable.select(ExpenseSplitsTable.id, ExpenseSplitsTable.expenseId)
            .where { ExpenseSplitsTable.id inList splitRequests.map { it.id.toUuidOrReject() } }
            .associate { it[ExpenseSplitsTable.id] to it[ExpenseSplitsTable.expenseId] }
        if (existing.values.any { it != expenseId }) throw DuplicateEntityException(DuplicateErrorCode.SPLIT_ID_ALREADY_EXISTS)

        val (known, new) = splitRequests.partition { UUID.fromString(it.id) in existing }
        known.forEach { share ->
            ExpenseSplitsTable.update({ ExpenseSplitsTable.id eq UUID.fromString(share.id) }) {
                it[owedById] = share.owedById.toUuidOrReject()
                it[amount] = share.amount
                it[percentage] = share.percentage
                it[updatedAt] = now
                it[deletedAt] = null
            }
        }
        ExpenseSplitsTable.batchInsert(new, shouldReturnGeneratedValues = false) { share ->
            this[ExpenseSplitsTable.id] = UUID.fromString(share.id)
            this[ExpenseSplitsTable.expenseId] = expenseId
            this[ExpenseSplitsTable.owedById] = share.owedById.toUuidOrReject()
            this[ExpenseSplitsTable.amount] = share.amount
            this[ExpenseSplitsTable.percentage] = share.percentage
            this[ExpenseSplitsTable.updatedAt] = now
        }
        return splitRequests.map {
            ExpenseSplitDto(
                id = it.id, expenseId = expenseId.toString(), owedById = it.owedById, amount = it.amount, percentage = it.percentage, updatedAt = now
            )
        }
    }
}

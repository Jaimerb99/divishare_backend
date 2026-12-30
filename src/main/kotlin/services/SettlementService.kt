package com.jrb.services

import com.jrb.utils.rethrowIfExpected
import com.jrb.utils.rejectNotFound
import com.jrb.utils.rejectBadRequest
import com.jrb.utils.RequestValidation.toUuidOrReject
import com.jrb.utils.RequestValidation
import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.SettlementsTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.CreateSettlementRequest
import com.jrb.models.PaginatedResponse
import com.jrb.models.SettlementDto
import com.jrb.models.UpdateSettlementRequest
import com.jrb.notifications.Notices
import com.jrb.utils.AppLogger
import com.jrb.utils.AuditUtils
import com.jrb.utils.Constants
import com.jrb.utils.DuplicateErrorCode
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.SecurityUtils
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

class SettlementService {

    private val tag = Constants.Logging.SETTLEMENT_SERVICE_TAG

    // A payment is registered by the person who pays or the person who receives it; waiving the debt is up to the
    // receiver only. When the person involved has no account, the creator of the group acts for them.
    // Says whether the receiver has to confirm it, when it is somebody else who registers it and they want to check them.
    private fun ensureCanRegister(callerId: UUID, groupId: UUID, payerId: UUID, receiverId: UUID, method: String): Boolean {
        val members = GroupMembersTable.selectAll().where {
            (GroupMembersTable.groupId eq groupId) and (GroupMembersTable.id inList listOf(payerId, receiverId))
        }.associateBy { it[GroupMembersTable.id] }
        val callerIsGroupCreator = GroupsTable.selectAll().where {
            (GroupsTable.id eq groupId) and (GroupsTable.createdById eq callerId)
        }.count() > 0

        fun actsFor(memberId: UUID): Boolean {
            val memberUser = members[memberId]?.get(GroupMembersTable.userId)
            return memberUser == callerId || (memberUser == null && callerIsGroupCreator)
        }

        val allowed = if (method == Constants.Settlements.METHOD_WAIVED) actsFor(receiverId)
        else actsFor(payerId) || actsFor(receiverId)
        if (!allowed) throw SecurityException(Constants.Messages.UNAUTHORIZED_ACCESS)
        return !actsFor(receiverId) && members[receiverId]?.get(GroupMembersTable.reviewsPayments) == true
    }

    // The payment, once nobody else is changing the accounts of its group. MUST be called inside a dbQuery block
    private fun lockedSettlement(id: UUID): ResultRow? {
        fun row() = SettlementsTable.selectAll().where { (SettlementsTable.id eq id) and SettlementsTable.deletedAt.isNull() }.singleOrNull()
        SettledAccounts.lock((row() ?: return null)[SettlementsTable.groupId])
        return row()
    }

    private fun ResultRow.toDto() = SettlementDto(
        id = this[SettlementsTable.id].toString(),
        groupId = this[SettlementsTable.groupId].toString(),
        payerId = this[SettlementsTable.payerId].toString(),
        receiverId = this[SettlementsTable.receiverId].toString(),
        amount = this[SettlementsTable.amount],
        method = this[SettlementsTable.method],
        createdAt = this[SettlementsTable.createdAt],
        updatedAt = this[SettlementsTable.updatedAt],
        deletedAt = this[SettlementsTable.deletedAt],
        isPending = this[SettlementsTable.isPending],
        closedAt = this[SettlementsTable.closedAt]
    )

    private fun dtoOf(id: UUID) = SettlementsTable.selectAll().where { SettlementsTable.id eq id }.single().toDto()

    suspend fun createSettlement(authenticatedUserId: UUID, request: CreateSettlementRequest): SettlementDto? {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()
                val newSettlementId = request.id.toUuidOrReject()
                val targetGroupId = request.groupId.toUuidOrReject()
                val payerId = request.payerId.toUuidOrReject()
                val receiverId = request.receiverId.toUuidOrReject()

                // Authorization first, before any lookup that could reveal whether an id already exists
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                RequestValidation.requireValidAmount(request.amount)
                RequestValidation.requireValidName(request.method, Constants.Validation.SETTLEMENT_METHOD_MAX_LENGTH, Constants.Messages.INVALID_REQUEST_BODY)
                if (payerId == receiverId) rejectBadRequest(Constants.Messages.SETTLEMENT_SAME_PARTIES)
                RequestValidation.ensureActiveMembers(targetGroupId, listOf(payerId, receiverId))
                val mustConfirm = ensureCanRegister(authenticatedUserId, targetGroupId, payerId, receiverId, request.method)

                // Verify if settlement ID already exists
                val exists = SettlementsTable.selectAll().where { SettlementsTable.id eq newSettlementId }.count() > 0
                if (exists) {
                    throw DuplicateEntityException(DuplicateErrorCode.SETTLEMENT_ID_ALREADY_EXISTS)
                }

                SettledAccounts.lock(targetGroupId)
                SettlementsTable.insert {
                    it[id] = newSettlementId
                    it[groupId] = targetGroupId
                    it[this.payerId] = payerId
                    it[this.receiverId] = receiverId
                    it[amount] = request.amount
                    it[method] = request.method
                    it[isPending] = mustConfirm
                    it[createdAt] = RequestValidation.sensibleDate(request.createdAt, now)
                    it[updatedAt] = now
                }

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_SETTLEMENT,
                    entityId = newSettlementId,
                    action = Constants.Audit.ACTION_CREATE,
                    timestamp = now
                )
                Notices.settlement(newSettlementId, targetGroupId, authenticatedUserId, payerId, receiverId, request.amount, request.method, mustConfirm)
                SettledAccounts.close(targetGroupId, now)

                AppLogger.info(tag, Constants.Logging.LogMessages.SETTLEMENT_CREATE_SUCCESS.format(request.id))

                dtoOf(newSettlementId)
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.SETTLEMENT_CREATE_ERROR.format(request.id), e)
            null
        }
    }

    suspend fun getSettlementsForGroup(
        authenticatedUserId: UUID,
        targetGroupId: UUID,
        page: Int,
        limit: Int
    ): PaginatedResponse<SettlementDto>? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                val offset = ((page - 1) * limit).toLong()

                val settlementsRows = SettlementsTable.selectAll().where {
                    (SettlementsTable.groupId eq targetGroupId) and SettlementsTable.deletedAt.isNull()
                }
                    .orderBy(SettlementsTable.createdAt to SortOrder.DESC, SettlementsTable.id to SortOrder.ASC)
                    .limit(limit).offset(offset)
                    .toList()

                val (totalItems, totalPages) = pagesOf(page, limit, settlementsRows.size) {
                    SettlementsTable.selectAll().where { (SettlementsTable.groupId eq targetGroupId) and SettlementsTable.deletedAt.isNull() }.count()
                }

                val items = settlementsRows.map { it.toDto() }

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
            AppLogger.error(tag, Constants.Logging.LogMessages.SETTLEMENT_FETCH_ERROR.format(targetGroupId), e)
            null
        }
    }

    suspend fun updateSettlement(
        authenticatedUserId: UUID,
        targetSettlementId: UUID,
        request: UpdateSettlementRequest
    ): SettlementDto? {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()

                val settlementRow = lockedSettlement(targetSettlementId)

                if (settlementRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.SETTLEMENT_NOT_FOUND_LOG.format(targetSettlementId))
                    rejectNotFound(Constants.Messages.SETTLEMENT_NOT_FOUND)
                }

                val targetGroupId = settlementRow[SettlementsTable.groupId]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                RequestValidation.requireValidAmount(request.amount)
                RequestValidation.requireValidName(request.method, Constants.Validation.SETTLEMENT_METHOD_MAX_LENGTH, Constants.Messages.INVALID_REQUEST_BODY)
                // The same people who could register it: nobody else changes what two people have settled
                val mustConfirm = ensureCanRegister(
                    authenticatedUserId, targetGroupId,
                    settlementRow[SettlementsTable.payerId], settlementRow[SettlementsTable.receiverId], request.method
                )
                settlementRow[SettlementsTable.closedAt]?.let { SettledAccounts.reopen(targetGroupId, it, now) }

                SettlementsTable.update({ SettlementsTable.id eq targetSettlementId }) {
                    it[amount] = request.amount
                    it[method] = request.method
                    it[isPending] = mustConfirm
                    it[updatedAt] = now
                }

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_SETTLEMENT,
                    entityId = targetSettlementId,
                    action = Constants.Audit.ACTION_UPDATE,
                    timestamp = now
                )

                SettledAccounts.close(targetGroupId, now)
                AppLogger.info(tag, Constants.Logging.LogMessages.SETTLEMENT_UPDATE_SUCCESS.format(targetSettlementId))

                dtoOf(targetSettlementId)
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.SETTLEMENT_UPDATE_ERROR.format(targetSettlementId), e)
            null
        }
    }

    /** Whoever is paid says that the money has arrived. Saying it twice does nothing; saying that it has not is deleting it. */
    suspend fun confirmSettlement(userId: UUID, settlementId: UUID) = dbQuery {
        val row = lockedSettlement(settlementId) ?: rejectNotFound(Constants.Messages.SETTLEMENT_NOT_FOUND)
        val groupId = row[SettlementsTable.groupId]
        val receiverId = row[SettlementsTable.receiverId]
        SecurityUtils.ensureUserIsGroupMember(userId, groupId, tag)
        // Only who could forgive the debt
        ensureCanRegister(userId, groupId, row[SettlementsTable.payerId], receiverId, Constants.Settlements.METHOD_WAIVED)
        if (!row[SettlementsTable.isPending]) return@dbQuery
        val now = System.currentTimeMillis()
        SettlementsTable.update({ SettlementsTable.id eq settlementId }) {
            it[isPending] = false
            it[updatedAt] = now
        }
        AuditUtils.logAction(groupId, userId, Constants.Audit.ENTITY_SETTLEMENT, settlementId, Constants.Audit.ACTION_CONFIRM, now)
        Notices.answered(groupId, userId, row[SettlementsTable.payerId], receiverId, row[SettlementsTable.amount], isConfirmed = true)
        SettledAccounts.close(groupId, now)
    }

    suspend fun deleteSettlement(authenticatedUserId: UUID, targetSettlementId: UUID): Boolean {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()

                val settlementRow = lockedSettlement(targetSettlementId)

                if (settlementRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.SETTLEMENT_NOT_FOUND_LOG.format(targetSettlementId))
                    return@dbQuery false
                }

                val targetGroupId = settlementRow[SettlementsTable.groupId]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
                // The same people who could register it
                ensureCanRegister(
                    authenticatedUserId, targetGroupId,
                    settlementRow[SettlementsTable.payerId], settlementRow[SettlementsTable.receiverId], settlementRow[SettlementsTable.method]
                )

                val updatedRows = SettlementsTable.update({ SettlementsTable.id eq targetSettlementId }) {
                    it[deletedAt] = now
                    it[updatedAt] = now
                }

                if (updatedRows > 0) {
                    settlementRow[SettlementsTable.closedAt]?.let { SettledAccounts.reopen(targetGroupId, it, now) }
                    SettledAccounts.close(targetGroupId, now)
                    if (settlementRow[SettlementsTable.isPending]) {
                        Notices.answered(targetGroupId, authenticatedUserId, settlementRow[SettlementsTable.payerId], settlementRow[SettlementsTable.receiverId], settlementRow[SettlementsTable.amount], isConfirmed = false)
                    }
                    AuditUtils.logAction(
                        groupId = targetGroupId,
                        userId = authenticatedUserId,
                        entityType = Constants.Audit.ENTITY_SETTLEMENT,
                        entityId = targetSettlementId,
                        action = Constants.Audit.ACTION_DELETE,
                        timestamp = now
                    )

                    AppLogger.info(tag, Constants.Logging.LogMessages.SETTLEMENT_DELETE_SUCCESS.format(targetSettlementId))
                    true
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.SETTLEMENT_DELETE_ERROR.format(targetSettlementId), e)
            false
        }
    }
}
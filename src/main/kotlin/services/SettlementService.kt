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
import com.jrb.utils.AppLogger
import com.jrb.utils.AuditUtils
import com.jrb.utils.Constants
import com.jrb.utils.DuplicateErrorCode
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.SecurityUtils
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.update
import java.util.UUID
import kotlin.math.ceil

class SettlementService {

    private val tag = Constants.Logging.SETTLEMENT_SERVICE_TAG

    // A payment is registered by the person who pays or the person who receives it; waiving the debt is up to the
    // receiver only. When the person involved has no account, the creator of the group acts for them.
    private fun ensureCanRegister(callerId: UUID, groupId: UUID, payerId: UUID, receiverId: UUID, method: String) {
        val members = GroupMembersTable.select {
            (GroupMembersTable.groupId eq groupId) and (GroupMembersTable.id inList listOf(payerId, receiverId))
        }.associateBy { it[GroupMembersTable.id] }
        val callerIsGroupCreator = GroupsTable.select {
            (GroupsTable.id eq groupId) and (GroupsTable.createdById eq callerId)
        }.count() > 0

        fun actsFor(memberId: UUID): Boolean {
            val memberUser = members[memberId]?.get(GroupMembersTable.userId)
            return memberUser == callerId || (memberUser == null && callerIsGroupCreator)
        }

        val allowed = if (method == Constants.Settlements.METHOD_WAIVED) actsFor(receiverId)
        else actsFor(payerId) || actsFor(receiverId)
        if (!allowed) throw SecurityException(Constants.Messages.UNAUTHORIZED_ACCESS)
    }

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
                ensureCanRegister(authenticatedUserId, targetGroupId, payerId, receiverId, request.method)

                // Verify if settlement ID already exists
                val exists = SettlementsTable.select { SettlementsTable.id eq newSettlementId }.count() > 0
                if (exists) {
                    throw DuplicateEntityException(DuplicateErrorCode.SETTLEMENT_ID_ALREADY_EXISTS)
                }

                SettlementsTable.insert {
                    it[id] = newSettlementId
                    it[groupId] = targetGroupId
                    it[this.payerId] = payerId
                    it[this.receiverId] = receiverId
                    it[amount] = request.amount
                    it[method] = request.method
                    it[createdAt] = request.createdAt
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

                AppLogger.info(tag, Constants.Logging.LogMessages.SETTLEMENT_CREATE_SUCCESS.format(request.id))

                SettlementDto(
                    id = request.id,
                    groupId = request.groupId,
                    payerId = request.payerId,
                    receiverId = request.receiverId,
                    amount = request.amount,
                    method = request.method,
                    createdAt = request.createdAt,
                    updatedAt = now,
                    deletedAt = null
                )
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

                val totalItems = SettlementsTable.select {
                    (SettlementsTable.groupId eq targetGroupId) and SettlementsTable.deletedAt.isNull()
                }.count()

                val totalPages = ceil(totalItems.toDouble() / limit).toInt()

                if (totalItems == 0L) {
                    return@dbQuery PaginatedResponse(emptyList(), page, limit, 0, 0, false)
                }

                val settlementsRows = SettlementsTable.select {
                    (SettlementsTable.groupId eq targetGroupId) and SettlementsTable.deletedAt.isNull()
                }
                    .orderBy(SettlementsTable.createdAt to SortOrder.DESC)
                    .limit(n = limit, offset = offset)

                val items = settlementsRows.map { row ->
                    SettlementDto(
                        id = row[SettlementsTable.id].toString(),
                        groupId = targetGroupId.toString(),
                        payerId = row[SettlementsTable.payerId].toString(),
                        receiverId = row[SettlementsTable.receiverId].toString(),
                        amount = row[SettlementsTable.amount],
                        method = row[SettlementsTable.method],
                        createdAt = row[SettlementsTable.createdAt],
                        updatedAt = row[SettlementsTable.updatedAt],
                        deletedAt = row[SettlementsTable.deletedAt]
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

                val settlementRow = SettlementsTable.select {
                    (SettlementsTable.id eq targetSettlementId) and SettlementsTable.deletedAt.isNull()
                }.singleOrNull()

                if (settlementRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.SETTLEMENT_NOT_FOUND_LOG.format(targetSettlementId))
                    rejectNotFound(Constants.Messages.SETTLEMENT_NOT_FOUND)
                }

                val targetGroupId = settlementRow[SettlementsTable.groupId]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                RequestValidation.requireValidAmount(request.amount)
                RequestValidation.requireValidName(request.method, Constants.Validation.SETTLEMENT_METHOD_MAX_LENGTH, Constants.Messages.INVALID_REQUEST_BODY)

                SettlementsTable.update({ SettlementsTable.id eq targetSettlementId }) {
                    it[amount] = request.amount
                    it[method] = request.method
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

                AppLogger.info(tag, Constants.Logging.LogMessages.SETTLEMENT_UPDATE_SUCCESS.format(targetSettlementId))

                SettlementDto(
                    id = targetSettlementId.toString(),
                    groupId = targetGroupId.toString(),
                    payerId = settlementRow[SettlementsTable.payerId].toString(),
                    receiverId = settlementRow[SettlementsTable.receiverId].toString(),
                    amount = request.amount,
                    method = request.method,
                    createdAt = settlementRow[SettlementsTable.createdAt],
                    updatedAt = now,
                    deletedAt = null
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.SETTLEMENT_UPDATE_ERROR.format(targetSettlementId), e)
            null
        }
    }

    suspend fun deleteSettlement(authenticatedUserId: UUID, targetSettlementId: UUID): Boolean {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()

                val settlementRow = SettlementsTable.select {
                    (SettlementsTable.id eq targetSettlementId) and SettlementsTable.deletedAt.isNull()
                }.singleOrNull()

                if (settlementRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.SETTLEMENT_NOT_FOUND_LOG.format(targetSettlementId))
                    return@dbQuery false
                }

                val targetGroupId = settlementRow[SettlementsTable.groupId]

                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                val updatedRows = SettlementsTable.update({ SettlementsTable.id eq targetSettlementId }) {
                    it[deletedAt] = now
                    it[updatedAt] = now
                }

                if (updatedRows > 0) {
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
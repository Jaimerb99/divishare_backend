package com.jrb.services

import com.jrb.utils.AuditUtils
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import com.jrb.db.ActivityLogsTable
import com.jrb.db.SettlementsTable
import com.jrb.db.UsersTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.ActivityLogDto
import com.jrb.models.ActivityPaymentDto
import com.jrb.models.PaginatedResponse
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import com.jrb.utils.SecurityUtils
import com.jrb.utils.rethrowIfExpected
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID

class ActivityLogService {

    private val tag = Constants.Logging.ACTIVITY_LOG_SERVICE_TAG

    suspend fun getActivityLogsForGroup(
        authenticatedUserId: UUID,
        targetGroupId: UUID,
        page: Int,
        limit: Int,
        // Only what has happened to one expense, payment or member
        entityId: UUID? = null
    ): PaginatedResponse<ActivityLogDto>? {
        return try {
            dbQuery {
                // 1. Security Check extracted to a single reusable line
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                // 2. Calculate pagination metrics
                val offset = ((page - 1) * limit).toLong()

                val ofGroup = ActivityLogsTable.groupId eq targetGroupId
                val asked = if (entityId == null) ofGroup else ofGroup and (ActivityLogsTable.entityId eq entityId)

                // 3. Fetch ONLY the requested page of logs
                val logsRows = ActivityLogsTable
                    .selectAll().where { asked }
                    .orderBy(ActivityLogsTable.createdAt to SortOrder.DESC)
                    .limit(limit).offset(offset) // <-- SQL LIMIT and OFFSET applied here

                // 4. Map to DTOs
                val rows = logsRows.toList()
                val (totalItems, totalPages) = pagesOf(page, limit, rows.size) { ActivityLogsTable.selectAll().where { asked }.count() }
                val actorNames = UsersTable
                    .select(UsersTable.id, UsersTable.name)
                    .where { UsersTable.id inList rows.map { it[ActivityLogsTable.userId] }.distinct() }
                    .associate { it[UsersTable.id] to it[UsersTable.name] }
                // Read from the payment itself, which is kept when it is undone: the lines written before this existed say it too
                val payments = rows.filter { it[ActivityLogsTable.entityType] == Constants.Audit.ENTITY_SETTLEMENT }
                    .map { it[ActivityLogsTable.entityId] }.distinct().ifEmpty { null }
                    ?.let { ids -> SettlementsTable.selectAll().where { SettlementsTable.id inList ids }.associate { it[SettlementsTable.id] to it.toPaymentDto() } }
                    .orEmpty()
                val items = rows.map { row ->
                    ActivityLogDto(
                        id = row[ActivityLogsTable.id].toString(),
                        groupId = targetGroupId.toString(),
                        userId = row[ActivityLogsTable.userId].toString(),
                        actorName = actorNames[row[ActivityLogsTable.userId]],
                        entityType = row[ActivityLogsTable.entityType],
                        entityId = row[ActivityLogsTable.entityId].toString(),
                        action = row[ActivityLogsTable.action],
                        changesSummary = row[ActivityLogsTable.changesSummary],
                        createdAt = row[ActivityLogsTable.createdAt],
                        changes = AuditUtils.readChanges(row[ActivityLogsTable.changes]),
                        payment = payments[row[ActivityLogsTable.entityId]]
                    )
                }

                // 5. Return the wrapped response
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
            AppLogger.error(tag, Constants.Logging.LogMessages.ACTIVITY_LOG_FETCH_ERROR.format(targetGroupId), e)
            null
        }
    }

    private fun ResultRow.toPaymentDto() = ActivityPaymentDto(
        payerId = this[SettlementsTable.payerId].toString(),
        receiverId = this[SettlementsTable.receiverId].toString(),
        amount = this[SettlementsTable.amount],
        method = this[SettlementsTable.method]
    )
}

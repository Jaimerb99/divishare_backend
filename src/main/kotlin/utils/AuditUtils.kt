package com.jrb.utils

import com.jrb.db.ActivityLogsTable
import com.jrb.models.ChangeDto
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.insert
import java.util.UUID

object AuditUtils {
    private val json = Json { ignoreUnknownKeys = true }
    private val changeList = ListSerializer(ChangeDto.serializer())

    fun readChanges(text: String?): List<ChangeDto> = text?.let { json.decodeFromString(changeList, it) }.orEmpty()

    /**
     * Centralized helper to insert audit logs.
     * MUST be called inside a DatabaseFactory.dbQuery { ... } transaction block.
     */
    fun logAction(
        groupId: UUID,
        userId: UUID,
        entityType: String,
        entityId: UUID,
        action: String,
        timestamp: Long,
        changesSummary: String? = null,
        changes: List<ChangeDto> = emptyList()
    ) {
        ActivityLogsTable.insert {
            it[this.groupId] = groupId
            it[this.userId] = userId
            it[this.entityType] = entityType
            it[this.entityId] = entityId
            it[this.action] = action
            it[this.changesSummary] = changesSummary
            it[this.changes] = changes.ifEmpty { null }?.let { list -> json.encodeToString(changeList, list) }
            it[this.createdAt] = timestamp
        }
        LiveUpdates.groupChanged(groupId)
    }
}
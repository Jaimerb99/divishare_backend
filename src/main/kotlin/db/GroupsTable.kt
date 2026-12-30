package com.jrb.db

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

const val DEFAULT_GROUP_ICON = "general"
const val GROUP_ICON_MAX_LENGTH = 32

object GroupsTable : Table("groups") {
    val id = javaUUID("id").autoGenerate()
    val name = varchar("name", 128)
    val currency = varchar("currency", 3)
    val icon = varchar("icon", GROUP_ICON_MAX_LENGTH).default(DEFAULT_GROUP_ICON)
    val createdById = reference("created_by_id", UsersTable.id)

    // Sync & Audit metadata
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val deletedAt = long("deleted_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
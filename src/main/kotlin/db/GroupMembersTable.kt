package com.jrb.db

import org.jetbrains.exposed.sql.Table

object GroupMembersTable : Table("group_members") {
    val id = uuid("id").autoGenerate()
    val groupId = reference("group_id", GroupsTable.id)

    // Nullable to support "ghost users" (unregistered participants)
    val userId = reference("user_id", UsersTable.id).nullable()

    // Display name (e.g., "Carlos"). Useful for ghost users or overriding real names locally
    val name = varchar("name", 128)

    // True once the account of this member was anonymized; clients show a localized "former member" label
    val accountDeleted = bool("account_deleted").default(false)

    // When the person left the group on their own; the member stays as a ghost with the same name and records
    val leftAt = long("left_at").nullable()

    // Sync metadata
    val updatedAt = long("updated_at")
    val deletedAt = long("deleted_at").nullable()

    override val primaryKey = PrimaryKey(id, name = "pk_group_members_id")

    init {
        uniqueIndex("uq_group_user", groupId, userId)
    }
}
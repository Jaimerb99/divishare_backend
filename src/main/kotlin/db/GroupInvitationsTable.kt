package com.jrb.db

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

// A group has at most one live invitation: creating a new one replaces the previous
object GroupInvitationsTable : Table("group_invitations") {
    val id = javaUUID("id").autoGenerate()
    val groupId = reference("group_id", GroupsTable.id, onDelete = ReferenceOption.CASCADE)
    val code = varchar("code", 16).uniqueIndex()
    val createdById = reference("created_by_id", UsersTable.id)
    val expiresAt = long("expires_at")
    val uses = integer("uses").default(0)
    val maxUses = integer("max_uses")

    override val primaryKey = PrimaryKey(id)
}

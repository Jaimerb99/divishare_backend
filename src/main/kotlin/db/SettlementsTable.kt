package com.jrb.db

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

object SettlementsTable : Table("settlements") {
    val id = javaUUID("id").autoGenerate()

    // Relationships
    val groupId = reference("group_id", GroupsTable.id)
    val payerId = reference("payer_id", GroupMembersTable.id)     // The person paying the debt
    val receiverId = reference("receiver_id", GroupMembersTable.id) // The person receiving the money

    val amount = double("amount")

    // "PAID" or "WAIVED" (the receiver forgives the debt, as when covering a guest)
    val method = varchar("method", 50)

    // Whoever is paid wants to check it first: until they confirm it, it does not count
    val isPending = bool("is_pending").default(false)

    // The day everything it went with was paid in full
    val closedAt = long("closed_at").nullable()

    // Sync metadata
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val deletedAt = long("deleted_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
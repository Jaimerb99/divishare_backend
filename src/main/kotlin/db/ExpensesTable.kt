package com.jrb.db

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

object ExpensesTable : Table("expenses") {
    val id = javaUUID("id").autoGenerate()

    // Relationships
    val groupId = reference("group_id", GroupsTable.id, onDelete = ReferenceOption.CASCADE)
    val paidById = reference("paid_by_id", GroupMembersTable.id, onDelete = ReferenceOption.RESTRICT)

    // Expense details
    val description = varchar("description", 255)
    val amount = double("amount")
    val category = varchar("category", 50)
    val receiptUrl = varchar("receipt_url", 512).nullable()

    // When several paid it: who and how much, as JSON (PayerShare). Null when it was only [paidById]
    val payers = text("payers").nullable()
    // The products of the ticket, as JSON (ExpenseItem)
    val items = text("items").nullable()

    // Sync metadata
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val deletedAt = long("deleted_at").nullable()

    // A paid-off expense that was taken off the list: it still counts in the balances
    val archivedAt = long("archived_at").nullable()

    // The day everything it went with was paid in full. Null while something of it is still open
    val closedAt = long("closed_at").nullable()

    override val primaryKey = PrimaryKey(id)

}
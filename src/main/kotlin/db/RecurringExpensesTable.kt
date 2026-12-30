package com.jrb.db

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

/** An expense that is added again by itself: rent, electricity... Its [id] is the one of the first expense. */
object RecurringExpensesTable : Table("recurring_expenses") {
    val id = javaUUID("id")
    val groupId = reference("group_id", GroupsTable.id)
    val paidById = reference("paid_by_id", GroupMembersTable.id)
    val createdById = reference("created_by_id", UsersTable.id)
    val description = varchar("description", 255)
    val amount = double("amount")
    val category = varchar("category", 50)
    // The shares, as JSON: who, how much and what percentage
    val shares = text("shares")
    // As in ExpensesTable
    val payers = text("payers").nullable()
    val period = varchar("period", 16)
    // Counted from the first one, so the 31st does not become the 28th for ever after a February
    val startAt = long("start_at")
    val timeZone = varchar("time_zone", 64).default("UTC")
    val nextNumber = integer("next_number")
    val nextAt = long("next_at")
    val stoppedAt = long("stopped_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

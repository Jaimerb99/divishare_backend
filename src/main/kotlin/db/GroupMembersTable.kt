package com.jrb.db

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

object GroupMembersTable : Table("group_members") {
    val id = javaUUID("id").autoGenerate()
    val groupId = reference("group_id", GroupsTable.id)

    // Nullable to support "ghost users" (unregistered participants)
    val userId = reference("user_id", UsersTable.id).nullable()

    // Display name (e.g., "Carlos"). Useful for ghost users or overriding real names locally
    val name = varchar("name", 128)

    // True once the account of this member was anonymized; clients show a localized "former member" label
    val accountDeleted = bool("account_deleted").default(false)

    // When the person left the group on their own; the member stays as a ghost with the same name and records
    val leftAt = long("left_at").nullable()

    // How much of the usual split falls to them: 60 and 40, or 2 for a family and 1 for the others. All the same, equal shares
    val weight = double("weight").default(1.0)

    // When this person put the group away from their list. It is only theirs: the others go on seeing it
    val archivedAt = long("archived_at").nullable()

    // This person wants to confirm the payments that others say they have made to them
    val reviewsPayments = bool("reviews_payments").default(false)

    // Sync metadata
    val updatedAt = long("updated_at")
    val deletedAt = long("deleted_at").nullable()

    override val primaryKey = PrimaryKey(id, name = "pk_group_members_id")

    init {
        uniqueIndex("uq_group_user", groupId, userId)
    }
}
package com.jrb.utils

import com.jrb.db.ExpensesTable
import com.jrb.db.GroupMembersTable
import com.jrb.db.UsersTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.select
import java.util.UUID

object SecurityUtils {

    // An access token is only honoured while its account exists and has not been deleted
    suspend fun isAccountActive(userId: UUID): Boolean = dbQuery {
        UsersTable.select {
            (UsersTable.id eq userId) and UsersTable.deletedAt.isNull() and (UsersTable.isActive eq true)
        }.count() > 0
    }

    // Resolves the group of a live expense and checks the user belongs to it. Answers 404 for an unknown expense.
    suspend fun ensureUserCanAccessExpense(userId: UUID, expenseId: UUID, loggerTag: String) = dbQuery {
        val groupId = ExpensesTable
            .select { (ExpensesTable.id eq expenseId) and ExpensesTable.deletedAt.isNull() }
            .singleOrNull()
            ?.get(ExpensesTable.groupId)
            ?: rejectNotFound(Constants.Messages.EXPENSE_NOT_FOUND)

        ensureUserIsGroupMember(userId, groupId, loggerTag)
    }

    /**
     * Checks if a user is an active member of a group.
     * MUST be called inside a DatabaseFactory.dbQuery { ... } transaction block.
     * Throws SecurityException if the user is not a member.
     */
    fun ensureUserIsGroupMember(userId: UUID, groupId: UUID, loggerTag: String) {
        val isMember = GroupMembersTable.select {
            (GroupMembersTable.groupId eq groupId) and
                    (GroupMembersTable.userId eq userId) and
                    GroupMembersTable.deletedAt.isNull()
        }.count() > 0

        if (!isMember) {
            AppLogger.warn(loggerTag, Constants.Logging.LogMessages.UNAUTHORIZED_GROUP_ACCESS.format(userId, groupId))
            throw SecurityException(Constants.Exceptions.UNAUTHORIZED_GROUP_ACCESS)
        }
    }
}
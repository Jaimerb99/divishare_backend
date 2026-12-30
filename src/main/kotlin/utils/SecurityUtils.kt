package com.jrb.utils

import com.jrb.db.ExpensesTable
import com.jrb.db.GroupMembersTable
import com.jrb.db.UsersTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object SecurityUtils {

    // An access token is only honoured while its account exists and has not been deleted
    suspend fun isAccountActive(userId: UUID, now: Long = System.currentTimeMillis()): Boolean {
        // Opening the app makes several requests in a row: one look serves for all of them
        if ((seenActive[userId] ?: 0L) > now) return true
        val isActive = dbQuery {
            UsersTable.selectAll().where {
                (UsersTable.id eq userId) and UsersTable.deletedAt.isNull() and (UsersTable.isActive eq true)
            }.count() > 0
        }
        if (isActive) {
            if (seenActive.size > SEEN_CLEAN_ABOVE) seenActive.values.removeIf { it <= now }
            seenActive[userId] = now + SEEN_MS
        }
        return isActive
    }

    /** To be called when an account is closed, so its token stops working at once. */
    fun accountClosed(userId: UUID) {
        seenActive.remove(userId)
    }

    private val seenActive = ConcurrentHashMap<UUID, Long>()
    private const val SEEN_MS = 30_000L
    private const val SEEN_CLEAN_ABOVE = 10_000

    // Resolves the group of a live expense and checks the user belongs to it. Answers 404 for an unknown expense.
    suspend fun ensureUserCanAccessExpense(userId: UUID, expenseId: UUID, loggerTag: String) = dbQuery {
        val groupId = ExpensesTable
            .selectAll().where { (ExpensesTable.id eq expenseId) and ExpensesTable.deletedAt.isNull() }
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
        val isMember = GroupMembersTable.selectAll().where {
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
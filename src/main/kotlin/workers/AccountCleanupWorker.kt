package com.jrb.workers

import com.jrb.db.UserIdentitiesTable
import com.jrb.db.GroupInvitationsTable
import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.NoticesTable
import com.jrb.db.PushDevicesTable
import com.jrb.db.RefreshTokensTable
import com.jrb.db.UsersTable
import com.jrb.utils.AccountPolicy
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.notLike
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Daily housekeeping:
 *  - removes refresh tokens that have expired;
 *  - anonymizes accounts whose owner deleted them more than the grace period ago.
 *
 * Accounts are anonymized and not physically deleted because groups, members and audit entries
 * still reference them, and the other participants keep their balances and history.
 *
 * [removeAvatar] deletes the profile picture of an account being anonymized. It is a dependency
 * so tests do not reach the network; a failure is logged and does not stop the anonymization.
 */
class AccountCleanupWorker(
    private val removeAvatar: suspend (userId: UUID) -> Unit
) {
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    private companion object {
        const val TAG = "AccountCleanupWorker"
    }

    fun start() {
        scheduler.scheduleAtFixedRate(
            { runOnce() },
            Constants.Workers.CLEANUP_INITIAL_DELAY_MINUTES,
            Constants.Workers.CLEANUP_INTERVAL_MINUTES,
            TimeUnit.MINUTES
        )
    }

    // Never throws: an exception would silently cancel every later scheduled run
    fun runOnce(now: Long = System.currentTimeMillis()) {
        try {
            val purged = purgeExpiredRefreshTokens(now)
            AppLogger.info(TAG, Constants.Logging.LogMessages.CLEANUP_REFRESH_TOKENS_PURGED.format(purged))

            val invitations = purgeExpiredInvitations(now)
            AppLogger.info(TAG, Constants.Logging.LogMessages.CLEANUP_INVITATIONS_PURGED.format(invitations))

            val anonymized = anonymizeExpiredAccounts(now)
            AppLogger.info(TAG, Constants.Logging.LogMessages.CLEANUP_ACCOUNTS_ANONYMIZED.format(anonymized))
        } catch (e: Exception) {
            AppLogger.error(TAG, Constants.Logging.LogMessages.CLEANUP_EXCEPTION, e)
        }
    }

    private fun purgeExpiredRefreshTokens(now: Long): Int = transaction {
        RefreshTokensTable.deleteWhere { expiresAt less now }
    }

    private fun purgeExpiredInvitations(now: Long): Int = transaction {
        GroupInvitationsTable.deleteWhere { expiresAt less now }
    }

    private fun anonymizeExpiredAccounts(now: Long): Int {
        val alreadyAnonymized = "${Constants.User.DELETED_EMAIL_PREFIX}%${Constants.User.DELETED_EMAIL_DOMAIN}"
        val pending = transaction {
            UsersTable
                .selectAll().where {
                    (UsersTable.deletedAt lessEq AccountPolicy.graceCutoff(now)) and
                            (UsersTable.email notLike alreadyAnonymized)
                }
                .map { it[UsersTable.id] to it[UsersTable.email] }
        }

        // One transaction per account, so a failure on one of them does not block the others
        var anonymized = 0
        pending.forEach { (userId, userEmail) ->
            try {
                removeAvatarSafely(userId)
                transaction { anonymize(userId, userEmail, now) }
                anonymized++
            } catch (e: Exception) {
                AppLogger.error(TAG, Constants.Logging.LogMessages.CLEANUP_ACCOUNT_ERROR.format(userId), e)
            }
        }
        return anonymized
    }

    private fun removeAvatarSafely(userId: UUID) {
        try {
            runBlocking { removeAvatar(userId) }
        } catch (e: Exception) {
            AppLogger.error(TAG, Constants.Logging.LogMessages.CLEANUP_AVATAR_ERROR.format(userId), e)
        }
    }

    private fun anonymize(userId: UUID, userEmail: String, now: Long) {
        // Must go first: refresh_tokens.email references users.email
        RefreshTokensTable.deleteWhere { RefreshTokensTable.email eq userEmail }
        UserIdentitiesTable.deleteWhere { UserIdentitiesTable.userId eq userId }
        PushDevicesTable.deleteWhere { PushDevicesTable.userId eq userId }
        NoticesTable.deleteWhere { NoticesTable.userId eq userId }

        UsersTable.update({ UsersTable.id eq userId }) {
            it[UsersTable.email] = "${Constants.User.DELETED_EMAIL_PREFIX}$userId${Constants.User.DELETED_EMAIL_DOMAIN}"
            it[UsersTable.name] = Constants.User.DELETED_NAME
            it[UsersTable.passwordHash] = null
            it[UsersTable.resetPin] = null
            it[UsersTable.phone] = null
            it[UsersTable.avatarUrl] = null
            it[UsersTable.birthDate] = null
            it[UsersTable.gender] = null
            it[UsersTable.isActive] = false
        }

        // The members stay in their groups (balances and history are kept) but lose the person's name.
        // The groups are touched too, because clients sync groups incrementally through updatedAt.
        val groupIds = GroupMembersTable
            .selectAll().where { GroupMembersTable.userId eq userId }
            .map { it[GroupMembersTable.groupId] }
            .distinct()

        GroupMembersTable.update({ GroupMembersTable.userId eq userId }) {
            it[GroupMembersTable.name] = Constants.User.DELETED_NAME
            it[GroupMembersTable.accountDeleted] = true
            it[GroupMembersTable.updatedAt] = now
        }

        if (groupIds.isNotEmpty()) {
            GroupsTable.update({ GroupsTable.id inList groupIds }) {
                it[GroupsTable.updatedAt] = now
            }
        }
    }
}

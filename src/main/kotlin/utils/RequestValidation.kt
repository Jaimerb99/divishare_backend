package com.jrb.utils

import com.jrb.db.GROUP_ICON_MAX_LENGTH
import com.jrb.db.GroupMembersTable
import com.jrb.models.CreateExpenseSplitRequest
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.select
import java.util.UUID
import kotlin.math.abs

// Business rules that every write must satisfy. Failures are answered with 400 through RequestRejectedException.
object RequestValidation {

    fun String.toUuidOrReject(messageKey: String = Constants.Messages.INVALID_REQUEST_BODY): UUID =
        try {
            UUID.fromString(this)
        } catch (e: IllegalArgumentException) {
            rejectBadRequest(messageKey)
        }

    fun requireValidAmount(amount: Double) {
        if (!amount.isFinite() || amount <= 0.0 || amount > Constants.Validation.AMOUNT_MAX) {
            rejectBadRequest(Constants.Messages.INVALID_AMOUNT)
        }
    }

    // The shares must cover the total, and nobody can appear twice
    fun requireValidSplits(total: Double, splits: List<CreateExpenseSplitRequest>) {
        val tolerance = Constants.Validation.SPLIT_TOLERANCE
        val invalidShare = splits.any {
            !it.amount.isFinite() || it.amount < 0.0 ||
                    !it.percentage.isFinite() || it.percentage < 0.0 || it.percentage > 100.0 + tolerance
        }
        val repeatedPerson = splits.map { it.owedById }.distinct().size != splits.size

        if (splits.isEmpty() || invalidShare || repeatedPerson || abs(splits.sumOf { it.amount } - total) > tolerance) {
            rejectBadRequest(Constants.Messages.INVALID_SPLITS)
        }
    }

    fun requireValidGroup(name: String, icon: String) {
        requireValidName(name, Constants.Validation.GROUP_NAME_MAX_LENGTH, Constants.Messages.INVALID_GROUP_NAME)
        if (icon.isBlank() || icon.length > GROUP_ICON_MAX_LENGTH) rejectBadRequest()
    }

    fun requireValidName(name: String, maxLength: Int, messageKey: String) {
        if (name.isBlank() || name.length > maxLength) rejectBadRequest(messageKey)
    }

    // Names of people (accounts and group members) cannot contain parentheses: when someone takes over a ghost
    // member, the name is shown as "Account name (Previous name)", so what is in parentheses is always the previous one.
    fun requireValidPersonName(name: String, maxLength: Int, messageKey: String) {
        requireValidName(name, maxLength, messageKey)
        if (name.any { it == '(' || it == ')' }) rejectBadRequest(messageKey)
    }

    // Every id must be an active member of the group. MUST run inside a DatabaseFactory.dbQuery { ... } block.
    fun ensureActiveMembers(groupId: UUID, memberIds: Collection<UUID>) {
        val distinctIds = memberIds.toSet()
        val activeCount = GroupMembersTable.select {
            (GroupMembersTable.groupId eq groupId) and
                    (GroupMembersTable.id inList distinctIds) and
                    GroupMembersTable.deletedAt.isNull()
        }.count()

        if (activeCount != distinctIds.size.toLong()) rejectBadRequest(Constants.Messages.INVALID_PARTICIPANTS)
    }
}

package com.jrb.utils

import com.jrb.db.GROUP_ICON_MAX_LENGTH
import com.jrb.db.GroupMembersTable
import com.jrb.models.CreateExpenseSplitRequest
import com.jrb.models.ExpenseItem
import com.jrb.models.PayerShare
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID
import kotlin.math.abs
import kotlin.math.round

// 1 January 2015, before the app existed
private const val EARLIEST_DATE = 1_420_070_400_000L

// The only place where the server keeps them. Any other would let somebody know when the others open the expense
private const val PICTURES_ADDRESS = "https://res.cloudinary.com/"

// Business rules that every write must satisfy. Failures are answered with 400 through RequestRejectedException.
object RequestValidation {

    fun String.toUuidOrReject(messageKey: String = Constants.Messages.INVALID_REQUEST_BODY): UUID =
        try {
            UUID.fromString(this)
        } catch (e: IllegalArgumentException) {
            rejectBadRequest(messageKey)
        }

    fun requireValidAmount(amount: Double) {
        if (!amount.isFinite() || amount <= 0.0 || amount > Constants.Validation.AMOUNT_MAX || !isInCents(amount)) {
            rejectBadRequest(Constants.Messages.INVALID_AMOUNT)
        }
    }

    // Something smaller than a cent would be added up here and rounded in the devices
    private fun isInCents(amount: Double): Boolean = abs(amount * 100 - round(amount * 100)) < 0.0001

    /**
     * When something was written, according to the device. One with its clock wrong still gets its change in, but with a date
     * that makes sense: the lists are in this order.
     */
    fun sensibleDate(createdAt: Long, now: Long): Long =
        if (createdAt < EARLIEST_DATE || createdAt > now + Constants.Time.MILLIS_PER_DAY) now else createdAt

    // The shares must cover the total, and nobody can appear twice
    fun requireValidSplits(total: Double, splits: List<CreateExpenseSplitRequest>) {
        val tolerance = Constants.Validation.SPLIT_TOLERANCE
        val invalidShare = splits.any {
            !it.amount.isFinite() || it.amount < 0.0 || !isInCents(it.amount) ||
                    !it.percentage.isFinite() || it.percentage < 0.0 || it.percentage > 100.0 + tolerance
        }
        val repeatedPerson = splits.map { it.owedById }.distinct().size != splits.size || splits.distinctBy { it.id.lowercase() }.size != splits.size

        if (splits.isEmpty() || invalidShare || repeatedPerson || abs(splits.sumOf { it.amount } - total) > tolerance) {
            rejectBadRequest(Constants.Messages.INVALID_SPLITS)
        }
    }

    /** Several payers cover the total to the cent, each one once, and [mainPayerId] is one of them. */
    fun requireValidPayers(total: Double, mainPayerId: UUID, payers: List<PayerShare>) {
        if (payers.isEmpty()) return
        val people = payers.map { it.memberId.toUuidOrReject() }
        val isInvalid = payers.size < 2 || people.distinct().size != people.size || mainPayerId !in people ||
                payers.any { !it.amount.isFinite() || it.amount <= 0.0 || !isInCents(it.amount) } ||
                abs(payers.sumOf { it.amount } - total) > 0.0001
        if (isInvalid) rejectBadRequest(Constants.Messages.INVALID_SPLITS)
    }

    /** The products are only shown, but nobody can take one without being in the expense. */
    fun requireValidItems(items: List<ExpenseItem>, owedByIds: Collection<UUID>) {
        if (items.size > Constants.Validation.MAX_ITEMS) rejectBadRequest()
        val people = owedByIds.toSet()
        items.forEach { item ->
            requireValidName(item.name, Constants.Validation.ITEM_NAME_MAX_LENGTH, Constants.Messages.INVALID_DESCRIPTION)
            requireValidAmount(item.amount)
            val takers = item.memberIds.map { it.toUuidOrReject() }
            if (takers.isEmpty() || takers.distinct().size != takers.size || !people.containsAll(takers)) rejectBadRequest(Constants.Messages.INVALID_PARTICIPANTS)
        }
    }

    fun requireValidExpense(description: String, category: String, receiptUrl: String?) {
        requireValidName(description, Constants.Validation.DESCRIPTION_MAX_LENGTH, Constants.Messages.INVALID_DESCRIPTION)
        if (category.isBlank() || category.length > Constants.Validation.CATEGORY_MAX_LENGTH) rejectBadRequest()
        if (receiptUrl != null && (receiptUrl.length > Constants.Validation.RECEIPT_URL_MAX_LENGTH || !receiptUrl.startsWith(PICTURES_ADDRESS))) rejectBadRequest()
    }

    // ISO 4217: three capital letters. Anything longer does not even fit in its column
    fun requireValidCurrency(currency: String) {
        if (currency.length != 3 || currency.any { it !in 'A'..'Z' }) rejectBadRequest()
    }

    fun requireValidGroup(name: String, icon: String) {
        requireValidName(name, Constants.Validation.GROUP_NAME_MAX_LENGTH, Constants.Messages.INVALID_GROUP_NAME)
        if (icon.isBlank() || icon.length > GROUP_ICON_MAX_LENGTH) rejectBadRequest()
    }

    fun requireValidName(name: String, maxLength: Int, messageKey: String) {
        // PostgreSQL cannot keep a null character: it would fail each time it is tried
        if (name.isBlank() || name.length > maxLength || '\u0000' in name) rejectBadRequest(messageKey)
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
        val activeCount = GroupMembersTable.selectAll().where {
            (GroupMembersTable.groupId eq groupId) and
                    (GroupMembersTable.id inList distinctIds) and
                    GroupMembersTable.deletedAt.isNull()
        }.count()

        if (activeCount != distinctIds.size.toLong()) rejectBadRequest(Constants.Messages.INVALID_PARTICIPANTS)
    }
}

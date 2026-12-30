package com.jrb.services

import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.NoticesTable
import com.jrb.db.PushDevicesTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.NoticeCardDto
import com.jrb.models.NoticeDto
import com.jrb.models.NoticesDto
import com.jrb.models.RegisterPushRequest
import com.jrb.notifications.FirebaseChannel
import com.jrb.notifications.NoticeDispatcher
import com.jrb.notifications.NoticeEvent
import com.jrb.notifications.NoticeText
import com.jrb.notifications.Notices
import com.jrb.notifications.PushMessage
import com.jrb.notifications.PushResult
import com.jrb.notifications.WebPushChannel
import com.jrb.notifications.WebPushCrypto
import com.jrb.utils.AppLanguage
import com.jrb.utils.Constants
import com.jrb.utils.Messages
import com.jrb.utils.RequestValidation.toUuidOrReject
import com.jrb.utils.rejectBadRequest
import com.jrb.utils.rejectConflict
import com.jrb.utils.rejectNotFound
import com.jrb.utils.rejectTooManyRequests
import com.jrb.utils.rejectUnprocessable
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID

private const val MAX_DEVICE_ID = 128
private const val MAX_ADDRESS = 2_000
private const val MAX_ITEMS = 200
private const val REMINDER_EVERY_MS = 12 * 60 * 60 * 1000L

class NoticeService(private val dispatcher: NoticeDispatcher, private val balances: BalanceService) {

    /** The browser or the phone now belongs to whoever is signed in on it, and to nobody else. */
    suspend fun register(userId: UUID, request: RegisterPushRequest, lang: AppLanguage) {
        val isValid = request.deviceId.isNotBlank() && request.deviceId.length <= MAX_DEVICE_ID && request.address.length <= MAX_ADDRESS &&
            (FirebaseChannel.isAddress(request.address) || isBrowser(request))
        if (!isValid) rejectBadRequest()
        dbQuery {
            // Also by address: a browser whose data was cleared comes back with another id and the same address
            PushDevicesTable.deleteWhere { (deviceId eq request.deviceId) or (address eq request.address) }
            PushDevicesTable.insert {
                it[deviceId] = request.deviceId
                it[this.userId] = userId
                it[address] = request.address
                it[publicKey] = request.publicKey
                it[authSecret] = request.authSecret
                it[language] = lang.code
            }
        }
    }

    private fun isBrowser(request: RegisterPushRequest) = WebPushChannel.isAllowed(request.address) &&
        runCatching { WebPushCrypto.publicKey(request.publicKey) }.isSuccess && WebPushCrypto.isValidSecret(request.authSecret)

    suspend fun forget(userId: UUID, device: String) {
        dbQuery { PushDevicesTable.deleteWhere { (PushDevicesTable.userId eq userId) and (deviceId eq device) } }
    }

    suspend fun sendTest(userId: UUID, deviceId: String) {
        val result = dispatcher.sendNow(userId, deviceId) { PushMessage("DiviShare", Messages.get("push_test_body", it), "./", "test") }
        if (result != PushResult.SENT) rejectUnprocessable(Constants.Messages.PUSH_NOT_SENT)
    }

    /** What has happened since [after], for the devices that ask by themselves. The first time (null) there is no news, only where to start. */
    suspend fun since(userId: UUID, after: Long?, lang: AppLanguage): NoticesDto = dbQuery {
        val newest = NoticesTable.selectAll().where { NoticesTable.userId eq userId }.orderBy(NoticesTable.id to SortOrder.DESC).limit(1)
            .singleOrNull()?.get(NoticesTable.id) ?: 0L
        if (after == null) return@dbQuery NoticesDto(newest, emptyList())
        val rows = (NoticesTable innerJoin GroupsTable).selectAll().where { (NoticesTable.userId eq userId) and (NoticesTable.id greater after) }
            .orderBy(NoticesTable.id to SortOrder.DESC).limit(MAX_ITEMS).toList().reversed()
        val items = rows.groupBy { it[NoticesTable.groupId] }.map { (groupId, notices) ->
            val cards = NoticeText.cards(notices.map { NoticeEvent.valueOf(it[NoticesTable.event]) to Notices.read(it[NoticesTable.data]) }, lang)
            NoticeDto(
                title = notices.first()[GroupsTable.name],
                body = NoticeText.plain(cards),
                groupId = groupId.toString(),
                cards = cards.map { NoticeCardDto(it.title, it.text, it.kind.name, it.lines, it.paymentId) }
            )
        }
        NoticesDto(maxOf(newest, after), items)
    }

    /** Tells the person of [rawMemberId] what they owe to whoever asks. The amount is worked out here, so it is always the real one. */
    suspend fun remind(userId: UUID, groupId: UUID, rawMemberId: String) {
        val memberId = rawMemberId.toUuidOrReject()
        // It also checks that whoever asks is in the group
        val balance = balances.getGroupBalance(userId, groupId) ?: error("The balance of $groupId could not be worked out")
        dbQuery {
            val members = GroupMembersTable.selectAll().where { (GroupMembersTable.groupId eq groupId) and GroupMembersTable.deletedAt.isNull() }.toList()
            val mine = members.first { it[GroupMembersTable.userId] == userId }[GroupMembersTable.id]
            val debtor = members.firstOrNull { it[GroupMembersTable.id] == memberId } ?: rejectNotFound(Constants.Messages.MEMBER_NOT_FOUND)
            val debtorUser = debtor[GroupMembersTable.userId] ?: rejectConflict(Constants.Messages.REMINDER_NO_ACCOUNT)
            val owed = balance.transfers.firstOrNull { it.fromMemberId == "$memberId" && it.toMemberId == "$mine" }
                ?: rejectConflict(Constants.Messages.REMINDER_NOTHING_OWED)
            val myName = members.first { it[GroupMembersTable.id] == mine }[GroupMembersTable.name]
            val isTooSoon = NoticesTable.selectAll().where {
                (NoticesTable.userId eq debtorUser) and (NoticesTable.groupId eq groupId) and (NoticesTable.event eq NoticeEvent.REMINDER.name) and
                    (NoticesTable.createdAt greater System.currentTimeMillis() - REMINDER_EVERY_MS)
            }.any { Notices.read(it[NoticesTable.data]).actor == myName }
            if (isTooSoon) rejectTooManyRequests(Constants.Messages.REMINDER_TOO_SOON)
            Notices.reminder(groupId, userId, debtorUser, owed.amount)
        }
    }
}

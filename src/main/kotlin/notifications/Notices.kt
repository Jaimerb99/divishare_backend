package com.jrb.notifications

import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.NoticesTable
import com.jrb.models.RepeatPeriod
import com.jrb.utils.Constants
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID

enum class NoticeEvent { EXPENSE, REPEATED, REPEAT_STOPPED, PAID, PAYMENT_NOTED, PAYMENT_TO_CONFIRM, PAYMENT_CONFIRMED, PAYMENT_REFUSED, WAIVED, JOINED, REMINDER }

/** [actor] is who did it. [share] is the part of whoever is told, when they have one; [mine] says that they paid it all. */
@Serializable
data class NoticeData(
    val actor: String = "",
    val description: String = "",
    val amount: Double = 0.0,
    val currency: String = "",
    val share: Double? = null,
    val mine: Boolean = false,
    /** Of an expense that repeats: how often. */
    val period: String? = null,
    /** Of a payment that waits for an answer. */
    val paymentId: String? = null
)

/** Writes down what people have to be told. MUST be called inside a dbQuery block: if the change fails, there is no notice. */
object Notices {
    private val json = Json { ignoreUnknownKeys = true }

    /** Wakes up [NoticeDispatcher] without waiting for its turn. */
    internal val wake = Channel<Unit>(Channel.CONFLATED)

    /**
     * Everyone in the group with an account, except [actorId]. Null when it was the server: then nobody is left out.
     * [payerId] is null when several paid: then nobody is told that they paid it all.
     */
    fun expense(
        groupId: UUID, actorId: UUID?, payerId: UUID?, description: String, amount: Double, shares: Map<UUID, Double>,
        event: NoticeEvent = NoticeEvent.EXPENSE, period: RepeatPeriod? = null
    ) {
        val members = membersOf(groupId)
        val currency = currencyOf(groupId)
        val actor = nameOf(members, actorId)
        write(groupId, event, members.mapNotNull { (memberId, member) ->
            val user = member.userId?.takeIf { it != actorId } ?: return@mapNotNull null
            user to NoticeData(actor, description, amount, currency, shares[memberId]?.takeIf { it > 0 }, memberId == payerId, period?.name)
        })
    }

    /** Only the two people of the payment, and not the one who has written it down. */
    fun settlement(paymentId: UUID, groupId: UUID, actorId: UUID, payerId: UUID, receiverId: UUID, amount: Double, method: String, mustConfirm: Boolean = false) {
        val members = membersOf(groupId)
        val currency = currencyOf(groupId)
        val payer = members[payerId]?.userId
        val receiver = members[receiverId]?.userId
        val isWaived = method == Constants.Settlements.METHOD_WAIVED
        if (receiver != null && receiver != actorId && !isWaived) {
            write(receiver, groupId, if (mustConfirm) NoticeEvent.PAYMENT_TO_CONFIRM else NoticeEvent.PAID, NoticeData(members.getValue(payerId).name, amount = amount, currency = currency, paymentId = "$paymentId"))
        }
        if (payer != null && payer != actorId) {
            val event = if (isWaived) NoticeEvent.WAIVED else NoticeEvent.PAYMENT_NOTED
            write(payer, groupId, event, NoticeData(members.getValue(receiverId).name, amount = amount, currency = currency))
        }
    }

    /** What whoever is paid says of a payment that was waiting for them. Taking back one of their own is told to nobody. */
    fun answered(groupId: UUID, actorId: UUID, payerId: UUID, receiverId: UUID, amount: Double, isConfirmed: Boolean) {
        val members = membersOf(groupId)
        val payer = members[payerId]?.userId?.takeIf { it != actorId } ?: return
        if (members[receiverId]?.userId != actorId) return
        val event = if (isConfirmed) NoticeEvent.PAYMENT_CONFIRMED else NoticeEvent.PAYMENT_REFUSED
        write(payer, groupId, event, NoticeData(members.getValue(receiverId).name, amount = amount, currency = currencyOf(groupId)))
    }

    fun joined(groupId: UUID, userId: UUID) {
        val members = membersOf(groupId)
        val name = nameOf(members, userId)
        members.values.mapNotNull { it.userId }.filter { it != userId }.let { others -> write(groupId, NoticeEvent.JOINED, others.map { it to NoticeData(name) }) }
    }

    fun reminder(groupId: UUID, actorId: UUID, debtorId: UUID, amount: Double) =
        write(debtorId, groupId, NoticeEvent.REMINDER, NoticeData(nameOf(membersOf(groupId), actorId), amount = amount, currency = currencyOf(groupId)))

    fun read(data: String): NoticeData = json.decodeFromString(NoticeData.serializer(), data)

    private class Member(val userId: UUID?, val name: String)

    private fun membersOf(groupId: UUID): Map<UUID, Member> = GroupMembersTable
        .selectAll().where { (GroupMembersTable.groupId eq groupId) and GroupMembersTable.deletedAt.isNull() }
        .associate { it[GroupMembersTable.id] to Member(it[GroupMembersTable.userId], it[GroupMembersTable.name]) }

    private fun nameOf(members: Map<UUID, Member>, userId: UUID?): String =
        if (userId == null) "" else members.values.firstOrNull { it.userId == userId }?.name.orEmpty()

    private fun currencyOf(groupId: UUID): String = GroupsTable.selectAll().where { GroupsTable.id eq groupId }.single()[GroupsTable.currency]

    private fun write(userId: UUID, groupId: UUID, event: NoticeEvent, data: NoticeData) = write(groupId, event, listOf(userId to data))

    private fun write(groupId: UUID, event: NoticeEvent, notices: List<Pair<UUID, NoticeData>>) {
        if (notices.isEmpty()) return
        val now = System.currentTimeMillis()
        NoticesTable.batchInsert(notices, shouldReturnGeneratedValues = false) { (userId, data) ->
            this[NoticesTable.userId] = userId
            this[NoticesTable.groupId] = groupId
            this[NoticesTable.event] = event.name
            this[NoticesTable.data] = json.encodeToString(NoticeData.serializer(), data)
            this[NoticesTable.createdAt] = now
        }
        wake.trySend(Unit)
    }
}

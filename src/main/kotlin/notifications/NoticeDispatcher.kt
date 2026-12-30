package com.jrb.notifications

import com.jrb.db.GroupsTable
import com.jrb.db.NoticesTable
import com.jrb.db.PushDevicesTable
import com.jrb.db.RefreshTokensTable
import com.jrb.db.UsersTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.utils.AppLanguage
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

/** Sends the notices to the browsers and the phones. What happens in a burst is told together, once per group. */
class NoticeDispatcher(private val channel: suspend () -> PushChannel) {
    private class Device(val id: String, val address: PushAddress, val language: AppLanguage)
    private class Batch(val userId: UUID, val groupId: UUID, val groupName: String, val notices: List<Pair<NoticeEvent, NoticeData>>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val atOnce = Semaphore(PARALLEL)
    private var channelInUse: PushChannel? = null
    private var lastCleanAt = 0L

    fun start() {
        scope.launch {
            while (true) {
                if (withTimeoutOrNull(MINUTE_MS) { Notices.wake.receive() } != null) delay(GATHER_MS)
                runOnce()
            }
        }
    }

    // Never throws: the loop has to go on whatever happens
    suspend fun runOnce(now: Long = System.currentTimeMillis()) {
        try {
            deliver(now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.error(TAG, "The notices could not be sent", e)
        }
    }

    private suspend fun deliver(now: Long) {
        // Marked before being sent: a server that dies here loses a notice, but never repeats one
        val batches = dbQuery {
            if (now - lastCleanAt > CLEAN_EVERY_MS) {
                NoticesTable.deleteWhere { createdAt less now - KEEP_MS }
                lastCleanAt = now
            }
            val rows = (NoticesTable innerJoin GroupsTable).selectAll().where { NoticesTable.pushed eq false }.orderBy(NoticesTable.id to SortOrder.ASC).limit(MAX_AT_ONCE).toList()
            if (rows.isNotEmpty()) NoticesTable.update({ NoticesTable.id inList rows.map { it[NoticesTable.id] } }) { it[pushed] = true }
            rows.groupBy { it[NoticesTable.userId] to it[NoticesTable.groupId] }.map { (whom, notices) ->
                Batch(whom.first, whom.second, notices.first()[GroupsTable.name], notices.map { NoticeEvent.valueOf(it[NoticesTable.event]) to Notices.read(it[NoticesTable.data]) })
            }
        }
        coroutineScope {
            batches.forEach { batch ->
                dbQuery { devicesOf(batch.userId) }.forEach { device ->
                    launch { atOnce.withPermit { messagesOf(batch, device).forEach { send(device, it) } } }
                }
            }
        }
    }

    // The group goes last: the title is for what has happened. A payment to answer has its own, that nothing else covers
    private fun messagesOf(batch: Batch, device: Device): List<PushMessage> {
        val messages = NoticeText.cards(batch.notices, device.language).map { card ->
            val body = (card.lines.ifEmpty { listOf(card.text) } + batch.groupName).joinToString("\n")
            PushMessage(card.title, body, "./?group=${batch.groupId}", card.paymentId ?: batch.groupId.toString())
        }
        // A phone is only woken up, and once is enough
        return if (device.address.address.startsWith(FirebaseChannel.PREFIX)) messages.take(1) else messages
    }

    /** What the "send me a test" button uses. Null when that device is not registered or has no session. */
    suspend fun sendNow(userId: UUID, deviceId: String, text: (AppLanguage) -> PushMessage): PushResult? =
        dbQuery { devicesOf(userId) }.firstOrNull { it.id == deviceId }?.let { send(it, text(it.language)) }

    // Only where there is still a session: somebody who signed out or lost the phone is not told any more
    private fun devicesOf(user: UUID): List<Device> {
        val email = UsersTable.selectAll().where { (UsersTable.id eq user) and (UsersTable.isActive eq true) and UsersTable.deletedAt.isNull() }
            .singleOrNull()?.get(UsersTable.email) ?: return emptyList()
        val signedIn = RefreshTokensTable.selectAll().where { (RefreshTokensTable.email eq email) and (RefreshTokensTable.expiresAt greater System.currentTimeMillis()) }
            .mapTo(mutableSetOf()) { it[RefreshTokensTable.deviceId] }
        return PushDevicesTable.selectAll().where { PushDevicesTable.userId eq user }.filter { it[PushDevicesTable.deviceId] in signedIn }.map {
            Device(
                it[PushDevicesTable.deviceId],
                PushAddress(it[PushDevicesTable.address], it[PushDevicesTable.publicKey], it[PushDevicesTable.authSecret]),
                AppLanguage.entries.firstOrNull { language -> language.code == it[PushDevicesTable.language] } ?: AppLanguage.EN
            )
        }
    }

    private suspend fun send(device: Device, message: PushMessage, isRetry: Boolean = false): PushResult {
        val result = try {
            (channelInUse ?: channel().also { channelInUse = it }).send(device.address, message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            AppLogger.warn(TAG, "The push service cannot be reached: ${e.message.orEmpty()}")
            PushResult.RETRY
        } catch (e: Exception) {
            AppLogger.error(TAG, "A notice could not be sent", e)
            PushResult.FAILED
        }
        when (result) {
            // Unless it has got a new address meanwhile
            PushResult.GONE -> dbQuery { PushDevicesTable.deleteWhere { (deviceId eq device.id) and (address eq device.address.address) } }
            PushResult.RETRY -> if (!isRetry) scope.launch {
                delay(RETRY_MS)
                send(device, message, isRetry = true)
            }
            PushResult.SENT, PushResult.FAILED -> Unit
        }
        return result
    }

    private companion object {
        const val TAG = "NoticeDispatcher"
        const val PARALLEL = 10
        const val MAX_AT_ONCE = 1_000
        const val MINUTE_MS = 60_000L
        const val GATHER_MS = 4_000L
        const val RETRY_MS = 30_000L
        const val CLEAN_EVERY_MS = 60 * 60_000L
        const val KEEP_MS = 14 * Constants.Time.MILLIS_PER_DAY
    }
}

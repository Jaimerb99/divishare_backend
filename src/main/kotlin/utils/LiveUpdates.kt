package com.jrb.utils

import com.jrb.db.GroupMembersTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "LiveUpdates"

// Changes made in a burst reach the devices as one notice, after the transaction that made them has committed
private const val COALESCE_MS = 300L

/**
 * Tells the connected devices that a group changed, so they ask for the news instead of waiting to be opened.
 * The notice only names the group; the data still travels through the normal, authorized endpoints.
 */
object LiveUpdates {

    private val connections = ConcurrentHashMap<UUID, MutableSet<DefaultWebSocketSession>>()
    private val pendingGroups = ConcurrentHashMap.newKeySet<UUID>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun register(userId: UUID, session: DefaultWebSocketSession) {
        connections.compute(userId) { _, sessions ->
            (sessions ?: ConcurrentHashMap.newKeySet<DefaultWebSocketSession>()).also { it.add(session) }
        }
    }

    fun unregister(userId: UUID, session: DefaultWebSocketSession) {
        // The entry goes with its last device, or the map would only grow
        connections.computeIfPresent(userId) { _, sessions -> sessions.also { it.remove(session) }.takeIf { it.isNotEmpty() } }
    }

    /** Safe to call from inside a transaction: nothing is sent until it has had time to commit. */
    fun groupChanged(groupId: UUID) {
        if (connections.values.none { it.isNotEmpty() }) return
        if (!pendingGroups.add(groupId)) return
        scope.launch {
            delay(COALESCE_MS)
            pendingGroups.remove(groupId)
            deliver(groupId)
        }
    }

    /** Whoever is no longer in the group is not among its members, but their devices still have it on screen. */
    fun leftGroup(groupId: UUID, userId: UUID) {
        if (connections[userId].isNullOrEmpty()) return
        scope.launch {
            delay(COALESCE_MS)
            send(listOf(userId), groupId)
        }
    }

    /** The picture or the name of a person is shown in every group they are in. */
    fun userChanged(userId: UUID) {
        if (connections.values.none { it.isNotEmpty() }) return
        scope.launch {
            try {
                dbQuery {
                    GroupMembersTable
                        .selectAll().where { (GroupMembersTable.userId eq userId) and GroupMembersTable.deletedAt.isNull() }
                        .map { it[GroupMembersTable.groupId] }
                        .distinct()
                }.forEach(::groupChanged)
            } catch (e: Exception) {
                AppLogger.error(TAG, "The live notice for user $userId failed", e)
            }
        }
    }

    private suspend fun deliver(groupId: UUID) {
        try {
            val members = dbQuery {
                GroupMembersTable
                    .selectAll().where { (GroupMembersTable.groupId eq groupId) and GroupMembersTable.deletedAt.isNull() }
                    .mapNotNull { it[GroupMembersTable.userId] }
            }
            send(members, groupId)
        } catch (e: Exception) {
            AppLogger.error(TAG, "The live notice for group $groupId failed", e)
        }
    }

    private fun send(users: List<UUID>, groupId: UUID) {
        val notice = noticeOf(groupId)
        users.flatMap { connections[it].orEmpty() }.forEach { session ->
            try {
                // Without waiting: a device that does not read must not hold back the notices of the others
                session.outgoing.trySend(Frame.Text(notice))
            } catch (e: Exception) {
                AppLogger.warn(TAG, "A device could not be reached: ${e.message}")
            }
        }
    }

    fun noticeOf(groupId: UUID): String = """{"type":"group_changed","groupId":"$groupId"}"""
}

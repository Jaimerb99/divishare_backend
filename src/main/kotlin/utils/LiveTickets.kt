package com.jrb.utils

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID

/**
 * Single-use tickets to open the live connection from a browser, which cannot send the Authorization header of a
 * WebSocket. The ticket is random, valid for [Constants.Security.LIVE_TICKET_TTL_MS] and works once, so seeing it in
 * an address or a log gives nothing to whoever finds it later.
 *
 * Like [LiveUpdates], this lives in memory: with several server instances, both would need a shared store.
 */
object LiveTickets {

    private class Ticket(val userId: UUID, val expiresAt: Long)

    private val random = SecureRandom()
    private val tickets = ConcurrentHashMap<String, Ticket>()

    fun issue(userId: UUID, now: Long = System.currentTimeMillis()): String {
        removeExpired(now)
        val bytes = ByteArray(TICKET_BYTES).also(random::nextBytes)
        val value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        tickets[value] = Ticket(userId, now + Constants.Security.LIVE_TICKET_TTL_MS)
        return value
    }

    /** The user the ticket was issued to, or null when it is unknown, used already or expired. */
    fun consume(value: String?, now: Long = System.currentTimeMillis()): UUID? {
        if (value.isNullOrBlank()) return null
        val ticket = tickets.remove(value) ?: return null
        return ticket.userId.takeIf { ticket.expiresAt >= now }
    }

    private fun removeExpired(now: Long) {
        tickets.entries.removeIf { it.value.expiresAt < now }
    }

    private const val TICKET_BYTES = 32
}

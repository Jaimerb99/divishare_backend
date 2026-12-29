package com.jrb.utils

import java.util.concurrent.ConcurrentHashMap

/** Lets something happen [max] times for the same key every [windowMs]. In memory: each instance of the server has its own count. */
class AttemptLimit(private val max: Int, private val windowMs: Long) {
    private class Count(val since: Long, val times: Int)

    private val counts = ConcurrentHashMap<String, Count>()

    fun isReached(key: String, now: Long = System.currentTimeMillis()): Boolean =
        counts[key.short()]?.let { now - it.since < windowMs && it.times >= max } ?: false

    fun count(key: String, now: Long = System.currentTimeMillis()) {
        if (counts.size > CLEAN_ABOVE) counts.values.removeIf { now - it.since >= windowMs }
        counts.compute(key.short()) { _, current ->
            if (current == null || now - current.since >= windowMs) Count(now, 1) else Count(current.since, current.times + 1)
        }
    }

    /** Takes back one [count]: it turned out to be legitimate. */
    fun forgive(key: String) {
        counts.computeIfPresent(key.short()) { _, current -> if (current.times <= 1) null else Count(current.since, current.times - 1) }
    }

    fun clear() = counts.clear()

    // The key comes from the request, so its size cannot be trusted
    private fun String.short() = take(MAX_KEY)

    private companion object {
        const val CLEAN_ABOVE = 10_000
        const val MAX_KEY = 300
    }
}

/** What can be tried without having signed in, and how often. */
object AccountLimits {
    private const val MINUTE_MS = 60_000L


    // Wrong passwords. The first one stops whoever tries many on one account, the second whoever tries many accounts from one
    // place (generous: a whole office shares its address), and the third an attack on one account from many places
    private val fromAddressToAccount = AttemptLimit(max = 10, windowMs = 15 * MINUTE_MS)
    private val fromAddress = AttemptLimit(max = 100, windowMs = 15 * MINUTE_MS)
    private val toAccount = AttemptLimit(max = 100, windowMs = 60 * MINUTE_MS)

    /** Codes asked for by email: without this, somebody could fill the mailbox of others from our account. */
    private val codes = AttemptLimit(max = 30, windowMs = 60 * MINUTE_MS)

    /** Counts the attempt before checking the password, so that many at once do not slip through. [loginSucceeded] takes it back. */
    fun requireLoginAllowed(email: String, address: String) {
        if (fromAddressToAccount.isReached("$address|$email") || fromAddress.isReached(address) || toAccount.isReached(email)) {
            rejectTooManyRequests(Constants.Messages.TOO_MANY_ATTEMPTS)
        }
        fromAddressToAccount.count("$address|$email")
        fromAddress.count(address)
        toAccount.count(email)
    }

    fun loginSucceeded(email: String, address: String) {
        fromAddressToAccount.forgive("$address|$email")
        fromAddress.forgive(address)
        toAccount.forgive(email)
    }

    fun requireCodeAllowed(address: String) {
        if (codes.isReached(address)) rejectTooManyRequests(Constants.Messages.TOO_MANY_ATTEMPTS)
        codes.count(address)
    }

    private val googles = AttemptLimit(max = 60, windowMs = 60 * MINUTE_MS)

    /** Each one takes some memory until it expires. */
    fun requireGoogleAllowed(address: String) {
        if (googles.isReached(address)) rejectTooManyRequests(Constants.Messages.TOO_MANY_ATTEMPTS)
        googles.count(address)
    }

    /** For the tests, which all come from the same address. */
    fun clear() = listOf(fromAddressToAccount, fromAddress, toAccount, codes, googles).forEach { it.clear() }
}

package com.jrb.utils

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Hashtable
import java.util.concurrent.ConcurrentHashMap
import javax.naming.NameNotFoundException
import javax.naming.NamingException
import javax.naming.directory.InitialDirContext

private const val TAG = "EmailDomainCheck"
private const val DNS_TIMEOUT_MS = "2000"
private const val DNS_RETRIES = "1"
private const val NULL_MX_PREFIX = "0 ."

/**
 * Refuses addresses whose domain has no mail server, so mistyped or made-up domains never get an email.
 * It cannot tell whether the mailbox itself exists: that cannot be known without sending a message.
 */
object EmailDomainCheck {

    var enabled: Boolean = AppConfig.checkEmailDomains

    // Replaceable so the tests never depend on the network
    var hasMailServer: (String) -> Boolean = ::lookupCached

    private val answers = ConcurrentHashMap<String, Boolean>()

    suspend fun requireDeliverable(email: String) {
        if (!enabled) return
        val domain = email.substringAfterLast('@').lowercase()
        val accepts = withContext(Dispatchers.IO) { hasMailServer(domain) }
        if (!accepts) rejectBadRequest(Constants.Messages.INVALID_EMAIL_DOMAIN)
    }

    private fun lookupCached(domain: String): Boolean = answers.getOrPut(domain) { lookupMailServer(domain) }

    // A domain without MX records can still receive mail through its address record (RFC 5321). When the DNS
    // cannot be asked (timeout, no resolver) the address is accepted, so an outage never blocks sign-ups.
    private fun lookupMailServer(domain: String): Boolean {
        val env = Hashtable<String, String>().apply {
            put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory")
            put("com.sun.jndi.dns.timeout.initial", DNS_TIMEOUT_MS)
            put("com.sun.jndi.dns.timeout.retries", DNS_RETRIES)
        }
        return try {
            val context = InitialDirContext(env)
            try {
                val mx = context.getAttributes(domain, arrayOf("MX")).get("MX")
                if (mx != null && mx.size() > 0) {
                    val servers = mx.all
                    var usable = false
                    while (servers.hasMore()) {
                        if (!servers.next().toString().trim().startsWith(NULL_MX_PREFIX)) usable = true
                    }
                    usable
                } else {
                    context.getAttributes(domain, arrayOf("A", "AAAA")).all.hasMore()
                }
            } finally {
                context.close()
            }
        } catch (e: NameNotFoundException) {
            false
        } catch (e: NamingException) {
            AppLogger.warn(TAG, "DNS lookup failed for $domain, the address is accepted: ${e.message}")
            true
        }
    }
}

package com.jrb.utils

import io.ktor.server.application.ApplicationCall
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Where a request comes from. Behind the proxy every connection comes from the proxy itself, which writes the real address at the
 * end of X-Forwarded-For. That header is only believed when TRUST_PROXY says there is a proxy: otherwise anybody could make it up.
 */
fun ApplicationCall.clientAddress(): String {
    val connected = request.local.remoteAddress
    val address = if (AppConfig.trustProxy) request.headers["X-Forwarded-For"]?.substringAfterLast(',')?.trim()?.ifEmpty { null } ?: connected else connected
    return networkOf(address)
}

/** With IPv6 a single home has millions of addresses, so the whole network (/64) counts as one. */
internal fun networkOf(address: String): String {
    // Only literal addresses: a name would make Java ask the DNS
    if (':' !in address || address.any { it !in "0123456789abcdefABCDEF:." }) return address
    val parsed = runCatching { InetAddress.getByName(address) }.getOrNull() as? Inet6Address ?: return address
    return parsed.address.take(8).joinToString("") { "%02x".format(it) }
}

package com.jrb.services

import kotlin.math.ceil

/** How many there are, and in how many pages. They are only counted when what has been read does not say it already. */
internal inline fun pagesOf(page: Int, limit: Int, read: Int, count: () -> Long): Pair<Long, Int> {
    val isLast = read < limit && (read > 0 || page == 1)
    val total = if (isLast) (page - 1L) * limit + read else count()
    return total to ceil(total.toDouble() / limit).toInt()
}

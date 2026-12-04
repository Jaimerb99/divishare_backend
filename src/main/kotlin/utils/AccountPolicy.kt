package com.jrb.utils

// Rules for accounts that were deleted by their owner (soft delete) and are waiting to be anonymized
object AccountPolicy {

    // Accounts deleted at or before this instant are past the grace period
    fun graceCutoff(now: Long = System.currentTimeMillis()): Long =
        now - Constants.User.GRACE_PERIOD_DAYS * Constants.Time.MILLIS_PER_DAY

    fun isGracePeriodOver(deletedAt: Long, now: Long = System.currentTimeMillis()): Boolean =
        deletedAt <= graceCutoff(now)
}

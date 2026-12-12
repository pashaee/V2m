package com.v2ray.ang.handler

/**
 * Retry policy for the periodic subscription worker.
 *
 * A blocked subscription host in Iran fails on every attempt; without a cap, WorkManager's exponential
 * retry would keep waking the radio and drain the battery while the user sees nothing. After
 * [MAX_CONSECUTIVE_FAILURES] consecutive failures the run fails and waits for the next scheduled interval
 * (or a manual refresh) instead of retrying in a tight loop.
 */
internal object SubscriptionRetryPolicy {

    const val MAX_CONSECUTIVE_FAILURES = 5

    /** Bounds the per-subscription interval pref to something sane. */
    fun intervalMinutes(preferred: Long): Long =
        preferred.coerceAtLeast(com.v2ray.ang.AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES)

    /**
     * @param succeeded true when the update produced at least one profile
     * @param consecutiveFailures failures *including* the current one (as persisted)
     */
    fun shouldRetry(succeeded: Boolean, consecutiveFailures: Int): Boolean {
        if (succeeded) return false
        return consecutiveFailures < MAX_CONSECUTIVE_FAILURES
    }
}

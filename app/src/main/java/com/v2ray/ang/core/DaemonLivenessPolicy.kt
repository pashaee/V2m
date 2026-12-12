package com.v2ray.ang.core

/**
 * Decides whether the core daemon is **alive** (ME-15).
 *
 * The settings screen and the notification used to treat "no reply" as "the core died", which is wrong in both
 * directions: a `RELOADING`/`STARTING` core does not answer the status probe yet, and a killed core keeps a stale
 * `Alive` flag in memory. The rule here is deliberately conservative:
 *
 * - a reply (even a transitional one) means the daemon is up,
 * - no reply at all means *disconnected* only after the caller has retried for [timeoutMs],
 * - probing is retried with a bounded backoff while the screen is visible, so a dead daemon is eventually surfaced,
 * - a service that is mid-handover/reload is never reported as dead.
 *
 * Pure and clock-injected: the callers (UI poller, notification, service) share one interpretation.
 */
internal object DaemonLivenessPolicy {

    enum class Reply {
        /** The daemon answered with a usable status. */
        ALIVE,

        /** The daemon answered, but is starting/reloading/stopping: not dead yet. */
        TRANSITIONAL,

        /** No reply within the probe window. */
        NONE,
    }

    enum class Status {
        /** Core up and answering. */
        CONNECTED,

        /** Core is in a deliberate transition; show "starting"/"reloading". */
        TRANSITIONAL,

        /** Core is not reachable. */
        DISCONNECTED,
    }

    const val PROBE_TIMEOUT_MS = 1_500L
    const val MIN_REPROBE_MS = 1_000L
    const val MAX_REPROBE_MS = 30_000L

    /** Classifies one probe result. */
    fun classify(reply: Reply, elapsedWithoutReplyMs: Long, timeoutMs: Long = PROBE_TIMEOUT_MS): Status = when (reply) {
        Reply.ALIVE -> Status.CONNECTED
        Reply.TRANSITIONAL -> Status.TRANSITIONAL
        // One missed probe is not death: a reload or a busy daemon can miss it.
        Reply.NONE -> if (elapsedWithoutReplyMs >= timeoutMs) Status.DISCONNECTED else Status.TRANSITIONAL
    }

    /** True when the user must see the state (and when `start`/`stop` must be offered). */
    fun shouldSurface(status: Status): Boolean = status == Status.DISCONNECTED

    /** True when the entry point must re-register its listener (onResume, or after a disconnect was surfaced). */
    fun shouldReregister(status: Status, alreadyRegistered: Boolean): Boolean =
        !alreadyRegistered || status == Status.DISCONNECTED

    /**
     * Backoff for the next probe, capped at [MAX_REPROBE_MS].
     *
     * @param attempt 1-based; a visible screen keeps probing until the state is known.
     */
    fun nextReprobeDelayMs(attempt: Int): Long {
        if (attempt <= 0) return MIN_REPROBE_MS
        var delay = MIN_REPROBE_MS
        repeat(attempt - 1) {
            if (delay >= MAX_REPROBE_MS / 2) return MAX_REPROBE_MS
            delay *= 2
        }
        return delay.coerceIn(MIN_REPROBE_MS, MAX_REPROBE_MS)
    }

    /** True when probing must stop (screen hidden and the last known state is stable). */
    fun shouldStopProbing(screenVisible: Boolean, status: Status): Boolean =
        !screenVisible && status == Status.CONNECTED
}

package com.v2ray.ang.core

/**
 * ME-15 wiring: the missing state machine between the broadcast handshake and the main screen.
 *
 * The repository used to treat "the last broadcast said running" as permanently true, so a daemon that died
 * (the core runs in the separate `:RunSoLibV2RayDaemon` process) left the UI showing "Connected" forever. The
 * call site now asks the daemon (`MSG_REGISTER_CLIENT`), feeds the answer here, and this monitor decides what
 * the user should see.
 *
 * All interpretation is delegated to [DaemonLivenessPolicy]; this class only remembers *when* the probe was
 * sent and *what* came back, so a `RELOADING`/`STARTING` core is never mistaken for a dead one (HI-10).
 * Pure and clock-injected: the probe cadence and the flips are unit-testable on a plain JVM.
 */
internal class DaemonLivenessMonitor(
    private val timeoutMs: Long = DaemonLivenessPolicy.PROBE_TIMEOUT_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    private companion object {
        const val NEVER = Long.MIN_VALUE
    }

    private var reply: DaemonLivenessPolicy.Reply = DaemonLivenessPolicy.Reply.NONE
    private var replyAt: Long = NEVER
    private var probeAt: Long = NEVER
    private var stopped = false
    private var attempt = 0

    /** A probe was just sent; until the bounded reply window closes this is "starting", not "dead". */
    fun onProbeSent() {
        probeAt = clock()
        attempt += 1
    }

    /** A reply arrived from the daemon. */
    fun onReply(reply: DaemonLivenessPolicy.Reply) {
        this.reply = reply
        replyAt = clock()
        stopped = reply == DaemonLivenessPolicy.Reply.NONE
        if (reply != DaemonLivenessPolicy.Reply.NONE) attempt = 0
    }

    /** The daemon answered with a usable status. */
    fun onAlive() = onReply(DaemonLivenessPolicy.Reply.ALIVE)

    /** The daemon answered, but is starting/reloading/stopping. */
    fun onTransitional() = onReply(DaemonLivenessPolicy.Reply.TRANSITIONAL)

    /** The daemon answered "not running" — no need to wait out the reply window. */
    fun onStopped() = onReply(DaemonLivenessPolicy.Reply.NONE)

    /**
     * What the user should see *now*.
     *
     * - a fresh usable reply → CONNECTED,
     * - a fresh transitional reply → TRANSITIONAL (never a flicker to disconnected),
     * - no reply within [timeoutMs] of the probe → DISCONNECTED,
     * - a definitive "not running" reply → DISCONNECTED.
     */
    fun status(): DaemonLivenessPolicy.Status {
        val now = clock()
        val repliedAfterProbe = replyAt >= probeAt
        val effectiveReply = when {
            stopped -> DaemonLivenessPolicy.Reply.NONE
            repliedAfterProbe -> reply
            else -> DaemonLivenessPolicy.Reply.NONE
        }
        val elapsed = when {
            // A stopped daemon is disconnected immediately; classify() needs elapsed >= timeout.
            stopped -> timeoutMs
            !repliedAfterProbe -> if (probeAt == NEVER) 0L else (now - probeAt).coerceAtLeast(0L)
            else -> 0L
        }
        return DaemonLivenessPolicy.classify(effectiveReply, elapsed, timeoutMs)
    }

    /** Bounded 1s→30s cadence for the next periodic re-register (used while the screen is hidden). */
    fun nextReprobeDelayMs(): Long = DaemonLivenessPolicy.nextReprobeDelayMs(attempt)

    /** True when the last state is stable enough to stop probing (screen hidden and connected). */
    fun shouldStopProbing(screenVisible: Boolean): Boolean =
        DaemonLivenessPolicy.shouldStopProbing(screenVisible, status())

    /** Whether the call site must re-register now (first time, or after a disconnect was surfaced). */
    fun shouldReregister(alreadyRegistered: Boolean): Boolean =
        DaemonLivenessPolicy.shouldReregister(status(), alreadyRegistered)

    /** Whether the current state must be shown to the user. */
    fun shouldSurface(): Boolean = DaemonLivenessPolicy.shouldSurface(status())
}

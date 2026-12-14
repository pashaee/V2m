package com.v2ray.ang.core

/**
 * States of the tunnel lifecycle, shared by `CoreServiceManager` and its tests.
 */
internal enum class CoreLifecycleState {
    IDLE,
    STARTING,
    RUNNING,
    RELOADING,
    STOPPING,
    STOPPED,
    FAILED,
}

/**
 * Single source of truth for the tunnel lifecycle and for "is this request still current?".
 *
 * The previous code used a `ReentrantLock` around the *whole* stop/build/start sequence plus a fixed
 * 400 ms latch and a 500 ms delay. This gate replaces those guesses with explicit states and a generation
 * counter:
 *
 * * every user-visible transition (start / stop / restart) bumps [generation];
 * * a reload remembers the generation it started with, so a newer request wins and a superseded reload
 *   silently aborts instead of swapping the core;
 * * a delayed restart captured before the user pressed "stop" can detect that it is stale.
 *
 * Pure Kotlin (no Android, no locks of its own) so the whole matrix is unit-testable.
 */
internal class LifecycleGate {

    @Volatile
    var state: CoreLifecycleState = CoreLifecycleState.IDLE
        private set

    @Volatile
    private var generation: Long = 0

    /** Current generation, for callers that need to capture it (a queued restart). */
    fun currentGeneration(): Long = generation

    /** Claims a start; false when one is already in flight or the core is running. */
    @Synchronized
    fun beginStart(): Boolean {
        if (state == CoreLifecycleState.STARTING || state == CoreLifecycleState.RUNNING) return false
        if (state == CoreLifecycleState.RELOADING || state == CoreLifecycleState.STOPPING) return false
        generation++
        state = CoreLifecycleState.STARTING
        return true
    }

    @Synchronized
    fun markRunning() {
        state = CoreLifecycleState.RUNNING
    }

    /**
     * Claims a reload. Returns the generation the reload must pass to [completeReload].
     *
     * A reload is only allowed from RUNNING; anything else returns null and the caller must not swap.
     */
    @Synchronized
    fun beginReload(): Long? {
        if (state != CoreLifecycleState.RUNNING) return null
        generation++
        state = CoreLifecycleState.RELOADING
        return generation
    }

    /**
     * @return true when this reload was not superseded (a newer start/stop/reload happened in between)
     */
    @Synchronized
    fun completeReload(reloadGeneration: Long, running: Boolean): Boolean {
        val latest = reloadGeneration == generation
        // A superseded reload must not touch the state: a newer stop/start already owns it.
        if (latest) {
            state = if (running) CoreLifecycleState.RUNNING else CoreLifecycleState.FAILED
        }
        return latest
    }

    /** Begins a stop (from any state) and invalidates any queued reload/restart. */
    @Synchronized
    fun beginStop(): Long {
        generation++
        state = CoreLifecycleState.STOPPING
        return generation
    }

    @Synchronized
    fun markStopped() {
        if (state == CoreLifecycleState.STOPPING) state = CoreLifecycleState.STOPPED
    }

    @Synchronized
    fun markFailed() {
        state = CoreLifecycleState.FAILED
    }

    /** True when no newer transition happened since [capturedGeneration]. */
    fun isCurrent(capturedGeneration: Long): Boolean = capturedGeneration == generation

    /** A queued restart is still valid only when nothing else happened in between. */
    fun isRestartStillWanted(restartGeneration: Long): Boolean = restartGeneration == generation

    fun isStopping(): Boolean = state == CoreLifecycleState.STOPPING
}

/**
 * Bounded, verifiable wait for the native core to stop.
 *
 * The old code waited a fixed 400 ms and tore the tunnel down regardless, which could leave a second
 * `startLoop` rejected with "core already running" while the interface was already closed. This helper
 * polls the real state instead of guessing, and reports whether the core actually stopped.
 */
internal object StopVerification {

    const val DEFAULT_ATTEMPTS = 20
    const val DEFAULT_INTERVAL_MS = 100L
    /**
     * @param isRunning probe (the native `CoreController.isRunning`)
     * @param sleep injected so tests do not wait
     * @return true when the probe reported "not running" within the budget
     */
    fun awaitStopped(
        isRunning: () -> Boolean,
        attempts: Int = DEFAULT_ATTEMPTS,
        intervalMs: Long = DEFAULT_INTERVAL_MS,
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): Boolean {
        if (!isRunning()) return true
        repeat(attempts) {
            sleep(intervalMs)
            if (!isRunning()) return true
        }
        return !isRunning()
    }
}

/**
 * Holds the shell that owns the core with a **strong** reference.
 *
 * Rationale (HI-07): the field used to be a `SoftReference`, which the GC may clear while the service is
 * perfectly alive — the tunnel then reported "Service is null". A strong reference plus an explicit
 * `clearIfCurrent` from `onDestroy` keeps the lifetime tied to the service, not to the GC.
 */
internal class ServiceHandle<T : Any> {

    @Volatile
    private var ref: T? = null

    fun set(value: T?) {
        ref = value
    }

    fun get(): T? = ref

    /** Clears only when the destroyed instance is still the current one (a restart may already own it). */
    fun clearIfCurrent(candidate: T) {
        if (ref === candidate) ref = null
    }
}

/**
 * Backoff for handover reloads.
 *
 * A flapping network (cell tower changes on Iranian mobile data) used to reset the backoff after the sixth
 * reload, so the core was torn down at full rate forever. The delay now keeps growing up to [MAX_MS] and is
 * only reset by a reload that actually succeeded.
 *
 * Two properties are added for the "no connection storm" requirement:
 *
 * - **jitter** ([jitteredDelayMs]): every device that saw the same outage would otherwise reload in lock-step;
 *   a ±[JITTER_RATIO] spread keeps a cell's worth of devices from retrying at the same instant.
 * - **attempt cap** ([shouldAttempt]): after [MAX_ATTEMPTS] consecutive failures the automatic reload stops
 *   entirely for [QUIET_MS]. The tunnel is *not* torn down — `NetworkMonitor` already handed the new upstream
 *   network to the platform, so new flows use it; only the (failed) reload is paused.
 */
internal object ReloadBackoff {

    const val BASE_MS = 2_000L
    const val MAX_MS = 30_000L

    /** Consecutive failed reloads after which the automatic reload pauses for [QUIET_MS]. */
    const val MAX_ATTEMPTS = 5

    /** How long the automatic reload stays paused once [MAX_ATTEMPTS] was reached. */
    const val QUIET_MS = 5 * 60_000L

    /** Spread applied by [jitteredDelayMs], as a fraction of the delay (±20 %). */
    const val JITTER_RATIO = 0.2

    /** @param consecutiveFailures how many reloads in a row did not report success */
    fun delayMs(consecutiveFailures: Int): Long {
        if (consecutiveFailures <= 0) return 0L
        val shift = (consecutiveFailures - 1).coerceAtMost(4)
        return (BASE_MS shl shift).coerceAtMost(MAX_MS)
    }

    /**
     * [delayMs] with a bounded ±[JITTER_RATIO] spread.
     *
     * @param random injected so the spread is testable; production passes a plain `Random`
     */
    fun jitteredDelayMs(
        consecutiveFailures: Int,
        random: kotlin.random.Random = kotlin.random.Random.Default,
    ): Long {
        val base = delayMs(consecutiveFailures)
        if (base <= 0L) return 0L
        val spread = (base * JITTER_RATIO).toLong().coerceAtLeast(1L)
        val offset = if (spread > 0) random.nextLong(-spread, spread + 1) else 0L
        return (base + offset).coerceIn(1L, MAX_MS)
    }

    /**
     * Whether an automatic handover reload may be attempted now.
     *
     * Below [MAX_ATTEMPTS] every attempt is allowed (the delay itself grows). Once the cap is reached the
     * caller must stay quiet for [QUIET_MS] since the last attempt; after that one more attempt is allowed, so
     * a genuinely recovered network is picked up without a user action.
     */
    fun shouldAttempt(consecutiveFailures: Int, now: Long, lastAttemptAt: Long): Boolean {
        if (consecutiveFailures < MAX_ATTEMPTS) return true
        if (lastAttemptAt <= 0L) return true
        return now - lastAttemptAt >= QUIET_MS
    }
}

/**
 * The bookkeeping `NetworkMonitor` uses for automatic handover reloads.
 *
 * **Event-driven plus one bounded quiet-window attempt.** [onNetworkEvent] is the only entry point a real network
 * change uses; nothing here starts a thread. Phase 3 adds the one case the previous design left dead: after
 * [ReloadBackoff.MAX_ATTEMPTS] consecutive failures the ladder pauses for [ReloadBackoff.QUIET_MS], and if the user
 * still wants the tunnel but no network callback ever arrives, the end of that window used to change nothing. The
 * monitor may now schedule **one** attempt per quiet window ([dueAt] + [planQuietRecovery]) and must re-check before
 * it runs:
 *
 * - the tunnel is still wanted and the service is not stopping ([QuietContext.stillWanted]),
 * - a usable upstream exists ([QuietContext.usableNetwork]),
 * - the failure is still the latest outcome ([lastAttemptFailed]) and the window really elapsed,
 * - the lifecycle generation is still the one the attempt was planned for ([claimQuietAttempt]).
 *
 * Consequences, all intentional:
 * - a reload that succeeds **before** the deadline resets the ladder, so the timer becomes a no-op
 *   ([planQuietRecovery] returns `null`),
 * - a network event and the timer cannot both fire: whichever comes first consumes the window, the other is vetoed,
 * - Stop/shutdown/generation change cancels the attempt (`reset`, `claimQuietAttempt(generation)`),
 * - the delay still comes from the same jittered backoff, so the recovery attempt is not an immediate retry loop and
 *   never probes an external service.
 *
 * The clock is supplied by the caller and [Random] is injectable, so a five-failure/quiet-window scenario is fully
 * deterministic in a JVM test. A result is reported back through [onResult] so only a successful reload resets the
 * ladder.
 */
internal class HandoverReloadPolicy(
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
) {

    /** The delay to wait before calling the reload path, or `null` when the event must be ignored. */
    data class Plan(val delayMs: Long)

    /** The re-checks a quiet-window attempt must pass before it may run. */
    data class QuietContext(
        val stillWanted: Boolean,
        val usableNetwork: Boolean,
        val generation: Long,
    )

    @Volatile
    var consecutiveFailures: Int = 0
        private set

    @Volatile
    var lastAttemptAt: Long = 0L
        private set

    /** True when the last reported reload did not succeed (the "failure is still present" input). */
    @Volatile
    var lastAttemptFailed: Boolean = false
        private set

    /** One pending quiet-window attempt; never more than one for the active generation. */
    @Volatile
    private var quietPending: Boolean = false

    @Volatile
    private var quietExecuting: Boolean = false

    @Volatile
    private var quietGeneration: Long = -1L

    /**
     * When the quiet-window attempt is due, or `null` when the ladder is not at the cap.
     *
     * [ReloadBackoff.QUIET_MS] after the last attempt; the monitor schedules a single delayed job for this instant.
     */
    fun dueAt(): Long? =
        if (consecutiveFailures >= ReloadBackoff.MAX_ATTEMPTS && lastAttemptAt > 0L) {
            lastAttemptAt + ReloadBackoff.QUIET_MS
        } else {
            null
        }

    /**
     * Handles one real upstream change at [now].
     *
     * Inside the quiet window after [ReloadBackoff.MAX_ATTEMPTS] failures this returns `null`; after the window it
     * returns exactly one plan at the ceiling of the backoff ladder. When a quiet-window attempt is already pending,
     * the event is vetoed: both paths may not produce an attempt for the same window.
     */
    @Synchronized
    fun onNetworkEvent(now: Long): Plan? {
        // The quiet-window attempt already owns this window; a simultaneous event must not add a second reload.
        if (quietPending || quietExecuting) return null
        if (!ReloadBackoff.shouldAttempt(consecutiveFailures, now, lastAttemptAt)) return null
        if (consecutiveFailures >= ReloadBackoff.MAX_ATTEMPTS) {
            consecutiveFailures = ReloadBackoff.MAX_ATTEMPTS - 1
        }
        val delay = ReloadBackoff.jitteredDelayMs(consecutiveFailures, random)
        lastAttemptAt = now
        return Plan(delay)
    }

    /**
     * Plans the single quiet-window attempt, or `null` when it must not happen.
     *
     * The context is evaluated here (not at scheduling time) so a Stop, a handover or a recovered path between the
     * deadline and the callback cancels the attempt instead of tearing down a healthy tunnel. The plan is only
     * remembered when every precondition held, which is what keeps "at most one pending attempt" true.
     */
    @Synchronized
    fun planQuietRecovery(now: Long, context: QuietContext): Plan? {
        if (quietPending || quietExecuting) return null
        if (!context.stillWanted || !context.usableNetwork) return null
        if (!lastAttemptFailed) return null
        if (consecutiveFailures < ReloadBackoff.MAX_ATTEMPTS) return null
        val due = dueAt() ?: return null
        if (now < due) return null
        quietPending = true
        quietGeneration = context.generation
        // The attempt itself is the next rung; the deadline moves with it so a failure re-arms the same window.
        consecutiveFailures = ReloadBackoff.MAX_ATTEMPTS - 1
        lastAttemptAt = now
        return Plan(ReloadBackoff.jitteredDelayMs(consecutiveFailures, random))
    }

    /**
     * Claims the pending quiet-window attempt for [capturedGeneration].
     *
     * @return `true` only when an attempt was pending and the lifecycle generation is unchanged. A stale callback
     *         clears the slot and reports `false`, so a Stop/restart cannot execute an old recovery.
     */
    @Synchronized
    fun claimQuietAttempt(capturedGeneration: Long): Boolean {
        if (!quietPending) return false
        quietPending = false
        if (capturedGeneration != quietGeneration) {
            // The callback belongs to a session that no longer exists. Re-arm the cap so the *current* generation can
            // still schedule its own single attempt after the same quiet window.
            consecutiveFailures = ReloadBackoff.MAX_ATTEMPTS
            return false
        }
        quietExecuting = true
        return true
    }

    /** True between a successful [claimQuietAttempt] and its [onResult]; a network event must not add a second try. */
    @Synchronized
    fun isQuietExecuting(): Boolean = quietExecuting

    /** Drops an armed attempt (a real network event supersedes it). An executing attempt is not interrupted. */
    @Synchronized
    fun cancelQuietAttempt() {
        quietPending = false
    }

    /** Records the outcome of the reload that [onNetworkEvent] or [planQuietRecovery] planned. */
    @Synchronized
    fun onResult(success: Boolean) {
        quietPending = false
        quietExecuting = false
        lastAttemptFailed = !success
        consecutiveFailures = if (success) 0 else consecutiveFailures + 1
    }

    /** Called when the monitor is unregistered; a later event starts from a clean ladder. */
    @Synchronized
    fun reset() {
        consecutiveFailures = 0
        lastAttemptAt = 0L
        lastAttemptFailed = false
        quietPending = false
        quietExecuting = false
        quietGeneration = -1L
    }
}

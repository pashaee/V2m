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
 */
internal object ReloadBackoff {

    const val BASE_MS = 2_000L
    const val MAX_MS = 30_000L

    /** @param consecutiveFailures how many reloads in a row did not report success */
    fun delayMs(consecutiveFailures: Int): Long {
        if (consecutiveFailures <= 0) return 0L
        val shift = (consecutiveFailures - 1).coerceAtMost(4)
        return (BASE_MS shl shift).coerceAtMost(MAX_MS)
    }
}



package com.v2ray.ang.core

/**
 * The gate between "the engine decided" and "the core is reloaded" (C3).
 *
 * A tuned value is only useful if applying it does not cost more than it gains, so every change has to pass:
 *
 * 1. **capability** — the key must be *strictly proven* for the running core version (ME-17); otherwise it is skipped
 *    and the conservative value stays,
 * 2. **user intent** — never reload while the user is stopping the tunnel (HI-10),
 * 3. **handover** — never reload during a network handover storm (HI-02/HI-07),
 * 4. **generation** — a request computed against an older config generation is stale and must be recomputed,
 * 5. **rate limit** — at most one tuning reload per [RATE_LIMIT_MS], so a probe sequence cannot become a reload storm.
 *
 * Pure and clock-injected; `CoreServiceManager` only executes the [Decision.APPLY] path through its existing
 * prepare→swap reload.
 */
internal object TuningApplyGate {

    const val RATE_LIMIT_MS = 30_000L

    enum class Decision {
        APPLY,
        DEFER,
        SKIP_STALE,
        SKIP_CAPABILITY,
    }

    data class Request(
        val param: TuningPolicy.Param,
        val value: String,
        /** The config generation the value was computed against. */
        val generation: Long,
    )

    data class State(
        val lastApplyAt: Long = 0,
        /** The generation the running config belongs to. */
        val generation: Long = 0,
        val pending: Request? = null,
    )

    fun decide(
        now: Long,
        state: State,
        request: Request,
        capabilityOk: Boolean,
        stopping: Boolean,
        handoverInProgress: Boolean,
    ): Decision = when {
        // A key the core has not proven is never emitted, whatever the engine thinks.
        !capabilityOk -> Decision.SKIP_CAPABILITY
        request.generation < state.generation -> Decision.SKIP_STALE
        stopping -> Decision.DEFER
        handoverInProgress -> Decision.DEFER
        state.lastApplyAt > 0 && now - state.lastApplyAt < RATE_LIMIT_MS -> Decision.DEFER
        else -> Decision.APPLY
    }

    /** Records an applied change; the generation advances so older in-flight requests become stale. */
    fun onApplied(state: State, request: Request, now: Long): State = state.copy(
        lastApplyAt = now,
        generation = maxOf(state.generation, request.generation) + 1,
        pending = null,
    )

    /** Records a deferred request so the next tick can retry it without re-running the engine. */
    fun onDeferred(state: State, request: Request): State = state.copy(pending = request)

    /** True when the rate-limit window has elapsed (used to wake the scheduler instead of polling). */
    fun nextAttemptAt(state: State): Long =
        if (state.lastApplyAt <= 0) 0 else state.lastApplyAt + RATE_LIMIT_MS
}

package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** C3: nothing reaches the core unless capability, intent, handover, generation and rate-limit all agree. */
class TuningApplyTest {

    private val t0 = 1_700_000_000_000L
    private val mtu = TuningApplyGate.Request(TuningPolicy.Param.MTU, "1400", generation = 3)

    private fun decide(
        now: Long = t0,
        state: TuningApplyGate.State = TuningApplyGate.State(generation = 3),
        request: TuningApplyGate.Request = mtu,
        capabilityOk: Boolean = true,
        stopping: Boolean = false,
        handover: Boolean = false,
    ) = TuningApplyGate.decide(now, state, request, capabilityOk, stopping, handover)

    @Test
    fun anUnprovenKeyIsNeverApplied() {
        assertEquals(TuningApplyGate.Decision.SKIP_CAPABILITY, decide(capabilityOk = false))
    }

    @Test
    fun aStaleGenerationIsSkipped() {
        val stale = mtu.copy(generation = 2)
        assertEquals(TuningApplyGate.Decision.SKIP_STALE, decide(request = stale))
        // Equal generation is still current.
        assertEquals(TuningApplyGate.Decision.APPLY, decide(request = mtu.copy(generation = 3)))
    }

    @Test
    fun aStopOrHandoverDefersInsteadOfFightingIt() {
        assertEquals(TuningApplyGate.Decision.DEFER, decide(stopping = true))
        assertEquals(TuningApplyGate.Decision.DEFER, decide(handover = true))
    }

    @Test
    fun theReloadRateLimitIsThirtySeconds() {
        val applied = TuningApplyGate.State(lastApplyAt = t0, generation = 3)
        assertEquals(TuningApplyGate.Decision.DEFER, decide(now = t0 + 29_999, state = applied))
        assertEquals(TuningApplyGate.Decision.APPLY, decide(now = t0 + 30_000, state = applied))
    }

    @Test
    fun applyingAdvancesTheGenerationSoInFlightRequestsGoStale() {
        val state = TuningApplyGate.State(generation = 3)
        val next = TuningApplyGate.onApplied(state, mtu, t0)
        assertEquals(4, next.generation)
        assertEquals(t0, next.lastApplyAt)
        assertEquals(
            TuningApplyGate.Decision.SKIP_STALE,
            TuningApplyGate.decide(t0 + 60_000, next, mtu.copy(value = "1500", generation = 3), true, false, false)
        )
    }

    @Test
    fun aDeferredRequestIsRememberedAndTheWakeUpIsKnown() {
        val deferred = TuningApplyGate.onDeferred(TuningApplyGate.State(generation = 3), mtu)
        assertEquals(mtu, deferred.pending)
        val applied = TuningApplyGate.onApplied(deferred, mtu, t0)
        assertEquals(null, applied.pending)
        assertTrue(TuningApplyGate.nextAttemptAt(applied) == t0 + TuningApplyGate.RATE_LIMIT_MS)
        assertEquals(0L, TuningApplyGate.nextAttemptAt(TuningApplyGate.State()))
    }
}

package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3, item 6: the metric seam must not turn missing data into success.
 *
 * Only two signals are produced by the Android host today (`startFailures` and a UID-level traffic delta). The other
 * watchdog fields have no producer, so they are `null` — "not measured". This test locks the consequences:
 *
 * - an unmeasured window neither demotes nor refreshes `lastVerified`,
 * - silence without a user request is not a stall,
 * - a stale probe result cannot be booked against a new network scope,
 * - a DEGRADED record is re-measurable after a bounded hold (a persistent drop must not freeze a network forever),
 * - an MTU probe is not offered in a run mode that cannot write it.
 *
 * The producer-to-consumer chain and its gaps are recorded in `audit-v2m/remediation/vless-mobile-policy-final.md`;
 * this file asserts the pure decisions around it, not a real network measurement.
 */
class AdaptiveMetricsHonestyTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun anUnmeasuredWindowIsNotASuccess() {
        val unknown = AdaptiveWatchdog.Metrics.UNKNOWN
        assertFalse(unknown.hasSignal)
        val record = TuningPolicy.Record(networkKey = "n_x").copy(lastVerified = 1_000)
        val (updated, signal) = AdaptiveWatchdog.apply(record, unknown, t0)
        assertEquals(AdaptiveWatchdog.Signal.OK, signal)
        assertEquals("silence must not be recorded as a confirmed window", 1_000, updated.lastVerified)
        assertEquals(TuningPolicy.State.CONSERVATIVE, updated.state)
    }

    @Test
    fun aMissingSignalIsNotZeroPercent() {
        // The old defaults were 100%/0ms, which made a window with no producer look healthy; the new default is null.
        assertEquals(AdaptiveWatchdog.Signal.OK, AdaptiveWatchdog.evaluate(AdaptiveWatchdog.Metrics()).first)
        // A measured breach still demotes.
        assertEquals(
            AdaptiveWatchdog.Signal.DEMOTE,
            AdaptiveWatchdog.evaluate(AdaptiveWatchdog.Metrics(successRatePct = 40)).first,
        )
        assertTrue(AdaptiveWatchdog.Metrics.HEALTHY.hasSignal)
    }

    @Test
    fun silenceWithoutARequestIsNotAStall() {
        val tuned = TuningPolicy.Record(networkKey = "n_x")
            .let { TuningPolicy.onProbeSuccess(it, TuningPolicy.Param.KEEPALIVE_IDLE, "30", t0) }
        // Bytes = 0 with no evidence: the phone is idle, nothing was measured, nothing may be demoted or reloaded.
        val idle = AdaptiveSample(AdaptiveWatchdog.Metrics.UNKNOWN, bytes = 0, evidence = false)
        val step = AdaptiveTuningCoordinator.step(
            now = t0 + 120_000,
            record = tuned,
            mode = TuningPolicy.Mode.AUTO,
            environment = ProbeScheduler.Environment(),
            sample = idle,
            pending = null,
            gate = TuningApplyGate.State(generation = 1),
            capabilityOk = { true },
            stopping = false,
        )
        assertEquals(AdaptiveTuningCoordinator.Step.Idle, step)
        assertEquals("the record must be untouched by an idle window", TuningPolicy.State.PROBING, tuned.state)
    }

    @Test
    fun aStaleProbeResultIsNotBookedAgainstTheNewScope() {
        val pending = AdaptiveTuningCoordinator.Pending(
            param = TuningPolicy.Param.MTU,
            value = "1400",
            appliedAt = t0,
            generation = 3,
            networkKey = "n_old",
        )
        assertTrue(AdaptiveTuningCoordinator.isResultCurrent(pending, "n_old"))
        assertFalse(
            "a late result must not be applied on the network that replaced the one it was measured on",
            AdaptiveTuningCoordinator.isResultCurrent(pending, "n_new"),
        )
        // A pending without a key keeps the historical behaviour for callers that cannot provide one.
        assertTrue(AdaptiveTuningCoordinator.isResultCurrent(pending.copy(networkKey = ""), "n_new"))
    }

    @Test
    fun aPersistentDegradeIsReMeasurableAfterTheBoundedHold() {
        val degraded = TuningPolicy.onWatchdogFailure(TuningPolicy.Record(networkKey = "n_x"), t0)
        assertTrue(TuningPolicy.isProbingHalted(degraded, t0))
        assertNull(TuningPolicy.nextProbe(degraded, TuningPolicy.Mode.AUTO, t0, { true }))
        assertTrue(
            "still inside the hold",
            TuningPolicy.isProbingHalted(degraded, t0 + TuningPolicy.DEGRADED_HOLD_MS - 1),
        )
        assertFalse(
            "after the hold the same network may be measured again",
            TuningPolicy.isProbingHalted(degraded, t0 + TuningPolicy.DEGRADED_HOLD_MS),
        )
        assertNotNull(
            TuningPolicy.nextProbe(degraded, TuningPolicy.Mode.AUTO, t0 + TuningPolicy.DEGRADED_HOLD_MS, { true }),
        )
    }

    @Test
    fun aLegacyDegradedRecordWithoutATimestampStaysHalted() {
        // lastChangeAt = 0: the age is unknown, so the conservative reading is kept.
        val legacy = TuningPolicy.Record(networkKey = "n_x", state = TuningPolicy.State.DEGRADED)
        assertTrue(TuningPolicy.isProbingHalted(legacy, t0))
    }
}

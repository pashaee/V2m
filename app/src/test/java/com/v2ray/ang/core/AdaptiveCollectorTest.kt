package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F4: the real collector must produce TTFB / stall / success-rate / loss-proxy from real events, and must still
 * never turn a missing measurement into a healthy window.
 *
 * The window is pure ([AdaptiveSignals]) and the clock is injected, so a day of link behaviour runs in microseconds.
 * The Android part ([AdaptiveMetricsCollector]) only feeds these functions.
 */
class AdaptiveCollectorTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun aRateNeedsMoreThanOneSample() {
        var signals = AdaptiveSignals.recordConnect(AdaptiveSignals.EMPTY, success = true, now = t0)
        assertNull("one attempt is not a rate", AdaptiveSignals.metrics(signals, t0).successRatePct)

        signals = AdaptiveSignals.recordConnect(signals, success = true, now = t0 + 1_000)
        assertEquals(100, AdaptiveSignals.metrics(signals, t0 + 1_000).successRatePct)

        signals = AdaptiveSignals.recordConnect(signals, success = false, now = t0 + 2_000)
        assertEquals(66, AdaptiveSignals.metrics(signals, t0 + 2_000).successRatePct)
    }

    @Test
    fun theLossProxyComesFromFailedProbes() {
        var signals = AdaptiveSignals.recordProbe(AdaptiveSignals.EMPTY, delayMs = 900, now = t0)
        assertNull("one probe is not a rate", AdaptiveSignals.metrics(signals, t0).lossPct)

        signals = AdaptiveSignals.recordProbe(signals, delayMs = -1, now = t0 + 1_000)
        assertEquals(50, AdaptiveSignals.metrics(signals, t0 + 1_000).lossPct)

        signals = AdaptiveSignals.recordProbe(signals, delayMs = -1, now = t0 + 2_000)
        assertEquals(66, AdaptiveSignals.metrics(signals, t0 + 2_000).lossPct)
    }

    @Test
    fun aFailedProbeKeepsTheLastGoodTtfbUntilItGoesStale() {
        var signals = AdaptiveSignals.recordProbe(AdaptiveSignals.EMPTY, delayMs = 850, now = t0)
        signals = AdaptiveSignals.recordProbe(signals, delayMs = -1, now = t0 + 1_000)
        assertEquals(850L, AdaptiveSignals.metrics(signals, t0 + 1_000).ttfbMs)
        assertNull(
            "a TTFB measured ten minutes ago is not a measurement of this window",
            AdaptiveSignals.metrics(signals, t0 + AdaptiveSignals.TTFB_TTL_MS + 1).ttfbMs
        )
    }

    @Test
    fun anIdleLinkIsNeverAStall() {
        assertNull("no traffic yet: silence is not a stall", AdaptiveSignals.stallMs(t0, lastByteAt = 0, movedBytes = 0))
        assertNull("bytes moved", AdaptiveSignals.stallMs(t0, lastByteAt = t0 - 60_000, movedBytes = 10))
        assertNull(
            "below the watchdog threshold",
            AdaptiveSignals.stallMs(t0, lastByteAt = t0 - 1_000, movedBytes = 0)
        )
        assertEquals(60_000L, AdaptiveSignals.stallMs(t0, lastByteAt = t0 - 60_000, movedBytes = 0))
    }

    @Test
    fun theWindowRollsOverSoOldFailuresDoNotStick() {
        var signals = AdaptiveSignals.recordConnect(AdaptiveSignals.EMPTY, success = false, now = t0)
        signals = AdaptiveSignals.recordConnect(signals, success = false, now = t0 + 1_000)
        assertEquals(0, AdaptiveSignals.metrics(signals, t0 + 1_000).successRatePct)

        val later = t0 + AdaptiveSignals.WINDOW_MS + 1
        assertNull("a new window has no samples yet", AdaptiveSignals.metrics(signals, later).successRatePct)
    }

    @Test
    fun anEmptyWindowIsNotHealthy() {
        val metrics = AdaptiveSignals.metrics(AdaptiveSignals.EMPTY, t0)
        assertFalse(metrics.hasSignal)
        assertEquals(AdaptiveWatchdog.Signal.OK, AdaptiveWatchdog.evaluate(metrics).first)
        assertNull(metrics.successRatePct)
        assertNull(metrics.ttfbMs)
        assertNull(metrics.lossPct)
        assertNull(metrics.stalledMs)
    }

    @Test
    fun theRichSignalsReachTheWatchdogDecisions() {
        // 2 failed probes -> 100% loss -> demote
        var signals = AdaptiveSignals.recordProbe(AdaptiveSignals.EMPTY, delayMs = -1, now = t0)
        signals = AdaptiveSignals.recordProbe(signals, delayMs = -1, now = t0 + 1_000)
        val lossy = AdaptiveSignals.metrics(signals, t0 + 1_000)
        assertEquals(100, lossy.lossPct)
        assertEquals(AdaptiveWatchdog.Signal.DEMOTE, AdaptiveWatchdog.evaluate(lossy).first)

        // a TTFB spike demotes
        var slow = AdaptiveSignals.recordProbe(AdaptiveSignals.EMPTY, delayMs = 9_000, now = t0)
        slow = AdaptiveSignals.recordProbe(slow, delayMs = 9_000, now = t0 + 1_000)
        assertEquals(9_000L, AdaptiveSignals.metrics(slow, t0 + 1_000).ttfbMs)
        assertEquals(
            AdaptiveWatchdog.Signal.DEMOTE,
            AdaptiveWatchdog.evaluate(AdaptiveSignals.metrics(slow, t0 + 1_000)).first
        )

        // a clean rich window is a confirmation, never a trigger
        var good = AdaptiveSignals.recordConnect(AdaptiveSignals.EMPTY, success = true, now = t0)
        good = AdaptiveSignals.recordConnect(good, success = true, now = t0 + 1_000)
        val healthy = AdaptiveSignals.metrics(good, t0 + 1_000)
        assertTrue(healthy.hasSignal)
        assertEquals(AdaptiveWatchdog.Signal.OK, AdaptiveWatchdog.evaluate(healthy).first)
    }

    @Test
    fun aProbeIsResolvedAsFailedWhenTheWindowShowsLoss() {
        var signals = AdaptiveSignals.recordProbe(AdaptiveSignals.EMPTY, delayMs = -1, now = t0)
        signals = AdaptiveSignals.recordProbe(signals, delayMs = -1, now = t0 + 1_000)
        val now = t0 + AdaptiveTuningCoordinator.OBSERVE_MS
        val sample = AdaptiveSample(AdaptiveSignals.metrics(signals, now), bytes = 0, evidence = false)
        val pending = AdaptiveTuningCoordinator.Pending(
            param = TuningPolicy.Param.MTU,
            value = "1400",
            appliedAt = t0,
            generation = 1,
        )
        val step = AdaptiveTuningCoordinator.step(
            now = now,
            record = TuningPolicy.Record(networkKey = "n_test"),
            mode = TuningPolicy.Mode.AUTO,
            environment = ProbeScheduler.Environment(),
            sample = sample,
            pending = pending,
            gate = TuningApplyGate.State(generation = 1),
            capabilityOk = { true },
            stopping = false,
        )
        assertEquals(AdaptiveTuningCoordinator.Step.Resolve(success = false), step)
    }

    @Test
    fun aStallIsNeverInferredFromTheWindowAlone() {
        // metrics() never invents a stall; the collector attaches it only while a probe is under observation.
        assertNull(AdaptiveSignals.metrics(AdaptiveSignals.EMPTY, t0).stalledMs)
        assertNull(
            AdaptiveSignals.metrics(
                AdaptiveSignals.recordConnect(AdaptiveSignals.EMPTY, success = true, now = t0),
                t0
            ).stalledMs
        )
    }

    @Test
    fun theSignalSnapshotRoundTripsAndNeverThrows() {
        val signals = AdaptiveSignals.recordProbe(
            AdaptiveSignals.recordConnect(AdaptiveSignals.EMPTY, success = true, now = t0),
            delayMs = 700,
            now = t0 + 10,
        )
        val decoded = AdaptiveSignals.decode(AdaptiveSignals.encode(signals))
        assertEquals(signals.attempts, decoded.attempts)
        assertEquals(signals.successes, decoded.successes)
        assertEquals(signals.probeAttempts, decoded.probeAttempts)
        assertEquals(signals.ttfbMs, decoded.ttfbMs)
        assertEquals(AdaptiveSignals.EMPTY, AdaptiveSignals.decode("{not json"))
        assertEquals(AdaptiveSignals.EMPTY, AdaptiveSignals.decode(null))
    }
}

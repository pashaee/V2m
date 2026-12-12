package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C3/P2.4: a breached metric degrades the record and stops probing; a healthy window only confirms. */
class WatchdogDemoteTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun aHealthyWindowIsOk() {
        val (signal, reason) = AdaptiveWatchdog.evaluate(AdaptiveWatchdog.Metrics.HEALTHY)
        assertEquals(AdaptiveWatchdog.Signal.OK, signal)
        assertEquals(null, reason)
    }

    @Test
    fun eachSignalDemotesWithAReason() {
        listOf(
            AdaptiveWatchdog.Metrics(startFailures = 2) to "start",
            AdaptiveWatchdog.Metrics(stalledMs = 20_000) to "no bytes",
            AdaptiveWatchdog.Metrics(successRatePct = 40) to "success rate",
            AdaptiveWatchdog.Metrics(ttfbMs = 9_000) to "TTFB",
            AdaptiveWatchdog.Metrics(cfErrors = 10) to "CF errors",
        ).forEach { (metrics, expected) ->
            val (signal, reason) = AdaptiveWatchdog.evaluate(metrics)
            assertEquals("$metrics", AdaptiveWatchdog.Signal.DEMOTE, signal)
            assertNotNull(reason)
            assertTrue(reason!!.contains(expected))
        }
    }

    @Test
    fun aDemoteDegradesAndHaltsProbing() {
        val record = TuningPolicy.Record(networkKey = "n_x")
        val (updated, signal) = AdaptiveWatchdog.apply(record, AdaptiveWatchdog.Metrics(stalledMs = 30_000), t0)
        assertEquals(AdaptiveWatchdog.Signal.DEMOTE, signal)
        assertEquals(TuningPolicy.State.DEGRADED, updated.state)
        assertTrue(TuningPolicy.isProbingHalted(updated))
        assertEquals(1, updated.failureCount)
    }

    @Test
    fun aHealthyWindowNeverAdvancesTheEngineOnItsOwn() {
        val tuned = TuningPolicy.Record(networkKey = "n_x")
            .let { TuningPolicy.onProbeSuccess(it, TuningPolicy.Param.MTU, "1400", t0) }
        val (updated, signal) = AdaptiveWatchdog.apply(tuned, AdaptiveWatchdog.Metrics.HEALTHY, t0 + 60_000)
        assertEquals(AdaptiveWatchdog.Signal.OK, signal)
        // Confidence must not increase: "nothing broke" is not evidence that the last probe helped.
        assertEquals(tuned.confidence, updated.confidence)
        assertEquals(tuned.values, updated.values)
        assertEquals(t0 + 60_000, updated.lastVerified)
    }

    @Test
    fun thresholdsAreInclusiveAtTheBoundary() {
        val thresholds = AdaptiveWatchdog.Thresholds()
        assertEquals(
            AdaptiveWatchdog.Signal.OK,
            AdaptiveWatchdog.evaluate(AdaptiveWatchdog.Metrics(successRatePct = thresholds.minSuccessRatePct)).first
        )
        assertEquals(
            AdaptiveWatchdog.Signal.DEMOTE,
            AdaptiveWatchdog.evaluate(AdaptiveWatchdog.Metrics(ttfbMs = thresholds.maxTtfbMs + 1)).first
        )
    }
}

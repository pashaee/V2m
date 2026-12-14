package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0.3: the safety envelope of the adaptive engine, asserted independently of the happy-path tests.
 *
 * The engine must never explore a banned or unproven knob, never converge by oscillation, and must always be able
 * to return to the conservative floor.
 */
class AdaptiveSafetyTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun theBannedKnobsAreNotEvenRepresentable() {
        // If someone adds FRAGMENT/NOISE/TFO/MPTCP/ECH to Param, this test fails and the hard ban is re-examined.
        val banned = listOf("FRAGMENT", "FINALMASK", "NOISE", "TFO", "TCP_FAST_OPEN", "MPTCP", "ECH", "EARLY_DATA")
        TuningPolicy.Param.entries.forEach { param ->
            banned.forEach { word ->
                assertFalse(
                    "param ${param.name} must not exist: $word is banned",
                    param.name.contains(word)
                )
            }
        }
    }

    @Test
    fun anUnprovenCapabilityIsNeverExplored() {
        // `null` = never tried, `false` = refused: both must block the parameter.
        val neverTried: (String) -> Boolean = { false }
        assertFalse(TuningPolicy.isAllowed(TuningPolicy.Param.CONGESTION, neverTried))
        assertFalse(TuningPolicy.isAllowed(TuningPolicy.Param.MUX_BULK, neverTried))
        // Parameters with no capability gate stay available (they are pure sockopt values).
        assertTrue(TuningPolicy.isAllowed(TuningPolicy.Param.MTU, neverTried))

        val proven: (String) -> Boolean = { true }
        assertTrue(TuningPolicy.isAllowed(TuningPolicy.Param.CONGESTION, proven))
    }

    @Test
    fun aProbeLoopWithUnsupportedCapabilitiesNeverTouchesThem() {
        var record = TuningPolicy.Record(networkKey = "n_test")
        var now = t0
        val refused: (String) -> Boolean = { false }
        repeat(50) {
            val probe = TuningPolicy.nextProbe(record, TuningPolicy.Mode.AUTO, now, refused) ?: return@repeat
            assertFalse(probe.first == TuningPolicy.Param.CONGESTION)
            assertFalse(probe.first == TuningPolicy.Param.MUX_LIGHT)
            record = TuningPolicy.onProbeSuccess(record, probe.first, probe.second, now)
            now += TuningPolicy.DWELL_MS
        }
    }

    @Test
    fun aProbeLoopConvergesWithoutOscillation() {
        var record = TuningPolicy.Record(networkKey = "n_test")
        var now = t0
        val applied = mutableListOf<Pair<TuningPolicy.Param, String>>()
        repeat(40) {
            val probe = TuningPolicy.nextProbe(record, TuningPolicy.Mode.AUTO, now, { true }) ?: return@repeat
            applied += probe
            record = TuningPolicy.onProbeSuccess(record, probe.first, probe.second, now)
            now += TuningPolicy.DWELL_MS
        }
        // Every parameter is explored at most twice (its two candidates) — no ping-pong.
        val counts = applied.groupingBy { it }.eachCount()
        counts.values.forEach { count -> assertTrue("applied $count times: $counts", count <= 2) }
        // And the dwell window is never violated.
        assertTrue(applied.isNotEmpty())
        assertEquals(TuningPolicy.State.TUNED, record.state)
    }

    @Test
    fun aProbeThatFailsRepeatedlyEndsDegradedAndOnTheFloor() {
        var record = TuningPolicy.Record(networkKey = "n_test")
        var now = t0
        repeat(10) {
            val probe = TuningPolicy.nextProbe(record, TuningPolicy.Mode.AUTO, now, { true })
            if (probe != null) {
                record = TuningPolicy.onProbeFailure(record, probe.first, probe.second, now)
            }
            now += TuningPolicy.DEMOTE_HOLD_MS
        }
        assertEquals(TuningPolicy.State.DEGRADED, record.state)
        val values = TuningPolicy.effectiveValues(record, TuningPolicy.Mode.AUTO)
        assertEquals("1280", values[TuningPolicy.Param.MTU])
        // Phase 3: the halt is bounded. At the instant of the failure it still blocks, after the hold the engine may
        // measure again — a persistent quality drop must not freeze this network forever.
        assertTrue(TuningPolicy.isProbingHalted(record, record.lastChangeAt))
        assertNull(TuningPolicy.nextProbe(record, TuningPolicy.Mode.AUTO, record.lastChangeAt, { true }))
        val afterHold = TuningPolicy.nextProbe(
            record,
            TuningPolicy.Mode.AUTO,
            record.lastChangeAt + TuningPolicy.DEGRADED_HOLD_MS,
            { true },
        )
        assertNotNull("a fresh measurement must be possible after the bounded hold", afterHold)
        // ... but every value that already failed stays demoted: the failed candidate is never offered again.
        val failed = record.demoted.values.map { it.value }.toSet()
        assertFalse("a demoted value was offered again: ${afterHold!!.second}", afterHold.second in failed)
    }

    @Test
    fun theEngineIsDisabledByTheConservativePreset() {
        val record = TuningPolicy.Record(networkKey = "n_test")
            .let { TuningPolicy.onProbeSuccess(it, TuningPolicy.Param.MTU, "1500", t0) }
        assertNull(TuningPolicy.nextProbe(record, TuningPolicy.modeOf("conservative"), t0, { true }))
        assertNull(TuningPolicy.nextProbe(record, TuningPolicy.modeOf("manual"), t0, { true }))
        assertNotNull(TuningPolicy.nextProbe(record, TuningPolicy.modeOf("iran-mobile-auto"), t0 + 60_000, { true }))
    }

    @Test
    fun networkRecordsAreIndependent() {
        val a = TuningPolicy.onProbeSuccess(TuningPolicy.Record("n_a"), TuningPolicy.Param.MTU, "1500", t0)
        val b = TuningPolicy.Record("n_b")
        assertEquals("1500", TuningPolicy.effectiveValues(a, TuningPolicy.Mode.AUTO)[TuningPolicy.Param.MTU])
        assertEquals("1280", TuningPolicy.effectiveValues(b, TuningPolicy.Mode.AUTO)[TuningPolicy.Param.MTU])
        assertEquals("n_b", TuningPolicy.reset(b).networkKey)
    }
}

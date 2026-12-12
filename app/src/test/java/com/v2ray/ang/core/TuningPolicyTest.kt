package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2.2/P2.3: the adaptive state machine.
 *
 * Every guarantee is time-driven, so a whole day of probing fits in one test.
 */
class TuningPolicyTest {

    private val key = "n_abcdef123456"
    private val t0 = 1_700_000_000_000L
    private val hour = TuningPolicy.HOUR_MS

    /** Every capability is proven, so the policy itself is under test. */
    private val allSupported: (String) -> Boolean = { true }

    private fun record() = TuningPolicy.Record(networkKey = key)

    @Test
    fun aFreshNetworkStartsConservative() {
        val record = record()
        assertEquals(TuningPolicy.State.CONSERVATIVE, record.state)
        assertEquals(0, record.confidence)
        val values = TuningPolicy.effectiveValues(record, TuningPolicy.Mode.AUTO)
        assertEquals("1280", values[TuningPolicy.Param.MTU])
        assertEquals("20", values[TuningPolicy.Param.KEEPALIVE_IDLE])
        assertEquals("cubic", values[TuningPolicy.Param.CONGESTION])
    }

    @Test
    fun oneParameterPerProbe() {
        val probe = TuningPolicy.nextProbe(record(), TuningPolicy.Mode.AUTO, t0, allSupported)
        assertNotNull(probe)
        assertEquals(TuningPolicy.Param.MTU, probe!!.first)
        assertEquals("1400", probe.second)
    }

    @Test
    fun dwellBlocksBackToBackProbes() {
        val first = TuningPolicy.nextProbe(record(), TuningPolicy.Mode.AUTO, t0, allSupported)!!
        val afterSuccess = TuningPolicy.onProbeSuccess(record(), first.first, first.second, t0)
        assertNull(
            "the next probe must wait for the dwell window",
            TuningPolicy.nextProbe(afterSuccess, TuningPolicy.Mode.AUTO, t0 + 30_000, allSupported)
        )
        assertNotNull(
            TuningPolicy.nextProbe(afterSuccess, TuningPolicy.Mode.AUTO, t0 + TuningPolicy.DWELL_MS, allSupported)
        )
    }

    @Test
    fun conservativeAndManualNeverProbe() {
        assertNull(TuningPolicy.nextProbe(record(), TuningPolicy.Mode.CONSERVATIVE, t0, allSupported))
        assertNull(TuningPolicy.nextProbe(record(), TuningPolicy.Mode.MANUAL, t0, allSupported))
        assertFalse(TuningPolicy.canProbe(record(), TuningPolicy.Mode.CONSERVATIVE, t0))
    }

    @Test
    fun aFailedValueIsDemotedAndHeld() {
        val failed = TuningPolicy.onProbeFailure(record(), TuningPolicy.Param.MTU, "1400", t0)
        assertTrue(failed.values.isEmpty())
        assertEquals("1400", failed.demoted[TuningPolicy.Param.MTU]?.value)

        // Inside the hold, MTU is skipped and the next parameter is explored instead.
        val next = TuningPolicy.nextProbe(failed, TuningPolicy.Mode.AUTO, t0 + TuningPolicy.DWELL_MS, allSupported)!!
        assertFalse(next.first == TuningPolicy.Param.MTU)

        // After the hold it may be retried (with the other candidate).
        val afterHold = TuningPolicy.nextProbe(
            failed,
            TuningPolicy.Mode.AUTO,
            t0 + TuningPolicy.DEMOTE_HOLD_MS + TuningPolicy.DWELL_MS,
            allSupported
        )!!
        assertEquals(TuningPolicy.Param.MTU, afterHold.first)
        assertEquals("1500", afterHold.second)
    }

    @Test
    fun aDemotedValueIsNotApplied() {
        val record = record()
            .let { TuningPolicy.onProbeSuccess(it, TuningPolicy.Param.MTU, "1400", t0) }
            .let { TuningPolicy.onProbeFailure(it, TuningPolicy.Param.MTU, "1400", t0 + 60_000) }
        val values = TuningPolicy.effectiveValues(record, TuningPolicy.Mode.AUTO)
        assertEquals("1280", values[TuningPolicy.Param.MTU])
    }

    @Test
    fun twoSuccessesMakeTheValueSticky() {
        val record = record()
            .let { TuningPolicy.onProbeSuccess(it, TuningPolicy.Param.MTU, "1400", t0) }
            .let { TuningPolicy.onProbeSuccess(it, TuningPolicy.Param.KEEPALIVE_IDLE, "30", t0 + 60_000) }
        assertEquals(TuningPolicy.State.TUNED, record.state)
        assertEquals(2, record.confidence)
        val values = TuningPolicy.effectiveValues(record, TuningPolicy.Mode.AUTO)
        assertEquals("1400", values[TuningPolicy.Param.MTU])
        assertEquals("30", values[TuningPolicy.Param.KEEPALIVE_IDLE])
    }

    @Test
    fun theHourlyBudgetIsEnforcedAndResets() {
        var record = record()
        repeat(TuningPolicy.budgetPerHour(TuningPolicy.Mode.AUTO)) { index ->
            record = record.copy(
                probesThisHour = index + 1,
                hourBucket = TuningPolicy.hourBucket(t0),
                lastChangeAt = 0,
            )
        }
        assertFalse(TuningPolicy.canProbe(record, TuningPolicy.Mode.AUTO, t0 + 1_000))
        // Next hour: a fresh budget.
        assertTrue(TuningPolicy.canProbe(record, TuningPolicy.Mode.AUTO, t0 + hour + 1_000))
    }

    @Test
    fun aLowBatteryOrDozeStopsProbing() {
        assertFalse(TuningPolicy.canProbe(record(), TuningPolicy.Mode.AUTO, t0, batteryOk = false))
    }

    @Test
    fun aWatchdogFailureDegradesAndHaltsProbing() {
        val degraded = TuningPolicy.onWatchdogFailure(record(), t0)
        assertEquals(TuningPolicy.State.DEGRADED, degraded.state)
        assertTrue(TuningPolicy.isProbingHalted(degraded))
        assertNull(TuningPolicy.nextProbe(degraded, TuningPolicy.Mode.AUTO, t0 + hour, allSupported))
        // A manual reset brings it back to the floor.
        assertEquals(TuningPolicy.State.CONSERVATIVE, TuningPolicy.reset(degraded).state)
    }

    @Test
    fun turningAdaptationOffReturnsToTheFloorImmediately() {
        val record = record().let { TuningPolicy.onProbeSuccess(it, TuningPolicy.Param.MTU, "1500", t0) }
        assertEquals("1500", TuningPolicy.effectiveValues(record, TuningPolicy.Mode.AUTO)[TuningPolicy.Param.MTU])
        assertEquals(
            "1280",
            TuningPolicy.effectiveValues(record, TuningPolicy.Mode.CONSERVATIVE)[TuningPolicy.Param.MTU]
        )
    }

    @Test
    fun presetsMapToModesAndDefaultSafely() {
        assertEquals(TuningPolicy.Mode.AUTO, TuningPolicy.modeOf("iran-mobile-auto"))
        assertEquals(TuningPolicy.Mode.CONSERVATIVE, TuningPolicy.modeOf("conservative"))
        assertEquals(TuningPolicy.Mode.AGGRESSIVE, TuningPolicy.modeOf("aggressive"))
        assertEquals(TuningPolicy.Mode.MANUAL, TuningPolicy.modeOf("manual"))
        assertEquals(TuningPolicy.Mode.AUTO, TuningPolicy.modeOf(null))
        assertEquals(TuningPolicy.Mode.AUTO, TuningPolicy.modeOf("garbage"))
        assertTrue(TuningPolicy.isAdaptive(TuningPolicy.Mode.AUTO))
        assertFalse(TuningPolicy.isAdaptive(TuningPolicy.Mode.CONSERVATIVE))
        assertEquals(4, TuningPolicy.PRESETS.size)
    }

    @Test
    fun aggressiveTradesDwellForSpeedButNeverSafety() {
        assertTrue(TuningPolicy.dwellMs(TuningPolicy.Mode.AGGRESSIVE) < TuningPolicy.dwellMs(TuningPolicy.Mode.AUTO))
        assertTrue(
            TuningPolicy.budgetPerHour(TuningPolicy.Mode.AGGRESSIVE) >
                    TuningPolicy.budgetPerHour(TuningPolicy.Mode.AUTO)
        )
        assertEquals(0, TuningPolicy.budgetPerHour(TuningPolicy.Mode.MANUAL))
    }

    @Test
    fun aBaselineOverrideIsRespected() {
        val baseline = TuningPolicy.Baseline(mtu = 1360, keepaliveIdle = 15)
        val values = TuningPolicy.effectiveValues(record(), TuningPolicy.Mode.AUTO, baseline)
        assertEquals("1360", values[TuningPolicy.Param.MTU])
        assertEquals("15", values[TuningPolicy.Param.KEEPALIVE_IDLE])
    }
}

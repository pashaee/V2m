package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C3: exploration never runs in the situations that only cost battery. */
class ProbeSchedulerTest {

    private val t0 = 1_700_000_000_000L
    private val allSupported: (String) -> Boolean = { true }
    private val fresh = TuningPolicy.Record(networkKey = "n_abc")

    private fun plan(
        env: ProbeScheduler.Environment,
        mode: TuningPolicy.Mode = TuningPolicy.Mode.AUTO,
        record: TuningPolicy.Record = fresh,
        now: Long = t0,
    ) = ProbeScheduler.plan(record, mode, now, env, allSupported)

    @Test
    fun theFirstProbeIsTheSafestImprovement() {
        val first = plan(ProbeScheduler.Environment())
        assertNotNull(first)
        assertEquals(TuningPolicy.Param.MTU, first!!.param)
        assertEquals("1400", first.value)
    }

    @Test
    fun aLowBatteryOrDozeOrScreenOffStopsExploration() {
        assertNull(plan(ProbeScheduler.Environment(batteryOk = false)))
        assertNull(plan(ProbeScheduler.Environment(dozing = true)))
        assertNull(plan(ProbeScheduler.Environment(screenOn = false)))
        assertTrue(ProbeScheduler.Environment().permitsProbing)
    }

    @Test
    fun aStopOrHandoverIsNeverInterrupted() {
        assertNull(plan(ProbeScheduler.Environment(stopping = true)))
        assertNull(plan(ProbeScheduler.Environment(handoverInProgress = true)))
    }

    @Test
    fun thePresetAndTheHourlyBudgetStillApply() {
        assertNull(plan(ProbeScheduler.Environment(), mode = TuningPolicy.Mode.CONSERVATIVE))
        val spent = fresh.copy(
            probesThisHour = TuningPolicy.budgetPerHour(TuningPolicy.Mode.AUTO),
            hourBucket = TuningPolicy.hourBucket(t0),
        )
        assertNull(plan(ProbeScheduler.Environment(), record = spent))
    }

    @Test
    fun anUnprovenCapabilityIsNotScheduled() {
        val muxOnly = TuningPolicy.Record(networkKey = "n_abc").copy(
            values = mapOf(
                TuningPolicy.Param.MTU to "1400",
                TuningPolicy.Param.KEEPALIVE_IDLE to "30",
                TuningPolicy.Param.KEEPALIVE_INTERVAL to "15",
                TuningPolicy.Param.HANDSHAKE_TIMEOUT to "10",
                TuningPolicy.Param.CONN_IDLE to "120",
                TuningPolicy.Param.FAKE_DNS to "true",
            )
        )
        // The next candidate without a capability gate would be AETHER_MODE; with every gated key refused the plan
        // must still be safe to execute.
        val planned = ProbeScheduler.plan(
            muxOnly,
            TuningPolicy.Mode.AUTO,
            t0 + TuningPolicy.DWELL_MS,
            ProbeScheduler.Environment(),
            { false }
        )
        assertTrue(planned == null || planned.param != TuningPolicy.Param.CONGESTION)
    }

    @Test
    fun everyRefusalIsExplainable() {
        assertTrue(ProbeScheduler.explain(fresh, TuningPolicy.Mode.AUTO, t0, ProbeScheduler.Environment(stopping = true)).contains("stopping"))
        assertTrue(ProbeScheduler.explain(fresh, TuningPolicy.Mode.AUTO, t0, ProbeScheduler.Environment(dozing = true)).contains("dozing"))
        assertTrue(ProbeScheduler.explain(fresh, TuningPolicy.Mode.CONSERVATIVE, t0, ProbeScheduler.Environment()).contains("preset"))
        assertTrue(
            ProbeScheduler.explain(
                fresh.copy(state = TuningPolicy.State.DEGRADED),
                TuningPolicy.Mode.AUTO,
                t0,
                ProbeScheduler.Environment()
            ).contains("DEGRADED")
        )
        assertTrue(
            ProbeScheduler.explain(
                fresh.copy(lastChangeAt = t0),
                TuningPolicy.Mode.AUTO,
                t0 + 1_000,
                ProbeScheduler.Environment()
            ).contains("dwell")
        )
        assertTrue(ProbeScheduler.explain(fresh, TuningPolicy.Mode.AUTO, t0, ProbeScheduler.Environment()).isNotEmpty())
    }
}

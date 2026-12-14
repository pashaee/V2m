package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3, item 6 (MTU): a parameter may only be explored where the build can actually write it.
 *
 * The tuned MTU reaches the generated config in exactly one place — the Xray `tun` inbound
 * (`CoreConfigManager.configureInbounds` with `needTun()`). The HEV and root paths build their own YAML from the
 * stored setting, and the VpnService interface keeps the MTU it was established with. A probe there would reload the
 * core, spend the hourly budget and record a "success" for a value nothing applied, which is why the scheduler
 * refuses it instead.
 *
 * What is asserted here is the *decision*; the Android flag itself
 * (`isVpnMode() && !isUsingHevTun() && !isRootMode()`) is production wiring and needs a device.
 */
class TuningWritabilityTest {

    private val t0 = 1_700_000_000_000L

    private fun openRecord() = TuningPolicy.Record(networkKey = "n_x")

    @Test
    fun anMtuProbeIsOfferedWhenTheRunModeCanWriteIt() {
        val planned = ProbeScheduler.plan(
            record = openRecord(),
            mode = TuningPolicy.Mode.AUTO,
            now = t0,
            environment = ProbeScheduler.Environment(mtuWritable = true),
            verdict = { true },
        )
        assertEquals(TuningPolicy.Param.MTU, planned?.param)
    }

    @Test
    fun anMtuProbeIsSkippedWithoutSpendingBudgetWhenItCannotBeWritten() {
        val record = openRecord()
        val planned = ProbeScheduler.plan(
            record = record,
            mode = TuningPolicy.Mode.AUTO,
            now = t0,
            environment = ProbeScheduler.Environment(mtuWritable = false),
            verdict = { true },
        )
        // The next parameter in the ladder is offered instead; nothing was written to the record/budget.
        assertNotNull(planned)
        assertEquals(TuningPolicy.Param.KEEPALIVE_IDLE, planned?.param)
        assertEquals(0, record.probesThisHour)
        assertEquals(0L, record.lastChangeAt)
    }

    @Test
    fun mtuIsTheOnlyParameterLeftAndTheModeCannotWriteIt() {
        // Every other parameter already holds a value; MTU is the only candidate left.
        val settled = openRecord().copy(
            values = TuningPolicy.Param.entries
                .filter { it != TuningPolicy.Param.MTU }
                .associateWith { "1" },
        )
        assertNull(
            ProbeScheduler.plan(
                record = settled,
                mode = TuningPolicy.Mode.AUTO,
                now = t0,
                environment = ProbeScheduler.Environment(mtuWritable = false),
                verdict = { true },
            )
        )
        assertEquals(
            "the diagnostic string must name the run mode, not hide the reason",
            "MTU tuning is disabled in this run mode (HEV/root/proxy-only)",
            ProbeScheduler.explain(
                settled,
                TuningPolicy.Mode.AUTO,
                t0,
                ProbeScheduler.Environment(mtuWritable = false),
            ),
        )
    }

    @Test
    fun theWritableFlagNeverChangesWhatTheRecordEmits() {
        // A skipped probe must not alter the effective values: the conservative floor stays.
        val record = openRecord()
        ProbeScheduler.plan(
            record,
            TuningPolicy.Mode.AUTO,
            t0,
            ProbeScheduler.Environment(mtuWritable = false),
            { true },
        )
        assertEquals(
            "1280",
            TuningPolicy.effectiveValues(record, TuningPolicy.Mode.AUTO)[TuningPolicy.Param.MTU],
        )
    }

    @Test
    fun theMtuLadderStillHonoursTheLinkHint() {
        assertEquals(1400, MtuProbePolicy.clampToHint(1500, 1400))
        assertEquals(1280, MtuProbePolicy.clampToHint(1280, 1400))
        assertTrue("1280 is a floor, not a blackhole cure", MtuProbePolicy.isValid(1280))
        assertTrue("1500 is not always optimal", MtuProbePolicy.isValid(1500))
    }
}

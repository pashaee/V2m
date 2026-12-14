package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F4: fake DNS is automatic and per network.
 *
 * - adaptive mode turns it on without touching a toggle (local DNS must be on),
 * - a network whose `FAKE_DNS` value the watchdog demoted keeps it off there — and only there,
 * - the conservative/manual presets never auto-enable,
 * - the tunnel's own server hostname is never handed to the fake pool,
 * - the parameter is policy-driven, so it never spends the hourly probe budget.
 */
class FakeDnsAutoTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun adaptiveTurnsFakeDnsOnWithoutAToggle() {
        assertTrue(FakeDnsPolicy.isAutoActive(adaptive = true, demoted = false))
        assertTrue(
            FakeDnsPolicy.isActive(localDnsEnabled = true, userEnabled = false, tunedEnabled = false, autoEnabled = true)
        )
        // No DNS module, no fake DNS — the sniffer would advertise a pool that is not there.
        assertFalse(
            FakeDnsPolicy.isActive(localDnsEnabled = false, userEnabled = false, tunedEnabled = true, autoEnabled = true)
        )
        // The explicit user pref still works on its own.
        assertTrue(
            FakeDnsPolicy.isActive(localDnsEnabled = true, userEnabled = true, tunedEnabled = false, autoEnabled = false)
        )
    }

    @Test
    fun conservativeAndManualNeverAutoEnable() {
        assertFalse(FakeDnsPolicy.isAutoActive(adaptive = false, demoted = false))
        assertFalse(
            FakeDnsPolicy.isActive(localDnsEnabled = true, userEnabled = false, tunedEnabled = false, autoEnabled = false)
        )
    }

    @Test
    fun aNetworkThatBrokeKeepsItOff() {
        assertFalse(FakeDnsPolicy.isAutoActive(adaptive = true, demoted = true))
        assertFalse(
            FakeDnsPolicy.isActive(localDnsEnabled = true, userEnabled = false, tunedEnabled = false, autoEnabled = false)
        )
        // A demotion is per network: the same decision on another network is unaffected.
        assertTrue(FakeDnsPolicy.isAutoActive(adaptive = true, demoted = false))
    }

    @Test
    fun theServerHostIsNeverFaked() {
        val servers = FakeDnsPolicy.serverHosts(listOf("Edge.Example.com.", "10.0.0.1"))
        assertFalse(FakeDnsPolicy.mayFakeDomain("edge.example.com.", servers))
        assertFalse(FakeDnsPolicy.mayFakeDomain("10.0.0.1", servers))
        assertFalse(FakeDnsPolicy.mayFakeDomain("localhost", servers))
        assertTrue(FakeDnsPolicy.mayFakeDomain("cdn.example.net", servers))
    }

    @Test
    fun theParameterIsPolicyDrivenAndNeverProbed() {
        assertTrue(TuningPolicy.Param.FAKE_DNS in AdaptiveTuningCoordinator.POLICY_DRIVEN)

        val settled = AdaptiveTuningCoordinator.settleUnwirable(TuningPolicy.Record(networkKey = "n_test"))
        assertEquals(TuningPolicy.baselineValues()[TuningPolicy.Param.FAKE_DNS], settled.values[TuningPolicy.Param.FAKE_DNS])

        var record = settled
        var now = t0
        repeat(20) {
            val probe = TuningPolicy.nextProbe(record, TuningPolicy.Mode.AUTO, now, { true })
            if (probe != null) {
                assertNotEquals("fake DNS must not be probed", TuningPolicy.Param.FAKE_DNS, probe.first)
                record = TuningPolicy.onProbeSuccess(record, probe.first, probe.second, now)
            }
            now += TuningPolicy.DWELL_MS
        }
    }
}

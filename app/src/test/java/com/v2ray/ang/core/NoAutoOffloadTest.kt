package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No automatic offload: the adaptive engine may not spawn, prefer or explore Aether.
 *
 * This is a *negative* guard, so it asserts absence rather than behaviour: no parameter, no candidate value, no
 * automatic target. If someone re-adds `aetherMode` to the tuning space, this test fails before the change can ship.
 */
class NoAutoOffloadTest {

    @Test
    fun theEngineCannotEvenNameAether() {
        TuningPolicy.Param.entries.forEach { param ->
            assertFalse("${param.name} must not be an Aether knob", param.name.contains("AETHER", ignoreCase = true))
        }
    }

    @Test
    fun noCandidateValueIsAnAetherMode() {
        TuningPolicy.Param.entries.forEach { param ->
            TuningPolicy.candidates(param).forEach { value ->
                assertFalse("${param.name}=$value looks like an Aether mode", value == "h3" || value == "masque")
            }
        }
    }

    @Test
    fun theBaselineHasNoAetherMode() {
        TuningPolicy.baselineValues().forEach { (param, value) ->
            assertFalse("$param=$value looks like an Aether mode", value == "h3" || value == "masque")
        }
    }

    @Test
    fun aLongProbeLoopNeverYieldsAnAetherParameter() {
        var record = TuningPolicy.Record(networkKey = "n_test")
        var now = 1_700_000_000_000L
        repeat(60) {
            val probe = TuningPolicy.nextProbe(record, TuningPolicy.Mode.AUTO, now, { true })
            if (probe != null) {
                assertFalse(probe.first.name.contains("AETHER", ignoreCase = true))
                record = TuningPolicy.onProbeSuccess(record, probe.first, probe.second, now)
            }
            now += TuningPolicy.DWELL_MS
        }
    }

    @Test
    fun thePolicyIsExplicitAboutIt() {
        // A one-line, greppable statement of the rule for future reviewers.
        assertFalse(AetherRoutingPolicy.allowsAutomaticAetherTarget())
        assertTrue(AetherRoutingPolicy.AETHER_IS_SELECTABLE)
    }
}

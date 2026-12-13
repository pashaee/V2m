package com.v2ray.ang.core

import com.v2ray.ang.enums.EConfigType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The non-negotiable product rule: the adaptive engine only tunes technical parameters. It can never switch the
 * node or the transport, and it can never start Aether on its own.
 */
class NoNodeSwitchingTest {

    @Test
    fun theTuningSpaceHasNoNodeTransportOrAetherKnob() {
        val banned = listOf("NODE", "TRANSPORT", "AETHER", "PROFILE", "SERVER", "SELECT")
        TuningPolicy.Param.entries.forEach { param ->
            banned.forEach { word ->
                assertFalse("${param.name} must not exist: $word", param.name.contains(word, ignoreCase = true))
            }
        }
    }

    @Test
    fun theEngineCanOnlyEmitAParameterValue() {
        val step = AdaptiveTuningCoordinator.step(
            now = 1_700_000_000_000L,
            record = TuningPolicy.Record(networkKey = "n_test"),
            mode = TuningPolicy.Mode.AUTO,
            environment = ProbeScheduler.Environment(),
            sample = AdaptiveSample(AdaptiveWatchdog.Metrics.HEALTHY, bytes = 1024, evidence = true),
            pending = null,
            gate = TuningApplyGate.State(generation = 1),
            capabilityOk = { true },
            stopping = false,
        )
        assertTrue(step is AdaptiveTuningCoordinator.Step.Apply)
        val request = (step as AdaptiveTuningCoordinator.Step.Apply).request
        assertTrue(request.param in TuningPolicy.Param.entries)
        // A value is a number/boolean, never a share link or a profile identifier.
        assertFalse(request.value.contains("://"))
        assertFalse(request.value.contains("vless", ignoreCase = true))
        assertFalse(request.value.contains("vmess", ignoreCase = true))
    }

    @Test
    fun aetherIsNeverAnAutomaticTarget() {
        assertFalse(AetherRoutingPolicy.allowsAutomaticAetherTarget())
        assertTrue(AetherRoutingPolicy.isAetherActive(EConfigType.AETHER))
        assertFalse(AetherRoutingPolicy.isAetherActive(EConfigType.VLESS))
        assertFalse(AetherRoutingPolicy.isAetherActive(listOf(EConfigType.VLESS, EConfigType.VMESS)))
        // Even under the guard, media offload is never allowed.
        assertFalse(AetherRoutingPolicy.guards(true).allowMediaOffload)
        assertFalse(AetherRoutingPolicy.guards(false).allowMediaOffload)
    }

    @Test
    fun theSettledPlanningCopyOnlyContainsBaselineParameters() {
        val settled = AdaptiveTuningCoordinator.settleUnwirable(TuningPolicy.Record(networkKey = "n_test"))
        val baseline = TuningPolicy.baselineValues()
        settled.values.forEach { (param, value) ->
            assertTrue(param in TuningPolicy.Param.entries)
            assertEquals(baseline[param], value)
        }
    }
}

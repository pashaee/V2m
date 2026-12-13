package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C3 wiring: collector -> watchdog -> scheduler -> apply gate, driven with fakes and a virtual clock.
 *
 * Pins the safety envelope of the wired controller: no evidence/no permission means no probe; a probe is observed
 * (never replaced); a breached window demotes; and the only thing the controller can ask for is one technical
 * [TuningPolicy.Param] value.
 */
class TuningApplyWiringTest {

    private val t0 = 1_700_000_000_000L
    private val gate = TuningApplyGate.State(generation = 3)
    private val env = ProbeScheduler.Environment()
    private val allSupported: (String) -> Boolean = { true }
    private fun fresh() = TuningPolicy.Record(networkKey = "n_test")

    private fun healthy(bytes: Long = 4_096) =
        AdaptiveSample(AdaptiveWatchdog.Metrics.HEALTHY, bytes = bytes, evidence = bytes > 0)

    private fun step(
        now: Long = t0,
        record: TuningPolicy.Record = fresh(),
        mode: TuningPolicy.Mode = TuningPolicy.Mode.AUTO,
        environment: ProbeScheduler.Environment = env,
        sample: AdaptiveSample = healthy(),
        pending: AdaptiveTuningCoordinator.Pending? = null,
        stopping: Boolean = false,
    ) = AdaptiveTuningCoordinator.step(
        now = now,
        record = record,
        mode = mode,
        environment = environment,
        sample = sample,
        pending = pending,
        gate = gate,
        capabilityOk = allSupported,
        stopping = stopping,
    )

    @Test
    fun noLiveTrafficNeverStartsAProbe() {
        assertEquals(
            AdaptiveTuningCoordinator.Step.Idle,
            step(sample = AdaptiveSample.NONE)
        )
    }

    @Test
    fun aHealthyEvidenceTickSchedulesOneTechnicalParameter() {
        val result = step()
        assertTrue("expected Apply, got $result", result is AdaptiveTuningCoordinator.Step.Apply)
        val request = (result as AdaptiveTuningCoordinator.Step.Apply).request
        assertEquals(TuningPolicy.Param.MTU, request.param)
        assertEquals("1400", request.value)
        assertEquals(gate.generation, request.generation)
    }

    @Test
    fun batteryScreenDozeStopAndHandoverAllBlockAProbe() {
        assertEquals(AdaptiveTuningCoordinator.Step.Idle, step(environment = ProbeScheduler.Environment(batteryOk = false)))
        assertEquals(AdaptiveTuningCoordinator.Step.Idle, step(environment = ProbeScheduler.Environment(dozing = true)))
        assertEquals(AdaptiveTuningCoordinator.Step.Idle, step(environment = ProbeScheduler.Environment(screenOn = false)))
        assertEquals(AdaptiveTuningCoordinator.Step.Idle, step(environment = ProbeScheduler.Environment(stopping = true)))
        assertEquals(AdaptiveTuningCoordinator.Step.Idle, step(environment = ProbeScheduler.Environment(handoverInProgress = true)))
    }

    @Test
    fun theConservativePresetNeverProbes() {
        assertEquals(
            AdaptiveTuningCoordinator.Step.Idle,
            step(mode = TuningPolicy.Mode.CONSERVATIVE)
        )
    }

    @Test
    fun aProbeInFlightIsObservedNotReplaced() {
        val pending = AdaptiveTuningCoordinator.Pending(TuningPolicy.Param.MTU, "1400", t0, 3)
        assertEquals(
            AdaptiveTuningCoordinator.Step.Idle,
            step(now = t0 + AdaptiveTuningCoordinator.OBSERVE_MS - 1, pending = pending)
        )
    }

    @Test
    fun theObservationWindowResolvesOnLiveTraffic() {
        val pending = AdaptiveTuningCoordinator.Pending(TuningPolicy.Param.MTU, "1400", t0, 3)
        val result = step(now = t0 + AdaptiveTuningCoordinator.OBSERVE_MS, pending = pending, sample = healthy())
        assertEquals(AdaptiveTuningCoordinator.Step.Resolve(success = true), result)
    }

    @Test
    fun aProbeThatBrokeTheLinkIsDemoted() {
        val pending = AdaptiveTuningCoordinator.Pending(TuningPolicy.Param.MTU, "1400", t0, 3)
        val broken = AdaptiveSample(
            AdaptiveWatchdog.Metrics(startFailures = 2, successRatePct = 0),
            bytes = 0,
            evidence = false
        )
        assertEquals(
            AdaptiveTuningCoordinator.Step.Resolve(success = false),
            step(now = t0 + AdaptiveTuningCoordinator.OBSERVE_MS, pending = pending, sample = broken)
        )
    }

    @Test
    fun aBreachedWindowOnATunedRecordDemotesInsteadOfProbing() {
        val tuned = fresh().copy(values = mapOf(TuningPolicy.Param.MTU to "1400"))
        val stalled = AdaptiveSample(AdaptiveWatchdog.Metrics(stalledMs = 20_000), bytes = 1, evidence = true)
        val result = step(record = tuned, sample = stalled)
        assertTrue(result is AdaptiveTuningCoordinator.Step.Demote)
    }

    @Test
    fun anUnhealthyBaselineDoesNotProbeAndDoesNotDegrade() {
        val stalled = AdaptiveSample(AdaptiveWatchdog.Metrics(stalledMs = 20_000), bytes = 1, evidence = true)
        assertEquals(AdaptiveTuningCoordinator.Step.Idle, step(sample = stalled))
    }

    @Test
    fun unWirableParametersAreSettledAtBaselineSoTheLadderMovesOn() {
        val settled = AdaptiveTuningCoordinator.settleUnwirable(fresh())
        assertTrue(settled.values.containsKey(TuningPolicy.Param.MUX_LIGHT))
        assertTrue(settled.values.containsKey(TuningPolicy.Param.MUX_BULK))
        assertTrue(settled.values.containsKey(TuningPolicy.Param.CONGESTION))
        assertFalse(settled.values.containsKey(TuningPolicy.Param.MTU))
        val next = TuningPolicy.nextProbe(settled, TuningPolicy.Mode.AUTO, t0, allSupported)
        assertEquals(TuningPolicy.Param.MTU, next?.first)
    }

    @Test
    fun theMtuProbeLadderFollowsTheLinkHint() {
        assertEquals(1400, MtuProbePolicy.clampToHint(1500, 1400))
        assertEquals(1280, MtuProbePolicy.clampToHint(1280, 1400))
        assertEquals(1500, MtuProbePolicy.clampToHint(1500, null))
        assertEquals(listOf(1280, 1400), MtuProbePolicy.candidates(1400))
        assertEquals(1400, MtuProbePolicy.nextStep(1280, 1400))
        assertNull(MtuProbePolicy.nextStep(1400, 1400))
    }
}

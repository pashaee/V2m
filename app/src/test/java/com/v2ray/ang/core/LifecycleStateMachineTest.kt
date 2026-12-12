package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-02 / HI-03 / HI-10: the tunnel lifecycle is explicit and generation-based instead of timing-based.
 *
 * Covers the reload supersede rule (a newer handover or a user stop wins), the cancelled-restart case, the
 * verified-stop budget and the handover backoff that must not reset after the sixth attempt.
 */
class LifecycleStateMachineTest {

    @Test
    fun startIsExclusiveAndReachesRunning() {
        val gate = LifecycleGate()

        assertTrue(gate.beginStart())
        assertEquals(CoreLifecycleState.STARTING, gate.state)
        assertFalse(gate.beginStart())

        gate.markRunning()
        assertEquals(CoreLifecycleState.RUNNING, gate.state)
        assertFalse(gate.beginStart())
    }

    @Test
    fun reloadClaimsRunningStateAndCompletes() {
        val gate = runningGate()

        val generation = gate.beginReload()
        assertTrue(generation != null)
        assertEquals(CoreLifecycleState.RELOADING, gate.state)

        assertTrue(gate.completeReload(generation!!, running = true))
        assertEquals(CoreLifecycleState.RUNNING, gate.state)
    }

    @Test
    fun reloadIsOnlyAllowedFromRunning() {
        val gate = LifecycleGate()
        assertNull(gate.beginReload())

        gate.beginStart()
        assertNull(gate.beginReload())
    }

    @Test
    fun newerStopSupersedesAnInFlightReload() {
        val gate = runningGate()
        val reload = gate.beginReload()!!

        val stopGeneration = gate.beginStop()
        assertNotEquals(reload, stopGeneration)
        assertFalse(gate.isCurrent(reload))

        assertFalse(gate.completeReload(reload, running = true))
        assertEquals(CoreLifecycleState.STOPPING, gate.state)
    }

    @Test
    fun newerHandoverSupersedesTheOlderBuild() {
        val gate = runningGate()
        val first = gate.beginReload()!!

        gate.beginStop()
        assertFalse(gate.isCurrent(first))
    }

    @Test
    fun restartIsCancelledByAStopInTheWindow() {
        val gate = runningGate()

        val restartGeneration = gate.beginStop()
        assertTrue(gate.isRestartStillWanted(restartGeneration))

        gate.beginStop()
        assertFalse(gate.isRestartStillWanted(restartGeneration))
    }

    @Test
    fun restartIsCancelledByAnotherRestart() {
        val gate = runningGate()
        val first = gate.beginStop()
        gate.beginStop()
        assertFalse(gate.isRestartStillWanted(first))
    }

    @Test
    fun stopMovesThroughStoppingToStoppedAndFailedIsVisible() {
        val gate = runningGate()
        gate.beginStop()
        assertEquals(CoreLifecycleState.STOPPING, gate.state)
        gate.markStopped()
        assertEquals(CoreLifecycleState.STOPPED, gate.state)

        gate.markRunning()
        gate.beginStop()
        gate.markFailed()
        assertEquals(CoreLifecycleState.FAILED, gate.state)
    }

    @Test
    fun verifiedStopSucceedsAfterAPartialStop() {
        var polls = 0
        val stopped = StopVerification.awaitStopped(
            isRunning = { polls++ < 3 },
            attempts = 10,
            intervalMs = 1L,
            sleep = {},
        )
        assertTrue(stopped)
        assertEquals(4, polls)
    }

    @Test
    fun verifiedStopFailsWithinTheBudgetWhenTheCoreHangs() {
        var polls = 0
        val stopped = StopVerification.awaitStopped(
            isRunning = { polls++; true },
            attempts = 5,
            intervalMs = 1L,
            sleep = {},
        )
        assertFalse(stopped)
        assertEquals(7, polls)
    }

    @Test
    fun alreadyStoppedNeedsNoPolling() {
        var polls = 0
        assertTrue(StopVerification.awaitStopped({ polls++; false }, attempts = 5, intervalMs = 1L, sleep = {}))
        assertEquals(1, polls)
    }

    @Test
    fun handoverBackoffGrowsAndNeverResetsByAttemptCount() {
        assertEquals(0L, ReloadBackoff.delayMs(0))
        assertEquals(ReloadBackoff.BASE_MS, ReloadBackoff.delayMs(1))
        assertEquals(ReloadBackoff.BASE_MS * 2, ReloadBackoff.delayMs(2))
        assertEquals(ReloadBackoff.BASE_MS * 4, ReloadBackoff.delayMs(3))
        assertEquals(ReloadBackoff.MAX_MS, ReloadBackoff.delayMs(5))
        assertEquals(ReloadBackoff.MAX_MS, ReloadBackoff.delayMs(6))
        assertEquals(ReloadBackoff.MAX_MS, ReloadBackoff.delayMs(50))
    }

    private fun runningGate(): LifecycleGate = LifecycleGate().apply {
        beginStart()
        markRunning()
    }
}

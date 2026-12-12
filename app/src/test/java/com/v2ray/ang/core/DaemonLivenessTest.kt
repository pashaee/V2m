package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ME-15: a transitional core is not a dead core, and a dead core is surfaced within a bounded number of probes. */
class DaemonLivenessTest {

    @Test
    fun oneMissedProbeIsNotDeath() {
        assertEquals(
            DaemonLivenessPolicy.Status.TRANSITIONAL,
            DaemonLivenessPolicy.classify(DaemonLivenessPolicy.Reply.NONE, 0)
        )
        assertEquals(
            DaemonLivenessPolicy.Status.DISCONNECTED,
            DaemonLivenessPolicy.classify(DaemonLivenessPolicy.Reply.NONE, DaemonLivenessPolicy.PROBE_TIMEOUT_MS)
        )
    }

    @Test
    fun aReloadingOrStartingCoreIsNeverReportedDead() {
        assertEquals(
            DaemonLivenessPolicy.Status.TRANSITIONAL,
            DaemonLivenessPolicy.classify(DaemonLivenessPolicy.Reply.TRANSITIONAL, 60_000)
        )
        assertEquals(
            DaemonLivenessPolicy.Status.CONNECTED,
            DaemonLivenessPolicy.classify(DaemonLivenessPolicy.Reply.ALIVE, 60_000)
        )
    }

    @Test
    fun onlyADisconnectIsSurfacedAndItReRegisters() {
        assertTrue(DaemonLivenessPolicy.shouldSurface(DaemonLivenessPolicy.Status.DISCONNECTED))
        assertFalse(DaemonLivenessPolicy.shouldSurface(DaemonLivenessPolicy.Status.TRANSITIONAL))
        assertTrue(DaemonLivenessPolicy.shouldReregister(DaemonLivenessPolicy.Status.DISCONNECTED, true))
        assertTrue(DaemonLivenessPolicy.shouldReregister(DaemonLivenessPolicy.Status.CONNECTED, false))
        assertFalse(DaemonLivenessPolicy.shouldReregister(DaemonLivenessPolicy.Status.CONNECTED, true))
    }

    @Test
    fun reprobeBacksOffAndIsBounded() {
        assertEquals(DaemonLivenessPolicy.MIN_REPROBE_MS, DaemonLivenessPolicy.nextReprobeDelayMs(0))
        assertEquals(1_000L, DaemonLivenessPolicy.nextReprobeDelayMs(1))
        assertEquals(2_000L, DaemonLivenessPolicy.nextReprobeDelayMs(2))
        assertEquals(4_000L, DaemonLivenessPolicy.nextReprobeDelayMs(3))
        assertEquals(DaemonLivenessPolicy.MAX_REPROBE_MS, DaemonLivenessPolicy.nextReprobeDelayMs(20))
        // Never negative, never zero: a zero delay would spin the caller.
        (1..100).forEach { assertTrue(DaemonLivenessPolicy.nextReprobeDelayMs(it) > 0) }
    }

    @Test
    fun probingStopsWhenTheScreenIsHiddenAndTheCoreIsHealthy() {
        assertTrue(DaemonLivenessPolicy.shouldStopProbing(screenVisible = false, DaemonLivenessPolicy.Status.CONNECTED))
        assertFalse(
            DaemonLivenessPolicy.shouldStopProbing(
                screenVisible = false,
                DaemonLivenessPolicy.Status.DISCONNECTED
            )
        )
        assertFalse(DaemonLivenessPolicy.shouldStopProbing(screenVisible = true, DaemonLivenessPolicy.Status.CONNECTED))
    }
}

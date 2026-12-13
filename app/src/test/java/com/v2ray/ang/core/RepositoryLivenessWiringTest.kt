package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-15 wiring: the main screen now feeds the register/probe handshake into [DaemonLivenessMonitor], which is
 * the single call site of [DaemonLivenessPolicy]. These tests pin the state flips with a fake clock: a bounded
 * no-reply window, a transitional core that never dies, and a bounded 1s->30s re-register cadence.
 */
class RepositoryLivenessWiringTest {

    private var now = 0L

    private fun monitor() = DaemonLivenessMonitor(
        timeoutMs = DaemonLivenessPolicy.PROBE_TIMEOUT_MS,
        clock = { now }
    )

    @Test
    fun aMissingReplyIsTransitionalInsideTheWindowThenDisconnected() {
        val monitor = monitor()
        monitor.onProbeSent()
        assertEquals(DaemonLivenessPolicy.Status.TRANSITIONAL, monitor.status())

        now = DaemonLivenessPolicy.PROBE_TIMEOUT_MS - 1
        assertEquals(DaemonLivenessPolicy.Status.TRANSITIONAL, monitor.status())

        now = DaemonLivenessPolicy.PROBE_TIMEOUT_MS
        assertEquals(DaemonLivenessPolicy.Status.DISCONNECTED, monitor.status())
        assertTrue(monitor.shouldSurface())
    }

    @Test
    fun anAliveReplyConnectsAndATransitionalReplyNeverDies() {
        val monitor = monitor()
        monitor.onProbeSent()
        now = 10
        monitor.onAlive()
        now = 10 + 60_000
        assertEquals(DaemonLivenessPolicy.Status.CONNECTED, monitor.status())
        assertFalse(monitor.shouldSurface())

        // HI-10: a reload/starting core answers TRANSITIONAL and must not flicker to disconnected.
        monitor.onTransitional()
        now += 60_000
        assertEquals(DaemonLivenessPolicy.Status.TRANSITIONAL, monitor.status())
        assertFalse(monitor.shouldSurface())
    }

    @Test
    fun aDefinitiveStopDisconnectsWithoutWaitingOutTheWindow() {
        val monitor = monitor()
        monitor.onProbeSent()
        now = 5
        monitor.onStopped()
        assertEquals(DaemonLivenessPolicy.Status.DISCONNECTED, monitor.status())
    }

    @Test
    fun aProbeAfterAHealthyReplyWaitsForTheFreshAnswer() {
        val monitor = monitor()
        monitor.onProbeSent()
        monitor.onAlive()
        now = 100
        // A new probe was sent; the previous ALIVE must not mask a missing answer.
        monitor.onProbeSent()
        now = 100 + DaemonLivenessPolicy.PROBE_TIMEOUT_MS
        assertEquals(DaemonLivenessPolicy.Status.DISCONNECTED, monitor.status())
    }

    @Test
    fun theReprobeCadenceIsBoundedAndReRegistrationIsConditional() {
        val monitor = monitor()
        monitor.onProbeSent()
        assertEquals(1_000L, monitor.nextReprobeDelayMs())
        repeat(10) { monitor.onProbeSent() }
        assertEquals(DaemonLivenessPolicy.MAX_REPROBE_MS, monitor.nextReprobeDelayMs())

        // Re-register on first attach, and after a disconnect was surfaced; not while connected+registered.
        assertTrue(monitor.shouldReregister(alreadyRegistered = false))
        monitor.onAlive()
        assertFalse(monitor.shouldReregister(alreadyRegistered = true))
        assertTrue(monitor.shouldReregister(alreadyRegistered = false))
    }

    @Test
    fun probingStopsWhenHiddenAndHealthy() {
        val monitor = monitor()
        monitor.onProbeSent()
        monitor.onAlive()
        assertTrue(monitor.shouldStopProbing(screenVisible = false))
        assertFalse(monitor.shouldStopProbing(screenVisible = true))

        monitor.onStopped()
        assertFalse(monitor.shouldStopProbing(screenVisible = false))
    }
}

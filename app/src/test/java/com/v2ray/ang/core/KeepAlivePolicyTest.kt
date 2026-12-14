package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C4-1: the keep-alive written to every outbound is the only heartbeat a WS/xhttp connection has.
 *
 * The test fixes three properties that the report cites:
 * 1. the defaults stay inside a carrier-NAT-safe window (first probe no later than 45 s, interval >= 10 s so it
 *    is not a beacon, interval < idle so the socket is never quiet for a full idle window again),
 * 2. an explicit user value is never replaced by the default — only clamped to the range the core accepts,
 * 3. a value the adaptive engine learned wins over the stored one.
 */
class KeepAlivePolicyTest {

    @Test
    fun theDefaultsAreCarrierNatSafeAndNotABeacon() {
        // The pre-phase-3 review reverted the experimental 30/15 default pending a real carrier measurement.
        assertEquals(25, KeepAlivePolicy.idle(null, null))
        assertEquals(10, KeepAlivePolicy.interval(null, null))
        assertTrue(KeepAlivePolicy.DEFAULT_IDLE_SECONDS in KeepAlivePolicy.IDLE_RANGE)
        assertTrue(KeepAlivePolicy.DEFAULT_INTERVAL_SECONDS in KeepAlivePolicy.INTERVAL_RANGE)
        assertTrue("first probe must stay inside the shortest carrier idle window", KeepAlivePolicy.DEFAULT_IDLE_SECONDS <= 45)
        assertTrue("interval below idle time", KeepAlivePolicy.DEFAULT_INTERVAL_SECONDS < KeepAlivePolicy.DEFAULT_IDLE_SECONDS)
        assertTrue("no probe more often than every 10 s", KeepAlivePolicy.DEFAULT_INTERVAL_SECONDS >= 10)
    }

    @Test
    fun aStoredValueWinsOverTheDefaultAndIsOnlyClamped() {
        assertEquals(60, KeepAlivePolicy.idle(60, null))
        assertEquals(5, KeepAlivePolicy.idle(1, null))
        assertEquals(7200, KeepAlivePolicy.idle(99_999, null))
        assertEquals(30, KeepAlivePolicy.interval(30, null))
        assertEquals(1, KeepAlivePolicy.interval(0, null))
        assertEquals(75, KeepAlivePolicy.interval(1_000, null))
    }

    @Test
    fun aLearnedValueWinsOverTheStoredOne() {
        assertEquals(45, KeepAlivePolicy.idle(60, 45))
        assertEquals(5, KeepAlivePolicy.interval(30, 5))
    }

    @Test
    fun httpCarriersAreTheOnesWhoseOnlyHeartbeatIsThisSocket() {
        listOf("ws", "WS", " httpupgrade ", "xhttp", "grpc", "h2", "http").forEach {
            assertTrue(it, KeepAlivePolicy.isHttpCarrier(it))
        }
        listOf(null, "", "tcp", "kcp", "quic", "reality").forEach {
            assertFalse(it.orEmpty(), KeepAlivePolicy.isHttpCarrier(it))
        }
    }
}

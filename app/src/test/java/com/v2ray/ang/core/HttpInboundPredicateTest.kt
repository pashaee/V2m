package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-09: the HTTP inbound and the platform HTTP proxy must be derived from one predicate, so the proxy is
 * never advertised while nothing listens on the port.
 */
class HttpInboundPredicateTest {

    @Test
    fun localProxyIsForcedByHevRootAndLanSharing() {
        assertTrue(InboundPolicy.isLocalProxyRequired(true, hevTunnel = true, false, false, localProxyPref = false))
        assertTrue(InboundPolicy.isLocalProxyRequired(false, false, rootMode = true, false, localProxyPref = false))
        assertTrue(InboundPolicy.isLocalProxyRequired(false, false, false, rootLanSharing = true, localProxyPref = false))
        assertTrue(InboundPolicy.isLocalProxyRequired(true, false, false, false, localProxyPref = true))
    }

    @Test
    fun localProxyCanBeDisabledWhenNothingForcesIt() {
        assertFalse(InboundPolicy.isLocalProxyRequired(true, false, false, false, localProxyPref = false))
        // HEV only forces it in VPN mode.
        assertFalse(InboundPolicy.isLocalProxyRequired(false, hevTunnel = true, false, false, localProxyPref = false))
    }

    @Test
    fun httpInboundRequiresTheLocalProxyAndADistinctPort() {
        assertTrue(InboundPolicy.isHttpInboundEnabled(true, httpPort = 10809, socksPort = 10808))
        assertFalse(InboundPolicy.isHttpInboundEnabled(true, httpPort = 10808, socksPort = 10808))
        assertFalse(InboundPolicy.isHttpInboundEnabled(false, httpPort = 10809, socksPort = 10808))
    }
}

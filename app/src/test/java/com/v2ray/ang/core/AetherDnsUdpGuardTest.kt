package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The DNS/UDP half of the user-triggered Aether policy (W3).
 *
 * While an Aether outbound is active the router must (a) block UDP outright, because the Aether listener is a TCP
 * SOCKS proxy, and (b) keep DNS off that listener by pointing the dns-module rule at the direct path. For every other
 * profile the guards must be completely inert.
 */
class AetherDnsUdpGuardTest {

    @Test
    fun anActiveAetherBlocksUdpAndMovesDnsOffIt() {
        val guards = AetherRoutingPolicy.guards(aetherActive = true)
        assertTrue(guards.blockAllUdp)
        assertTrue(guards.dnsToNonAether)
        assertFalse("media offload is deferred by policy", guards.allowMediaOffload)
    }

    @Test
    fun theGuardsAreInertForEveryOtherProfile() {
        val guards = AetherRoutingPolicy.guards(aetherActive = false)
        assertFalse(guards.blockAllUdp)
        assertFalse(guards.dnsToNonAether)
        assertFalse(guards.allowMediaOffload)
    }

    @Test
    fun dnsNeverTargetsTheAetherOutbound() {
        assertEquals("direct", AetherRoutingPolicy.dnsOutboundTag(aetherActive = true, "proxy", "direct"))
        assertEquals("proxy", AetherRoutingPolicy.dnsOutboundTag(aetherActive = false, "proxy", "direct"))
    }

    @Test
    fun theTwoRoutingStatesAreDistinctAndOrdered() {
        // State 1: a CF profile, not Aether -> the QUIC/UDP-443 block is emitted, and no blanket UDP block exists.
        val cfProfile = listOf<String?>("tls")
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("ws", cfProfile.first()))
        assertTrue(QuicRoutingPolicy.actionFor(null, cloudflareProfile = true) == QuicRoutingPolicy.Action.BLOCK)
        assertFalse(AetherRoutingPolicy.guards(aetherActive = false).blockAllUdp)

        // State 2: an Aether outbound -> the blanket UDP block wins, and `appendQuicAndIpv6Rules` returns before the
        // CF rule can be added twice (the early return is in the builder; here we pin the guard that drives it).
        assertTrue(AetherRoutingPolicy.guards(aetherActive = true).blockAllUdp)
    }

    @Test
    fun noAutomaticAetherTargetIsEverAllowed() {
        // Not a mode, not a fallback, not a ranking candidate - in any configuration.
        assertFalse(AetherRoutingPolicy.allowsAutomaticAetherTarget())
    }

    @Test
    fun dnsTargetIsNonAetherInBothStates() {
        // CF profile: DNS goes through the proxy (which is the CDN path, not Aether).
        assertEquals("proxy", AetherRoutingPolicy.dnsOutboundTag(false, "proxy", "direct"))
        // Aether profile: DNS must go direct.
        assertEquals("direct", AetherRoutingPolicy.dnsOutboundTag(true, "proxy", "direct"))
    }
}

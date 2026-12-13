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
    fun noAutomaticAetherTargetIsEverAllowed() {
        // Not a mode, not a fallback, not a ranking candidate - in any configuration.
        assertFalse(AetherRoutingPolicy.allowsAutomaticAetherTarget())
    }
}

package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PERF-06: QUIC/UDP-443 must be **emitted** as a routing rule on CF profiles (not just decided), the user override
 * must still win, and the rule must not exist for a self-hosted profile.
 */
class QuicBlockRoutingTest {

    private val cfProfile = true
    private val selfHosted = false

    @Test
    fun anUnsetPreferenceBlocksUdp443OnACfProfile() {
        assertEquals(QuicRoutingPolicy.Action.BLOCK, QuicRoutingPolicy.actionFor(null, cfProfile))
        assertEquals(QuicRoutingPolicy.Action.BLOCK, QuicRoutingPolicy.actionFor("", cfProfile))
        assertEquals(QuicRoutingPolicy.Action.BLOCK, QuicRoutingPolicy.actionFor("   ", cfProfile))
        // A value from a future build must not silently disable the block.
        assertEquals(QuicRoutingPolicy.Action.BLOCK, QuicRoutingPolicy.actionFor("turbo", cfProfile))
    }

    @Test
    fun aSelfHostedProfileKeepsProxyingQuic() {
        assertEquals(QuicRoutingPolicy.Action.PROXY, QuicRoutingPolicy.actionFor(null, selfHosted))
        assertEquals(QuicRoutingPolicy.Action.PROXY, QuicRoutingPolicy.actionFor("proxy", selfHosted))
        assertNull(QuicRoutingPolicy.ruleFor(QuicRoutingPolicy.Action.PROXY))
    }

    @Test
    fun anExplicitUserChoiceIsHonouredAndFlagged() {
        assertEquals(QuicRoutingPolicy.Action.DIRECT, QuicRoutingPolicy.actionFor("direct", cfProfile))
        assertEquals(QuicRoutingPolicy.Action.PROXY, QuicRoutingPolicy.actionFor("proxy", cfProfile))
        assertEquals(QuicRoutingPolicy.Action.BLOCK, QuicRoutingPolicy.actionFor("block", selfHosted))
        assertTrue(QuicRoutingPolicy.isExplicitOverride("direct", cfProfile))
        assertTrue(QuicRoutingPolicy.isExplicitOverride("PROXY", cfProfile))
        assertFalse("the CF default is not an override", QuicRoutingPolicy.isExplicitOverride(null, cfProfile))
        assertFalse(QuicRoutingPolicy.isExplicitOverride("block", cfProfile))
        assertFalse(QuicRoutingPolicy.isExplicitOverride("direct", selfHosted))
    }

    @Test
    fun theBlockRuleMatchesEveryUdp443FlowAndGoesToTheBlockedOutbound() {
        val rule = QuicRoutingPolicy.ruleFor(QuicRoutingPolicy.Action.BLOCK)!!
        assertEquals("udp", rule.network)
        assertEquals("443", rule.port)
        assertEquals(AppConfig.TAG_BLOCKED, rule.outboundTag)
        assertNull(rule.ip)
        assertNull(rule.domain)
        assertNull(rule.balancerTag)
    }

    @Test
    fun theDirectRuleGoesToTheDirectOutbound() {
        val rule = QuicRoutingPolicy.ruleFor(QuicRoutingPolicy.Action.DIRECT)!!
        assertEquals(AppConfig.TAG_DIRECT, rule.outboundTag)
        assertEquals("udp", rule.network)
        assertEquals("443", rule.port)
    }

    @Test
    fun onlyATlsSecuredCdnTransportCountsAsCloudflare() {
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("ws", "tls"))
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("grpc", "TLS"))
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("httpupgrade", "tls"))
        // Self-hosted shapes must never be blocked.
        assertFalse(TransportInvariantPolicy.isCloudflareProfile("ws", "reality"))
        assertFalse(TransportInvariantPolicy.isCloudflareProfile("xhttp", "tls"))
        assertFalse(TransportInvariantPolicy.isCloudflareProfile("tcp", "tls"))
        assertFalse(TransportInvariantPolicy.isCloudflareProfile("tcp", "reality"))
    }

    @Test
    fun theRuleSerialisesWithTheSchemaTheCoreReads() {
        val rule = QuicRoutingPolicy.ruleFor(QuicRoutingPolicy.Action.BLOCK)!!
        val json = com.v2ray.ang.util.JsonUtil.toJson(rule)
        assertNotNull(json)
        assertTrue(json!!.contains("\"network\":\"udp\""))
        assertTrue(json.contains("\"port\":\"443\""))
        assertTrue(json.contains("\"outboundTag\""))
    }
}

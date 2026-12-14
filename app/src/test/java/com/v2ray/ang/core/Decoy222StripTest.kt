package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * DECOY phase: the runtime config carries the dialMode, but the three derived configs must not —
 * share-full-content (someone else's core), the latency test (an extra hop per server) and the hops of a
 * proxy chain (a hop dialed through another outbound has no raw socket).
 */
class Decoy222StripTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    private class FakeCapability(private val supported: Boolean) : Decoy222CapabilityProvider {
        override fun isSupported(): Boolean = supported
    }

    private val expected = "Decoy222.auto.${AppConfig.DEFAULT_DECOY222_SNI}"

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(mapOf(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1"))
        Decoy222Capability.provider = FakeCapability(true)
        // DECOY-PTR: the pointer never answers on a plain JVM; the builder must fall back to the default.
        DecoySniResolver.reset()
        DecoySniResolver.useTransportForTest(FixedDecoyTransport(listOf(DecoySniResolver.Reply.Failed)))
    }

    @After
    fun tearDown() {
        DecoySniResolver.reset()
        Decoy222Capability.reset()
        CoreSettings.reset()
    }

    private fun vless(remarks: String = "vless") = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = remarks,
        server = "203.0.113.11",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "ws",
        security = "tls",
        host = "cdn.example.com",
        path = "/ws",
        sni = "cdn.example.com",
    )

    @Test
    fun theRuntimeConfigKeepsTheDecoy() {
        val outbound = CoreOutboundBuilder.convert(vless())!!
        assertEquals(expected, outbound.streamSettings?.sockopt?.dialMode)
    }

    @Test
    fun theSharedConfigLosesTheDecoy() {
        val outbound = CoreOutboundBuilder.convert(vless())!!
        CoreConfigManager.stripGlobalDecoy222(listOf(outbound))
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(outbound).contains("dialMode"))
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
        // Everything else the profile needs is still there.
        assertEquals("cdn.example.com", outbound.streamSettings?.tlsSettings?.serverName)
        assertNotNull(outbound.streamSettings?.sockopt?.tcpKeepAliveIdle)
    }

    @Test
    fun theLatencyTestConfigLosesTheDecoy() {
        val outbound = CoreOutboundBuilder.convert(vless())!!
        // `postProcessForSpeedtest` calls exactly this helper before it nulls the mux.
        CoreConfigManager.stripGlobalDecoy222(listOf(outbound))
        outbound.mux = null
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
    }

    @Test
    fun aChainHopLosesTheDecoyAndTheExitHopKeepsIt() {
        val hop0 = CoreOutboundBuilder.convert(vless("hop0"))!!
        val hop1 = CoreOutboundBuilder.convert(vless("hop1"))!!
        hop0.tag = "proxy"
        hop1.tag = "proxy-chain-1"
        assertEquals(expected, hop0.streamSettings?.sockopt?.dialMode)
        assertEquals(expected, hop1.streamSettings?.sockopt?.dialMode)

        CoreConfigManager.linkChainDialers(listOf(hop0, hop1))

        assertEquals("proxy-chain-1", hop0.ensureSockopt().dialerProxy)
        assertNull("a hop dialed through another outbound has no raw socket", hop0.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(hop0).contains("Decoy222"))
        // The exit hop is dialed by Xray itself and keeps its decoy.
        assertEquals(expected, hop1.streamSettings?.sockopt?.dialMode)
        assertNull(hop1.ensureSockopt().dialerProxy)
    }

    @Test
    fun aSingleHopChainIsLeftAlone() {
        val only = CoreOutboundBuilder.convert(vless())!!
        CoreConfigManager.linkChainDialers(listOf(only))
        assertEquals(expected, only.streamSettings?.sockopt?.dialMode)
        assertNull(only.ensureSockopt().dialerProxy)
        assertTrue(JsonUtil.toJson(only).contains("Decoy222"))
    }
}

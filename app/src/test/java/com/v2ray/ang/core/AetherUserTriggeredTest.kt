package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Aether is **user-triggered only**: an Aether profile (or the user's own masque custom JSON) may produce the loopback
 * SOCKS outbound; every other profile type must not mention it at all.
 */
class AetherUserTriggeredTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(mapOf(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1"))
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
    }

    private fun vless() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "vless",
        server = "example.com",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "ws",
        security = "tls",
        sni = "example.com",
        host = "example.com",
        path = "/ws",
    )

    private fun aether() = ProfileItem(
        configType = EConfigType.AETHER,
        remarks = "aether",
        server = "162.159.192.1",
        serverPort = "2408",
        aetherProtocol = "wg",
        aetherTransport = "h3",
    )

    @Test
    fun aNonAetherProfileNeverReferencesTheAetherListener() {
        val outbound = CoreOutboundBuilder.convert(vless())!!
        assertEquals("vless", outbound.protocol)
        val json = JsonUtil.toJson(outbound)!!
        assertFalse("the VLESS outbound must not become a socks one", json.contains("\"protocol\":\"socks\""))
        assertFalse(json.contains("1819"))
        assertFalse(json.contains("1820"))
    }

    @Test
    fun anAetherProfileDoesProduceTheLoopbackSocksOutbound() {
        val outbound = CoreOutboundBuilder.convert(aether())!!
        assertEquals("socks", outbound.protocol)
        assertEquals(AppConfig.LOOPBACK, outbound.settings?.address)
        assertEquals(AetherDependency.dialPort(aether()), outbound.settings?.port)
    }

    @Test
    fun thePolicyKnowsWhichProfileTypeIsAether() {
        assertTrue(AetherRoutingPolicy.isAetherActive(EConfigType.AETHER))
        assertFalse(AetherRoutingPolicy.isAetherActive(EConfigType.VLESS))
        assertFalse(AetherRoutingPolicy.isAetherActive(EConfigType.VMESS))
        assertFalse(AetherRoutingPolicy.isAetherActive(EConfigType.TROJAN))
        assertFalse(AetherRoutingPolicy.isAetherActive(null))
        assertTrue(AetherRoutingPolicy.isAetherActive(listOf(EConfigType.VLESS, EConfigType.AETHER)))
        assertFalse(AetherRoutingPolicy.isAetherActive(listOf(EConfigType.VLESS)))
    }

    @Test
    fun theShippedPayloadStillContainsTheAetherCore() {
        // Class removal is explicitly forbidden: the phase after this one needs it.
        assertNotNull(java.io.File("libs/arm64-v8a/libaether.so").takeIf { it.exists() })
    }
}

package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * C0.6 — the CF invariants must never reach a self-hosted node.
 *
 * REALITY + Vision over raw TCP and REALITY + xhttp are the two shapes Iranian providers actually sell; touching
 * either (rewriting `security`, stripping `flow`, forcing ALPN) breaks the node at the TLS layer, which looks like
 * "the server is down". These tests pin the exact emitted values.
 */
class RegressionRealityVisionTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(
            mapOf(
                AppConfig.PREF_MUX_ENABLED to false,
                AppConfig.PREF_TCP_FAST_OPEN to false,
                AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
            )
        )
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
    }

    private fun realityVisionTcp() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "reality-vision-tcp",
        server = "203.0.113.10",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        flow = "xtls-rprx-vision",
        network = "tcp",
        security = "reality",
        sni = "masquerade.example.com",
        fingerPrint = "chrome",
        publicKey = "PUBKEY_PLACEHOLDER_43_CHARS_BASE64URL_XXXXXX",
        shortId = "0123456789abcdef",
        spiderX = "/",
        alpn = "h2,http/1.1",
    )

    private fun realityXhttp() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "reality-xhttp",
        server = "203.0.113.11",
        serverPort = "8443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "xhttp",
        security = "reality",
        sni = "www.example.org",
        fingerPrint = "chrome",
        publicKey = "PUBKEY_PLACEHOLDER_43_CHARS_BASE64URL_XXXXXX",
        shortId = "0123456789abcdef",
        path = "/x",
        host = "www.example.org",
        xhttpMode = "packet-up",
        alpn = "h2",
    )

    @Test
    fun realityVisionOverTcpIsUntouched() {
        val outbound = CoreOutboundBuilder.convert(realityVisionTcp())!!
        assertEquals("reality", outbound.streamSettings?.security)
        assertEquals("xtls-rprx-vision", outbound.settings?.flow)
        assertNull("REALITY must use realitySettings, not tlsSettings", outbound.streamSettings?.tlsSettings)
        assertNotNull(outbound.streamSettings?.realitySettings)
        assertEquals("masquerade.example.com", outbound.streamSettings?.realitySettings?.serverName)
        assertEquals(listOf("h2", "http/1.1"), outbound.streamSettings?.realitySettings?.alpn)
        assertEquals("chrome", outbound.streamSettings?.realitySettings?.fingerprint)
    }

    @Test
    fun realityXhttpIsUntouched() {
        val outbound = CoreOutboundBuilder.convert(realityXhttp())!!
        assertEquals("reality", outbound.streamSettings?.security)
        assertNotNull(outbound.streamSettings?.realitySettings)
        assertNull(outbound.streamSettings?.tlsSettings)
        assertEquals("xhttp", outbound.streamSettings?.network)
        assertEquals("packet-up", outbound.streamSettings?.xhttpSettings?.mode)
        // ALPN is normalised to h2 for xhttp, which is what the profile already says.
        assertEquals(listOf("h2"), outbound.streamSettings?.realitySettings?.alpn)
    }

    @Test
    fun realityProfilesAreNotTreatedAsCloudflare() {
        assertTrue(!TransportInvariantPolicy.isCloudflareProfile("ws", "reality"))
        assertTrue(!TransportInvariantPolicy.isCloudflareProfile("xhttp", "tls"))
        assertTrue(!TransportInvariantPolicy.isCloudflareProfile("tcp", "tls"))
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("ws", "tls"))
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("grpc", "TLS"))
    }

    @Test
    fun aRealityProfileKeepsItsSecurityAndFlowThroughNormalize() {
        val normalized = TransportInvariantPolicy.normalize(
            transport = "tcp",
            security = "reality",
            flow = "xtls-rprx-vision",
            alpn = listOf("h2"),
            insecure = true,
            tcpFastOpen = true,
        )
        assertEquals("reality", normalized.security)
        assertEquals("xtls-rprx-vision", normalized.flow)
        assertTrue("REALITY keeps the user's own verification choice", normalized.allowInsecure)
        assertTrue(!normalized.blockUdp443)
        assertTrue(!normalized.cloudflare)
    }

    @Test
    fun theVisionFlowSurvivesTheWholeBuilder() {
        val json = JsonUtil.toJson(CoreOutboundBuilder.convert(realityVisionTcp())!!)
        assertTrue(json.contains("xtls-rprx-vision"))
        assertTrue(json.contains("\"realitySettings\""))
        assertTrue(!json.contains("\"tlsSettings\""))
    }
}

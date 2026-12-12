package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P1: the Cloudflare profile invariants are global, so they are asserted on the emitted JSON, not just on the policy.
 *
 * A CF-fronted profile is TLS-only (never REALITY), verified, with the ALPN its transport requires, no vision flow,
 * no early data, no TFO/mux surprises and a QUIC-block decision.
 */
class CfProfileCompatTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    private val settings = mapOf(
        AppConfig.PREF_MUX_ENABLED to false,
        AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
        AppConfig.PREF_TCP_FAST_OPEN to true,
    )

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(settings)
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
    }

    private fun cf(network: String, security: String = "tls", flow: String? = null, alpn: String? = null) =
        ProfileItem(
            configType = EConfigType.VLESS,
            remarks = "cf-$network",
            server = "edge.example.com",
            serverPort = "443",
            password = "11111111-2222-3333-4444-555555555555",
            method = "none",
            network = network,
            security = security,
            sni = "edge.example.com",
            host = "edge.example.com",
            path = "/ws",
            serviceName = "svc",
            flow = flow,
            alpn = alpn,
            insecure = true,
        )

    @Test
    fun websocketOffersHttp11Only() {
        val outbound = CoreOutboundBuilder.convert(cf("ws"))!!
        assertEquals(listOf("http/1.1"), outbound.streamSettings?.tlsSettings?.alpn)
    }

    @Test
    fun grpcAndXhttpOfferH2() {
        assertEquals(listOf("h2"), CoreOutboundBuilder.convert(cf("grpc"))!!.streamSettings?.tlsSettings?.alpn)
        assertEquals(listOf("h2"), CoreOutboundBuilder.convert(cf("xhttp"))!!.streamSettings?.tlsSettings?.alpn)
        assertEquals(listOf("h2"), CoreOutboundBuilder.convert(cf("h2"))!!.streamSettings?.tlsSettings?.alpn)
    }

    @Test
    fun anIncompatibleProfileAlpnIsReplacedNotMergedFirst() {
        val outbound = CoreOutboundBuilder.convert(cf("ws", alpn = "h2"))!!
        assertEquals(listOf("http/1.1", "h2"), outbound.streamSettings?.tlsSettings?.alpn)
    }

    @Test
    fun aCompatibleProfileAlpnIsKept() {
        val outbound = CoreOutboundBuilder.convert(cf("ws", alpn = "http/1.1"))!!
        assertEquals(listOf("http/1.1"), outbound.streamSettings?.tlsSettings?.alpn)
    }

    @Test
    fun aRealityProfileOnAWebSocketIsNotTreatedAsCloudflare() {
        // C0.6: REALITY means a self-hosted node. It is left exactly as written (see RegressionRealityVisionTest).
        val outbound = CoreOutboundBuilder.convert(cf("ws", security = "reality"))!!
        assertEquals("reality", outbound.streamSettings?.security)
        assertNull(outbound.streamSettings?.tlsSettings)
    }

    @Test
    fun allowInsecureIsNeverEmittedForCf() {
        val json = JsonUtil.toJson(CoreOutboundBuilder.convert(cf("ws"))!!)
        assertFalse(json.contains("\"allowInsecure\":true"))
    }

    @Test
    fun visionFlowIsDroppedOnCfTransports() {
        val outbound = CoreOutboundBuilder.convert(cf("ws", flow = "xtls-rprx-vision"))!!
        assertNull(outbound.settings?.flow)
    }

    @Test
    fun earlyDataIsStructurallyImpossible() {
        // `WsSettingsBean.maxEarlyData` is a val that is never assigned, so the key cannot appear in the JSON.
        val json = JsonUtil.toJson(CoreOutboundBuilder.convert(cf("ws"))!!)
        assertFalse(json.contains("maxEarlyData"))
        assertFalse(json.contains("useBrowserForwarding"))
    }

    @Test
    fun tcpFastOpenIsNeverEmitted() {
        val json = JsonUtil.toJson(CoreOutboundBuilder.convert(cf("ws"))!!)
        assertFalse(json.contains("\"tcpFastOpen\":true"))
    }

    @Test
    fun policyFlagsCfTransportsForAQuicBlock() {
        assertTrue(TransportInvariantPolicy.isCloudflareTransport("ws"))
        assertTrue(TransportInvariantPolicy.isCloudflareTransport(" GRPC "))
        assertFalse(TransportInvariantPolicy.isCloudflareTransport("tcp"))
        assertTrue(TransportInvariantPolicy.normalize("ws", "tls", null, null, false, false).blockUdp443)
        assertFalse(TransportInvariantPolicy.normalize("tcp", "tls", null, null, false, false).blockUdp443)
    }

    @Test
    fun aNonCfTransportIsLeftAlone() {
        val normalized = TransportInvariantPolicy.normalize("tcp", "reality", "xtls-rprx-vision", null, true, true)
        assertEquals("reality", normalized.security)
        assertEquals("xtls-rprx-vision", normalized.flow)
        assertTrue(normalized.allowInsecure)
        assertFalse(normalized.blockUdp443)
        // TFO is banned globally, not only on CF.
        assertFalse(normalized.tcpFastOpen)
    }
}

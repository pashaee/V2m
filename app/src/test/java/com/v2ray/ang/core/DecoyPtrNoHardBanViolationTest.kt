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
 * DECOY-PTR guard: resolving the decoy from the owner's pointer must not weaken a single standing ban.
 *
 * The decoy is still one `sockopt` string: fragment/UDP-noise stay stripped, `tcpFastOpen`/`tcpMptcp` stay off,
 * the CF invariants (verified TLS, transport ALPN, no flow, no early data) still hold, and a REALITY profile
 * is still emitted exactly as written — and therefore without a decoy and without a lookup.
 */
class DecoyPtrNoHardBanViolationTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    private class FakeCapability(private val supported: Boolean) : Decoy222CapabilityProvider {
        override fun isSupported(): Boolean = supported
    }

    /** Worst case on purpose: every banned switch is turned on while the decoy is active. */
    private val bannedSettings = mapOf(
        AppConfig.PREF_FRAGMENT_ENABLED to true,
        AppConfig.PREF_FRAGMENT_UDP_NOISE to true,
        AppConfig.PREF_TCP_FAST_OPEN to true,
        AppConfig.PREF_MUX_ENABLED to true,
        AppConfig.PREF_IPV6_ENABLED to false,
        AppConfig.PREF_PREFER_IPV6 to false,
        AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
    )

    private lateinit var dns: FixedDecoyTransport

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(bannedSettings)
        Decoy222Capability.provider = FakeCapability(true)
        NetworkTuningStore.useDecoyPtrStorageForTest(InMemoryDecoyPtrStorage())
        dns = FixedDecoyTransport(listOf(DecoySniResolver.Reply.Alias("decoy.example.com", 300)))
        DecoySniResolver.reset()
        DecoySniResolver.useTransportForTest(dns)
    }

    @After
    fun tearDown() {
        DecoySniResolver.reset()
        NetworkTuningStore.useDecoyPtrStorageForTest(null)
        Decoy222Capability.reset()
        CoreSettings.reset()
    }

    private fun cf() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "cf",
        server = "edge.example.com",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "ws",
        security = "tls",
        host = "edge.example.com",
        path = "/ws",
        sni = "edge.example.com",
        flow = "xtls-rprx-vision",
        alpn = "h2",
        insecure = true,
        finalMask = """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello"}}],"udp":[{"type":"noise"}]}""",
    )

    private fun reality() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "reality",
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
        insecure = true,
    )

    @Test
    fun theResolvedDecoyDoesNotDragAFragmentOrNoiseMaskBackIn() {
        val outbound = CoreOutboundBuilder.convert(cf())!!
        val json = JsonUtil.toJson(outbound)
        assertEquals("Decoy222.auto.decoy.example.com", outbound.streamSettings?.sockopt?.dialMode)
        assertNull(outbound.streamSettings?.finalmask)
        assertFalse(json.contains("\"fragment\""))
        assertFalse(json.contains("\"noise\""))
    }

    @Test
    fun tcpFastOpenAndMptcpStayImpossible() {
        val json = JsonUtil.toJson(CoreOutboundBuilder.convert(cf())!!)
        assertFalse(json.contains("\"tcpFastOpen\":true"))
        assertFalse(json.contains("tcpMptcp"))
    }

    @Test
    fun theCloudflareInvariantsStillHold() {
        val outbound = CoreOutboundBuilder.convert(cf())!!
        assertEquals("tls", outbound.streamSettings?.security)
        assertNull("a CF profile never carries a vision flow", outbound.settings?.flow)
        assertEquals(false, outbound.streamSettings?.tlsSettings?.allowInsecure)
        assertEquals(listOf("http/1.1", "h2"), outbound.streamSettings?.tlsSettings?.alpn)
        assertNull(outbound.streamSettings?.realitySettings)
        assertFalse(JsonUtil.toJson(outbound).contains("maxEarlyData"))
    }

    @Test
    fun realityStaysExactlyAsWrittenWithoutADecoyOrALookup() {
        val outbound = CoreOutboundBuilder.convert(reality())!!
        val json = JsonUtil.toJson(outbound)
        assertEquals("reality", outbound.streamSettings?.security)
        assertEquals("xtls-rprx-vision", outbound.settings?.flow)
        assertNull(outbound.streamSettings?.tlsSettings)
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(json.contains("Decoy222"))
        assertFalse(json.contains("\"fragment\""))
        assertFalse(json.contains("\"noise\""))
        assertTrue("a REALITY profile never pays for a pointer lookup", dns.servers.isEmpty())
    }

    @Test
    fun theResolvedDecoyDoesNotAddAnyPerPacketWork() {
        val json = JsonUtil.toJson(CoreOutboundBuilder.convert(cf())!!)
        assertTrue(json.contains("Decoy222.auto.decoy.example.com"))
        assertFalse(json.contains("\"routing\""))
        assertFalse(json.contains("\"policy\""))
        assertFalse(json.contains("\"observatory\""))
    }
}

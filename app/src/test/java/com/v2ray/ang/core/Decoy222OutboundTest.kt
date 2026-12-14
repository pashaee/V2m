package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig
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
 * DECOY phase: the global Decoy222 dialMode is on by default for a VLESS profile, and only there.
 *
 * The capability provider is faked so the builder runs on a plain JVM: a supported core must receive
 * `sockopt.dialMode = "Decoy222.auto.chatgpt.com"`, an unsupported one must receive nothing at all.
 */
class Decoy222OutboundTest {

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
        CoreSettings.source = FakeSource(
            mapOf(
                AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
                AppConfig.PREF_MUX_ENABLED to false,
            )
        )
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

    private fun vlessTlsWs() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "vless-tls-ws",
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

    private fun vlessReality() = vlessTlsWs().copy(
        remarks = "vless-reality",
        network = "tcp",
        security = "reality",
        publicKey = "PUBKEY_PLACEHOLDER_43_CHARS_BASE64URL_XXXXXX",
        shortId = "0123456789abcdef",
    )

    private fun trojanTls() = ProfileItem(
        configType = EConfigType.TROJAN,
        remarks = "trojan",
        server = "203.0.113.14",
        serverPort = "443",
        password = "trojan-password",
        network = "tcp",
        security = "tls",
        sni = "trojan.example.com",
    )

    private fun vmessWs() = ProfileItem(
        configType = EConfigType.VMESS,
        remarks = "vmess",
        server = "203.0.113.13",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "auto",
        network = "ws",
        security = "tls",
        host = "cdn.example.com",
        path = "/vm",
        sni = "cdn.example.com",
    )

    private fun aether() = ProfileItem(
        configType = EConfigType.AETHER,
        remarks = "aether",
        server = "engage.cloudflareclient.com",
        serverPort = "2408",
        aetherProtocol = "wg",
        aetherTransport = "h3",
    )

    private fun wireguard() = ProfileItem(
        configType = EConfigType.WIREGUARD,
        remarks = "wg",
        server = "162.159.192.1",
        serverPort = "2408",
        secretKey = "SECRET",
        publicKey = "PUBLIC",
        localAddress = "172.16.0.2/32",
        mtu = 1280,
    )

    @Test
    fun aVlessProfileGetsTheGlobalDialMode() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        assertEquals(expected, outbound.streamSettings?.sockopt?.dialMode)
        assertTrue(JsonUtil.toJson(outbound).contains("\"dialMode\":\"$expected\""))
    }

    @Test
    fun realityIsLeftAsWritten() {
        val outbound = CoreOutboundBuilder.convert(vlessReality())!!
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(outbound).contains("dialMode"))
        assertEquals("reality", outbound.streamSettings?.security)
    }

    @Test
    fun otherProtocolsNeverGetADecoy() {
        listOf(vmessWs(), trojanTls()).forEach { profile ->
            val outbound = CoreOutboundBuilder.convert(profile)!!
            assertNull("${profile.configType} must stay unchanged", outbound.streamSettings?.sockopt?.dialMode)
            assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
        }
    }

    @Test
    fun aetherNeverGetsADecoy() {
        val outbound = CoreOutboundBuilder.convert(aether())!!
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
    }

    @Test
    fun aWireGuardOutboundNeverGetsADecoy() {
        val outbound = CoreOutboundBuilder.convert(wireguard())!!
        // The global socket options exist for every outbound (pre-existing behaviour), but a WireGuard
        // dial carries no ClientHello, so no decoy is written.
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
    }

    @Test
    fun anUnsupportedCoreGetsNoDialMode() {
        Decoy222Capability.provider = FakeCapability(false)
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
        // The rest of the socket options are untouched.
        assertEquals(false, outbound.streamSettings?.sockopt?.tcpFastOpen)
        assertNotNull(outbound.streamSettings?.sockopt?.tcpKeepAliveIdle)
    }

    @Test
    fun theKeepAliveAndTheTfoBanSurviveTheDecoy() {
        val sockopt = CoreOutboundBuilder.convert(vlessTlsWs())!!.streamSettings?.sockopt
        assertNotNull(sockopt)
        assertEquals(expected, sockopt!!.dialMode)
        assertNotNull(sockopt.tcpKeepAliveIdle)
        assertNotNull(sockopt.tcpKeepAliveInterval)
        assertEquals(false, sockopt.tcpFastOpen)
    }

    @Test
    fun dialerProxyDomainStrategyAndHappyEyeballsSurviveTheDecoy() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        // These are written after the outbound is built (DNS pinning / chain wiring), so the decoy must
        // coexist with them instead of replacing the sockopt.
        outbound.ensureSockopt().apply {
            dialerProxy = "hop-2"
            domainStrategy = "UseIP"
            happyEyeballs = V2rayConfig.OutboundBean.StreamSettingsBean.HappyEyeballsBean(
                prioritizeIPv6 = false,
                interleave = 2,
            )
        }
        val sockopt = outbound.streamSettings?.sockopt
        assertEquals(expected, sockopt?.dialMode)
        assertEquals("hop-2", sockopt?.dialerProxy)
        assertEquals("UseIP", sockopt?.domainStrategy)
        assertNotNull(sockopt?.happyEyeballs)
    }

    @Test
    fun aProfilesOwnDecoyWins() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        outbound.ensureSockopt().dialMode = "Decoy222.fullhello.17.profile.example"
        CoreOutboundBuilder.applyGlobalDecoy222(outbound, vlessTlsWs(), capabilitySupported = true)
        assertEquals("Decoy222.fullhello.17.profile.example", outbound.streamSettings?.sockopt?.dialMode)
    }

    @Test
    fun aProfilesOobOrTtlGivesWayAndIsRemembered() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        val sockopt = outbound.ensureSockopt()
        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        sockopt.dialMode = "ttl.64"
        CoreOutboundBuilder.applyGlobalDecoy222(outbound, vlessTlsWs(), capabilitySupported = true)
        assertEquals(expected, sockopt.dialMode)
        assertEquals("ttl.64", sockopt.globalDecoy222ReplacedDialMode)
    }
}

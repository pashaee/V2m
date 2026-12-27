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
 * DECOY-PTR: the resolved CNAME target is what reaches the VLESS outbound — and nothing else changes.
 *
 * The capability and the DNS transport are faked, so a plain JVM covers the emission rules, the default
 * fallback, and the share/speedtest/chain strips that must stay decoy-free.
 */
class DecoyPtrOutboundTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    private class FakeCapability(private val supported: Boolean) : Decoy222CapabilityProvider {
        override fun isSupported(): Boolean = supported
    }

    private val resolved = "decoy.example.com"
    private val expected = "Decoy222.auto.$resolved"
    private lateinit var dns: FixedDecoyTransport

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(
            mapOf(
                AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
                AppConfig.PREF_MUX_ENABLED to false,
            )
        )
        Decoy222Capability.provider = FakeCapability(true)
        NetworkTuningStore.useDecoyPtrStorageForTest(InMemoryDecoyPtrStorage())
        dns = FixedDecoyTransport(listOf(DecoySniResolver.Reply.Alias(resolved, 300)))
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

    private fun aether() = ProfileItem(
        configType = EConfigType.AETHER,
        remarks = "aether",
        server = "engage.cloudflareclient.com",
        serverPort = "2408",
        aetherProtocol = "wg",
        aetherTransport = "h3",
    )

    @Test
    fun aVlessTlsOutboundUsesTheResolvedCnameTarget() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        assertEquals(expected, outbound.streamSettings?.sockopt?.dialMode)
        assertTrue(JsonUtil.toJson(outbound).contains("\"dialMode\":\"$expected\""))
        assertEquals(AppConfig.DECOY_RESOLVERS.first(), dns.servers.first())
    }

    @Test
    fun anUnresolvedPointerFallsBackToTheDefault() {
        val failed = FixedDecoyTransport(listOf(DecoySniResolver.Reply.AddressOnly))
        DecoySniResolver.useTransportForTest(failed)
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        assertEquals(
            "Decoy222.auto.${AppConfig.DEFAULT_DECOY222_SNI}",
            outbound.streamSettings?.sockopt?.dialMode,
        )
    }

    @Test
    fun realityAetherAndOtherProtocolsAreNeverResolved() {
        listOf(vlessReality(), trojanTls(), aether()).forEach { profile ->
            val outbound = CoreOutboundBuilder.convert(profile)!!
            assertFalse(
                "${profile.configType} must stay without a decoy",
                JsonUtil.toJson(outbound).contains("Decoy222"),
            )
        }
        assertTrue("no lookup may happen when no decoy is emitted", dns.servers.isEmpty())
    }

    @Test
    fun anUnsupportedCoreIsInert() {
        Decoy222Capability.provider = FakeCapability(false)
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
        assertTrue("the pointer must not be resolved for an unsupported core", dns.servers.isEmpty())
    }

    @Test
    fun theSharedConfigLosesTheResolvedDecoy() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        assertEquals(expected, outbound.streamSettings?.sockopt?.dialMode)
        CoreConfigManager.stripGlobalDecoy222(listOf(outbound))
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
    }

    @Test
    fun theLatencyConfigLosesTheResolvedDecoy() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())!!
        CoreConfigManager.stripGlobalDecoy222(listOf(outbound))
        outbound.mux = null
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
    }

    @Test
    fun aChainHopLosesTheResolvedDecoyAndTheExitKeepsIt() {
        val hop0 = CoreOutboundBuilder.convert(vlessTlsWs().copy(remarks = "hop0"))!!
        val hop1 = CoreOutboundBuilder.convert(vlessTlsWs().copy(remarks = "hop1"))!!
        hop0.tag = "proxy"
        hop1.tag = "proxy-chain-1"

        CoreConfigManager.linkChainDialers(listOf(hop0, hop1))

        assertNull(hop0.streamSettings?.sockopt?.dialMode)
        assertEquals(expected, hop1.streamSettings?.sockopt?.dialMode)
        assertEquals("proxy-chain-1", hop0.ensureSockopt().dialerProxy)
    }

    @Test
    fun theBuildsNetworkKeyScopesTheCache() {
        val two = FixedDecoyTransport(
            listOf(
                DecoySniResolver.Reply.Alias("a.example.com", 300),
                DecoySniResolver.Reply.Alias("b.example.com", 300),
            ).flatMap { listOf(it, it) }
        )
        DecoySniResolver.useTransportForTest(two)

        val buildA = BuildTuning("n_ptr_a", null, false, emptyMap())
        val buildB = BuildTuning("n_ptr_b", null, false, emptyMap())

        assertEquals(
            "Decoy222.auto.a.example.com",
            CoreOutboundBuilder.convert(vlessTlsWs(), buildA)?.streamSettings?.sockopt?.dialMode,
        )
        assertEquals(
            "Decoy222.auto.b.example.com",
            CoreOutboundBuilder.convert(vlessTlsWs(), buildB)?.streamSettings?.sockopt?.dialMode,
        )
        assertEquals(4, two.servers.size)
    }

    @Test
    fun aBuildThatStripsTheDecoyNeverResolvesThePointer() {
        // share/latency builds pass `decoyPointer = false`: they strip the decoy anyway, so a network lookup
        // there would only delay a share sheet or a speed test.
        val tuning = BuildTuning("n_ptr_share", null, false, emptyMap(), decoyPointer = false)
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs(), tuning)!!
        CoreConfigManager.stripGlobalDecoy222(listOf(outbound))
        assertFalse(JsonUtil.toJson(outbound).contains("Decoy222"))
        assertTrue("a stripped build must not pay for a pointer lookup", dns.servers.isEmpty())
    }

    @Test
    fun oneBuildDecidesTheTargetOnceEvenAtZeroTtl() {
        val zero = FixedDecoyTransport(listOf(DecoySniResolver.Reply.Alias("zero.example.com", 0)))
        DecoySniResolver.useTransportForTest(zero)
        val tuning = BuildTuning("n_ptr_zero", null, false, emptyMap())

        repeat(10) {
            assertEquals(
                "Decoy222.auto.zero.example.com",
                CoreOutboundBuilder.convert(vlessTlsWs(), tuning)?.streamSettings?.sockopt?.dialMode,
            )
        }
        assertEquals("ten conversions of one build pay for one confirmation", 2, zero.servers.size)

        val next = BuildTuning("n_ptr_zero", null, false, emptyMap())
        assertEquals(
            "Decoy222.auto.zero.example.com",
            CoreOutboundBuilder.convert(vlessTlsWs(), next)?.streamSettings?.sockopt?.dialMode,
        )
        assertEquals("a fresh build decides again", 4, zero.servers.size)
    }

    @Test
    fun aStrippingBuildNeverTakesADecision() {
        val tuning = BuildTuning("n_ptr_share", null, false, emptyMap(), decoyPointer = false)
        CoreOutboundBuilder.convert(vlessTlsWs(), tuning)
        assertNull("no decision is taken for a build that strips the decoy anyway", tuning.decoyTarget.value)
        assertTrue("and it never pays for a lookup", dns.servers.isEmpty())
    }
}

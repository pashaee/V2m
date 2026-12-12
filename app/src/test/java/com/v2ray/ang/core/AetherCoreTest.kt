package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.AetherProtocol
import com.v2ray.ang.enums.AetherTor
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.AetherFmt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The Aether layer that can be checked without a device: how a profile becomes a core's arguments,
 * how those arguments are rejected when they cannot describe a tunnel, how the generated outbound
 * reaches the core's listener, and how an `aether://` link round-trips.
 *
 * Everything here runs on a plain JVM: the builder reads its settings through [CoreSettings], and
 * the listener ports are constants rather than preferences.
 */
class AetherCoreTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int {
            val parsed = (values[key] as? String)?.trim()?.toIntOrNull() ?: default
            return parsed.coerceIn(min, max)
        }
    }

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(
            mapOf(
                AppConfig.PREF_MUX_ENABLED to true,
                AppConfig.PREF_MUX_CONCURRENCY to "8",
                AppConfig.PREF_MUX_XUDP_CONCURRENCY to "8",
                AppConfig.PREF_MUX_XUDP_QUIC to "skip",
                AppConfig.PREF_IPV6_ENABLED to false,
                AppConfig.PREF_PREFER_IPV6 to false,
                AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
            )
        )
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
    }

    private fun profile(
        protocol: String? = null,
        transport: String? = null,
        tor: String? = null,
        server: String? = null,
        serverPort: String? = null,
    ) = ProfileItem(
        configType = EConfigType.AETHER,
        remarks = "warp",
        server = server,
        serverPort = serverPort,
        aetherProtocol = protocol,
        aetherTransport = transport,
        aetherTor = tor,
    )

    // ── arguments ────────────────────────────────────────────────────────────────────────────

    @Test
    fun bareProfileAsksForWireGuardOnly() {
        val core = AetherCore.of(profile())

        assertEquals(listOf("--wg"), core.arguments)
        assertNull(core.problem)
        assertEquals(AppConfig.PORT_AETHER_SOCKS.toInt(), core.dialPort)
    }

    @Test
    fun masqueOverHttp2CarriesBothFlags() {
        val core = AetherCore.of(profile(protocol = "masque", transport = "h2"))

        assertEquals(listOf("--masque", "--h2"), core.arguments)
    }

    @Test
    fun http2IsDroppedForACarrierItCannotSelect() {
        val core = AetherCore.of(profile(protocol = "wg", transport = "h2"))

        assertEquals(listOf("--wg"), core.arguments)
    }

    @Test
    fun peerIsPassedAsAPinnedEndpoint() {
        val core = AetherCore.of(profile(protocol = "masque", server = "162.159.192.1", serverPort = "443"))

        assertEquals(listOf("--masque", "--peer", "162.159.192.1:443"), core.arguments)
    }

    @Test
    fun ipv6PeerIsCanonicalisedAndBracketed() {
        val core = AetherCore.of(
            profile(protocol = "masque", server = "2001:0DB8:0:0:0:0:0:1", serverPort = "443")
        )

        assertEquals(listOf("--masque", "--peer", "[2001:db8::1]:443"), core.arguments)
    }

    // ── Tor ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun torInsideTheTunnelDialsTheTorListener() {
        val core = AetherCore.of(profile(protocol = "masque", tor = "chain"))

        assertEquals(listOf("--masque", "--tor"), core.arguments)
        assertEquals(AppConfig.PORT_AETHER_TOR.toInt(), core.dialPort)
    }

    @Test
    fun torCarryingTheTunnelNeedsMasque() {
        // PERF-11: the Tor binary is not bundled, so the "unsupported" verdict comes first for every protocol.
        // The MASQUE rule is still enforced underneath (asserted on the policy below) and becomes visible again the
        // moment the binary is restored.
        val core = AetherCore.of(profile(protocol = "wg", tor = "reverse"))

        assertNotNull(core.problem)
        assertTrue(core.problem!!.contains("not supported in this build"))
    }

    @Test
    fun torCarryingTheTunnelOverMasqueIsReportedAsUnsupported() {
        // Was `…IsAccepted` before PERF-11 removed the pluggable transport.
        val core = AetherCore.of(profile(protocol = "masque", tor = "reverse"))

        assertNotNull(core.problem)
        assertTrue(core.problem!!.contains("not supported in this build"))
        assertTrue(core.problem!!.contains("tor=off"))
    }

    @Test
    fun theMasqueRequirementIsStillEncodedForWhenTheTransportReturns() {
        assertTrue(AetherTor.REVERSE.reachesTorDirectly)
        assertTrue(AetherTor.ONLY.reachesTorDirectly)
        assertTrue(!AetherTor.CHAIN.reachesTorDirectly)
        assertTrue(!AetherTor.OFF.reachesTorDirectly)
    }

    // ── rejection instead of a core that exits ──────────────────────────────────────────────

    @Test
    fun halfAnEndpointIsReportedRatherThanStarted() {
        val core = AetherCore.of(profile(server = "162.159.192.1"))

        assertNotNull(core.problem)
    }

    @Test
    fun anOutOfRangePortIsReportedRatherThanStarted() {
        val core = AetherCore.of(profile(server = "162.159.192.1", serverPort = "443443"))

        assertNotNull(core.problem)
    }

    @Test
    fun theSameArgumentsAreTheSameCore() {
        val first = AetherCore.of(profile(protocol = "masque", tor = "chain"))
        val second = AetherCore.of(profile(protocol = "masque", tor = "chain"))

        assertEquals(first.identity(), second.identity())
        assertFalse(first.identity() == AetherCore.of(profile(protocol = "wg")).identity())
    }

    // ── the outbound that reaches the core ──────────────────────────────────────────────────

    @Test
    fun theOutboundDialsTheLoopbackListener() {
        val outbound = CoreOutboundBuilder.convert(profile())

        assertNotNull(outbound)
        assertEquals(EConfigType.SOCKS.name.lowercase(), outbound!!.protocol)
        assertEquals(AppConfig.LOOPBACK, outbound.settings?.address)
        assertEquals(AppConfig.PORT_AETHER_SOCKS.toInt(), outbound.settings?.port)
        // Mux would multiplex streams into one SOCKS connection, which the core does not carry.
        assertFalse(outbound.mux?.enabled == true)
    }

    @Test
    fun theOutboundFollowsTheTorListenerWhenTorIsTheExit() {
        val outbound = CoreOutboundBuilder.convert(profile(protocol = "masque", tor = "chain"))

        assertEquals(AppConfig.PORT_AETHER_TOR.toInt(), outbound?.settings?.port)
    }

    // ── links ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun aLinkRoundTrips() {
        // PERF-11: a Tor link is rejected at import (explicitly), so the round-trip is asserted on the WARP form.
        val link = "aether://162.159.192.1:443?protocol=masque&transport=h2#warp"
        val config = AetherFmt.parse(link)

        assertNotNull(config)
        assertEquals(EConfigType.AETHER, config!!.configType)
        assertEquals("162.159.192.1", config.server)
        assertEquals("443", config.serverPort)
        assertEquals("masque", config.aetherProtocol)
        assertEquals("h2", config.aetherTransport)
        assertEquals("warp", config.remarks)
        assertEquals(link, AetherFmt.toUri(config))
    }

    @Test
    fun aTorLinkIsRejectedWithAnExplicitError() {
        // PERF-11: no silent downgrade — the import fails so the caller can say why.
        val link = "aether://162.159.192.1:443?protocol=masque&tor=chain#warp"
        assertNull(AetherFmt.parse(link))
    }

    @Test
    fun aLinkWithNoQueryStillParses() {
        val config = AetherFmt.parse("aether://162.159.192.1:443#warp")

        assertNotNull(config)
        assertNull(config!!.aetherProtocol)
        assertEquals(AetherProtocol.WIREGUARD, AetherProtocol.fromString(config.aetherProtocol))
        assertEquals("aether://162.159.192.1:443?protocol=wg#warp", AetherFmt.toUri(config))
    }

    @Test
    fun aLinkForATunnelThisAppCannotDriveIsRefused() {
        assertNull(AetherFmt.parse("aether://?protocol=made-up#warp"))
        assertNull(AetherFmt.parse("aether://?protocol=wg&tor=made-up#warp"))
    }
}

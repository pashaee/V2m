package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * DECOY phase: taking the global dialMode back out is the half that keeps the shared/speedtest/chain configs
 * clean, so it must give back what it replaced and be safe to call any number of times.
 */
class Decoy222RemoveTest {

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

    private fun vless() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "vless",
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
    fun removingThreeTimesLeavesTheOutboundCleanAndStable() {
        val outbound = CoreOutboundBuilder.convert(vless())!!
        val sockopt = outbound.ensureSockopt()
        assertEquals(expected, sockopt.dialMode)

        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        assertNull(sockopt.dialMode)
        val afterFirstRemoval = JsonUtil.toJson(outbound)

        repeat(2) {
            CoreOutboundBuilder.removeGlobalDecoy222(outbound)
            assertEquals(afterFirstRemoval, JsonUtil.toJson(outbound))
        }
        // The keep-alive values are not ours and stay.
        assertNotNull(sockopt.tcpKeepAliveIdle)
        assertEquals(false, sockopt.tcpFastOpen)
    }

    @Test
    fun theProfilesOwnDialModeIsGivenBack() {
        val outbound = CoreOutboundBuilder.convert(vless())!!
        val sockopt = outbound.ensureSockopt()
        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        sockopt.dialMode = "oob.1200"

        CoreOutboundBuilder.applyGlobalDecoy222(outbound, vless(), capabilitySupported = true)
        assertEquals(expected, sockopt.dialMode)

        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        assertEquals("oob.1200", sockopt.dialMode)
    }

    @Test
    fun aSockoptCreatedOnlyForTheDecoyDisappears() {
        val outbound = V2rayConfig.OutboundBean(
            protocol = "vless",
            settings = V2rayConfig.OutboundBean.OutSettingsBean(),
            streamSettings = V2rayConfig.OutboundBean.StreamSettingsBean(network = "tcp", security = "tls"),
        )
        CoreOutboundBuilder.applyGlobalDecoy222(outbound, vless(), capabilitySupported = true)
        assertNotNull(outbound.streamSettings?.sockopt)

        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        assertNull("the sockopt only existed for the decoy", outbound.streamSettings?.sockopt)
    }

    @Test
    fun anOutboundWithoutADecoyIsUntouched() {
        Decoy222Capability.provider = FakeCapability(false)
        val outbound = CoreOutboundBuilder.convert(vless())!!
        val before = JsonUtil.toJson(outbound)
        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        assertEquals(before, JsonUtil.toJson(outbound))
        assertNull(outbound.streamSettings?.sockopt?.dialMode)
    }

    @Test
    fun aProfilesOwnDecoyIsNeverRemoved() {
        val outbound = CoreOutboundBuilder.convert(vless())!!
        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        outbound.ensureSockopt().dialMode = "Decoy222.auto.profile.example"

        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        assertEquals("Decoy222.auto.profile.example", outbound.streamSettings?.sockopt?.dialMode)
    }

    @Test
    fun aWireGuardOutboundIsSafeToPassThrough() {
        val outbound = V2rayConfig.OutboundBean(protocol = "wireguard")
        CoreOutboundBuilder.removeGlobalDecoy222(outbound)
        assertNull(outbound.streamSettings)
    }
}

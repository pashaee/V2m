package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C2 wiring: Telegram + Instagram/Meta pre-rules and the Aether/QUIC/IPv6 tail, as emitted into the config.
 *
 * The two-state assertion is the important one: a non-Aether CF profile gets the QUIC/UDP-443 block, while an
 * Aether profile gets a blanket UDP block and **no** duplicate QUIC rule.
 */
class C2RoutingWiringTest {

    @Test
    fun telegramAndInstagramGoToTheSelectedProxy() {
        val pre = RoutingPreRules.preRules(telegramEnabled = true)
        assertEquals(2, pre.count { it.ip != null })
        val instagram = pre.single { it.domain != null }
        assertEquals(AppConfig.TAG_PROXY, instagram.outboundTag)
        assertTrue(instagram.domain!!.contains("geosite:instagram"))
        assertTrue(instagram.domain!!.any { it.contains("cdninstagram") })
        assertTrue(instagram.domain!!.any { it.contains("fbcdn") })
        // Nothing in the pre-rules may route to Aether/blocked/direct.
        pre.forEach { assertEquals(AppConfig.TAG_PROXY, it.outboundTag) }
    }

    @Test
    fun telegramCanBeDisabledButInstagramKeepsWorking() {
        val pre = RoutingPreRules.preRules(telegramEnabled = false)
        assertEquals(1, pre.size)
        assertEquals(AppConfig.TAG_PROXY, pre.single().outboundTag)
        assertTrue(pre.single().domain!!.contains("geosite:instagram"))
    }

    @Test
    fun aNonAetherCloudflareProfileGetsTheQuicBlockAndTheIpv6Drop() {
        val tail = RoutingPreRules.tailRules(
            aetherActive = false,
            quicAction = QuicRoutingPolicy.Action.BLOCK,
            blockIpv6 = true,
        )
        assertTrue(tail.any { it.network == "udp" && it.port == "443" && it.outboundTag == AppConfig.TAG_BLOCKED })
        assertTrue(tail.any { it.network == "tcp,udp" && it.ip?.contains("::/0") == true })
        // No blanket UDP block in this state.
        assertTrue("unexpected blanket udp block", tail.none { it.network == "udp" && it.port == null })
    }

    @Test
    fun anAetherProfileGetsABlanketUdpBlockAndNoQuicDuplicate() {
        val tail = RoutingPreRules.tailRules(
            aetherActive = true,
            quicAction = QuicRoutingPolicy.Action.BLOCK,
            blockIpv6 = true,
        )
        assertEquals(1, tail.size)
        val block = tail.single()
        assertEquals("udp", block.network)
        assertNull("the Aether block must not duplicate the QUIC rule", block.port)
        assertEquals(AppConfig.TAG_BLOCKED, block.outboundTag)
    }

    @Test
    fun proxiedQuicWithIpv6EnabledEmitsNoTail() {
        assertTrue(
            RoutingPreRules.tailRules(
                aetherActive = false,
                quicAction = QuicRoutingPolicy.Action.PROXY,
                blockIpv6 = false,
            ).isEmpty()
        )
    }

    @Test
    fun fakeDnsNeverFakesTheServerHostOrLanNames() {
        val servers = FakeDnsPolicy.serverHosts(listOf("Edge.Example.com.", " 10.0.0.1 "))
        assertFalse(FakeDnsPolicy.mayFakeDomain("edge.example.com", servers))
        assertFalse(FakeDnsPolicy.mayFakeDomain("localhost", servers))
        assertFalse(FakeDnsPolicy.mayFakeDomain("router.local", servers))
        assertFalse(FakeDnsPolicy.mayFakeDomain("192.168.1.1", servers))
        assertTrue(FakeDnsPolicy.mayFakeDomain("www.instagram.com", servers))
    }

    @Test
    fun fakeDnsIsGatedOnTheDnsModuleAndAnExplicitOrLearnedOptIn() {
        assertTrue(FakeDnsPolicy.isActive(localDnsEnabled = true, userEnabled = true, tunedEnabled = false))
        assertTrue(FakeDnsPolicy.isActive(localDnsEnabled = true, userEnabled = false, tunedEnabled = true))
        assertFalse(FakeDnsPolicy.isActive(localDnsEnabled = false, userEnabled = true, tunedEnabled = true))
        assertFalse(FakeDnsPolicy.isActive(localDnsEnabled = true, userEnabled = false, tunedEnabled = false))
    }
}

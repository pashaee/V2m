package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C2 wiring: Telegram + Instagram/Meta pre-rules, the UDP guards and the IPv6 tail, as emitted into the config.
 *
 * The two-state assertion is the important one: a non-Aether CF profile gets the QUIC/UDP-443 guard, while an
 * Aether profile gets a blanket UDP guard and **no** duplicate QUIC rule.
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
    fun aNonAetherCloudflareProfileGetsTheQuicGuardAndTheIpv6TailSeparately() {
        val head = RoutingPreRules.headRules(aetherActive = false, quicAction = QuicRoutingPolicy.Action.BLOCK)
        assertEquals(1, head.size)
        assertTrue(head.single().network == "udp" && head.single().port == "443")
        assertEquals(AppConfig.TAG_BLOCKED, head.single().outboundTag)

        val tail = RoutingPreRules.ipv6TailRules(blockIpv6 = true)
        assertEquals(1, tail.size)
        assertTrue(tail.single().network == "tcp,udp" && tail.single().ip?.contains("::/0") == true)
        // The guard is not the blanket block.
        assertTrue("unexpected blanket udp block", head.none { it.network == "udp" && it.port == null })
    }

    @Test
    fun anAetherProfileGetsABlanketUdpGuardAndNoQuicDuplicate() {
        val head = RoutingPreRules.headRules(aetherActive = true, quicAction = QuicRoutingPolicy.Action.BLOCK)
        assertEquals(1, head.size)
        val block = head.single()
        assertEquals("udp", block.network)
        assertNull("the Aether block must not duplicate the QUIC rule", block.port)
        assertEquals(AppConfig.TAG_BLOCKED, block.outboundTag)
    }

    @Test
    fun proxiedQuicWithIpv6EnabledEmitsNoGuardAndNoTail() {
        assertTrue(
            RoutingPreRules.headRules(aetherActive = false, quicAction = QuicRoutingPolicy.Action.PROXY).isEmpty()
        )
        assertTrue(RoutingPreRules.ipv6TailRules(blockIpv6 = false).isEmpty())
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

package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CR-04: IPv6 must be captured even when the user disabled it, otherwise the family leaves the device
 * outside the tunnel. These tests pin the route plan the VpnService builder consumes.
 */
class VpnRoutePlanTest {

    private val lanBypass = listOf("10.0.0.0/8", "192.168.0.0/16", "broken", "10.1.2.3/99")

    @Test
    fun ipv6DisabledStillCapturesTheWholeFamily() {
        val routes = VpnRoutePlan.routes(ipv6Enabled = false, bypassLan = false, routedIpList = emptyList())

        assertTrue(routes.contains(VpnRoutePlan.Route("::", 0)))
        assertEquals(VpnRoutePlan.Route("0.0.0.0", 0), routes.first())
    }

    @Test
    fun ipv6EnabledUsesTheFullRoute() {
        val routes = VpnRoutePlan.ipv6Routes(ipv6Enabled = true, bypassLan = false)
        assertEquals(listOf(VpnRoutePlan.Route("::", 0)), routes)
    }

    @Test
    fun lanBypassKeepsOnlyThePublicAndUlaRangesForIpv6() {
        val routes = VpnRoutePlan.ipv6Routes(ipv6Enabled = true, bypassLan = true)
        assertEquals(
            listOf(VpnRoutePlan.Route("2000::", 3), VpnRoutePlan.Route("fc00::", 18)),
            routes
        )
    }

    @Test
    fun ipv6DisabledIgnoresTheBypassForIpv6() {
        // Even with LAN bypass on, a disabled family is captured completely (and dropped by the core).
        val routes = VpnRoutePlan.ipv6Routes(ipv6Enabled = false, bypassLan = true)
        assertEquals(listOf(VpnRoutePlan.Route("::", 0)), routes)
    }

    @Test
    fun ipv4BypassListIsValidated() {
        val routes = VpnRoutePlan.ipv4Routes(bypassLan = true, routedIpList = lanBypass)

        assertEquals(listOf(VpnRoutePlan.Route("10.0.0.0", 8), VpnRoutePlan.Route("192.168.0.0", 16)), routes)
    }

    @Test
    fun invalidOrEmptyBypassListFallsBackToTheDefaultRoute() {
        assertEquals(listOf(VpnRoutePlan.Route("0.0.0.0", 0)), VpnRoutePlan.ipv4Routes(true, emptyList()))
        assertEquals(listOf(VpnRoutePlan.Route("0.0.0.0", 0)), VpnRoutePlan.ipv4Routes(true, listOf("bad")))
        assertEquals(listOf(VpnRoutePlan.Route("0.0.0.0", 0)), VpnRoutePlan.ipv4Routes(false, lanBypass))
    }

    @Test
    fun fullPlanAlwaysContainsBothFamilies() {
        listOf(true, false).forEach { bypass ->
            val plan = VpnRoutePlan.routes(ipv6Enabled = false, bypassLan = bypass, routedIpList = lanBypass)
            assertTrue(plan.any { !it.address.contains(':') })
            assertTrue(plan.any { it.address == "::" })
        }
    }
}

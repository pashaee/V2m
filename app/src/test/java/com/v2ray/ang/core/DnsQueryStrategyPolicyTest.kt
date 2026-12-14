package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 3, item 5: IPv4-only links and the DNS answer family.
 *
 * Three things are deliberately not conflated: the family the outbound dials the server with (the core's `sockopt` /
 * happy-eyeballs, not this code), `dns.queryStrategy` (this decision, the family handed to applications), and IPv6
 * traffic inside the VPN (`VpnRoutePlan` / the `::/0` rule). Only the middle one is decided here, and only for the
 * current build — the user's IPv6 setting is never rewritten and nothing is persisted per network.
 */
class DnsQueryStrategyPolicyTest {

    @Test
    fun ipv6DisabledAlwaysUsesIpv4Answers() {
        assertEquals(DnsQueryStrategyPolicy.USE_IPV4, DnsQueryStrategyPolicy.of(false, true))
        assertEquals(DnsQueryStrategyPolicy.USE_IPV4, DnsQueryStrategyPolicy.of(false, null))
    }

    @Test
    fun aDualStackLinkUsesBothFamilies() {
        assertEquals(DnsQueryStrategyPolicy.USE_IP, DnsQueryStrategyPolicy.of(true, true))
    }

    @Test
    fun anIpv4OnlyLinkDoesNotHandOutUnusableIpv6Answers() {
        // IPv6 is enabled by the user, but the carrier reports no IPv6 default route: AAAA only stalls applications.
        assertEquals(DnsQueryStrategyPolicy.USE_IPV4, DnsQueryStrategyPolicy.of(true, false))
    }

    @Test
    fun anUnknownLinkStateKeepsThePreviousBehaviour() {
        // Guessing "IPv4-only" would silently drop AAAA for every device whose platform does not answer.
        assertEquals(DnsQueryStrategyPolicy.USE_IP, DnsQueryStrategyPolicy.of(true, null))
    }
}

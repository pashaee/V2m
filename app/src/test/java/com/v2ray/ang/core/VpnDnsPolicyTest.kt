package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B-1: what the VPN interface advertises as its resolver.
 *
 * Only literal IPs can be advertised (Android silently falls back to the underlying network's resolver for a
 * hostname, which is a DNS leak), at most two are used (stacked timeouts), and the single placeholder is used
 * only when the user configured nothing usable — no second default resolver is invented.
 */
class VpnDnsPolicyTest {

    @Test
    fun usableIpsAreKeptInTheUsersOrderAndCappedAtTwo() {
        val plan = VpnDnsPolicy.plan(listOf("9.9.9.9", " 149.112.112.112 ", "1.1.1.1", "1.0.0.1"))
        assertEquals(listOf("9.9.9.9", "149.112.112.112"), plan.servers)
        assertFalse(plan.usedFallback)
        assertTrue(plan.rejected.isEmpty())
    }

    @Test
    fun aHostnameIsNeverAdvertisedAsAResolver() {
        val plan = VpnDnsPolicy.plan(listOf("dns.example.com", "  ", "9.9.9.9"))
        assertEquals(listOf("9.9.9.9"), plan.servers)
        assertEquals(listOf("dns.example.com"), plan.rejected)
        assertFalse(plan.usedFallback)
    }

    @Test
    fun thePlaceholderAppliesOnlyWhenNothingUsableIsConfigured() {
        val plan = VpnDnsPolicy.plan(listOf("https://cloudflare-dns.com/dns-query"), fallback = "1.1.1.1")
        assertEquals(listOf("1.1.1.1"), plan.servers)
        assertTrue(plan.usedFallback)
        assertEquals(listOf("https://cloudflare-dns.com/dns-query"), plan.rejected)
    }

    @Test
    fun anUnusableFallbackLeavesTheInterfaceWithoutAResolverInsteadOfGuessing() {
        val plan = VpnDnsPolicy.plan(emptyList(), fallback = "not-an-ip")
        assertTrue(plan.servers.isEmpty())
        assertFalse(plan.usedFallback)
    }

    @Test
    fun theDefaultPlaceholderIsTheSingleDocumentedConstant() {
        val plan = VpnDnsPolicy.plan(emptyList())
        assertEquals(listOf(AppConfig.DNS_VPN), plan.servers)
        assertTrue(plan.usedFallback)
    }

    @Test
    fun duplicatesAreCollapsedSoTheSameResolverIsNotQueriedTwice() {
        val plan = VpnDnsPolicy.plan(listOf("9.9.9.9", "9.9.9.9", "9.9.9.9"))
        assertEquals(listOf("9.9.9.9"), plan.servers)
    }
}

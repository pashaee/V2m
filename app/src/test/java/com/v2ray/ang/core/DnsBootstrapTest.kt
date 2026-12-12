package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-05: a DoH/DoT hostname must be bootstrapped to a validated address before the local DNS hijack is
 * enabled, otherwise the resolver is resolved by the module that is starting (a loop).
 */
class DnsBootstrapTest {

    private val resolvers = listOf(
        "https://cloudflare-dns.com/dns-query",
        "https://1.1.1.1/dns-query",
        "tls://dot.example.org:853",
        "https://unresolvable.example.net/dns-query",
    )

    private val lookup: (String) -> List<String>? = { host ->
        when (host) {
            "cloudflare-dns.com" -> listOf("104.16.248.249", "104.16.249.249")
            "dot.example.org" -> listOf("0.0.0.0", "10.1.2.3") // poisoned/bogon only
            else -> null
        }
    }

    @Test
    fun hostnamesAreDetectedAndIpLiteralsAreNot() {
        assertEquals("cloudflare-dns.com", DnsBootstrapPolicy.hostOf("https://cloudflare-dns.com/dns-query"))
        assertEquals("dot.example.org", DnsBootstrapPolicy.hostOf("tls://dot.example.org:853"))
        assertNull(DnsBootstrapPolicy.hostOf("https://1.1.1.1/dns-query"))
        assertNull(DnsBootstrapPolicy.hostOf("223.5.5.5"))
        assertNull(DnsBootstrapPolicy.hostOf("localhost"))
        assertNull(DnsBootstrapPolicy.hostOf(null))
    }

    @Test
    fun planPinsOnlyValidatedAddressesAndReportsTheRest() {
        val plan = DnsBootstrapPolicy.plan(resolvers, lookup)

        assertEquals(listOf("104.16.248.249", "104.16.249.249"), plan.pins["cloudflare-dns.com"])
        // dot.example.org resolved to bogons only: it must not be pinned.
        assertNull(plan.pins["dot.example.org"])
        assertTrue(plan.unresolvedHosts.contains("dot.example.org"))
        assertTrue(plan.unresolvedHosts.contains("unresolvable.example.net"))
        // The server list itself is untouched, so an unpinned resolver still reaches the proxy path.
        assertEquals(resolvers, plan.servers)
    }

    @Test
    fun bogonsAreRejectedForPublicUse() {
        listOf("0.0.0.0", "10.0.0.1", "127.0.0.1", "169.254.1.1", "172.20.1.1", "192.168.1.1", "224.0.0.1", "255.255.255.255")
            .forEach { assertTrue("$it must be a bogon", DnsBootstrapPolicy.isBogon(it)) }

        listOf("1.1.1.1", "104.16.248.249", "8.8.8.8", "2001:db8::1", "2606:4700::1111")
            .forEach { assertTrue("$it must not be a bogon", !DnsBootstrapPolicy.isBogon(it)) }

        listOf("::1", "fe80::1", "fd00::1", "::").forEach {
            assertTrue("$it must be a bogon", DnsBootstrapPolicy.isBogon(it))
        }
        assertTrue(DnsBootstrapPolicy.isBogon("not-an-ip"))
        assertTrue(DnsBootstrapPolicy.isBogon(null))
    }

    @Test
    fun validPinsFiltersAndDeduplicates() {
        assertEquals(
            listOf("1.1.1.1", "8.8.8.8"),
            DnsBootstrapPolicy.validPins(listOf("1.1.1.1", "10.0.0.1", "1.1.1.1", " 8.8.8.8 ", ""))
        )
        assertTrue(DnsBootstrapPolicy.validPins(null).isEmpty())
    }

    @Test
    fun allUnresolvedMeansNoHijackIsAllowed() {
        val plan = DnsBootstrapPolicy.plan(listOf("https://down.example.com/dns-query")) { null }
        assertTrue(plan.unresolvedHosts.isNotEmpty())
        assertTrue(plan.pins.isEmpty())
    }

    @Test
    fun ipLiteralResolversNeverAppearInTheUnresolvedList() {
        val plan = DnsBootstrapPolicy.plan(listOf("https://1.1.1.1/dns-query", "tls://8.8.8.8"), lookup)
        assertTrue(plan.unresolvedHosts.isEmpty())
        assertTrue(plan.pins.isEmpty())
    }
}

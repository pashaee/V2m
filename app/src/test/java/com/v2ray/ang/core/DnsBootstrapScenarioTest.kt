package com.v2ray.ang.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 3, item 4: the three DNS questions are kept apart.
 *
 * 1. **resolving the server address** (`ensureServerHostPinned`): an IP literal needs no lookup; a hostname is pinned
 *    only from a validated answer or a valid cache,
 * 2. **resolving the resolver hostname** ([DnsBootstrapPolicy]): a blocked direct lookup must not turn into a
 *    policy change — the resolver entry stays configured and port 53 keeps going through the proxy,
 * 3. **DNS inside the tunnel** after the connection: not modelled here, and the report says so.
 *
 * Nothing in this file performs I/O: every lookup is a fake, every clock is injected, and no public resolver,
 * Cloudflare endpoint or device is contacted.
 */
class DnsBootstrapScenarioTest {

    private class FakeStorage : DnsPinStore.Storage {
        val map = linkedMapOf<String, String>()
        var generation = 0L
        override fun read(key: String): String? = map[key]
        override fun write(key: String, value: String?) {
            if (value.isNullOrBlank()) map.remove(key) else map[key] = value
        }

        override fun readGeneration(): Long = generation
        override fun writeGeneration(generation: Long) {
            this.generation = generation
        }
    }

    private val t0 = 1_700_000_000_000L
    private val netA = "n_aaaaaaaaaaaa"
    private val netB = "n_bbbbbbbbbbbb"
    private val doh = "https://cloudflare-dns.com/dns-query"
    private val validated = listOf("104.16.248.249")

    @Before
    fun installFake() {
        DnsPinStore.useStorageForTest(FakeStorage())
    }

    @After
    fun restore() {
        DnsPinStore.useStorageForTest(FakeStorage())
    }

    @Test
    fun aServerIpLiteralNeedsNoLookupAtAll() {
        var lookups = 0
        val plan = DnsBootstrapPolicy.plan(listOf("203.0.113.7", "https://1.1.1.1/dns-query")) {
            lookups++
            validated
        }
        assertEquals("an IP server/resolver must not cost a lookup", 0, lookups)
        assertTrue(plan.pins.isEmpty())
        assertTrue(plan.unresolvedHosts.isEmpty())
    }

    @Test
    fun aHostnameIsPinnedWhileItsValidatedCacheIsFresh() {
        // A fresh, validated answer was stored on this network...
        assertTrue(DnsPinStore.saveIfFresh(netA, "edge.example.com", validated, t0, DnsPinStore.currentGeneration()))
        // ... and a later build reuses it without touching the network.
        assertEquals(validated, DnsPinStore.load(netA, "edge.example.com", t0 + 60_000))
    }

    @Test
    fun anExpiredOrForeignCacheIsNotReused() {
        DnsPinStore.saveIfFresh(netA, "edge.example.com", validated, t0, DnsPinStore.currentGeneration())
        assertNull(
            "the 24 h TTL is the only lifetime a pin has",
            DnsPinStore.load(netA, "edge.example.com", t0 + DnsPinScope.TTL_MS + 1),
        )
        assertNull(
            "another network must never see this answer",
            DnsPinStore.load(netB, "edge.example.com", t0 + 60_000),
        )
    }


    @Test
    fun aCompletelyBlockedBootstrapNeverTurnsThePolicyIntoDirect() {
        val entries = listOf(doh, "tls://dot.example.net:853")
        val plan = DnsBootstrapPolicy.plan(entries) { null }
        assertEquals("every resolver host is reported unresolved", entries.size, plan.unresolvedHosts.size)
        assertTrue(plan.pins.isEmpty())
        // The resolver list is untouched: the caller disables the local DNS hijack and keeps port 53 on the proxy.
        assertEquals(entries, plan.servers)
    }

    @Test
    fun anInTunnelUsableResolverIsNotDroppedBecauseDirectResolutionIsBlocked() {
        // The resolver is reachable only from inside the tunnel, so the direct lookup fails.
        val plan = DnsBootstrapPolicy.plan(listOf(doh)) { null }
        assertTrue(DnsBootstrapPolicy.hostOf(doh) in plan.unresolvedHosts)
        assertTrue(plan.pins.isEmpty())
        // It is *not* removed from the DNS module's server list — only the pin (and the hijack) is skipped.
        assertEquals(listOf(doh), plan.servers)
        // The two facts are different: syntax is valid, direct reachability is not.
        assertTrue(DnsResolverValidation.isSyntacticallyValid(doh))
    }

    @Test
    fun everyAllowedResolverFailingLeavesNoPinAndNoInventedFallback() {
        val entries = listOf(doh, "https://dns.google/dns-query", "tls://dot.example.net:853")
        var asked = 0
        val plan = DnsBootstrapPolicy.plan(entries) {
            asked++
            null
        }
        assertEquals(entries.size, asked)
        assertTrue(plan.pins.isEmpty())
        assertEquals(entries.size, plan.unresolvedHosts.size)
        assertEquals("no public resolver may be invented", entries, plan.servers)
    }

    @Test
    fun aPoisonedAnswerIsNotTreatedAsAuthentic() {
        val plan = DnsBootstrapPolicy.plan(listOf(doh)) { listOf("10.0.0.1", "0.0.0.0") }
        assertTrue(plan.pins.isEmpty())
        assertTrue(plan.unresolvedHosts.contains("cloudflare-dns.com"))
        // Non-bogon is only a syntax/range filter; identity still depends on the TLS handshake to the resolver, which
        // this policy deliberately does not weaken.
        assertFalse(DnsBootstrapPolicy.isBogon("104.16.248.249"))
    }

    @Test
    fun aLookupStaysInsideItsBudgetEvenWhenAResolverIsSlow() {
        var now = 0L
        val plan = DnsBootstrapPolicy.plan(
            entries = listOf(doh, "https://dns.google/dns-query"),
            now = { now },
            budgetMs = 2_000L,
            perLookupMs = 1_500L,
        ) { _, timeout ->
            now += timeout
            null
        }
        assertEquals(2_000L, now)
        assertEquals(2, plan.unresolvedHosts.size)
    }
}

package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B-2: a blocked DoH/DoT resolver must not stretch the tunnel start.
 *
 * `HttpUtil.resolveHostToIP` is bounded per lookup (1.5 s, see `DnsLookupTimeoutTest`); this test bounds the
 * *whole* bootstrap. The clock and the lookup are injected, so a "blocked resolver" is simulated by a lookup
 * that eats the budget instead of a real network.
 */
class DnsBootstrapBudgetTest {

    private fun entry(host: String) = "https://$host/dns-query"

    @Test
    fun aBlockedResolverCannotStackTimeoutsBeyondTheBudget() {
        var now = 0L
        val asked = mutableListOf<String>()
        val plan = DnsBootstrapPolicy.plan(
            entries = listOf(entry("a.example"), entry("b.example"), entry("c.example")),
            now = { now },
            budgetMs = DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS,
            lookup = { host ->
                asked.add(host)
                now += 1_200L
                null
            },
        )
        // Two 1.2 s attempts fit the 2 s budget; the third is reported unresolved without a lookup.
        assertEquals(listOf("a.example", "b.example"), asked)
        assertEquals(listOf("a.example", "b.example", "c.example"), plan.unresolvedHosts)
        assertTrue(plan.pins.isEmpty())
    }

    @Test
    fun aReachableResolverIsStillPinnedInsideTheBudget() {
        var now = 0L
        val plan = DnsBootstrapPolicy.plan(
            entries = listOf(entry("dns.example")),
            now = { now },
            budgetMs = 2_000L,
            lookup = {
                now += 100L
                listOf("203.0.113.5")
            },
        )
        assertEquals(listOf("203.0.113.5"), plan.pins["dns.example"])
        assertTrue(plan.unresolvedHosts.isEmpty())
    }

    @Test
    fun anIpResolverCostsNothingBecauseThereIsNoHostToResolve() {
        var lookups = 0
        val plan = DnsBootstrapPolicy.plan(listOf("1.1.1.1", "9.9.9.9")) {
            lookups++
            listOf("203.0.113.9")
        }
        assertEquals(0, lookups)
        assertTrue(plan.pins.isEmpty())
        assertTrue(plan.unresolvedHosts.isEmpty())
        assertEquals(listOf("1.1.1.1", "9.9.9.9"), plan.servers)
    }

    @Test
    fun aPinnedHostIsNeverLookedUpTwice() {
        var lookups = 0
        val plan = DnsBootstrapPolicy.plan(
            listOf(entry("dns.example"), entry("dns.example"), "https://dns.example:8443/dns-query")
        ) {
            lookups++
            listOf("203.0.113.7")
        }
        assertEquals(1, lookups)
        assertTrue(plan.unresolvedHosts.isEmpty())
    }

    @Test
    fun eachLookupIsCappedToTheBudgetLeftBeforeItStarts() {
        var now = 0L
        val asked = mutableListOf<Pair<String, Long>>()
        val plan = DnsBootstrapPolicy.plan(
            entries = listOf(entry("a.example"), entry("b.example"), entry("c.example")),
            now = { now },
            budgetMs = 2_000L,
            perLookupMs = 1_500L,
            lookup = { host, timeoutMs ->
                asked.add(host to timeoutMs)
                // A blocked resolver consumes exactly the timeout it was given.
                now += timeoutMs
                null
            },
        )
        // 1500 ms leaves 500 ms; the second lookup may not get another full 1500 ms.
        assertEquals(listOf("a.example" to 1_500L, "b.example" to 500L), asked)
        // The third host is reported unresolved without ever being looked up.
        assertEquals(listOf("a.example", "b.example", "c.example"), plan.unresolvedHosts)
        assertTrue(plan.pins.isEmpty())
        assertEquals(2_000L, now)
    }

    @Test
    fun aFastAnswerInsideTheRemainingBudgetIsStillPinned() {
        var now = 0L
        val plan = DnsBootstrapPolicy.plan(
            entries = listOf(entry("slow.example"), entry("fast.example")),
            now = { now },
            budgetMs = 2_000L,
            perLookupMs = 1_500L,
            lookup = { host, timeoutMs ->
                when (host) {
                    "slow.example" -> {
                        now += timeoutMs // blocked, uses its whole 1500 ms
                        null
                    }
                    else -> {
                        // A real answer arrives well inside its 500 ms share.
                        now += 100L
                        listOf("203.0.113.5")
                    }
                }
            },
        )
        assertEquals(listOf("203.0.113.5"), plan.pins["fast.example"])
        assertEquals(listOf("slow.example"), plan.unresolvedHosts)
        assertTrue(now <= 2_000L)
    }

    @Test
    fun theDefaultBudgetKeepsTheStartPathShort() {
        assertTrue(DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS <= 3_000L)
        assertTrue(DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS > 0L)
    }
}


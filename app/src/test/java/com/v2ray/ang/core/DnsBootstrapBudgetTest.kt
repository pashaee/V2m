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
        val asked = mutableListOf<Pair<String, Long>>()
        val plan = DnsBootstrapPolicy.plan(
            entries = listOf(entry("a.example"), entry("b.example"), entry("c.example")),
            now = { now },
            budgetMs = DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS,
            perLookupMs = DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS,
            lookup = { host, timeoutMs ->
                asked.add(host to timeoutMs)
                // The blocked resolver consumes exactly the window it was given.
                now += timeoutMs
                null
            },
        )
        // V2-DNS-004: the first lookup gets the whole 2.5 s; the other hosts are reported unresolved without a
        // lookup at all, so a blocked resolver can never stack its timeouts.
        assertEquals(listOf("a.example" to DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS), asked)
        assertEquals(listOf("a.example", "b.example", "c.example"), plan.unresolvedHosts)
        assertTrue(plan.pins.isEmpty())
        assertEquals(DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS, now)
    }

    @Test
    fun theDefaultBudgetCoversAllFourTiersAndLeavesRoomForTheSystemFallback() {
        // V2-DNS-004: four tiers of the report, no new resolver invented.
        val tiers = com.v2ray.ang.AppConfig.DNS_BOOTSTRAP_TIERS
        assertEquals(4, tiers.size)
        assertTrue(tiers.all { it.size >= 2 })
        // 3/4 of the default lookup is the domestic window; it must cover 4 × ROUND_MS (1 600 ms) plus a TCP try.
        val domestic = DnsBootstrapPolicy.domesticBudget(DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS)
        val tiersWorstCase = tiers.size * BootstrapDns.ROUND_MS
        assertTrue(
            "domestic window $domestic ms must cover ${tiers.size} tiers ($tiersWorstCase ms)",
            domestic >= tiersWorstCase,
        )
        // The platform resolver keeps a real share of the lookup.
        assertTrue(domestic < DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS)
        assertTrue(DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS - domestic >= 500L)
        // Documented ceiling for the bootstrap delay.
        assertTrue(DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS <= 2_500L)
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


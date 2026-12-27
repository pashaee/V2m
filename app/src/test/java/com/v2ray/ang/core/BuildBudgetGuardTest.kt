package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * C-003: the cold build's worst case stays inside the reload watchdog.
 *
 * The build does its blocking I/O in one place: the decoy pointer chain (one decision per build, up to
 * [AppConfig.DECOY_RESOLVE_BUDGET_MS]) and the DNS bootstrap phases. Before C-003 the bootstrap phases each
 * bought a fresh 2.5 s budget of their own (resolver plan, then one per domain outbound, then the same domains
 * again in the retry phase), which a blocked resolver could stack far past `RELOAD_BUILD_TIMEOUT_MS` — the
 * handover reload would then time out and keep the old config. One build-wide DNS deadline now bounds all of
 * them together.
 *
 * Arithmetic (measured against the constants, not guessed):
 *   worst case = shared DNS deadline (2 500 ms) + decoy chain (2 000 ms) = 4 500 ms
 *   watchdog    = RELOAD_BUILD_TIMEOUT_MS (6 000 ms)  → margin 1 500 ms
 */
class BuildBudgetGuardTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun theColdBuildWorstCaseLeavesARealMarginUnderTheWatchdog() {
        val dnsWorstMs = DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS
        val decoyWorstMs = AppConfig.DECOY_RESOLVE_BUDGET_MS
        val worstMs = dnsWorstMs + decoyWorstMs

        assertEquals("the DNS deadline is the shared one per build", 2_500L, dnsWorstMs)
        assertEquals("the decoy chain keeps one confirmation budget", 2_000L, decoyWorstMs)
        assertEquals("worst case of one cold build", 4_500L, worstMs)
        assertTrue(
            "worst case $worstMs ms must keep at least 1 000 ms of margin under the 6 000 ms watchdog",
            worstMs <= RELOAD_BUILD_TIMEOUT_MS - 1_000L,
        )
    }

    @Test
    fun theWatchdogValueIsTheOneThisGuardAssumes() {
        val manager = source("app/src/main/java/com/v2ray/ang/core/CoreServiceManager.kt")
        assertTrue(
            "RELOAD_BUILD_TIMEOUT_MS must still be 6 s, otherwise this guard is stale",
            manager.contains("private const val RELOAD_BUILD_TIMEOUT_MS = 6_000L"),
        )
    }

    @Test
    fun oneDeadlineIsSharedByEveryDnsPhaseOfABuild() {
        val config = source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        assertTrue(
            "the build creates one DNS deadline",
            config.contains("val dnsDeadlineAt = System.currentTimeMillis() + DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS"),
        )
        assertTrue("the resolver plan spends it", config.contains("buildDnsBootstrapPlan(dnsDeadlineAt)"))
        assertTrue(
            "the first pin phase spends it",
            config.contains("resolveOutboundDomainsToHosts(v2rayConfig, tuning, dnsDeadlineAt)"),
        )
        assertTrue(
            "the retry phase spends it",
            config.contains("ensureServerHostPinned(v2rayConfig, tuning, dnsDeadlineAt)"),
        )
        assertFalse(
            "no phase may start a fresh full budget again",
            config.contains("perLookupMs = DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS"),
        )
        assertFalse(
            "and no pin lookup may fall back to the full budget",
            config.contains("HttpUtil.resolveHost(\n            domain,\n            preferIpv6,\n            DnsBootstrapPolicy.DEFAULT_LOOKUP_BUDGET_MS,"),
        )
    }
}

/** `RELOAD_BUILD_TIMEOUT_MS` is private to [CoreServiceManager]; the value is pinned by source in this file. */
private const val RELOAD_BUILD_TIMEOUT_MS = 6_000L

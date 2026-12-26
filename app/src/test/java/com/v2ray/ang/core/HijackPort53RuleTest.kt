package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * DNS-001: when the local DNS hijack is not really active, port 53 must still be routed to the proxy path.
 *
 * `configureLocalDns` skips the hijack while any resolver host is unresolved, but the `53 → proxy` rule was
 * only emitted when the local DNS preference was off, so an unpinned resolver left port 53 to the generic
 * routing rules (which may send it direct). Hosts that the config always pins through `dns.hosts` must not
 * count as unresolved in the first place.
 */
class HijackPort53RuleTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    private fun configManagerSource(): String =
        source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")

    private fun configureDnsBody(): String = configManagerSource()
        .substringAfter("private fun configureDns(")
        .substringBefore("private fun dnsQueryStrategy(")

    private fun bootstrapPlanBody(): String = configManagerSource()
        .substringAfter("private fun buildDnsBootstrapPlan()")
        .substringBefore("/**\n     * HI-04: the only addresses that may be pinned")

    @Test
    fun aStaticHostNeverCountsAsAnUnresolvedResolver() {
        val resolvers = listOf("https://cloudflare-dns.com/dns-query", "https://dns.invalid.example/dns-query")
        val plan = DnsBootstrapPolicy.plan(resolvers) { null }
        assertEquals(listOf("cloudflare-dns.com", "dns.invalid.example"), plan.unresolvedHosts)

        val narrowed = DnsBootstrapPolicy.withoutStaticHosts(plan, setOf("cloudflare-dns.com"))
        assertEquals(listOf("dns.invalid.example"), narrowed.unresolvedHosts)
        // The plan is a data class and only the unresolved list is narrowed.
        assertEquals(plan.servers, narrowed.servers)
        assertEquals(plan.pins, narrowed.pins)
        assertEquals("the input plan must not be mutated", 2, plan.unresolvedHosts.size)
    }

    @Test
    fun everyStaticallyPinnedResolverHostIsListed() {
        val plan = bootstrapPlanBody()
        val staticHosts = plan.substringAfter("val staticHosts = setOf(").substringBefore(")")
        val hosts = Regex("AppConfig\\.(DNS_[A-Z0-9_]+_DOMAIN)").findAll(staticHosts)
            .map { it.groupValues[1] }
            .toList()
        assertEquals(
            "the static list must contain exactly the 13 remaining resolver hosts of AppConfig",
            listOf(
                // V2-DNS-005: DNS_ALIDNS_DOMAIN is no longer pinned (223.5.5.5 is unreachable from Iran).
                "DNS_CISCO_SSE_DOMAIN", "DNS_CISCO_UMBRELLA_DOMAIN",
                "DNS_CLOUDFLARE_ONE_DOMAIN", "DNS_CLOUDFLARE_ONEDOT_DNS_DOMAIN",
                "DNS_CLOUDFLARE_DNS_COM_DOMAIN", "DNS_CLOUDFLARE_DNS_DOMAIN",
                "DNS_CLOUDFLARE_WARP_DOMAIN", "DNS_DNSPOD_DOH_DOMAIN", "DNS_DNSPOD_DOT_DOMAIN",
                "DNS_GOOGLE_DOMAIN", "DNS_QUAD9_DOMAIN", "DNS_SB_DOMAIN", "DNS_YANDEX_DOMAIN",
            ).sorted(),
            hosts.sorted()
        )
        // Every listed host is really pinned in `dns.hosts`, which is what makes the shortcut safe.
        val hostsBlock = configManagerSource()
            .substringAfter("private fun buildDnsHostsFromRoutingRules(")
            .substringBefore("val userHosts = ")
        hosts.forEach { name ->
            assertTrue("$name must be pinned in dns.hosts", hostsBlock.contains("hosts[AppConfig.$name]"))
        }
        assertTrue(plan.contains("return DnsBootstrapPolicy.withoutStaticHosts(plan, staticHosts)"))
    }

    @Test
    fun thePort53RuleIsAddedWheneverTheHijackIsNotActive() {
        val dns = configureDnsBody()
        assertTrue(dns.contains("val hijackActive = MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true &&"))
        assertTrue(dns.contains("dnsPlan.unresolvedHosts.isEmpty()"))
        assertTrue(dns.contains("val usesDnsOut = hijackActive || SettingsManager.isRootMode()"))
        val port53 = dns.substringAfter("if (!usesDnsOut) {").take(400)
        assertTrue("port 53 must be routed explicitly", port53.contains("port = \"53\""))
        assertTrue("the rule must target the resolved DNS outbound (proxy)", port53.contains("outboundTag = dnsTargetTag"))
        assertFalse("the rule belongs to the fallback branch only", dns.substringBefore("if (!usesDnsOut) {").contains("port = \"53\""))
    }
}

package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V2-DNS-005: AliDNS is removed from the active DNS paths without touching unrelated entries.
 *
 * The filter runs on the **host** of an entry, so a URL whose path merely mentions "alidns" survives. When the
 * filter empties the list, the existing `DNS_PROXY` fallback must still be reached — the fallback lives in
 * `SettingsManager.getRemoteDnsServers`, which reads MMKV, so that half is guarded on the source.
 */
class AliDnsHostFilterTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun anAliDnsEntryIsRemovedByHost() {
        val kept = DnsResolverValidation.withoutAliDns(
            listOf(
                "https://dns.alidns.com/dns-query",
                "https://dns.alidns.com:443/dns-query",
                "https://user@DNS.ALIDNS.COM./dns-query",
                "dns.alidns.com",
                "https://doh.pub/dns-query",
            )
        )
        assertEquals(listOf("https://doh.pub/dns-query"), kept)
    }

    @Test
    fun anUnrelatedResolverThatMerelyMentionsAliDnsInItsPathSurvives() {
        val entries = listOf(
            "https://dns.example.net/alidns/dns-query",
            "https://dns.alidns.com.example.net/dns-query",
            "https://not-alidns.example.org/dns-query?ref=alidns",
            "223.5.5.5",
        )
        // The raw-substring filter the report sketched would have dropped the first three; only the host counts.
        assertEquals(entries, DnsResolverValidation.withoutAliDns(entries))
    }

    @Test
    fun theAliDnsAddressListStaysForCompatibilityButIsNotUsedByAnyActivePath() {
        // The constant still compiles in AppConfig...
        assertTrue(AppConfig.DNS_ALIDNS_ADDRESSES.contains("223.5.5.5"))
        // ...but no active path emits it: neither the stable-phase host map nor the bootstrap static-host set.
        val config = source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        assertFalse(config.contains("hosts[AppConfig.DNS_ALIDNS_DOMAIN] = AppConfig.DNS_ALIDNS_ADDRESSES"))
        assertFalse(config.contains("AppConfig.DNS_ALIDNS_ADDRESSES"))
        val plan = config.substringAfter("private fun buildDnsBootstrapPlan()")
        val staticHosts = plan.substringAfter("val staticHosts = setOf(").substringBefore(")")
        assertFalse("AliDNS must not be an always-pinned resolver host", staticHosts.contains("DNS_ALIDNS_DOMAIN"))
    }

    @Test
    fun theUserEntryIsFilteredBeforeTheSyntaxFilterAndTheFallbackStillApplies() {
        val settings = source("app/src/main/java/com/v2ray/ang/handler/SettingsManager.kt")
        val getter = settings.substringAfter("fun getRemoteDnsServers(): List<String> {").substringBefore("\n    }")
        val filtered = getter.indexOf("DnsResolverValidation.withoutAliDns(")
        val syntax = getter.indexOf("Utils.isPureIpAddress(it) || Utils.isCoreDNSAddress(it)")
        assertTrue("the AliDNS filter must run on the split entries", filtered > 0)
        assertTrue("it must run before the syntax filter", filtered < syntax)
        assertTrue(
            "an emptied list must still fall back to DNS_PROXY",
            getter.contains("return listOf(AppConfig.DNS_PROXY)"),
        )
        assertTrue(getter.indexOf("return listOf(AppConfig.DNS_PROXY)") > syntax)
    }
}

package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V2-DNS-002 / G5: the resolver the VPN interface advertises must answer queries from the foreign exit.
 *
 * The report proposed replacing [AppConfig.DNS_VPN] with an Iranian resolver. The gate (G5) showed why that
 * breaks the tunnel: with the local DNS hijack off, port 53 goes to the proxy, so the advertised address is dialled
 * from the exit's public IP — an Iranian resolver drops a non-domestic client. The decision is therefore: keep the
 * advertised fallback globally reachable and use the domestic resolvers for the pre-tunnel bootstrap only. These
 * tests pin that decision, the user's value, and the hijack-off config path.
 */
class VpnDnsFallbackDecisionTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun theAdvertisedFallbackIsGloballyReachableAndNotADomesticBootstrapResolver() {
        assertEquals("1.1.1.1", AppConfig.DNS_VPN)
        val domestic = AppConfig.DNS_BOOTSTRAP_TIERS.flatten().toSet()
        assertFalse("the advertised resolver must not be a domestic bootstrap-only address",
            AppConfig.DNS_VPN in domestic)
        // The interface placeholder still resolves to that single documented constant.
        val plan = VpnDnsPolicy.plan(emptyList())
        assertEquals(listOf(AppConfig.DNS_VPN), plan.servers)
        assertTrue(plan.usedFallback)
    }

    @Test
    fun aUserConfiguredResolverIsKeptVerbatim() {
        // A real user value is never replaced by the default, and the default never overrides the user.
        val plan = VpnDnsPolicy.plan(listOf("9.9.9.9", " 149.112.112.112 "))
        assertEquals(listOf("9.9.9.9", "149.112.112.112"), plan.servers)
        assertFalse(plan.usedFallback)
        // An Iranian resolver chosen by the user is honoured as well (it is their call, not ours).
        val domestic = VpnDnsPolicy.plan(listOf("217.218.155.155"))
        assertEquals(listOf("217.218.155.155"), domestic.servers)
        assertFalse(domestic.usedFallback)
    }

    @Test
    fun theSeededDefaultIsTheSameConstantSoNoMigrationIsNeeded() {
        // G6: `ensureDefaultValue` seeds AppConfig.DNS_VPN. Because that constant is unchanged by this ticket, a
        // stored "1.1.1.1" is already the current default — there is nothing to migrate, and a real user value is
        // never rewritten. Both sides must keep pointing at the same constant.
        val settings = source("app/src/main/java/com/v2ray/ang/handler/SettingsManager.kt")
        assertTrue(settings.contains("ensureDefaultValue(AppConfig.PREF_VPN_DNS, AppConfig.DNS_VPN)"))
        val getter = settings.substringAfter("fun getVpnDnsServers(): List<String> {").substringBefore("}")
        assertTrue(getter.contains("MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_DNS) ?: AppConfig.DNS_VPN"))
    }

    @Test
    fun withTheHijackOffTheAdvertisedResolverIsReachedThroughTheProxy() {
        val config = source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        val dns = config.substringAfter("private fun configureDns(").substringBefore("private fun dnsQueryStrategy(")
        assertTrue(dns.contains("val usesDnsOut = hijackActive || SettingsManager.isRootMode()"))
        val branch = dns.substringAfter("if (!usesDnsOut) {").take(400)
        // Un-intercepted DNS leaves through the resolved DNS outbound (the proxy), not direct: that is what makes
        // a globally reachable advertised address sufficient, and a domestic one unusable.
        assertTrue(branch.contains("port = \"53\""))
        assertTrue(branch.contains("outboundTag = dnsTargetTag"))
        assertTrue(dns.contains("AppConfig.TAG_PROXY"))
    }
}

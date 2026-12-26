package com.v2ray.ang.core

import com.v2ray.ang.util.HttpUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V2-DNS-001: the bootstrap answer is cross-validated, and its provenance decides what may be pinned.
 *
 * Nothing here performs network I/O: the resolver answers are values, the wire helpers are pure, and the
 * system-resolver case uses `localhost`, which never leaves the machine. The last test guards the source of the
 * two pin sites, because "an untrusted answer is dialable but never pinned" is a wiring rule, not a pure one.
 */
class DnsBootstrapCrossValidationTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    private fun answer(server: String, vararg ips: String, cname: Boolean = false) =
        DnsBootstrapPolicy.ResolverAnswer(server = server, ips = ips.toList(), hadCnameChain = cname)

    @Test
    fun twoIndependentResolversThatAgreeAreAccepted() {
        val accepted = DnsBootstrapPolicy.crossValidate(
            listOf(
                answer("217.218.155.155", "104.16.248.249", "104.16.249.249"),
                answer("85.15.1.14", "104.16.248.249", "203.0.113.9"),
            )
        )
        // Only the address both resolvers returned may be pinned.
        assertEquals(listOf("104.16.248.249"), accepted)
        assertTrue(DnsBootstrapPolicy.hasAgreement(
            listOf(answer("a", "104.16.248.249"), answer("b", "104.16.248.249"))
        ))
    }

    @Test
    fun aSingleResolverCnameAnswerIsDialableButNotPinned() {
        val answers = listOf(answer("217.218.155.155", "203.0.113.7", cname = true))
        assertTrue("a CNAME chain from one resolver must not be pinned", DnsBootstrapPolicy.crossValidate(answers).isEmpty())
        // It is still dialable for this build (G3): a legitimate CDN domain must not fail hard.
        assertEquals(listOf("203.0.113.7"), DnsBootstrapPolicy.dialableAddresses(answers))
        assertFalse(DnsBootstrapPolicy.hasAgreement(answers))
    }

    @Test
    fun aCnameAnswerIsPinnableOnceASecondResolverConfirmsIt() {
        val accepted = DnsBootstrapPolicy.crossValidate(
            listOf(
                answer("217.218.155.155", "203.0.113.7", cname = true),
                answer("178.22.122.100", "203.0.113.7"),
            )
        )
        assertEquals(listOf("203.0.113.7"), accepted)
    }

    @Test
    fun aBogonAnswerIsRejectedEvenWhenTwoResolversAgree() {
        val accepted = DnsBootstrapPolicy.crossValidate(
            listOf(
                answer("217.218.155.155", "10.0.0.1", "0.0.0.0"),
                answer("85.15.1.14", "10.0.0.1", "0.0.0.0"),
            )
        )
        assertTrue("bogons stay rejected (ME-03 rule)", accepted.isEmpty())
        assertTrue(DnsBootstrapPolicy.dialableAddresses(listOf(answer("a", "10.0.0.1"))).isEmpty())
    }

    @Test
    fun anEmptyAnswerSetIsUntrustedAndEmpty() {
        assertTrue(DnsBootstrapPolicy.crossValidate(emptyList()).isEmpty())
        assertTrue(DnsBootstrapPolicy.dialableAddresses(emptyList()).isEmpty())
        // Nothing could answer for a non-public name: the result is empty and explicitly untrusted.
        assertEquals(DnsBootstrapPolicy.Resolution(emptyList(), trusted = false),
            BootstrapDns.resolve("localhost", ipv6Preferred = false, budgetMs = 300L))
        assertEquals(DnsBootstrapPolicy.Resolution(emptyList(), trusted = false),
            BootstrapDns.resolve("dns.google", ipv6Preferred = false, budgetMs = 200L, tiers = emptyList()))
    }

    @Test
    fun thePlatformResolverFallbackIsNeverTrusted() {
        HttpUtil.clearDnsCache()
        val resolution = HttpUtil.resolveHost("localhost", ipv6Preferred = false, timeoutMs = 800L)
        assertTrue("the system resolver must still answer", resolution?.ips?.isNotEmpty() == true)
        assertFalse("a system-resolver answer must never be treated as cross-validated (G2)",
            resolution?.trusted == true)
    }

    @Test
    fun onlyACrossValidatedAnswerCanReachAPinSite() {
        val config = source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        // The per-build `dns.hosts` pin (bootstrap plan) must drop an untrusted answer.
        val plan = config.substringAfter("private fun buildDnsBootstrapPlan()")
            .substringBefore("private fun")
        assertTrue(plan.contains("if (resolution?.trusted == true) resolution.ips else null"))

        // The 24 h pin (`DnsPinStore.saveIfFresh`) must be guarded by the provenance of the answer.
        val validated = config.substringAfter("private fun validatedPins(")
            .substringBefore("private fun isLocalDomain(")
        val trustedGate = validated.indexOf("pinAllowed")
        assertTrue("validatedPins must derive the pin gate from the answer provenance", trustedGate > 0)
        assertTrue(
            "saveIfFresh must come after the provenance gate",
            trustedGate < validated.indexOf("DnsPinStore.saveIfFresh"),
        )
        assertTrue(validated.contains("resolution?.trusted == true"))
    }
}

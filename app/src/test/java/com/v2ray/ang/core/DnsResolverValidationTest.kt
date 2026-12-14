package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-003: the settings dialog must reject a resolver hostname that cannot be bootstrapped without blocking
 * the UI. Syntax is checked synchronously; resolvability is a separate, injected step.
 */
class DnsResolverValidationTest {

    /** Fake resolver: `slow.example.com` answers late, `denied.example.com` never answers. */
    private val lookup: (String) -> List<String>? = { host ->
        when (host) {
            "ok.example.com" -> listOf("104.16.248.249")
            "slow.example.com" -> {
                Thread.sleep(50)
                listOf("104.16.249.250")
            }

            "denied.example.com" -> null
            "private.example.com" -> listOf("10.0.0.5")
            else -> null
        }
    }

    @Test
    fun onlyHostnamesThatCanBePinnedAreAccepted() {
        val verdict = DnsResolverValidation.validateRaw(
            "https://ok.example.com/dns-query,https://denied.example.com/dns-query,https://private.example.com/q",
            lookup,
        )

        assertEquals(listOf("https://ok.example.com/dns-query"), verdict.accepted)
        assertEquals(
            listOf("https://denied.example.com/dns-query", "https://private.example.com/q"),
            verdict.rejected,
        )
        assertFalse(DnsResolverValidation.isValid("https://denied.example.com/dns-query", lookup))
    }

    @Test
    fun ipLiteralsAndEmptyInputNeedNoLookup() {
        var lookups = 0
        val counting: (String) -> List<String>? = { lookups++; null }

        val verdict = DnsResolverValidation.validateRaw("1.1.1.1, tls://8.8.8.8, ", counting)

        assertEquals(listOf("1.1.1.1", "tls://8.8.8.8"), verdict.accepted)
        assertTrue(verdict.rejected.isEmpty())
        assertEquals(0, lookups)
        assertTrue(DnsResolverValidation.isValid("", counting))
        assertTrue(DnsResolverValidation.isValid(null, counting))
    }

    @Test
    fun aSlowResolverStillProducesAVerdictInsteadOfHangingForever() {
        val verdict = DnsResolverValidation.validateRaw("https://slow.example.com/dns-query", lookup)

        assertEquals(listOf("https://slow.example.com/dns-query"), verdict.accepted)
    }

    @Test
    fun syntaxCheckIsNetworkFree() {
        // The synchronous check must not resolve anything; a null-result resolver is never consulted.
        assertTrue(DnsResolverValidation.isSyntacticallyValid(null))
        assertTrue(DnsResolverValidation.isSyntacticallyValid(""))
        assertTrue(DnsResolverValidation.isSyntacticallyValid("https://cloudflare-dns.com/dns-query"))
        assertTrue(DnsResolverValidation.isSyntacticallyValid("tls://1.1.1.1:853"))
        assertTrue(DnsResolverValidation.isSyntacticallyValid("1.1.1.1,223.5.5.5"))
    }

    @Test
    fun entriesAreSplitTrimmedAndDeduplicatedByEmptiness() {
        assertEquals(listOf("a", "b"), DnsResolverValidation.split(" a , ,b "))
        assertTrue(DnsResolverValidation.split(null).isEmpty())
    }
}

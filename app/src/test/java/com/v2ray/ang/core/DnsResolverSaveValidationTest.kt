package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-18: a resolver that cannot be validated is rejected at save time instead of silently losing the DNS
 * hijack at runtime (residual of HI-05).
 */
class DnsResolverSaveValidationTest {

    private val lookup: (String) -> List<String>? = { host ->
        when (host) {
            "dns.example.com" -> listOf("203.0.113.53")
            "poisoned.example.com" -> listOf("10.0.0.1", "fd00::1") // bogons only
            else -> null
        }
    }

    @Test
    fun ipLiteralsAreAlwaysAccepted() {
        assertTrue(DnsResolverValidation.isValid("https://1.1.1.1/dns-query", lookup))
        assertTrue(DnsResolverValidation.isValid("223.5.5.5,tls://8.8.8.8", lookup))
        assertTrue(DnsResolverValidation.isValid("", lookup))
    }

    @Test
    fun resolvableHostnamesAreAccepted() {
        assertTrue(DnsResolverValidation.isValid("https://dns.example.com/dns-query", lookup))
    }

    @Test
    fun unresolvableAndPoisonedHostnamesAreRejected() {
        assertFalse(DnsResolverValidation.isValid("https://down.example.org/dns-query", lookup))
        assertFalse(DnsResolverValidation.isValid("https://poisoned.example.com/dns-query", lookup))
    }

    @Test
    fun verdictListsBothSides() {
        val verdict = DnsResolverValidation.validateRaw(
            "https://1.1.1.1/dns-query,https://down.example.org/dns-query",
            lookup,
        )

        assertEquals(listOf("https://1.1.1.1/dns-query"), verdict.accepted)
        assertEquals(listOf("https://down.example.org/dns-query"), verdict.rejected)
    }

    @Test
    fun splitIgnoresBlanks() {
        assertEquals(listOf("a", "b"), DnsResolverValidation.split(" a, ,b ,"))
        assertTrue(DnsResolverValidation.split(null).isEmpty())
    }
}

package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-03: an IPv6 LAN subscription must not be rejected, and a junk URL must not be accepted.
 */
class SubscriptionUrlClassifierTest {

    @Test
    fun anIpv6LanUrlIsAccepted() {
        assertEquals(SubscriptionUrlClassifier.Verdict.VALID, SubscriptionUrlClassifier.classify("http://[fd00::1]/sub"))
        assertEquals(SubscriptionUrlClassifier.Verdict.VALID, SubscriptionUrlClassifier.classify("http://[fd00::1]:8080/sub"))
        assertEquals(SubscriptionUrlClassifier.Verdict.VALID, SubscriptionUrlClassifier.classify("https://[2001:db8::1]/p?x=1"))

        val parsed = SubscriptionUrlClassifier.parse("http://[fd00::1]:8080/sub")
        assertEquals("fd00::1", parsed?.host)
        assertEquals(8080, parsed?.port)
        assertTrue(parsed!!.isIpv6Literal)
        assertEquals("http", parsed.scheme)
    }

    @Test
    fun aPrivateHostIsFlaggedButStillValid() {
        assertTrue(SubscriptionUrlClassifier.isValid("http://192.168.1.10:8080/sub"))
        assertTrue(SubscriptionUrlClassifier.isPrivateHost("http://192.168.1.10:8080/sub"))
        assertTrue(SubscriptionUrlClassifier.isPrivateHost("http://[fd00::1]/sub"))
        assertFalse(SubscriptionUrlClassifier.isPrivateHost("https://example.com/sub"))
    }

    @Test
    fun aNormalUrlStillWorks() {
        val parsed = SubscriptionUrlClassifier.parse("https://user:pass@example.com:8443/sub?token=1#frag")
        assertEquals("example.com", parsed?.host)
        assertEquals(8443, parsed?.port)
        assertEquals("https", parsed?.scheme)
        assertNull(SubscriptionUrlClassifier.parse("https://example.com/sub")?.port)
    }

    @Test
    fun junkIsRejected() {
        assertEquals(SubscriptionUrlClassifier.Verdict.EMPTY, SubscriptionUrlClassifier.classify(null))
        assertEquals(SubscriptionUrlClassifier.Verdict.EMPTY, SubscriptionUrlClassifier.classify("   "))
        assertEquals(SubscriptionUrlClassifier.Verdict.INVALID_SCHEME, SubscriptionUrlClassifier.classify("ftp://x/y"))
        assertEquals(SubscriptionUrlClassifier.Verdict.INVALID_SCHEME, SubscriptionUrlClassifier.classify("example.com/sub"))
        assertEquals(SubscriptionUrlClassifier.Verdict.INVALID_HOST, SubscriptionUrlClassifier.classify("http://"))
        assertEquals(SubscriptionUrlClassifier.Verdict.INVALID_HOST, SubscriptionUrlClassifier.classify("http://[fd00::1/sub"))
        assertEquals(SubscriptionUrlClassifier.Verdict.INVALID_HOST, SubscriptionUrlClassifier.classify("http://[fd00::1]:abc/sub"))
        assertFalse(SubscriptionUrlClassifier.isValid("http://"))
    }

    @Test
    fun aBracketedLiteralIsParsedWithoutARegex() {
        // The old android.util.Patterns path rejected these; the classifier must not.
        listOf(
            "http://[::1]/s",
            "http://[fe80::1%25wlan0]/s",
            "https://[2606:4700::1111]:443/s",
        ).forEach { assertTrue(it, SubscriptionUrlClassifier.isValid(it)) }
        assertNull(SubscriptionUrlClassifier.parse("http://[::1]/s")?.port)
    }
}

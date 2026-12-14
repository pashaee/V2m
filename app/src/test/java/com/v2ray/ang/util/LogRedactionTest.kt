package com.v2ray.ang.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * ME-13 (phase-1 dependency): URI-shaped strings that may carry credentials must never reach a log
 * unredacted, at any log level.
 */
class LogRedactionTest {

    private val uuid = "11111111-2222-3333-4444-555555555555"

    @Test
    fun vlessLinkKeepsOnlyTheHostAndAHash() {
        val redacted = LogUtil.redactUri(
            "vless://$uuid@server.example.com:443?security=reality&pbk=SECRET#My%20Profile"
        )

        assertEquals("vless://server.example.com:443", redacted.substringBefore('#'))
        assertFalse(redacted.contains(uuid))
        assertFalse(redacted.contains("SECRET"))
        assertFalse(redacted.contains("reality"))
    }

    @Test
    fun base64ShareLinkHidesTheAuthority() {
        // Real vmess payloads are base64 (no dot/colon in the alphabet), so the authority must be hidden.
        val payload = java.util.Base64.getEncoder()
            .encodeToString("""{"v":"2","ps":"secret-payload"}""".toByteArray())
        val redacted = LogUtil.redactUri("vmess://$payload")

        assertFalse(redacted.contains("secret-payload"))
        assertFalse(redacted.contains(payload.take(8)))
        assertEquals("vmess://redacted", redacted.substringBefore('#'))
    }

    @Test
    fun userinfoIsStrippedFromHttpUrls() {
        val redacted = LogUtil.redactUri("https://user:password@dns.example.com/dns-query?token=abc")

        assertEquals("https://dns.example.com", redacted.substringBefore('#'))
        assertFalse(redacted.contains("password"))
        assertFalse(redacted.contains("token"))
    }

    @Test
    fun ipsAreKeptAndTrailingPartsDropped() {
        assertEquals("https://1.1.1.1", LogUtil.redactUri("https://1.1.1.1/dns-query").substringBefore('#'))
        assertEquals("tcp://[2001:db8::1]:443", LogUtil.redactUri("tcp://[2001:db8::1]:443").substringBefore('#'))
    }

    @Test
    fun hashIsStableButNotReversible() {
        val a = LogUtil.redactUri("vless://$uuid@host.example:443")
        val b = LogUtil.redactUri("vless://$uuid@host.example:443")
        val c = LogUtil.redactUri("vless://other@host.example:443")

        assertEquals(a, b)
        assertFalse(a == c)
        assertFalse(a.contains(uuid))
        assertEquals(8, a.substringAfterLast('#').length)
    }

    @Test
    fun markersInPathQueryAndUserInfoNeverSurvive() {
        val marker = "MARKER-9f3c1d"
        val cases = listOf(
            "https://user:$marker@sub.example.com/path",
            "https://sub.example.com/$marker/update",
            "https://sub.example.com/sub?token=$marker",
            "vless://$marker@host.example.com:443?path=/$marker#name-$marker",
        )

        cases.forEach { raw ->
            val redacted = LogUtil.redactUri(raw)
            assertFalse("$raw -> $redacted", redacted.contains(marker))
        }
    }

    @Test
    fun emptyAndOpaqueInputNeverLeak() {
        assertEquals("<empty>", LogUtil.redactUri(null))
        assertEquals("<empty>", LogUtil.redactUri("   "))
        val opaque = LogUtil.redactUri("ss://YWVzLTI1Ni1nY206cGFzcw==@1.2.3.4:8388")
        assertFalse(opaque.contains("YWVz"))
        assertFalse(opaque.contains("cGFzcw"))
    }
}

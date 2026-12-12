package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-07: `domain:value` and `domain=value` are both accepted, an IPv6 value survives intact, and malformed
 * pairs are reported instead of silently corrupting the hosts map.
 */
class DnsHostsParseTest {

    @Test
    fun ipv6ValuesAreNotTruncated() {
        val parsed = DnsHostsPolicy.parse("example.com:2001:db8::1")

        assertEquals(mapOf("example.com" to "2001:db8::1"), parsed.entries)
        assertTrue(parsed.invalid.isEmpty())
    }

    @Test
    fun bothSeparatorsAreSupported() {
        val parsed = DnsHostsPolicy.parse("a.example=1.1.1.1, b.example:8.8.8.8")

        assertEquals("1.1.1.1", parsed.entries["a.example"])
        assertEquals("8.8.8.8", parsed.entries["b.example"])
    }

    @Test
    fun ipv4WithPortStyleSeparatorIsNotConfused() {
        // A colon separator plus an IPv4 value: the first colon is the separator.
        val parsed = DnsHostsPolicy.parse("only.example:203.0.113.10")
        assertEquals("203.0.113.10", parsed.entries["only.example"])
    }

    @Test
    fun malformedEntriesAreReported() {
        val parsed = DnsHostsPolicy.parse("nohost, example.com=not-an-ip, bad name=1.1.1.1, range.example=10.0.0.0/8")

        assertTrue(parsed.entries.isEmpty())
        assertEquals(4, parsed.invalid.size)
    }

    @Test
    fun blankInputIsEmpty() {
        assertTrue(DnsHostsPolicy.parse(null).entries.isEmpty())
        assertTrue(DnsHostsPolicy.parse("   ").entries.isEmpty())
        assertTrue(DnsHostsPolicy.parse(",,").invalid.isEmpty())
    }

    @Test
    fun lastDuplicateWins() {
        val parsed = DnsHostsPolicy.parse("dup.example=1.1.1.1,dup.example=8.8.8.8")
        assertEquals("8.8.8.8", parsed.entries["dup.example"])
    }
}

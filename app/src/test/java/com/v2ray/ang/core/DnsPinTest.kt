package com.v2ray.ang.core

import com.v2ray.ang.handler.BackupManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-04: a server domain may only be pinned to a validated address; a poisoned answer is replaced by the last
 * validated one (24 h) and otherwise the domain is left unpinned.
 */
class DnsPinTest {

    private val day = 24L * 60 * 60 * 1000

    @Test
    fun poisonedAnswerIsNeverPinned() {
        // What a poisoned system resolver returns for a blocked domain.
        val poisoned = listOf("10.10.34.34", "0.0.0.0")
        assertTrue(DnsBootstrapPolicy.validPins(poisoned).isEmpty())
    }

    @Test
    fun lastValidatedAddressIsReusedWithinTheTtl() {
        val now = 1_700_000_000_000
        val stored = DnsPinCache.encode(listOf("203.0.113.10"), now, day)

        assertEquals(listOf("203.0.113.10"), DnsPinCache.decode(stored, now + 1_000))
        // Expired entries are ignored so a stale address cannot outlive its answer.
        assertNull(DnsPinCache.decode(stored, now + day + 1))
    }

    @Test
    fun malformedCacheEntriesAreIgnored() {
        assertNull(DnsPinCache.decode(null, 0))
        assertNull(DnsPinCache.decode("", 0))
        assertNull(DnsPinCache.decode("203.0.113.10", 0))
        assertNull(DnsPinCache.decode("203.0.113.10|not-a-number", 0))
        assertNull(DnsPinCache.decode("|123", 0))
        assertNull(DnsPinCache.decode("203.0.113.10|0", 1))
    }

    @Test
    fun cacheKeyStaysOnTheDevice() {
        // The pin cache is bookkeeping: a restore must not import another device's addresses.
        assertFalse(BackupManager.exportsSetting("dns_pin_server.example.com"))
        assertTrue(BackupManager.exportsSetting(com.v2ray.ang.AppConfig.PREF_REMOTE_DNS))
    }

    @Test
    fun validAddressesSurviveTheFilter() {
        assertEquals(
            listOf("203.0.113.10", "2001:db8::10"),
            DnsBootstrapPolicy.validPins(listOf("203.0.113.10", "127.0.0.1", "2001:db8::10", "fd00::1"))
        )
    }
}

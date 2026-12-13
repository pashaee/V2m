package com.v2ray.ang.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-18 wiring: a skipped local-DNS hijack is published through [HijackSkipNotifier] (persisted for the UI
 * process) instead of being only a log line. The storage is swapped for a fake so the flow is JVM-testable.
 */
class HijackSkipBannerWiringTest {

    private class FakeStorage : HijackSkipNotifier.Storage {
        var value: String? = null
        override fun write(message: String?) {
            value = message
        }

        override fun read(): String? = value
    }

    private val fake = FakeStorage()

    @org.junit.Before
    fun installFake() {
        HijackSkipNotifier.useStorageForTest(fake)
    }

    @After
    fun restoreDefault() {
        // Leave a clean, in-memory store for any other test in the same JVM (never MMKV).
        HijackSkipNotifier.useStorageForTest(FakeStorage())
    }

    @Test
    fun theNoticeIsPublishedAndReadBackByTheUi() {
        assertNull(HijackSkipNotifier.current())
        val message = HijackSkipNotifier.messageFor(listOf("dns.example.com"))
        HijackSkipNotifier.publish(message)
        assertEquals(message, HijackSkipNotifier.current())
    }

    @Test
    fun dismissingClearsTheBanner() {
        HijackSkipNotifier.publish(HijackSkipNotifier.messageFor(listOf("dns.example.com")))
        HijackSkipNotifier.clear()
        assertNull(HijackSkipNotifier.current())
    }

    @Test
    fun aBlankNoticeIsIgnored() {
        HijackSkipNotifier.publish("   ")
        assertNull(HijackSkipNotifier.current())
        HijackSkipNotifier.publish(null)
        assertNull(HijackSkipNotifier.current())
    }

    @Test
    fun theMessageNamesTheHostsAndTheDnsPath() {
        val message = HijackSkipNotifier.messageFor(listOf("dns.example.com", "other.example.org"))
        assertTrue(message.contains("dns.example.com"))
        assertTrue(message.contains("other.example.org"))
        assertTrue(message.contains("proxy", ignoreCase = true))
        assertTrue(message.contains("hijack", ignoreCase = true))
    }

    @Test
    fun anEmptyHostListStillProducesAReadableReason() {
        val message = HijackSkipNotifier.messageFor(emptyList())
        assertTrue(message.contains("resolver", ignoreCase = true))
    }
}

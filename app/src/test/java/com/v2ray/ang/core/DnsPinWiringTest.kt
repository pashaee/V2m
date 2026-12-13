package com.v2ray.ang.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** C2 wiring: pins are per-network, validated, TTL-bounded, and die on a handover. */
class DnsPinWiringTest {

    private class FakeStorage : DnsPinStore.Storage {
        val map = linkedMapOf<String, String>()
        var generation = 0L
        override fun read(key: String): String? = map[key]
        override fun write(key: String, value: String?) {
            if (value.isNullOrBlank()) map.remove(key) else map[key] = value
        }

        override fun readGeneration(): Long = generation
        override fun writeGeneration(generation: Long) {
            this.generation = generation
        }
    }

    private val t0 = 1_700_000_000_000L
    private val netA = "n_aaaaaaaaaaaa"
    private val netB = "n_bbbbbbbbbbbb"
    private val ips = listOf("104.16.248.249", "104.16.249.249")

    @Before
    fun installFake() {
        DnsPinStore.useStorageForTest(FakeStorage())
    }

    @After
    fun restore() {
        DnsPinStore.useStorageForTest(FakeStorage())
    }

    @Test
    fun aPinIsStoredUnderANetworkScopedHashedKey() {
        DnsPinStore.save(netA, "cdn.example.com", ips, t0)
        val key = DnsPinScope.storeKey(netA, "cdn.example.com")
        assertTrue(key.startsWith("dns_pin_"))
        assertFalse("the raw host must not be in the key", key.contains("cdn.example.com"))
        assertNotEquals(key, DnsPinScope.storeKey(netB, "cdn.example.com"))
        assertEquals(ips, DnsPinStore.load(netA, "cdn.example.com", t0 + 1_000))
        assertNull("another network must never inherit a pin", DnsPinStore.load(netB, "cdn.example.com", t0 + 1_000))
    }

    @Test
    fun aHandoverInvalidatesEveryPinAndARevalidationRestoresIt() {
        DnsPinStore.save(netA, "cdn.example.com", ips, t0)
        val before = DnsPinStore.currentGeneration()
        DnsPinStore.invalidateAll()
        assertNotEquals(before, DnsPinStore.currentGeneration())
        assertNull(DnsPinStore.load(netA, "cdn.example.com", t0 + 1_000))

        DnsPinStore.save(netA, "cdn.example.com", ips, t0 + 2_000)
        assertEquals(ips, DnsPinStore.load(netA, "cdn.example.com", t0 + 3_000))
    }

    @Test
    fun aPinExpiresAfterTheTwentyFourHourTtl() {
        DnsPinStore.save(netA, "cdn.example.com", ips, t0)
        assertNull(DnsPinStore.load(netA, "cdn.example.com", t0 + DnsPinScope.TTL_MS + 1))
    }

    @Test
    fun theBuilderKeyFollowsTheGenerationSoAHandoverCannotReuseIt() {
        val first = DnsPinStore.pinKey(netA, "cdn.example.com")
        DnsPinStore.invalidateAll()
        val second = DnsPinStore.pinKey(netA, "cdn.example.com")
        assertNotEquals("a handover must change the builder key", first, second)
        assertTrue(first.startsWith("dns_pin_"))
    }

    @Test
    fun theEncodedEntryRoundTrips() {
        val entry = DnsPinStore.Entry(ips, t0, 7)
        assertEquals(entry, DnsPinStore.decode(DnsPinStore.encode(entry)))
        assertNull(DnsPinStore.decode("garbage"))
        assertNull(DnsPinStore.decode("a,b|not-a-number|1"))
    }
}

package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PERF-07: pins belong to one network and die on a handover. */
class DnsPinPerNetworkTest {

    private val t0 = 1_700_000_000_000L
    private val netA = "n_aaaaaaaaaaaa"
    private val netB = "n_bbbbbbbbbbbb"

    private fun entry(network: String = netA, generation: Long = 5) = DnsPinScope.Entry(
        networkKey = network,
        host = "cdn.example.com",
        ips = listOf("104.16.248.249"),
        validatedAt = t0,
        handoverGeneration = generation,
    )

    @Test
    fun theStoreKeyIsIsolatedPerNetwork() {
        val a = DnsPinScope.storeKey(netA, "cdn.example.com")
        val b = DnsPinScope.storeKey(netB, "cdn.example.com")
        assertTrue(a != b)
        assertTrue(a.startsWith("dns_pin_"))
        assertFalse("the raw host must not be in the key", a.contains("cdn.example.com"))
        assertEquals(a, DnsPinScope.storeKey(netA, "CDN.Example.COM"))
    }

    @Test
    fun aPinIsUsableOnlyOnItsOwnNetwork() {
        assertTrue(DnsPinScope.isUsable(entry(), netA, t0 + 1_000, 5))
        assertFalse("another network must never inherit a pin", DnsPinScope.isUsable(entry(), netB, t0 + 1_000, 5))
    }

    @Test
    fun aHandoverInvalidatesEverything() {
        val invalidated = DnsPinScope.invalidateAll(listOf(entry(), entry(netB)), newGeneration = 6)
        invalidated.forEach {
            assertFalse(DnsPinScope.isUsable(it, it.networkKey, t0 + 1_000, 6))
        }
        // A fresh validation in the new generation is usable again.
        val revalidated = invalidated.first().copy(validatedAt = t0 + 2_000, handoverGeneration = 6)
        assertTrue(DnsPinScope.isUsable(revalidated, netA, t0 + 3_000, 6))
    }

    @Test
    fun aStaleOrEmptyPinIsNotUsed() {
        assertFalse(DnsPinScope.isUsable(entry(), netA, t0 + DnsPinScope.TTL_MS + 1, 5))
        assertFalse(DnsPinScope.isUsable(entry().copy(ips = emptyList()), netA, t0 + 1_000, 5))
    }
}

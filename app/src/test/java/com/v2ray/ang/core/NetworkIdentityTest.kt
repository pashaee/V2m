package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2.1: the per-network key is stable, hashed and reveals nothing.
 *
 * No SSID, IMSI, MCC/MNC digits or location may appear in a key or a log line — only a truncated hash over
 * information the app already has.
 */
class NetworkIdentityTest {

    @Test
    fun theSameNetworkAlwaysProducesTheSameKey() {
        val a = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR)
        val b = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR)
        assertEquals(a, b)
        assertTrue(a.startsWith(NetworkIdentity.PREFIX))
    }

    @Test
    fun differentOperatorsOrTransportsProduceDifferentKeys() {
        val a = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR)
        val b = NetworkIdentity.of("310410", NetworkIdentity.Transport.CELLULAR)
        val c = NetworkIdentity.of("310260", NetworkIdentity.Transport.WIFI)
        assertNotEquals(a, b)
        assertNotEquals(a, c)
    }

    @Test
    fun noRawIdentifierSurvives() {
        val key = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR)
        assertFalse(key.contains("310260"))
        // 12 hex chars after the prefix.
        assertEquals(NetworkIdentity.PREFIX.length + 12, key.length)
        assertTrue(key.removePrefix(NetworkIdentity.PREFIX).all { it in "0123456789abcdef" })
    }

    @Test
    fun malformedInputFallsBackToTheGenericTransportKey() {
        // No SIM / VPN-only device: there is still exactly one key per transport class.
        val generic = NetworkIdentity.of(null, NetworkIdentity.Transport.OTHER)
        assertTrue(generic.startsWith(NetworkIdentity.PREFIX))
        assertEquals(generic, NetworkIdentity.of("abc", NetworkIdentity.Transport.OTHER))
        assertEquals(generic, NetworkIdentity.of("   ", NetworkIdentity.Transport.OTHER))
        // A 3-digit operator is not MCC+MNC, so it must not become its own key.
        assertEquals(generic, NetworkIdentity.of("310", NetworkIdentity.Transport.OTHER))
        assertNotEquals(generic, NetworkIdentity.of("310260", NetworkIdentity.Transport.OTHER))
    }

    @Test
    fun theWifiHintOnlyAppliesToWifi() {
        val wifi = NetworkIdentity.of(null, NetworkIdentity.Transport.WIFI, "192.168.1.1/24")
        val wifiNoHint = NetworkIdentity.of(null, NetworkIdentity.Transport.WIFI)
        assertNotEquals(wifi, wifiNoHint)
        // The same hint on a cellular transport is ignored.
        val cell = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR, "192.168.1.1/24")
        val cellNoHint = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR)
        assertEquals(cell, cellNoHint)
    }

    @Test
    fun theStoreKeyIsNamespaced() {
        val key = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR)
        assertTrue(NetworkIdentity.storeKey(key).startsWith(NetworkIdentity.STORE_PREFIX))
        assertFalse(NetworkIdentity.storeKey(key).contains(NetworkIdentity.PREFIX))
    }

    @Test
    fun logFormIsShortAndStable() {
        val key = NetworkIdentity.of("310260", NetworkIdentity.Transport.CELLULAR)
        val redacted = NetworkIdentity.redact(key)
        assertTrue(redacted.length < key.length)
        assertEquals(redacted, NetworkIdentity.redact(key))
        assertEquals("?", NetworkIdentity.redact(null))
        assertEquals(NetworkIdentity.UNKNOWN, NetworkIdentity.redact(NetworkIdentity.UNKNOWN))
    }
}

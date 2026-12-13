package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-08 wiring: the SOCKS-port dialog now validates through [PortInput], which derives the HTTP port exactly
 * like the runtime and hands the collision test to [SettingsValidation.portsConflict].
 */
class PortValidationWiringTest {

    @Test
    fun theHttpPortDerivationMirrorsTheRuntime() {
        assertEquals(10809, PortInput.httpPortForSocks(10808))
        // At the top of the range the "one above" would overflow, so the runtime reuses the same port.
        assertEquals(65535, PortInput.httpPortForSocks(65535))
    }

    @Test
    fun theCollisionIsRejectedOnlyWhenTheHttpProxyIsEnabled() {
        assertFalse(PortInput.isValidSocksPort("65535", appendHttpProxy = true))
        assertTrue(PortInput.isValidSocksPort("65535", appendHttpProxy = false))
    }

    @Test
    fun ordinaryPortsAreAccepted() {
        assertTrue(PortInput.isValidSocksPort("10808", appendHttpProxy = true))
        assertTrue(PortInput.isValidSocksPort("10808", appendHttpProxy = false))
        // Blank means "use the default port".
        assertTrue(PortInput.isValidSocksPort("", appendHttpProxy = true))
        assertTrue(PortInput.isValidSocksPort(null, appendHttpProxy = true))
    }

    @Test
    fun malformedOrOutOfRangePortsAreRejected() {
        assertFalse(PortInput.isValidSocksPort("abc", appendHttpProxy = false))
        assertFalse(PortInput.isValidSocksPort("0", appendHttpProxy = false))
        assertFalse(PortInput.isValidSocksPort("70000", appendHttpProxy = false))
    }

    @Test
    fun theCollisionRuleIsTheSharedPolicy() {
        assertTrue(PortInput.conflictsWithHttp(65535, appendHttpProxy = true))
        assertFalse(PortInput.conflictsWithHttp(10808, appendHttpProxy = true))
        assertFalse(PortInput.conflictsWithHttp(65535, appendHttpProxy = false))
        assertTrue(
            SettingsValidation.portsConflict(
                PortInput.httpPortForSocks(65535),
                PortInput.httpPortForSocks(65535)
            )
        )
    }
}

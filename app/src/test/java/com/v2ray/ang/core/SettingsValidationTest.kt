package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-08: an MTU out of range is clamped/rejected and the HTTP/SOCKS ports may not collide.
 */
class SettingsValidationTest {

    @Test
    fun mtuIsClampedToTheUsableRange() {
        assertEquals(SettingsValidation.MIN_MTU, SettingsValidation.clampMtu(100))
        assertEquals(SettingsValidation.MAX_MTU, SettingsValidation.clampMtu(100_000))
        assertEquals(1500, SettingsValidation.clampMtu(1500))
        assertEquals(SettingsValidation.MIN_MTU, SettingsValidation.clampMtu(-5))
    }

    @Test
    fun storedMtuIsParsedAndClamped() {
        assertEquals(1500, SettingsValidation.parseMtu("1500", 1500))
        assertEquals(SettingsValidation.MIN_MTU, SettingsValidation.parseMtu("100", 1500))
        assertEquals(SettingsValidation.MAX_MTU, SettingsValidation.parseMtu("999999", 1500))
        // Blank / malformed values fall back to the (clamped) default.
        assertEquals(1500, SettingsValidation.parseMtu(null, 1500))
        assertEquals(1500, SettingsValidation.parseMtu("", 1500))
        assertEquals(1500, SettingsValidation.parseMtu("abc", 1500))
        assertEquals(SettingsValidation.MIN_MTU, SettingsValidation.parseMtu("abc", 100))
    }

    @Test
    fun portCollisionIsDetected() {
        assertTrue(SettingsValidation.portsConflict(10808, 10808))
        assertFalse(SettingsValidation.portsConflict(10809, 10808))
    }
}

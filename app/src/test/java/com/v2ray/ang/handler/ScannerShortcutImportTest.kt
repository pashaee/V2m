package com.v2ray.ang.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-010 / NC-002: the scanner is an external-style entry point, so it must be additive.
 *
 * This mirrors the arithmetic `MmkvManager.saveServerProfiles(append = true)` uses. Three existing
 * profiles plus one scanned profile must keep all four, and an empty/invalid payload must not remove
 * any of them.
 */
class ScannerShortcutImportTest {

    private val existing = listOf("guid-1", "guid-2", "guid-3")

    @Test
    fun threeExistingProfilesPlusOneScannedProfileAreAllKept() {
        val next = ProfileIndexPolicy.nextIndex(
            current = existing,
            incoming = listOf("scanned"),
            append = ExternalImportPolicy.append(),
        )
        assertEquals(4, next.size)
        assertEquals("scanned", next.first())
        assertTrue(next.containsAll(existing))
    }

    @Test
    fun aBrokenScannerPayloadDoesNotDeleteAnyProfile() {
        val next = ProfileIndexPolicy.nextIndex(
            current = existing,
            incoming = emptyList(),
            append = ExternalImportPolicy.append(),
        )
        assertEquals(existing, next)
    }

    @Test
    fun aRepeatedScanDoesNotDuplicateTheSameProfile() {
        val next = ProfileIndexPolicy.nextIndex(
            current = existing,
            incoming = listOf("guid-2"),
            append = ExternalImportPolicy.append(),
        )
        assertEquals(3, next.size)
        assertEquals(1, next.count { it == "guid-2" })
    }
}

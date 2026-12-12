package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CR-06: an Aether core left behind by a dead daemon must be reaped, and a reused PID must never be
 * signalled. The registry codec is pure, so both rules are pinned here.
 */
class AetherPidFileTest {

    private val argv = listOf("--masque", "--peer", "1.2.3.4:443")

    @Test
    fun recordRoundTrips() {
        val record = AetherProcessRegistry.Record(
            pid = 4242,
            argvHash = AetherProcessRegistry.argvHash(argv),
            startedAt = 1_700_000_000_000,
        )

        val decoded = AetherProcessRegistry.decode(AetherProcessRegistry.encode(record))
        assertEquals(record, decoded)
    }

    @Test
    fun malformedRecordsAreIgnored() {
        assertNull(AetherProcessRegistry.decode(null))
        assertNull(AetherProcessRegistry.decode(""))
        assertNull(AetherProcessRegistry.decode("garbage"))
        assertNull(AetherProcessRegistry.decode("pid=0;hash=abc"))
        assertNull(AetherProcessRegistry.decode("pid=abc;hash=abc"))
        assertNull(AetherProcessRegistry.decode("pid=42"))
    }

    @Test
    fun hashTracksTheArguments() {
        assertEquals(AetherProcessRegistry.argvHash(argv), AetherProcessRegistry.argvHash(argv.toList()))
        assertNotEquals(
            AetherProcessRegistry.argvHash(argv),
            AetherProcessRegistry.argvHash(listOf("--wg", "--peer", "1.2.3.4:443"))
        )
        assertEquals(16, AetherProcessRegistry.argvHash(argv).length)
    }

    @Test
    fun ourOwnProcessMatches() {
        val record = AetherProcessRegistry.Record(7, AetherProcessRegistry.argvHash(argv), 0)

        assertTrue(
            AetherProcessRegistry.matches(
                record,
                "/data/app/~~x/lib/arm64/libaether.so --masque --peer 1.2.3.4:443",
                AetherProcessRegistry.argvHash(argv),
            )
        )
    }

    @Test
    fun reusedPidIsNeverSignalled() {
        val record = AetherProcessRegistry.Record(7, AetherProcessRegistry.argvHash(argv), 0)

        // Same PID, different program: a reused PID.
        assertFalse(
            AetherProcessRegistry.matches(record, "/system/bin/surfaceflinger", record.argvHash)
        )
        // The record belongs to a core with different arguments than the one about to start: do not kill
        // through this path (the /proc scan decides separately).
        assertFalse(
            AetherProcessRegistry.matches(
                record,
                "/data/app/~~x/lib/arm64/libaether.so --masque --peer 1.2.3.4:443",
                AetherProcessRegistry.argvHash(listOf("--wg")),
            )
        )
        // No command line at all (process gone / unreadable).
        assertFalse(AetherProcessRegistry.matches(record, null, record.argvHash))
        // Missing record.
        assertFalse(
            AetherProcessRegistry.matches(null, "libaether.so --masque", record.argvHash)
        )
    }

    @Test
    fun commandLineDetectionIsSpecificToTheCore() {
        assertTrue(AetherProcessRegistry.isAetherCommandLine("/data/.../libaether.so --masque"))
        assertFalse(AetherProcessRegistry.isAetherCommandLine("/system/bin/app_process"))
        assertFalse(AetherProcessRegistry.isAetherCommandLine(null))
    }
}

package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * DECOY phase: the capability probe reads the installed core as bytes and never loads it.
 *
 * The scan is the only thing that decides whether the app may emit `Decoy222.*` on a fresh install, so a
 * false positive (a core that would reject the config) must be impossible and a marker split across the read
 * buffer must still be found.
 */
class Decoy222CapabilityProbeTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun aMissingLibraryIsNeverAssumedToSupportTheDialect() {
        assertFalse(Decoy222CapabilityProbe.containsMarker(null))
        assertFalse(Decoy222CapabilityProbe.containsMarker(File(temporaryFolder.root, "libgojni.so")))
        assertFalse(Decoy222CapabilityProbe.containsMarker(temporaryFolder.newFile("empty.so")))
    }

    @Test
    fun aLibraryWithoutTheMarkerIsUnsupported() {
        val library = temporaryFolder.newFile("libgojni.so")
        library.writeText("dialMode;unsupported dialMode:;ttl;oob;happyEyeballs;tcpUserTimeout")
        assertFalse(Decoy222CapabilityProbe.containsMarker(library))
    }

    @Test
    fun aLibraryCarryingTheMarkerIsSupported() {
        val library = temporaryFolder.newFile("libgojni.so")
        library.writeText("\u0000\u0001dialMode\u0000Decoy222.auto.chatgpt.com\u0000transport/internet/decoy\u0000")
        assertTrue(Decoy222CapabilityProbe.containsMarker(library))
    }

    @Test
    fun aMarkerSplitAcrossTheReadBufferIsStillFound() {
        // One read buffer is 1 MiB; put the marker so that it straddles the boundary of two reads.
        val chunk = 1 shl 20
        val prefix = ByteArray(chunk - 4) { 'a'.code.toByte() }
        val marker = Decoy222CapabilityProbe.MARKER.toByteArray(Charsets.US_ASCII)
        val library = temporaryFolder.newFile("libgojni.so")
        library.writeBytes(prefix + marker + ByteArray(4096) { 'b'.code.toByte() })
        assertTrue(Decoy222CapabilityProbe.containsMarker(library))
    }

    // ── SNI-004: a scan that could not read the file is "unknown", never "unsupported" ─────────────────────

    @Test
    fun aMissingOrEmptyLibraryScansAsUnknown() {
        assertNull(Decoy222CapabilityProbe.scanMarker(null))
        assertNull(Decoy222CapabilityProbe.scanMarker(File(temporaryFolder.root, "libgojni.so")))
        assertNull(Decoy222CapabilityProbe.scanMarker(temporaryFolder.newFile("empty.so")))
    }

    @Test
    fun aCompletelyReadLibraryWithoutTheMarkerScansAsUnsupported() {
        val library = temporaryFolder.newFile("libgojni.so")
        library.writeText("dialMode;ttl;oob;happyEyeballs;tcpUserTimeout")
        assertEquals(false, Decoy222CapabilityProbe.scanMarker(library))
    }

    @Test
    fun aCompletelyReadLibraryCarryingTheMarkerScansAsSupported() {
        val library = temporaryFolder.newFile("libgojni.so")
        library.writeText("\u0000dialMode\u0000${Decoy222CapabilityProbe.MARKER}.auto.example.com\u0000")
        assertEquals(true, Decoy222CapabilityProbe.scanMarker(library))
    }
}

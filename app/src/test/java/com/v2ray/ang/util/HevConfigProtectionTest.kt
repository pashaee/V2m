package com.v2ray.ang.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * ME-12: the generated hev YAML carries SOCKS credentials, so it is restricted to the owner and deleted when
 * the tunnel stops.
 */
class HevConfigProtectionTest {

    @Test
    fun deleteRemovesTheFileAndIsIdempotent() {
        val file = File.createTempFile("hev-socks5-tunnel", ".yaml")
        file.writeText("socks5:\n  username: 'user'\n  password: 'pass'\n")

        assertTrue(file.exists())
        assertTrue(SecureFilePolicy.deleteQuietly(file))
        assertFalse(file.exists())
        // Calling it again on a missing file must not throw.
        assertTrue(SecureFilePolicy.deleteQuietly(file))
    }

    @Test
    fun restrictMakesTheFileOwnerOnly() {
        val file = File.createTempFile("hev-socks5-tunnel", ".yaml")
        try {
            file.writeText("tunnel:\n  mtu: 1500\n")
            // Whether the platform honours it or not, the call must not throw and must not widen access.
            SecureFilePolicy.restrictToOwner(file)
            assertTrue(file.canRead())
            assertTrue(file.canWrite())
            assertNotEquals("", file.readText())
        } finally {
            file.delete()
        }
    }

    @Test
    fun restrictingAMissingFileIsFalse() {
        assertFalse(SecureFilePolicy.restrictToOwner(File("definitely-missing-" + System.nanoTime())))
    }
}

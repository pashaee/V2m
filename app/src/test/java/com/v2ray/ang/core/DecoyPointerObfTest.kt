package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * DECOY-OBF: the stored pointer constant and its decoder.
 *
 * The name is never spelled out in this file either: equality with the owner's pointer is pinned by a SHA-256
 * fingerprint, and every other assertion is structural (valid host name, three labels, round trip). That keeps
 * the guard meaningful — a test that contains the clear text would defeat the phase it is testing.
 */
class DecoyPointerObfTest {

    @Test
    fun theDecodedConstantMatchesTheOwnersPointer() {
        assertEquals(FINGERPRINT, sha256(decodeDecoyPointer()))
    }

    @Test
    fun theDecodedNameIsStillTheSameValidPointerDomain() {
        val pointer = decodeDecoyPointer()
        // Same value the resolver, the cache key and the DNS query consumed before the phase: nothing changed
        // but the storage form.
        assertEquals(AppConfig.DECOY_POINTER_DOMAIN, pointer)
        // SNI-002: the pointer may never become its own decoy, so it is not an acceptable CNAME target any more.
        assertFalse("the pointer must never be accepted as a decoy target", DecoySniResolver.isValidTarget(pointer))
        assertNull(DecoySniResolver.normalizeTarget(pointer))
        assertEquals("host + registrable domain + TLD, as before", 3, pointer.split('.').size)
        assertTrue("plain ASCII, no uppercase", pointer.all { it.code in 0x21..0x7E && !it.isUpperCase() })
    }

    @Test
    fun theTransformRoundTripsInBothDirections() {
        val pointer = decodeDecoyPointer()
        assertTrue(
            "re-encoding the constant must reproduce the stored array",
            DecoyPointerObf.encode(pointer).contentEquals(DecoyPointerObf.encoded()),
        )
        assertEquals(pointer, DecoyPointerObf.decode(DecoyPointerObf.encode(pointer)))

        listOf("a", "a.b", "cdn.decoy.example.co.uk").forEach { sample ->
            assertEquals(sample, DecoyPointerObf.decode(DecoyPointerObf.encode(sample)))
        }
        assertEquals("", DecoyPointerObf.decode(intArrayOf()))
    }

    @Test
    fun theStoredConstantIsNotThePlaintext() {
        val pointer = decodeDecoyPointer()
        val encoded = DecoyPointerObf.encoded()
        assertEquals(pointer.length, encoded.size)
        encoded.indices.forEach { index ->
            assertNotEquals(
                "position $index stores the plain character code",
                pointer[index].code,
                encoded[index],
            )
        }
        assertNotEquals(
            "the array must not read back as the name when cast to characters",
            pointer,
            String(encoded.map { it.toChar() }.toCharArray()),
        )
        assertFalse("the array size must not even hint at a raw string", encoded.isEmpty())
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** SHA-256 of the pointer name in ASCII; the only place the expected value is pinned. */
        const val FINGERPRINT = "592ef580bb50e478c8c5819defe259c1e5051941a893f35abe9ce9b57b5a8fdf"
    }
}

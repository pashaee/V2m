package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * DECOY-OBF guard: no file under `app/src` may carry the pointer name in clear text.
 *
 * The expected string is taken from the decoder at test time, so this guard never spells the name out and stays
 * valid if the owner rotates the pointer. It covers Kotlin sources, XML/resources, assets and the snapshot
 * goldens; large binaries (`geoip.dat`, images, fonts) are skipped because they are not hand-edited text and
 * reading 17 MB of database into a string would only slow the suite down.
 */
class DecoyPointerNoPlaintextTest {

    private val sourceRoot = File("src")

    /** Extensions that can hide a pasted host name; everything else under the size cap is still scanned. */
    private val binaryExtensions = setOf(
        "dat", "png", "webp", "jpg", "jpeg", "gif", "ttf", "otf", "so", "jar", "aar", "dex", "zip", "gz",
    )

    /** A text file bigger than this is a generated blob, not a place a host name is pasted by hand. */
    private val maxFileBytes = 2L * 1024 * 1024

    @Test
    fun noSourceOrResourceFileCarriesThePlaintextPointer() {
        assertTrue("source root not found at ${sourceRoot.absolutePath}", sourceRoot.isDirectory)
        val pointer = decodeDecoyPointer()
        assertTrue(pointer.isNotEmpty())

        // A leak of the middle label is as bad as the whole name, so every label long enough to be distinctive
        // is searched too.
        val needles = listOf(pointer) + pointer.split('.').filter { it.length >= 4 }

        val inspected = mutableListOf<String>()
        val offenders = mutableListOf<String>()
        sourceRoot.walkTopDown()
            .filter { it.isFile }
            .filter { it.extension.lowercase() !in binaryExtensions }
            .filter { it.length() <= maxFileBytes }
            .forEach { file ->
                val text = runCatching { file.readText() }.getOrNull() ?: return@forEach
                inspected += file.invariantSeparatorsPath
                if (needles.any { needle -> text.contains(needle) }) {
                    offenders += file.invariantSeparatorsPath
                }
            }

        assertTrue("the guard must actually walk the tree (only ${inspected.size} files)", inspected.size >= 100)
        assertEquals("these files carry the pointer in clear text", emptyList<String>(), offenders)
    }

    @Test
    fun theEncodedConstantIsNotStoredAsReadableCharacters() {
        val pointer = decodeDecoyPointer()
        val encoded = DecoyPointerObf.encoded()
        assertEquals(pointer.length, encoded.size)
        assertEquals(
            "the constant must be byte-coded, not the character codes of the name",
            false,
            encoded.contentEquals(pointer.map { it.code }.toIntArray()),
        )
    }
}

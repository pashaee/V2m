package com.v2ray.ang.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * ME-10: a backup zip is either complete or absent — never a truncated file that looks valid.
 */
class ZipAtomicityTest {

    private fun tempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "${prefix}_${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun aSuccessfulZipLeavesNoTempFileBehind() {
        val source = tempDir("zip-src")
        val out = File(tempDir("zip-out"), "backup.zip")
        try {
            File(source, "a.txt").writeText("alpha")
            File(source, "b.txt").writeText("beta")

            assertTrue(ZipUtil.zipFromFolder(source.absolutePath, out.absolutePath))
            assertTrue(out.isFile)

            ZipFile(out).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertEquals(setOf("a.txt", "b.txt"), names)
            }
            assertFalse("the temp file must be renamed away", File(out.absolutePath + ".tmp").exists())
        } finally {
            source.deleteRecursively()
            out.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun anEmptyFolderProducesNothing() {
        val source = tempDir("zip-empty")
        val out = File(tempDir("zip-out-empty"), "backup.zip")
        try {
            assertFalse(ZipUtil.zipFromFolder(source.absolutePath, out.absolutePath))
            assertFalse(out.exists())
            assertFalse(File(out.absolutePath + ".tmp").exists())
        } finally {
            source.deleteRecursively()
            out.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun anUnwritableTargetFailsCleanlyAndLeavesNoPartialFile() {
        val source = tempDir("zip-src-fail")
        try {
            File(source, "a.txt").writeText("alpha")
            // The parent directory does not exist, so opening the temp stream must fail.
            val out = File(source, "missing-dir/backup.zip")

            assertFalse(ZipUtil.zipFromFolder(source.absolutePath, out.absolutePath))
            assertFalse(out.exists())
            assertFalse(File(out.absolutePath + ".tmp").exists())
        } finally {
            source.deleteRecursively()
        }
    }

    @Test
    fun blankArgumentsAreRejectedWithoutTouchingTheDisk() {
        assertFalse(ZipUtil.zipFromFolder("", "whatever.zip"))
        assertFalse(ZipUtil.zipFromFolder(tempDir("zip-blank").absolutePath, ""))
        assertFalse(File("whatever.zip").exists())
    }
}

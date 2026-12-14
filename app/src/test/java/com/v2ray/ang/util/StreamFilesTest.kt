package com.v2ray.ang.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/** ME-009: bounded reads, atomic publish and no half-written destination on failure/cancel. */
class StreamFilesTest {

    private fun tempTarget(): File = File.createTempFile("streamfiles", ".bin").apply {
        writeText("old")
        deleteOnExit()
    }

    @Test
    fun aNormalCopyReplacesTheTargetOnlyAfterCompletion() {
        val target = tempTarget()
        val copied = StreamFiles.copyToAtomically(ByteArrayInputStream("new-content".toByteArray()), target)
        assertEquals("new-content".length.toLong(), copied)
        assertEquals("new-content", target.readText())
    }

    @Test
    fun aFailureInTheMiddleLeavesTheOldFileAndNoPartFile() {
        val target = tempTarget()
        val failing = object : InputStream() {
            private var sent = 0
            override fun read(): Int {
                if (sent == 0) {
                    sent++
                    return 'x'.code
                }
                throw IOException("disk failed")
            }
        }
        try {
            StreamFiles.copyToAtomically(failing, target)
            fail("the copy must fail")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("old", target.readText())
        val parts = target.parentFile?.listFiles { _, name -> name.startsWith(target.name + ".part-") }.orEmpty()
        assertTrue("a partial file must be removed", parts.isEmpty())
    }

    @Test
    fun anOversizedInputIsRejectedBeforeReplacingTheTarget() {
        val target = tempTarget()
        try {
            StreamFiles.copyToAtomically(ByteArrayInputStream(ByteArray(64)), target, maxBytes = 8)
            fail("the copy must be rejected")
        } catch (_: StreamFiles.TooLargeException) {
            // expected
        }
        assertEquals("old", target.readText())
    }

    @Test
    fun cancellationBeforePublishLeavesTheOldFile() {
        val target = tempTarget()
        val chunks = AtomicInteger(0)
        try {
            StreamFiles.copyToAtomically(
                ByteArrayInputStream(ByteArray(32 * 1024)),
                target,
                isActive = { chunks.get() >= 0 && chunks.getAndIncrement() < 1 },
            )
            fail("the copy must be cancelled")
        } catch (_: java.util.concurrent.CancellationException) {
            // expected
        }
        assertEquals("old", target.readText())
    }

    @Test
    fun textReadsAreBounded() {
        val text = StreamFiles.readTextLimited(ByteArrayInputStream("سلام".toByteArray()), maxBytes = 100)
        assertEquals("سلام", text)
        try {
            StreamFiles.readTextLimited(ByteArrayInputStream(ByteArray(64)), maxBytes = 8)
            fail("the read must be rejected")
        } catch (_: StreamFiles.TooLargeException) {
            // expected
        }
        assertFalse(text.isEmpty())
    }
}

package com.v2ray.ang.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * HI-011: a root helper that never exits or floods its pipe must be terminated inside the deadline, and
 * the captured output must stay bounded. No real `su` is executed; the process factory is injected.
 */
class RootShellDeadlineTest {

    /** Minimal [Process] that models "exits with a code", "never exits" and "floods stdout". */
    private class FakeProcess(
        private val stdout: InputStream,
        private val exitCode: Int? = null,
    ) : Process() {

        var forciblyDestroyed = false
            private set
        private var exited = exitCode != null

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()

        override fun getInputStream(): InputStream = stdout

        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int {
            while (!exited) Thread.sleep(5)
            return exitCode ?: -1
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            val deadline = System.nanoTime() + unit.toNanos(timeout)
            while (!exited) {
                if (System.nanoTime() >= deadline) return false
                Thread.sleep(5)
            }
            return true
        }

        override fun exitValue(): Int = exitCode ?: throw IllegalThreadStateException("still running")

        override fun destroy() {
            exited = true
        }

        override fun destroyForcibly(): Process {
            forciblyDestroyed = true
            exited = true
            return this
        }

        override fun isAlive(): Boolean = !exited
    }

    /** Endless stream: every read returns a byte, so a naive "read until EOF" would never return. */
    private fun endless(): InputStream = object : InputStream() {
        override fun read(): Int = 'x'.code

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            java.util.Arrays.fill(b, off, off + len, 'x'.code.toByte())
            return len
        }
    }

    private fun script(name: String) = listOf("su", "-c", name)

    @Test
    fun aHelperThatNeverExitsIsKilledInsideTheDeadline() {
        val process = FakeProcess(endless())
        val startedAt = System.nanoTime()

        val result = RootShell.runCommand(script("hang"), timeoutSeconds = 1) { process }

        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        assertEquals(-1, result.code)
        assertTrue("the process must be killed", process.forciblyDestroyed)
        assertTrue("elapsed=${elapsedMs}ms", elapsedMs < 4_000)
    }

    @Test
    fun floodedOutputIsCappedAndDoesNotBlockTheCaller() {
        val process = FakeProcess(endless())
        val startedAt = System.nanoTime()

        val result = RootShell.runCommand(script("flood"), timeoutSeconds = 1) { process }

        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        assertEquals(-1, result.code)
        assertTrue(result.output.length <= 16 * 1024)
        assertTrue("elapsed=${elapsedMs}ms", elapsedMs < 4_000)
    }

    @Test
    fun aFastSuccessfulCommandReturnsItsOutput() {
        val process = FakeProcess(ByteArrayInputStream("0\n".toByteArray()), exitCode = 0)

        val result = RootShell.runCommand(script("id -u"), timeoutSeconds = 5) { process }

        assertEquals(0, result.code)
        assertTrue(result.success)
        assertEquals("0\n", result.output)
        assertEquals(false, process.forciblyDestroyed)
    }

    @Test
    fun aFailingCommandKeepsItsExitCodeAndOutput() {
        val process = FakeProcess(ByteArrayInputStream("su: not allowed\n".toByteArray()), exitCode = 1)

        val result = RootShell.runCommand(script("id"), timeoutSeconds = 5) { process }

        assertEquals(1, result.code)
        assertEquals(false, result.success)
        assertEquals("su: not allowed\n", result.output)
    }

    @Test
    fun theDeadlineCountsTheSpawnTimeToo() {
        val process = FakeProcess(endless())
        val startedAt = System.nanoTime()

        // 300ms spent "spawning su" comes out of the 1s budget, it is not added on top of it.
        val result = RootShell.runCommand(script("sleep"), timeoutSeconds = 1) {
            Thread.sleep(300)
            process
        }

        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        assertEquals(-1, result.code)
        assertTrue("elapsed=${elapsedMs}ms", elapsedMs < 3_000)
    }

    @Test
    fun aSpawnFailureIsReportedInsteadOfThrowing() {
        val result = RootShell.runCommand(script("missing-su"), timeoutSeconds = 1) {
            throw java.io.IOException("su: not found")
        }

        assertEquals(-1, result.code)
        assertTrue(result.output.contains("su: not found"))
    }
}

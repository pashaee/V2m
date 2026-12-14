package com.v2ray.ang.root

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Minimal root command runner backed by the `su` binary.
 *
 * Scripts are written to the app's private root runtime dir and executed with
 * `su -c sh <file>` so shell quoting stays simple. stderr is merged into stdout to
 * avoid pipe-buffer deadlocks.
 */
object RootShell {

    data class Result(val code: Int, val output: String) {
        val success: Boolean get() = code == 0
    }

    /** Write [script] to `<filesDir>/root/<name>` and run it as root. */
    fun runScript(context: Context, name: String, script: String): Result {
        val dir = File(context.filesDir, AppConfig.ROOT_RUNTIME_DIR).apply { mkdirs() }
        val file = File(dir, name).apply {
            writeText(script)
            setExecutable(true, false)
        }
        val safePath = file.absolutePath.replace("'", "'\\''")
        return runCommand(listOf("su", "-c", "sh '$safePath'"), timeoutSeconds = 30)
    }

    /**
     * Runs a process with a real wall-clock deadline.
     *
     * stdout/stderr are drained on a separate thread while [Process.waitFor] owns the timeout. Reading
     * until EOF first would make the deadline unenforceable when a root helper leaves its pipe open.
     * Output is capped because a broken helper can otherwise exhaust the process heap.
     *
     * The budget starts before the process is spawned, so a slow `su` handshake counts against it.
     */
    fun runCommand(
        command: List<String>,
        timeoutSeconds: Long = 30,
    ): Result = runCommand(command, timeoutSeconds) { argv ->
        ProcessBuilder(argv).redirectErrorStream(true).start()
    }

    /**
     * Same as [runCommand], with an injectable process factory.
     *
     * Unit tests use this to drive the deadline/cap logic without running a real `su`; production code
     * always goes through the [ProcessBuilder] overload.
     */
    internal fun runCommand(
        command: List<String>,
        timeoutSeconds: Long,
        starter: (List<String>) -> Process,
    ): Result {
        val text = command.joinToString(" ")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        return try {
            val process = starter(command)
            val output = StringBuilder()
            val reader = thread(isDaemon = true, name = "root-shell-output") {
                try {
                    BufferedReader(InputStreamReader(process.inputStream)).use { input ->
                        val buffer = CharArray(1024)
                        while (output.length < MAX_OUTPUT_CHARS) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.append(buffer, 0, minOf(read, MAX_OUTPUT_CHARS - output.length))
                        }
                    }
                } catch (_: Exception) {
                    // The process was destroyed or closed; the deadline path reports the result.
                }
            }

            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(0)
            val finished = process.waitFor(remainingMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
                reader.join(250)
                LogUtil.e(AppConfig.TAG, "RootShell: timed out after ${timeoutSeconds}s: $text")
                return Result(-1, output.toString())
            }

            reader.join(500)
            val result = Result(process.exitValue(), output.toString())
            if (!result.success) {
                LogUtil.w(AppConfig.TAG, "RootShell: '$text' exited ${result.code}: ${output.toString().trim()}")
            }
            result
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "RootShell: failed to run '$text'", e)
            Result(-1, e.message ?: e.javaClass.simpleName)
        }
    }

    private const val MAX_OUTPUT_CHARS = 16 * 1024
}

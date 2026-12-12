package com.v2ray.ang.core

import android.content.Context
import android.system.OsConstants
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Lifecycle of the Aether core process.
 *
 * Aether ships as a native executable, not as a library: the app starts it, it opens a loopback
 * SOCKS5 listener, and the bundled Xray reaches the tunnel through an ordinary `socks` outbound.
 * That keeps this class out of the TUN, routing and timer code entirely — it only owns one process.
 *
 * The executable lives in `nativeLibraryDir`, which is the one place Android lets an app execute
 * from, and it is only there because `packaging.jniLibs.useLegacyPackaging` is on: the installer
 * extracts JNI libraries with the executable bit set.
 *
 * A process is identified by its arguments. Asking for the core that is already running is a no-op,
 * so a reload after a network handover does not restart the tunnel.
 */
object AetherCoreManager {

    private const val TAG = "AetherCoreManager"

    /** How long the core's listener may take to come up before the start is called a failure. */
    private const val READY_TIMEOUT_MS = 25_000L
    private const val READY_POLL_MS = 150L
    private const val READY_CONNECT_TIMEOUT_MS = 200

    /** How long a core gets to exit on SIGTERM before it is killed outright. */
    private const val STOP_TIMEOUT_MS = 1_500L

    /** Core log lines are trimmed: a single runaway line must not dominate the app log. */
    private const val MAX_LOG_LINE = 512

    /**
     * File name the Aether core looks for when a Tor mode is requested (PERF-11).
     *
     * The binary itself is no longer bundled; keeping the name here means a custom build that drops it back into
     * `libs/<abi>/` works without touching code.
     */
    private const val AETHER_TOR_PT_NAME = "liblyrebird.so"

    private val lock = ReentrantLock()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var runningIdentity: String? = null

    /** Path of the PID file written by [writePidRecord], so [deletePidRecord] works without a context. */
    @Volatile
    private var pidRecordPath: String? = null

    @Volatile
    private var logRelay: Thread? = null

    /** The core executable of this installation. */
    fun executable(context: Context): File =
        File(context.applicationContext.applicationInfo.nativeLibraryDir, AppConfig.AETHER_CORE_BIN)

    /**
     * Whether this installation carries the core at all.
     *
     * A build without `libaether.so` still lists and edits Aether profiles; it just cannot run one,
     * and says so instead of leaving the tunnel half-started.
     */
    fun isAvailable(context: Context): Boolean = executable(context).isFile

    fun isRunning(): Boolean = process?.isAlive == true

    /**
     * Starts [core] unless the very same core is already running.
     *
     * @return true when a listener is serving [AetherCore.dialPort] afterwards.
     */
    fun ensureStarted(context: Context, core: AetherCore): Boolean = lock.withLock {
        core.problem?.let { problem ->
            LogUtil.e(TAG, "Refusing to start the Aether core: $problem")
            return false
        }

        if (isRunning() && runningIdentity == core.identity()) {
            return true
        }

        // A different core is running: its listeners would clash with the new one's.
        stopLocked()
        // Then get rid of a core left behind by a previous daemon (it keeps 1819/1820 open).
        reapOrphans(context)

        val binary = executable(context)
        if (!isAvailable(context)) {
            LogUtil.e(
                TAG,
                "Aether core is not bundled with this build (${binary.absolutePath} is missing); " +
                        "the profile cannot be started"
            )
            return false
        }

        if (isListening(core.socksPort)) {
            LogUtil.e(
                TAG,
                "127.0.0.1:${core.socksPort} is still held by a process that is not this app's Aether core; " +
                        "free the port (reboot the device) and try again"
            )
            return false
        }

        try {
            val directory = binary.parentFile
            val command = listOf(binary.absolutePath) + core.arguments
            val builder = ProcessBuilder(command)
                .directory(directory)
                .redirectErrorStream(true)

            // PERF-11: the Tor pluggable transport is not bundled any more, so this block is normally a no-op. It is
            // kept (and made name-free) so re-adding the binary to libs/ is enough to re-enable the Tor modes:
            // the core looks for its transports beside the binary, which is a read-only directory here.
            val torTransport = File(directory, AETHER_TOR_PT_NAME)
            if (torTransport.isFile) {
                builder.environment()[AppConfig.ENV_AETHER_TOR_PT] = torTransport.absolutePath
            }

            val started = builder.start()
            process = started
            runningIdentity = core.identity()
            writePidRecord(context, core, pidOf(started))
            relayLogs(started)

            if (!awaitListeners(started, core.socksPort)) {
                LogUtil.e(
                    TAG,
                    "Aether core did not open 127.0.0.1:${core.socksPort} within ${READY_TIMEOUT_MS}ms"
                )
                stopLocked()
                return false
            }

            LogUtil.i(TAG, "Aether core started: ${core.arguments.joinToString(" ")}")
            true
        } catch (e: Exception) {
            LogUtil.e(TAG, "Failed to start the Aether core", e)
            stopLocked()
            false
        }
    }

    /** Stops the core process, if one is running. Safe to call from any thread and any state. */
    fun stop() = lock.withLock { stopLocked() }

    private fun stopLocked() {
        val current = process
        process = null
        runningIdentity = null
        logRelay = null
        deletePidRecord()
        if (current == null) return

        try {
            current.destroy()
            if (!current.waitFor(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                LogUtil.w(TAG, "Aether core ignored the stop request, killing it")
                current.destroyForcibly()
            }
            LogUtil.i(TAG, "Aether core stopped")
        } catch (e: Exception) {
            LogUtil.w(TAG, "Failed to stop the Aether core cleanly", e)
        }
    }

    /**
     * Waits until the core listens on [port] or the core dies.
     *
     * A bare connection to the SOCKS port is enough: the core accepts it and drops it once no SOCKS
     * greeting arrives, which costs nothing and needs no framing.
     */
    private fun awaitListeners(target: Process, port: Int): Boolean {
        val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!target.isAlive) {
                LogUtil.e(TAG, "Aether core exited while starting (exit code ${exitCodeOf(target)})")
                return false
            }
            if (isListening(port)) return true
            try {
                Thread.sleep(READY_POLL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    private fun isListening(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(AppConfig.LOOPBACK, port), READY_CONNECT_TIMEOUT_MS)
            true
        }
    } catch (_: Exception) {
        false
    }

    private fun exitCodeOf(target: Process): String = try {
        target.exitValue().toString()
    } catch (_: IllegalThreadStateException) {
        "still running"
    }

    /**
     * Forwards the core's output to the app log.
     *
     * The process is started with a merged error stream, so this is the whole of its output. The
     * thread ends by itself once the stream closes, which happens when the process exits.
     */
    private fun relayLogs(target: Process) {
        logRelay = thread(isDaemon = true, name = "aether-core-log") {
            try {
                BufferedReader(InputStreamReader(target.inputStream)).useLines { lines ->
                    lines.forEach { line -> LogUtil.i(TAG, line.take(MAX_LOG_LINE)) }
                }
            } catch (_: Exception) {
                // The stream is closed on stop; nothing to report.
            }
        }
    }

    // ------------------------------------------------------------ orphan handling

    private const val PID_FILE_NAME = "aether-core.pid"
    private const val TERM_TIMEOUT_MS = 1_500L
    private const val POLL_MS = 50L

    private fun pidFile(context: Context): File =
        File(context.applicationContext.filesDir, PID_FILE_NAME)

    private fun writePidRecord(context: Context, core: AetherCore, pid: Int?) {
        if (pid == null || pid <= 0) {
            // Android does not always expose the child PID; the /proc scan below still reaps it.
            LogUtil.d(TAG, "Aether PID is not observable on this platform; relying on the /proc scan")
            return
        }
        try {
            val record = AetherProcessRegistry.Record(
                pid = pid,
                argvHash = AetherProcessRegistry.argvHash(core.arguments),
                startedAt = System.currentTimeMillis(),
            )
            pidFile(context).writeText(AetherProcessRegistry.encode(record))
            pidRecordPath = pidFile(context).absolutePath
        } catch (e: Exception) {
            LogUtil.w(TAG, "Failed to persist the Aether PID file", e)
        }
    }

    private fun deletePidRecord() {
        try {
            // The path is derived from the last start; without a context we only have the cached file.
            pidRecordPath?.let { File(it).delete() }
            pidRecordPath = null
        } catch (e: Exception) {
            LogUtil.w(TAG, "Failed to delete the Aether PID file", e)
        }
    }

    /**
     * Kills a core left behind by a previous daemon.
     *
     * The PID file is only trusted when the command line at that PID still belongs to `libaether.so`
     * *and* the argument hash matches (PIDs are reused). A `/proc` scan of the same UID covers the case
     * where the PID file was lost but the process is still holding the loopback ports.
     */
    private fun reapOrphans(context: Context) {
        val file = pidFile(context)
        val record = AetherProcessRegistry.decode(runCatching { file.readText() }.getOrNull())
        if (record != null) {
            val cmdline = readCmdline(record.pid)
            if (AetherProcessRegistry.isAetherCommandLine(cmdline) && sameUid(record.pid)) {
                LogUtil.w(TAG, "Reaping the orphaned Aether core recorded in the PID file (pid=${record.pid})")
                killPid(record.pid)
            } else if (cmdline != null) {
                LogUtil.w(TAG, "Ignoring stale Aether PID record ${record.pid}: the command line is not our core")
            }
            runCatching { file.delete() }
        }

        val livePid = process?.takeIf { it.isAlive }?.let(::pidOf)
        scanAetherPids()
            .filter { it != livePid }
            .forEach { pid ->
                LogUtil.w(TAG, "Reaping a same-UID Aether process that is not tracked (pid=$pid)")
                killPid(pid)
            }
    }

    /** Best-effort child PID: Android's libcore Process does not expose one, the JVM does. */
    private fun pidOf(target: Process): Int? = try {
        (Process::class.java.getMethod("pid").invoke(target) as? Long)?.toInt()
    } catch (e: Exception) {
        null
    }

    private fun readCmdline(pid: Int): String? = try {
        File("/proc/$pid/cmdline").readText().replace('\u0000', ' ').trim().ifEmpty { null }
    } catch (e: Exception) {
        null
    }

    private fun sameUid(pid: Int): Boolean = try {
        val uid = android.os.Process.myUid().toString()
        File("/proc/$pid/status").readLines()
            .firstOrNull { it.startsWith("Uid:") }
            ?.split('\t', ' ')
            ?.filter { it.isNotBlank() }
            ?.getOrNull(1) == uid
    } catch (e: Exception) {
        false
    }

    private fun scanAetherPids(): List<Int> = try {
        File("/proc").listFiles()
            ?.mapNotNull { it.name.toIntOrNull() }
            ?.filter { it > 0 && it != android.os.Process.myPid() }
            ?.filter { pid ->
                sameUid(pid) && AetherProcessRegistry.isAetherCommandLine(readCmdline(pid))
            }
            ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    private fun killPid(pid: Int) {
        try {
            android.os.Process.sendSignal(pid, OsConstants.SIGTERM)
        } catch (e: Exception) {
            LogUtil.w(TAG, "Failed to signal pid=$pid", e)
        }
        if (waitForExit(pid, TERM_TIMEOUT_MS)) return
        try {
            android.os.Process.sendSignal(pid, OsConstants.SIGKILL)
        } catch (e: Exception) {
            LogUtil.w(TAG, "Failed to kill pid=$pid", e)
        }
        if (!waitForExit(pid, TERM_TIMEOUT_MS)) {
            LogUtil.e(TAG, "Aether process pid=$pid did not exit; the loopback port may stay busy")
        }
    }

    private fun waitForExit(pid: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!File("/proc/$pid").exists()) return true
            try {
                Thread.sleep(POLL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return !File("/proc/$pid").exists()
            }
        }
        return !File("/proc/$pid").exists()
    }
}

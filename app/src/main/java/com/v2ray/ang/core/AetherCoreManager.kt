package com.v2ray.ang.core

import android.content.Context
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

    private val lock = ReentrantLock()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var runningIdentity: String? = null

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

        val binary = executable(context)
        if (!isAvailable(context)) {
            LogUtil.e(
                TAG,
                "Aether core is not bundled with this build (${binary.absolutePath} is missing); " +
                        "the profile cannot be started"
            )
            return false
        }

        try {
            val directory = binary.parentFile
            val command = listOf(binary.absolutePath) + core.arguments
            val builder = ProcessBuilder(command)
                .directory(directory)
                .redirectErrorStream(true)

            // The core looks for its pluggable transports in a folder beside the binary, which is a
            // read-only directory here. Tell it where the one this build ships actually is.
            val torTransport = File(directory, AppConfig.AETHER_TOR_PT_BIN)
            if (torTransport.isFile) {
                builder.environment()[AppConfig.ENV_AETHER_TOR_PT] = torTransport.absolutePath
            }

            val started = builder.start()
            process = started
            runningIdentity = core.identity()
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
}

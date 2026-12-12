package com.v2ray.ang.core

import java.security.MessageDigest
import java.util.Locale

/**
 * Identity bookkeeping for the Aether child process.
 *
 * `libaether.so` is spawned with ProcessBuilder, so Android does not kill it with the app: after a
 * daemon death it keeps holding 127.0.0.1:1819/1820 and every later start fails to bind. The PID file
 * written here lets the next start recognise the orphan. It is pure (no Android/File I/O) so the
 * encoding and the PID-reuse guard are unit-testable.
 */
internal object AetherProcessRegistry {

    private const val AETHER_BINARY = "libaether.so"

    data class Record(val pid: Int, val argvHash: String, val startedAt: Long)

    /** Stable hash of the process arguments (the same arguments mean the same core). */
    fun argvHash(arguments: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(arguments.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(Locale.US, it) }
    }

    /** Serialises [record] as `pid=..;hash=..;startedAt=..`. */
    fun encode(record: Record): String =
        "pid=${record.pid};hash=${record.argvHash};startedAt=${record.startedAt}"

    /** Parses a PID file; any malformed content yields null (treated as "no record"). */
    fun decode(raw: String?): Record? {
        if (raw.isNullOrBlank()) return null
        val values = raw.trim().split(';').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            part.substring(0, idx).trim() to part.substring(idx + 1).trim()
        }.toMap()

        val pid = values["pid"]?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val hash = values["hash"]?.takeIf { it.isNotEmpty() } ?: return null
        val startedAt = values["startedAt"]?.toLongOrNull() ?: 0L
        return Record(pid = pid, argvHash = hash, startedAt = startedAt)
    }

    /** True when the command line belongs to the Aether core. */
    fun isAetherCommandLine(cmdline: String?): Boolean =
        cmdline?.contains(AETHER_BINARY) == true

    /**
     * True only when the recorded PID is still our core with the same arguments.
     *
     * The argument-hash check is what makes the PID safe to signal: Android reuses PIDs, and a reused
     * PID that happens to run a different binary (or our binary with different arguments) must not be
     * killed from here.
     */
    fun matches(record: Record?, cmdline: String?, expectedHash: String): Boolean {
        if (record == null) return false
        if (!isAetherCommandLine(cmdline)) return false
        return record.argvHash == expectedHash
    }
}

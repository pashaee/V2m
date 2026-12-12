package com.v2ray.ang.util

import java.io.File

/**
 * Best-effort protection for generated files that contain credentials (ME-12).
 *
 * The hev-socks5-tunnel YAML carries the SOCKS username/password in clear text. It lives in app-private
 * storage (excluded from backups), but a rooted device or a bugreport can read it, so it is restricted to the
 * owner while it exists and deleted as soon as the tunnel stops.
 */
internal object SecureFilePolicy {

    /** Owner-only read/write (0600 semantics). Returns false when the platform refused. */
    fun restrictToOwner(file: File): Boolean {
        if (!file.exists()) return false
        return try {
            val ownerOnly = file.setReadable(false, false) &&
                    file.setReadable(true, true) &&
                    file.setWritable(false, false) &&
                    file.setWritable(true, true)
            if (!ownerOnly) {
                // Fallback for platforms that only honour the Unix mode bits.
                runCatching { file.setExecutable(false, false) }
            }
            ownerOnly
        } catch (e: Exception) {
            false
        }
    }

    /** Deletes the file if it exists; never throws (the caller is in a teardown path). */
    fun deleteQuietly(file: File): Boolean = try {
        !file.exists() || file.delete()
    } catch (e: Exception) {
        false
    }
}

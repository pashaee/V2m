package com.v2ray.ang.core

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.v2ray.ang.handler.MmkvManager

/**
 * LO-003: the connection timer used to be written by three places with two different "inactive"
 * spellings (`""` in the daemon, `"0"` in the UI). The key names are part of the on-device
 * contract, so they are **not renamed**; only the handling is centralised here.
 *
 * Legacy values are read compatibly: `""`, `"0"`, non-numeric text and negative numbers all mean
 * "no active session". Callers must never derive a negative duration from this state.
 */
internal object ConnectionTimer {

    const val KEY_START_TIME = "v2m_start_time"
    const val KEY_START_ELAPSED = "v2m_start_elapsed"
    const val KEY_START_BOOT_COUNT = "v2m_start_boot_count"

    /** Wall-clock start (epoch ms) or `null` when there is no usable start. */
    fun parseStartTime(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0L }

    /** `elapsedRealtime()` start or `null` when there is no usable start. */
    fun parseElapsed(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0L }

    /** Stored boot count; `-1` means unknown (matches Settings.Global's sentinel). */
    fun parseBootCount(raw: String?): Int = raw?.trim()?.toIntOrNull() ?: -1

    /** True for every legacy/empty/corrupt spelling of "the timer is not running". */
    fun isInactive(raw: String?): Boolean = parseStartTime(raw) == null

    /** Non-negative elapsed time even if the wall clock moved backwards or boot was reset. */
    fun elapsedSince(startElapsed: Long, nowElapsed: Long): Long =
        (nowElapsed - startElapsed).coerceAtLeast(0L)
}

/**
 * Persistence side of [ConnectionTimer]. Runtime-only keys: they are deliberately excluded from a
 * backup by [com.v2ray.ang.handler.BackupManager.exportsSetting].
 */
internal object ConnectionTimerStore {

    fun save(context: Context, nowWallMs: Long = System.currentTimeMillis()) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) {
            -1
        }
        MmkvManager.encodeSettings(ConnectionTimer.KEY_START_TIME, nowWallMs.toString())
        MmkvManager.encodeSettings(ConnectionTimer.KEY_START_ELAPSED, nowElapsed.toString())
        MmkvManager.encodeSettings(ConnectionTimer.KEY_START_BOOT_COUNT, bootCount.toString())
    }

    /** Clears with the single canonical "inactive" spelling. */
    fun clear() {
        MmkvManager.encodeSettings(ConnectionTimer.KEY_START_TIME, "")
        MmkvManager.encodeSettings(ConnectionTimer.KEY_START_ELAPSED, "")
        MmkvManager.encodeSettings(ConnectionTimer.KEY_START_BOOT_COUNT, "")
    }
}

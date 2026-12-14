package com.v2ray.ang.core

import android.app.ActivityManager
import android.content.Context
import com.v2ray.ang.handler.MmkvManager

/**
 * ME-007: a lightweight "is the tunnel daemon running" source for the **UI process**.
 *
 * Asking [CoreServiceManager] from the UI eagerly constructs its `CoreController`, which loads
 * `libgojni` in the UI process. Instead the daemon writes a claim key on start/stop and the UI
 * verifies that the daemon *process* is still alive. A claim left behind by a killed process is
 * therefore not trusted forever, and an unknown answer is reported as "not running" so a failed
 * proxy fetch can never turn into a direct fetch.
 */
internal object DaemonStatusPolicy {

    /** Bookkeeping key; never exported (it is not in BackupManager's portable key lists). */
    const val KEY_CLAIMED_RUNNING = "v2m_daemon_running"

    fun isRunning(claimed: Boolean, processAlive: Boolean): Boolean = claimed && processAlive

    /** A claim whose daemon process is gone is stale and must be removed. */
    fun shouldClearStaleClaim(claimed: Boolean, processAlive: Boolean): Boolean = claimed && !processAlive

    /** Unknown liveness (e.g. ActivityManager unavailable) is treated as "not running". */
    fun isKnownRunning(claimed: Boolean?, processAlive: Boolean?): Boolean =
        claimed == true && processAlive == true
}

internal object DaemonStatus {

    private const val DAEMON_PROCESS_SUFFIX = ":RunSoLibV2RayDaemon"

    /** Called by the daemon process on start/stop. */
    fun markRunning(running: Boolean) {
        runCatching { MmkvManager.encodeSettings(DaemonStatusPolicy.KEY_CLAIMED_RUNNING, running) }
    }

    /** Called from the UI process; never references [CoreServiceManager]. */
    fun isRunning(): Boolean {
        val context = MmkvManager.appContextOrNull() ?: return false
        val claimed = MmkvManager.decodeSettingsBool(DaemonStatusPolicy.KEY_CLAIMED_RUNNING, false) == true
        val alive = isDaemonProcessAlive(context)
        if (DaemonStatusPolicy.shouldClearStaleClaim(claimed, alive)) {
            runCatching { MmkvManager.encodeSettings(DaemonStatusPolicy.KEY_CLAIMED_RUNNING, false) }
        }
        return DaemonStatusPolicy.isRunning(claimed, alive)
    }

    private fun isDaemonProcessAlive(context: Context): Boolean = try {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        @Suppress("DEPRECATION")
        val processes = manager?.runningAppProcesses
        processes?.any { it.processName == context.packageName + DAEMON_PROCESS_SUFFIX } == true
    } catch (_: Exception) {
        false
    }
}

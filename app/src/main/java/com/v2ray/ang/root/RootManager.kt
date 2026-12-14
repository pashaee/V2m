package com.v2ray.ang.root

import com.v2ray.ang.AppConfig
import com.v2ray.ang.root.RootManager.isRootAvailable
import com.v2ray.ang.root.RootManager.refresh
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Detects whether the device grants root (`su`) access.
 *
 * The result is cached after the first successful probe. Probing spawns `su` and
 * blocks, so [refresh] (a suspending call on [Dispatchers.IO]) should be used from UI
 * code; [isRootAvailable] may block and must not be called on the main thread the first time.
 */
object RootManager {

    @Volatile
    private var cached: Boolean? = null

    /** Last known result without probing. Defaults to false when never probed. */
    fun cachedRoot(): Boolean = cached ?: false

    /** True once a probe has produced an authoritative allow/deny result in this process. */
    fun hasCachedResult(): Boolean = cached != null

    /**
     * Returns whether root is available, probing once if unknown.
     * This is a blocking call; use [refresh] from UI and never call it on the main thread on a cache miss.
     */
    fun isRootAvailable(forceRefresh: Boolean = false): Boolean {
        if (!forceRefresh) cached?.let { return it }
        val result = probe()
        cached = result
        return result
    }

    /** Probes root off the main thread, updates the cache, and returns the result. */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        val result = probe()
        cached = result
        result
    }

    private fun probe(): Boolean {
        return try {
            val result = RootShell.runCommand(listOf("su", "-c", "id -u"), timeoutSeconds = 10)
            val output = result.output.trim()
            val isRoot = result.code == 0 && output.lineSequence().lastOrNull()?.trim() == "0"
            if (result.code < 0) {
                LogUtil.w(AppConfig.TAG, "RootManager: su probe timed out or failed")
            }
            LogUtil.i(AppConfig.TAG, "RootManager: root available = $isRoot")
            isRoot
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "RootManager: no root access (${e.message})")
            false
        }
    }
}

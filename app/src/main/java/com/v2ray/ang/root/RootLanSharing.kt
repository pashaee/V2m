package com.v2ray.ang.root

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull


object RootLanSharing {

    @Volatile
    private var lanSharingStarted = false

    @Volatile
    private var lanShareJob: Job? = null

    /**
     * Optional root feature: share the proxy with tethered LAN/USB clients while the
     * device itself stays on the VpnService.
     *
     * Three distinct outcomes, never one boolean: the feature is off, the request was accepted and the
     * helper really started ([onResult] true), or the request failed (denied root / helper failure,
     * [onResult] false). The UI-process root cache is not evidence inside the daemon, so the probe runs
     * here, on IO, in this process.
     *
     * @return true only when this call accepted the request; the real outcome arrives via [onResult]
     */
    fun startClientSharing(context: Context, onResult: (Boolean) -> Unit = {}): Boolean {
        if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_ROOT_LAN_SHARING)) {
            LogUtil.i(AppConfig.TAG, "RootLanSharing: feature is off")
            return false
        }
        if (lanShareJob != null) {
            LogUtil.i(AppConfig.TAG, "RootLanSharing: setup already in progress")
            return false
        }

        lanShareJob = CoroutineScope(Dispatchers.IO).launch {
            val allowed = RootManager.refresh()
            if (!allowed) {
                LogUtil.w(AppConfig.TAG, "RootLanSharing: root denied; LAN sharing was not started")
                lanShareJob = null
                onResult(false)
                return@launch
            }
            if (!RootProxyManager.startClientSharing(context)) {
                LogUtil.w(AppConfig.TAG, "RootLanSharing: setup failed; LAN sharing was not started")
                lanSharingStarted = false
                lanShareJob = null
                onResult(false)
                return@launch
            }
            lanSharingStarted = true
            LogUtil.i(AppConfig.TAG, "RootLanSharing: LAN sharing active")
            onResult(true)
        }
        return true
    }

    /**
     * Remove LAN/tethering sharing rules + helper before stopping the core. Wait for the
     * async setup to finish first, otherwise a stop during setup tears down before the
     * rules are installed and they leak (orphan FORWARD/policy-routing rules + client tun).
     *
     * The wait is bounded: this can be reached from a service callback, and an unbounded join would turn a
     * stuck `su` into an ANR.
     */
    fun stopClientSharing(context: Context) {
        val job = lanShareJob
        if (!lanSharingStarted && job == null) return

        lanSharingStarted = false
        lanShareJob = null
        runCatching { runBlocking { withTimeoutOrNull(SETUP_JOIN_TIMEOUT_MS) { job?.cancelAndJoin() } } }
        RootProxyManager.stop(context)
    }

    /**
     * Suspending teardown shared by both entry points (V2-HIGH-001): waits for an in-flight setup inside
     * [SETUP_JOIN_TIMEOUT_MS], then runs [tearDown]. The caller owns the dispatcher, so this can never block a
     * service callback; returns false when there was nothing to stop.
     */
    internal suspend fun stopSharingSuspend(tearDown: () -> Unit): Boolean {
        val job = lanShareJob
        if (!lanSharingStarted && job == null) return false

        lanSharingStarted = false
        lanShareJob = null
        runCatching { withTimeoutOrNull(SETUP_JOIN_TIMEOUT_MS) { job?.cancelAndJoin() } }
            .onFailure { LogUtil.w(AppConfig.TAG, "RootLanSharing: stop join failed", it) }
        tearDown()
        return true
    }

    /**
     * Suspending variant of [stopClientSharing] (V2-HIGH-001): same ordering contract — wait for an in-flight
     * setup, then tear the rules down — but the caller owns the dispatcher, so the VPN service stop path can run
     * it off the main thread. `stopClientSharing` stays for source compatibility; the VPN stop path uses this.
     */
    suspend fun stopClientSharingSuspend(context: Context) {
        stopSharingSuspend { RootProxyManager.stop(context) }
    }

    private const val SETUP_JOIN_TIMEOUT_MS = 3_000L

    /** Test hook: installs (or clears) the in-flight setup job and the started flag. */
    internal fun useSharingStateForTest(job: Job?, started: Boolean) {
        lanShareJob = job
        lanSharingStarted = started
    }
}

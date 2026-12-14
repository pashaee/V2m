package com.v2ray.ang.service

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.HandoverReloadPolicy
import com.v2ray.ang.core.NetworkFilter
import com.v2ray.ang.core.ReloadBackoff
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.v2ray.ang.extension.delay
import kotlinx.coroutines.launch

/**
 * Watches the network that carries the tunnel and reports topology changes.
 *
 * Cellular -> Wi-Fi is a make-before-break handover: the new network is announced while the old one
 * is still connected, so the socket to the server is never reset and the core keeps using a dead
 * connection. Deciding that a handover happened is what this class is for, acting on it is not.
 *
 * Only used from Android P and above, see CoreServiceManager.startNetworkMonitor().
 * [onHandover] is invoked on a background thread after the debounce window and may block.
 */
class NetworkMonitor(
    private val connectivity: ConnectivityManager,
    private val onUnderlyingNetworksChanged: (Array<Network>?) -> Unit,
    /** @return true when the handover was handled successfully (used to reset the backoff) */
    private val onHandover: () -> Boolean,
    /** A real upstream change; the adaptive engine re-scopes its per-network state here. */
    private val onNetworkChanged: () -> Unit = {},
    /** The user still wants the tunnel (not stopped/stopping); checked before a quiet-window attempt. */
    private val isStillWanted: () -> Boolean = { true },
    /** Lifecycle generation, so a quiet-window attempt captured for an older session cannot run. */
    private val lifecycleGeneration: () -> Long = { 0L },
) {
    private companion object {
        /** Wi-Fi handovers are usually clean; cellular tower changes are not. */
        const val HANDOVER_DEBOUNCE_WIFI_MS = 1_000L

        /** Iranian mobile networks change towers constantly; a short debounce would reload on every change. */
        const val HANDOVER_DEBOUNCE_CELLULAR_MS = 2_000L
    }

    private var upstream: Network? = null
    private var upstreamIsCellular = false
    private var handoverJob: Job? = null

    /** The single pending quiet-window recovery attempt (phase 3); never more than one. */
    private var quietJob: Job? = null
    private var registered = false

    /** Event-driven attempt ledger; it never schedules a retry on its own (see [ReloadBackoff]). */
    private val handoverPolicy = HandoverReloadPolicy()

    /**
     * Unfortunately registerDefaultNetworkCallback is going to return our VPN interface:
     * https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    private val request by lazy {
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            // HI-06: without NOT_VPN this request also matches the VPN network this app just created.
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (isVpnNetwork(network)) {
                LogUtil.w(AppConfig.TAG, "NetworkMonitor: ignoring the VPN network itself as upstream")
                return
            }
            val previous = upstream
            upstream = network
            onUnderlyingNetworksChanged(arrayOf(network))

            // A reload is only justified when the upstream network really changed (Wi-Fi <-> cellular,
            // new default network). Capability updates on the same network must not tear the core down.
            if (previous != null && previous != network) {
                onNetworkChanged()
                scheduleHandover(network)
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (!NetworkFilter.isUsableUpstream(
                    isVpn = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                    hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    notRestricted = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED),
                )
            ) {
                return
            }
            // Refresh the transport hint (used for the debounce choice) and the underlying networks, but
            // never trigger a reload from here: on mobile networks this fires on every cell change.
            val cellular = !networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (network == upstream) {
                upstreamIsCellular = cellular
            }
            onUnderlyingNetworksChanged(arrayOf(network))
        }

        override fun onLost(network: Network) {
            onUnderlyingNetworksChanged(null)
        }
    }

    /**
     * Starts watching. Safe to call more than once, only the first call registers.
     */
    fun register() {
        if (registered) return
        try {
            connectivity.requestNetwork(request, callback)
            registered = true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "NetworkMonitor: Failed to request network", e)
        }
    }

    /**
     * Stops watching and drops the tracked state. Safe to call more than once.
     */
    fun unregister() {
        handoverJob?.cancel()
        handoverJob = null
        quietJob?.cancel()
        quietJob = null
        upstream = null
        upstreamIsCellular = false
        handoverPolicy.reset()
        if (!registered) return
        registered = false
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "NetworkMonitor: Failed to unregister callback", e)
        }
    }

    /** True when [network] is this app's own VPN interface. */
    private fun isVpnNetwork(network: Network): Boolean =
        connectivity.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    private fun scheduleHandover(network: Network) {
        val debounceMs = if (upstreamIsCellular) HANDOVER_DEBOUNCE_CELLULAR_MS else HANDOVER_DEBOUNCE_WIFI_MS
        // Bounded retries: after ReloadBackoff.MAX_ATTEMPTS consecutive failures the automatic reload pauses for
        // ReloadBackoff.QUIET_MS instead of tearing the core down on every tower change. The new upstream network
        // was already handed to the platform in onAvailable(), so staying quiet keeps the tunnel usable.
        //
        // A real event supersedes any armed quiet-window attempt: one window, one attempt. An attempt that is already
        // executing owns the window, so this event is ignored instead of racing it.
        val now = System.currentTimeMillis()
        if (handoverPolicy.isQuietExecuting()) {
            LogUtil.i(AppConfig.TAG, "NetworkMonitor: quiet-window recovery is running; ignoring this event")
            return
        }
        handoverPolicy.cancelQuietAttempt()
        quietJob?.cancel()
        quietJob = null
        val plan = handoverPolicy.onNetworkEvent(now) ?: run {
            LogUtil.w(
                AppConfig.TAG,
                "NetworkMonitor: ${handoverPolicy.consecutiveFailures} handover reloads failed in a row; " +
                        "keeping the tunnel up and ignoring this event for ${ReloadBackoff.QUIET_MS}ms"
            )
            scheduleQuietRecovery()
            return
        }
        // Exponential backoff keeps a flapping network from reloading the core in a tight loop. It is only
        // reset by a reload that succeeded (see ReloadBackoff), never by an arbitrary attempt count.
        val backoffMs = plan.delayMs
        LogUtil.i(
            AppConfig.TAG,
            "NetworkMonitor: Upstream is now $network (cellular=$upstreamIsCellular, " +
                    "debounce=${debounceMs}ms, backoff=${backoffMs}ms)"
        )
        handoverJob?.cancel()
        handoverJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                delay(debounceMs + backoffMs)
                val handled = onHandover()
                handoverPolicy.onResult(handled)
                if (!handled) scheduleQuietRecovery()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handoverPolicy.onResult(false)
                scheduleQuietRecovery()
                LogUtil.e(AppConfig.TAG, "NetworkMonitor: Failed to handle upstream change", e)
            }
        }
    }

    /**
     * Schedules the single quiet-window attempt, if the ladder is at the cap.
     *
     * This is the phase-3 addition: after five failed reloads the tunnel may be broken while the network is still
     * usable, and the next network callback may never come (the phone stays on the same tower). Exactly one delayed
     * job is armed for [HandoverReloadPolicy.dueAt]; before it runs it re-checks that the tunnel is still wanted, an
     * upstream exists and the lifecycle generation is unchanged, and it only proceeds when no network event has
     * already consumed the window. Nothing here calls an external service: it reuses the existing reload path with
     * the existing (jittered, capped) backoff.
     */
    private fun scheduleQuietRecovery() {
        val due = handoverPolicy.dueAt() ?: return
        val previous = quietJob
        val capturedGeneration = lifecycleGeneration()
        quietJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val waitMs = (due - System.currentTimeMillis()).coerceAtLeast(0L)
                delay(waitMs)
                if (!registered) return@launch
                val plan = handoverPolicy.planQuietRecovery(
                    now = System.currentTimeMillis(),
                    context = HandoverReloadPolicy.QuietContext(
                        stillWanted = isStillWanted(),
                        usableNetwork = upstream != null,
                        generation = lifecycleGeneration(),
                    ),
                ) ?: return@launch
                if (!handoverPolicy.claimQuietAttempt(capturedGeneration)) {
                    LogUtil.i(AppConfig.TAG, "NetworkMonitor: quiet-window recovery superseded; not reloading")
                    return@launch
                }
                LogUtil.i(
                    AppConfig.TAG,
                    "NetworkMonitor: quiet window elapsed with the tunnel still wanted; one recovery attempt " +
                            "(backoff=${plan.delayMs}ms)"
                )
                delay(plan.delayMs)
                val handled = onHandover()
                handoverPolicy.onResult(handled)
                // This job is finishing; clear the slot so the next arming cannot cancel its own successor.
                quietJob = null
                if (!handled) scheduleQuietRecovery()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handoverPolicy.onResult(false)
                quietJob = null
                LogUtil.e(AppConfig.TAG, "NetworkMonitor: quiet-window recovery failed", e)
            }
        }
        // Assigned before cancelling, so a job that arms its successor never cancels the successor.
        previous?.cancel()
    }
}

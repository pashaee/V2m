package com.v2ray.ang.service

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.v2ray.ang.AppConfig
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
    private var registered = false
    private var consecutiveReloads = 0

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
        upstream = null
        upstreamIsCellular = false
        consecutiveReloads = 0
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
        // Exponential backoff keeps a flapping network from reloading the core in a tight loop. It is only
        // reset by a reload that succeeded (see ReloadBackoff), never by an arbitrary attempt count.
        val backoffMs = ReloadBackoff.delayMs(consecutiveReloads)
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
                consecutiveReloads = if (handled) 0 else consecutiveReloads + 1
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                consecutiveReloads += 1
                LogUtil.e(AppConfig.TAG, "NetworkMonitor: Failed to handle upstream change", e)
            }
        }
    }
}

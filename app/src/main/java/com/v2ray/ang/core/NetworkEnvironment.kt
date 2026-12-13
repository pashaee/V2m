package com.v2ray.ang.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.telephony.TelephonyManager

/**
 * C3 wiring: reads the environment the engine is allowed to act in.
 *
 * Nothing identifying leaves this object raw: the network key is the hashed [NetworkIdentity]; the MTU is only a
 * hint. No new permission is used — `ConnectivityManager`/`TelephonyManager.networkOperator`/`PowerManager` are
 * all available to the app already.
 */
internal object NetworkEnvironment {

    /** The hashed key of the network carrying the tunnel right now. */
    fun currentKey(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val active = cm?.activeNetwork
        val caps = active?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        val transport = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> NetworkIdentity.Transport.WIFI
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> NetworkIdentity.Transport.CELLULAR
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> NetworkIdentity.Transport.ETHERNET
            else -> NetworkIdentity.Transport.OTHER
        }
        val operator = runCatching {
            (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.networkOperator
        }.getOrNull()
        val wifiHint = if (transport == NetworkIdentity.Transport.WIFI) {
            runCatching {
                cm?.getLinkProperties(active)?.routes
                    ?.firstOrNull { it.isDefaultRoute }
                    ?.gateway?.hostAddress
            }.getOrNull()
        } else {
            null
        }
        return NetworkIdentity.of(operator, transport, wifiHint)
    }

    /** `LinkProperties.mtu` as a *hint only* (API 31+); the real value is proven by a transfer. */
    fun linkMtuHint(context: Context): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        return runCatching { cm.getLinkProperties(cm.activeNetwork)?.mtu }
            .getOrNull()
            ?.takeIf { it in 576..9000 }
    }

    /** Battery/doze/screen/handover/stop, as [ProbeScheduler] expects. */
    fun environment(
        context: Context,
        handoverInProgress: Boolean,
        stopping: Boolean,
    ): ProbeScheduler.Environment {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pct = runCatching {
            battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        }.getOrDefault(100)
        return ProbeScheduler.Environment(
            // A low battery or the system power-saver must never trigger a deliberate reload.
            batteryOk = pct > 15 && power?.isPowerSaveMode != true,
            dozing = power?.isDeviceIdleMode == true,
            screenOn = power?.isInteractive != false,
            handoverInProgress = handoverInProgress,
            stopping = stopping,
        )
    }
}

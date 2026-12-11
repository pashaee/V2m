package com.v2ray.ang.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.util.LogUtil

/**
 * Receives the home-screen widget click.
 *
 * The widget itself must stay exported because `APPWIDGET_UPDATE` is delivered by the system, which would
 * otherwise let any application toggle the tunnel by sending [AppConfig.BROADCAST_ACTION_WIDGET_CLICK] to it.
 * This receiver is declared `exported="false"` and is only reachable through the app's own PendingIntent
 * (a PendingIntent is sent with the creator's identity), so the control action stays inside the app.
 */
class WidgetClickReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != AppConfig.BROADCAST_ACTION_WIDGET_CLICK) {
            return
        }
        try {
            if (CoreServiceManager.isRunning()) {
                LauncherManager.stopService(context)
            } else {
                LauncherManager.startServiceFromToggle(context)
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "WidgetClickReceiver: failed to toggle service", e)
        }
    }
}

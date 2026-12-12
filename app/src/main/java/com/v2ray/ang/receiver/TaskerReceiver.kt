package com.v2ray.ang.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.TaskerCommand
import com.v2ray.ang.util.LogUtil

class TaskerReceiver : BroadcastReceiver() {

    /**
     * Executes a Tasker/Locale "fire setting" broadcast.
     *
     * The receiver stays exported (Tasker is a third-party app, so a signature permission would break the
     * feature). Every bundle must therefore carry the token the plugin editor stored, and the target GUID
     * must still exist; anything else is ignored.
     *
     * @param context The Context in which the receiver is running.
     * @param intent The Intent being received.
     */
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            val bundle = intent?.getBundleExtra(AppConfig.TASKER_EXTRA_BUNDLE)
            val command = TaskerCommand.parse(
                switch = bundle?.getBoolean(AppConfig.TASKER_EXTRA_BUNDLE_SWITCH, false),
                guid = bundle?.getString(AppConfig.TASKER_EXTRA_BUNDLE_GUID),
                token = bundle?.getString(AppConfig.TASKER_EXTRA_BUNDLE_TOKEN),
                expectedToken = taskerToken(),
            )

            if (command == null) {
                LogUtil.w(
                    AppConfig.TAG,
                    "TaskerReceiver: ignored an unauthenticated or malformed request " +
                            "(re-save the Tasker action after upgrading)"
                )
                return
            }

            if (command.switch) {
                if (command.guid == AppConfig.TASKER_DEFAULT_GUID) {
                    LauncherManager.startServiceFromToggle(context)
                } else if (MmkvManager.decodeServerConfig(command.guid) != null) {
                    LauncherManager.startService(context, command.guid)
                } else {
                    LogUtil.w(AppConfig.TAG, "TaskerReceiver: unknown profile guid, ignoring")
                }
            } else {
                LauncherManager.stopService(context)
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Error processing Tasker broadcast", e)
        }
    }

    /** Reads the provisioned token without creating one (a broadcast must never provision). */
    private fun taskerToken(): String? =
        MmkvManager.decodeSettingsString(AppConfig.PREF_TASKER_TOKEN)
}

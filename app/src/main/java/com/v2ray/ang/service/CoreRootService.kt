package com.v2ray.ang.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.v2ray.ang.AppConfig
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.root.RootProxyManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.lang.ref.SoftReference

/**
 * Foreground service for the root (system-wide) run modes. Unlike [CoreVpnService] it
 * does not use Android VpnService — traffic is routed by iptables instead
 * (see [RootProxyManager]).
 *
 * The in-process core is started first (so its listener is up and the foreground
 * notification is posted promptly), then the root routing rules are installed off the
 * main thread. On teardown the rules are removed before the core stops.
 */
class CoreRootService : Service(), ServiceControl {

    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopper = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var startJob: Job? = null
    private var setupJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        LogUtil.i(AppConfig.TAG, "StartCore-Root: Service created")
        CoreServiceManager.serviceControl = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationManager.ensureForeground()
        LogUtil.i(AppConfig.TAG, "StartCore-Root: command received")

        if (CoreServiceManager.isRunning() || startJob?.isActive == true) {
            LogUtil.i(AppConfig.TAG, "StartCore-Root: Core is already running or starting")
            return START_STICKY
        }

        // Config synthesis, DNS, native start and the root script can all block. Do none of them on the
        // service main thread; onStartCommand only keeps the foreground contract.
        startJob = worker.launch {
            try {
                if (!CoreServiceManager.startCoreLoop(null)) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Root: core failed to start")
                    stopSelf()
                    return@launch
                }
                setupJob = launch {
                    if (!RootProxyManager.start(this@CoreRootService)) {
                        LogUtil.e(AppConfig.TAG, "StartCore-Root: failed to start root mode, stopping")
                        stopSelf()
                    }
                }
                setupJob?.join()
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-Root: bootstrap failed", e)
                stopSelf()
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        startJob?.cancel()
        // Wait for any in-flight setup, remove the rules, then stop the core. This can take seconds
        // and must never run on the main thread.
        stopper.launch {
            setupJob?.cancelAndJoin()
            RootProxyManager.stop(this@CoreRootService)
            CoreServiceManager.stopCoreLoop()
        }
        worker.cancel()
    }

    override fun getService(): Service = this

    override fun startService() {
        // do nothing
    }

    override fun stopService() {
        stopSelf()
    }

    override fun vpnProtect(socket: Int): Boolean = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let(AppLocaleManager::localizedContext)
        super.attachBaseContext(context)
    }
}

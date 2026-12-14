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
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

class CoreProxyOnlyService : Service(), ServiceControl {

    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopper = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var startJob: Job? = null
    /**
     * Initializes the service.
     */
    override fun onCreate() {
        super.onCreate()
        LogUtil.i(AppConfig.TAG, "StartCore-Proxy: Service created")
        CoreServiceManager.serviceControl = this
    }

    /**
     * Handles the start command for the service.
     * @param intent The intent.
     * @param flags The flags.
     * @param startId The start ID.
     * @return The start mode.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationManager.ensureForeground()
        LogUtil.i(AppConfig.TAG, "StartCore-Proxy: Service command received")

        if (CoreServiceManager.isRunning() || startJob?.isActive == true) {
            LogUtil.i(AppConfig.TAG, "StartCore-Proxy: Core is already running or starting")
            return START_STICKY
        }

        // Config synthesis, DNS and native start can block for seconds. Keep onStartCommand inside the
        // foreground-service deadline and do the bootstrap on an owned IO worker.
        startJob = worker.launch {
            try {
                if (!CoreServiceManager.startCoreLoop(null)) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Proxy: Failed to start core loop")
                    stopSelf()
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-Proxy: bootstrap failed", e)
                stopSelf()
            }
        }

        return START_STICKY
    }

    /**
     * Destroys the service.
     */
    override fun onDestroy() {
        super.onDestroy()
        startJob?.cancel()
        // Wait for an in-flight bootstrap to observe the cancellation *before* tearing the core down,
        // otherwise a stop during start races a half-started core. Teardown is off the main thread.
        stopper.launch {
            startJob?.cancelAndJoin()
            CoreServiceManager.stopCoreLoop()
        }
        worker.cancel()
    }

    /**
     * Gets the service instance.
     * @return The service instance.
     */
    override fun getService(): Service {
        return this
    }

    /**
     * Starts the service.
     */
    override fun startService() {
        // do nothing
    }

    /**
     * Stops the service.
     */
    override fun stopService() {
        stopSelf()
    }

    /**
     * Protects the VPN socket.
     * @param socket The socket to protect.
     * @return True if the socket is protected, false otherwise.
     */
    override fun vpnProtect(socket: Int): Boolean {
        return true
    }

    /**
     * Binds the service.
     * @param intent The intent.
     * @return The binder.
     */
    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    /**
     * Attaches the base context to the service.
     * @param newBase The new base context.
     */
    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let(AppLocaleManager::localizedContext)
        super.attachBaseContext(context)
    }
}

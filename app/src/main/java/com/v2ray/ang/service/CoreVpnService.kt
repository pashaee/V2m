package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Network
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.contracts.Tun2SocksControl
import com.v2ray.ang.core.BootstrapDns
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.core.SessionTeardownGate
import com.v2ray.ang.core.VpnDnsPolicy
import com.v2ray.ang.core.VpnRoutePlan
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.root.RootLanSharing
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.SoftReference
import java.net.DatagramSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("VpnServicePolicy")
class CoreVpnService : VpnService(), ServiceControl {
    private companion object {
        /** A start that holds the lock longer than this is considered stuck and may be superseded. */
        const val START_LOCK_STALE_MS = 90_000L

        /**
         * Bound for the asynchronous root teardown (V2-HIGH-001). The LAN-sharing stop joins an in-flight setup
         * (up to 3 s) and then runs a root script (up to 30 s in RootShell), so the bound only has to be larger
         * than that sum; overrunning it is logged, never silently swallowed.
         */
        const val TEARDOWN_TIMEOUT_MS = 40_000L

        /**
         * Process-level scope for the teardown that must outlive the service (V2-HIGH-001 / G1).
         *
         * [worker] is a per-service scope and `onDestroy` cancels it **before** it calls `stopAllService`, so a
         * job launched on `worker` there would never start and the root rules would leak. This scope lives as long
         * as the process and is serial, so the teardown still runs after the setup it has to join. Its bound is
         * [TEARDOWN_TIMEOUT_MS], not the service lifetime, and nothing cancels it on destroy.
         */
        val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }

    @Volatile
    private var mInterface: ParcelFileDescriptor? = null

    @Volatile
    private var isRunning = false

    @Volatile
    private var tun2SocksService: Tun2SocksControl? = null

    /**
     * Dedicated, single-threaded scope for the whole tunnel bootstrap.
     *
     * Config synthesis (MMKV reads, DNS resolution) and [CoreServiceManager.startCoreLoop] are blocking,
     * so they must never run on the service main thread.
     */
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Coroutine-safe replacement for the previous `AtomicBoolean` start lock. */
    private val startLock = Mutex()

    /**
     * Owner token of the current [startLock] holder (BUG-014). `Mutex` is owner-based: the lock may only be
     * released with the same token it was taken with, so the stale-lock cleanup on the main thread needs the
     * holder's token and the worker's `finally` must skip the unlock once that cleanup already ran.
     */
    @Volatile
    private var startLockOwner: Any? = null

    /** Elapsed-realtime stamp of the current lock holder, used to recover from a stale lock. */
    @Volatile
    private var startLockAcquiredElapsed = 0L

    private val isStoppingLock = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service created")
        CoreServiceManager.serviceControl = this
        // DNS-003: a bootstrap query must not enter the tunnel it is helping to start. VpnService.protect has
        // official Socket/DatagramSocket overloads, so the socket itself is handed over (not a file descriptor).
        BootstrapDns.socketProtector = { socket ->
            when (socket) {
                is Socket -> runCatching { protect(socket) }
                // SNI-003: a failed protect must be visible to the caller. Only the decoy lookup turns it into
                // an aborted query; the bootstrap path keeps its best-effort contract (it wraps the call).
                is DatagramSocket -> check(protect(socket)) { "VPN protection unavailable" }
            }
        }
    }

    override fun onRevoke() {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: Permission revoked")
        stopAllService(isForced = true)
    }

    override fun onDestroy() {
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service destroyed")
        worker.cancel()
        if (isRunning || CoreServiceManager.isRunning() || mInterface != null || tun2SocksService != null) {
            stopAllService(isForced = false)
        } else {
            closeVpnInterfaceSafely()
            NotificationManager.cancelNotification()
        }
        if (CoreServiceManager.serviceControl === this) {
            CoreServiceManager.serviceControl = null
            BootstrapDns.socketProtector = null
        }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Only the foreground notification is posted here: it must happen within the FGS deadline.
        // The tunnel bootstrap itself is blocking and runs on [worker].
        NotificationManager.ensureForeground()
        val isSystemVpnStart = intent == null || intent.action == SERVICE_INTERFACE

        // Already running cleanly; keep sticky without rebuilding the active tunnel
        if (isRunning && CoreServiceManager.isRunning()) {
            LogUtil.i(AppConfig.TAG, "StartCore-VPN: Already running, ignoring duplicate start")
            return START_STICKY
        }

        val now = SystemClock.elapsedRealtime()
        if (isSystemVpnStart && startLockAcquiredElapsed > 0L &&
            now - startLockAcquiredElapsed > START_LOCK_STALE_MS
        ) {
            // The system restarted a VPN that never finished starting: drop the stale lock.
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Clearing stale start lock")
            startLockAcquiredElapsed = 0L
            val staleOwner = startLockOwner
            if (staleOwner != null && startLock.holdsLock(staleOwner)) startLock.unlock(staleOwner)
        }

        val lockOwner = Any()
        if (!startLock.tryLock(lockOwner)) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Start already in progress")
            return if (isRunning) START_STICKY else START_NOT_STICKY
        }
        startLockOwner = lockOwner
        startLockAcquiredElapsed = now

        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service command received, systemVpnStart=$isSystemVpnStart")
        // C-005: a session begins here, so any root teardown still queued for the previous session becomes stale.
        SessionTeardownGate.beginSession()
        worker.launch {
            try {
                LogUtil.i(AppConfig.TAG, "Start core on thread: ${Thread.currentThread().name}")
                if (!setupVpnService()) {
                    MessageHelper.sendMsg2UI(
                        this@CoreVpnService,
                        AppConfig.MSG_STATE_START_FAILURE,
                        "Failed to prepare the VPN interface"
                    )
                    stopSelf()
                } else if (!startCoreInternal()) {
                    stopAllService(isForced = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                LogUtil.e(
                    AppConfig.TAG,
                    "StartCore-VPN: Start failed on thread ${Thread.currentThread().name}",
                    e
                )
                stopAllService(isForced = false)
            } finally {
                startLockAcquiredElapsed = 0L
                // Only the holder may release: a stale-lock cleanup may already have released this token.
                if (startLock.holdsLock(lockOwner)) {
                    startLockOwner = null
                    startLock.unlock(lockOwner)
                }
            }
        }

        // The outcome is reported through MSG_STATE_START_SUCCESS / MSG_STATE_START_FAILURE.
        return START_STICKY
    }

    override fun getService(): Service = this

    override fun startService() {
        startCoreInternal()
    }

    private fun startCoreInternal(): Boolean {
        val vpnInterface = mInterface
        if (vpnInterface == null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Interface not initialized")
            stopAllService(isForced = true)
            return false
        }
        if (!CoreServiceManager.startCoreLoop(vpnInterface)) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to start core loop")
            stopAllService(isForced = true)
            return false
        }

        RootLanSharing.startClientSharing(this) { started ->
            if (!started) {
                // Distinct from "feature is off": the user asked for LAN sharing and it did not start.
                LogUtil.w(AppConfig.TAG, "StartCore-VPN: root LAN sharing requested but not active")
            }
        }
        return true
    }

    override fun stopService() {
        stopAllService(isForced = true)
    }

    override fun vpnProtect(socket: Int): Boolean {
        return protect(socket)
    }

    override fun setUnderlyingNetworks(networks: Array<Network>?): Boolean {
        return super<VpnService>.setUnderlyingNetworks(networks)
    }

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let(AppLocaleManager::localizedContext)
        super.attachBaseContext(context)
    }

    /**
     * Prepares the VPN and configures it if permission is granted.
     */
    private fun setupVpnService(): Boolean {
        val prepareIntent = prepare(this)
        if (prepareIntent != null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Permission not granted")
            return false
        }

        if (!configureVpnService()) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Configuration failed")
            return false
        }

        runTun2socks()
        return true
    }

    /**
     * Configures and establishes the VPN interface.
     */
    private fun configureVpnService(): Boolean {
        val builder = Builder()
        builder.setSession(getString(R.string.app_name))

        configureNetworkSettings(builder)
        configurePerAppProxy(builder)
        configurePlatformFeatures(builder)

        // Close any previous interface before establishing a new one
        closeVpnInterfaceSafely()

        return try {
            val established = builder.establish()
            if (established == null) {
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: builder.establish() returned null")
                stopAllService(isForced = false)
                false
            } else {
                mInterface = established
                isRunning = true
                true
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to establish VPN interface", e)
            stopAllService(isForced = false)
            false
        }
    }

    /**
     * Configures IP addresses, routing rules, and DNS servers on the VPN Builder.
     *
     * IPv6 is always routed into the tunnel: when the user disabled IPv6 the route only exists so the
     * core can drop the traffic (otherwise the family escapes through the underlying network).
     */
    private fun configureNetworkSettings(builder: Builder) {
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        val bypassLan = SettingsManager.routingRulesetsBypassLan()
        val ipv6Enabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED) == true

        builder.setMtu(SettingsManager.getVpnMtu())
        builder.addAddress(vpnConfig.ipv4Client, 30)

        if (ipv6Enabled) {
            builder.addAddress(vpnConfig.ipv6Client, 126)
        }

        VpnRoutePlan.routes(
            ipv6Enabled = ipv6Enabled,
            bypassLan = bypassLan,
            routedIpList = AppConfig.ROUTED_IP_LIST,
        ).forEach { route ->
            addRouteSafely(builder, route, vpnConfig.ipv6Client)
        }

        // The platform resolver is deliberately *not* the core's resolver: it only serves apps that ask the
        // system while the TUN is up. VpnDnsPolicy keeps the interface valid when the user's list has no IP,
        // and never invents a second default: the single placeholder is AppConfig.DNS_VPN.
        val dnsPlan = VpnDnsPolicy.plan(SettingsManager.getVpnDnsServers())
        dnsPlan.servers.forEach { builder.addDnsServer(it) }
        if (dnsPlan.rejected.isNotEmpty()) {
            LogUtil.w(
                AppConfig.TAG,
                "VPN DNS entry ${dnsPlan.rejected.joinToString(",")} is not an IP address and was ignored"
            )
        }
        if (dnsPlan.usedFallback) {
            LogUtil.w(
                AppConfig.TAG,
                "No usable VPN DNS configured; advertising ${dnsPlan.servers.first()} as a placeholder. " +
                        "If that resolver is blocked from inside the tunnel, DNS lookups will time out: " +
                        "set a reachable resolver in the VPN DNS row."
            )
        }
        if (dnsPlan.servers.isEmpty()) {
            LogUtil.e(AppConfig.TAG, "No usable VPN DNS server; the interface will have no resolver")
        }
    }

    /**
     * Adds one route, with the IPv6 fallback the platform sometimes needs: a few ROMs reject
     * `addRoute("::", 0)` when the interface has no IPv6 address, so the address is installed and the
     * route retried once (the core still drops the traffic when IPv6 is disabled).
     */
    private fun addRouteSafely(builder: Builder, route: VpnRoutePlan.Route, ipv6Client: String) {
        try {
            builder.addRoute(route.address, route.prefix)
        } catch (e: Exception) {
            if (!route.address.contains(':')) {
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: failed to add route $route", e)
                return
            }
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: IPv6 route rejected, adding the ULA address first", e)
            runCatching { builder.addAddress(ipv6Client, 126) }
                .onFailure { LogUtil.e(AppConfig.TAG, "StartCore-VPN: failed to add the IPv6 address", it) }
            runCatching { builder.addRoute(route.address, route.prefix) }
                .onFailure { LogUtil.e(AppConfig.TAG, "StartCore-VPN: failed to add route $route again", it) }
        }
    }

    /**
     * Configures platform-specific VPN features for Android Q+.
     */
    private fun configurePlatformFeatures(builder: Builder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            // ME-09: advertise the platform proxy only when the HTTP inbound will actually be listening.
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY) &&
                SettingsManager.isHttpInboundEnabled()
            ) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, SettingsManager.getHttpPort()))
            }
        }
    }

    /**
     * Configures per-app proxy rules while guaranteeing the VPN app itself never loops through TUN.
     */
    private fun configurePerAppProxy(builder: Builder) {
        val selfPackageName = BuildConfig.APPLICATION_ID

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY) == false) {
            addDisallowedAppSafely(builder, selfPackageName)
            return
        }

        val savedApps = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET)
        if (savedApps.isNullOrEmpty()) {
            addDisallowedAppSafely(builder, selfPackageName)
            return
        }

        val apps = savedApps.toMutableSet()
        val bypassApps = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS)
        if (bypassApps) {
            apps.add(selfPackageName)
        } else {
            apps.remove(selfPackageName)
        }

        var configuredCount = 0
        apps.forEach { packageName ->
            try {
                if (bypassApps) {
                    builder.addDisallowedApplication(packageName)
                } else {
                    builder.addAllowedApplication(packageName)
                }
                configuredCount++
            } catch (e: PackageManager.NameNotFoundException) {
                LogUtil.w(AppConfig.TAG, "StartCore-VPN: Package not found for per-app proxy: $packageName", e)
            }
        }

        // Prevent infinite VPN loop if all allowed packages were uninstalled
        if (!bypassApps && configuredCount == 0) {
            addDisallowedAppSafely(builder, selfPackageName)
        }
    }

    private fun addDisallowedAppSafely(builder: Builder, packageName: String) {
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: PackageManager.NameNotFoundException) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to disallow package: $packageName", e)
        }
    }

    /**
     * Starts tun2socks when HEV tunnel mode is enabled.
     */
    private fun runTun2socks() {
        stopTun2SocksSafely()
        if (!SettingsManager.isUsingHevTun()) {
            return
        }

        val vpnInterface = mInterface ?: return
        val service = TProxyService(
            context = applicationContext,
            vpnInterface = vpnInterface,
            isRunningProvider = { isRunning && mInterface != null },
            restartCallback = {
                if (isRunning && mInterface != null) {
                    runTun2socks()
                }
            }
        )
        tun2SocksService = service
        service.startTun2Socks()
    }

    private fun stopTun2SocksSafely() {
        val current = tun2SocksService
        tun2SocksService = null
        if (current != null) {
            try {
                current.stopTun2Socks()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-VPN: Failed to stop tun2socks", e)
            }
        }
    }

    private fun closeVpnInterfaceSafely() {
        val iface = mInterface
        mInterface = null
        if (iface != null) {
            try {
                iface.close()
                LogUtil.i(AppConfig.TAG, "StartCore-VPN: VPN interface closed")
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-VPN: Failed to close interface", e)
            }
        }
    }

    private fun stopAllService(isForced: Boolean = true) {
        if (!isStoppingLock.compareAndSet(false, true)) {
            return
        }
        try {
            isRunning = false

            stopTun2SocksSafely()

            try {
                // V2-HIGH-001 / G1: onRevoke and onDestroy run on the main thread, and this teardown joins an
                // in-flight setup (up to 3 s) before it runs a root script (up to 30 s). It is scheduled on the
                // process-level [teardownScope] instead of [worker], which `onDestroy` has already cancelled at
                // this point, so the stop neither blocks the main thread nor silently drops the root teardown.
                // C-005: the teardown belongs to the session it was queued for. A reconnect that started while it
                // was queued bumps the generation, and the stale teardown must not remove the new session's rules.
                val teardownToken = SessionTeardownGate.token()
                teardownScope.launch {
                    if (!SessionTeardownGate.isCurrent(teardownToken)) {
                        LogUtil.d(
                            AppConfig.TAG,
                            "StartCore-VPN: skipping a LAN sharing teardown of a previous session"
                        )
                        return@launch
                    }
                    val finished = withTimeoutOrNull(TEARDOWN_TIMEOUT_MS) {
                        RootLanSharing.stopClientSharingSuspend(this@CoreVpnService)
                        true
                    }
                    if (finished == null) {
                        LogUtil.w(
                            AppConfig.TAG,
                            "StartCore-VPN: LAN sharing teardown still running after ${TEARDOWN_TIMEOUT_MS}ms"
                        )
                    }
                }
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-VPN: Failed to stop LAN sharing", e)
            }

            val coreStopped = CoreServiceManager.stopCoreLoop()

            if (isForced) {
                // stopSelf() before closing the interface avoids port-in-use issues on quick restarts
                stopSelf()
            }

            if (coreStopped) {
                closeVpnInterfaceSafely()
            } else {
                // The core is still alive: closing the descriptor would leave it reading a dead interface.
                // Keeping it open surfaces the failure instead of blackholing traffic silently.
                LogUtil.e(
                    AppConfig.TAG,
                    "StartCore-VPN: stop did not finish; keeping the TUN interface open"
                )
            }
        } finally {
            isStoppingLock.set(false)
        }
    }
}
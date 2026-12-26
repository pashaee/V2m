package com.v2ray.ang.core

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.system.OsConstants
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.contracts.IDialerService
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.dto.ConfigResult
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BrowserDialerMode
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.DialerNativeService
import com.v2ray.ang.service.DialerWebviewService
import com.v2ray.ang.service.NetworkMonitor
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.ProcessFinder
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object CoreServiceManager {

    // LO-003: the timer key names live in ConnectionTimer; they are unchanged on disk.

    /**
     * At most one retry per unproven knob: `dns.queryStrategy`, the `-udp443` flow variant and the DECOY
     * phase's `Decoy222` dialMode. The budget is one attempt per knob plus the initial one.
     */
    private const val MAX_CAPABILITY_FALLBACK_ATTEMPTS = 4

    /** Bound for building a config during a handover reload (keeps the blackhole window short). */
    private const val RELOAD_BUILD_TIMEOUT_MS = 6_000L

    private val coreController: CoreController = CoreNativeManager.newCoreController(CoreCallback())
    private val mMsgReceive = ReceiveMessageHandler()
    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val coreLock = ReentrantLock()

    /** Explicit lifecycle + generation counter (see [LifecycleGate]). */
    private val lifecycle = LifecycleGate()

    /**
     * User-issued STOP/RESTART commands. The lifecycle generation also moves on the internal stop that a
     * restart performs itself, so it cannot tell a queued restart apart from a newer user request; this
     * counter only moves when the user asks for something.
     */
    private val userCommand = AtomicLong()

    private val isReceiverRegistered = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)

    @Volatile
    private var currentConfig: ProfileItem? = null

    @Volatile
    private var processFinder: XrayProcessFinder? = null

    @Volatile
    private var browserDialer: IDialerService? = null

    @Volatile
    private var networkMonitor: NetworkMonitor? = null

    @Volatile
    private var delayTestJob: Job? = null

    @Volatile
    private var isReloading = false

    /** Tun descriptor the core was started with, null in the proxy only and root run modes. */
    @Volatile
    private var currentVpnInterface: ParcelFileDescriptor? = null

    private val serviceHandle = ServiceHandle<ServiceControl>()

    /**
     * Strong reference to the shell that owns the core (see [ServiceHandle]).
     *
     * A `SoftReference` here could be cleared by the GC while the service was perfectly alive, turning a
     * running tunnel into "Service is null". Each `onDestroy` clears it when (and only when) it is the
     * current instance.
     */
    var serviceControl: ServiceControl?
        get() = serviceHandle.get()
        set(value) {
            serviceHandle.set(value)
            val service = value?.getService()
            CoreNativeManager.initCoreEnv(service)
            if (service != null && processFinder == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val finder = XrayProcessFinder(service.applicationContext)
                processFinder = finder
                coreController.registerProcessFinder(finder)
            }
        }

    /** Lifecycle state, exposed for diagnostics/tests. */
    internal fun lifecycleState(): CoreLifecycleState = lifecycle.state

    /**
     * Checks if the V2Ray service is running.
     */
    fun isRunning() = coreController.isRunning

    /** ME-15/C3: the current lifecycle generation (a tuning request must not outlive it). */
    internal fun currentLifecycleGeneration(): Long = lifecycle.currentGeneration()

    /** C3: true while the user is stopping the tunnel (the engine must never reload into a stop). */
    internal fun isStoppingNow(): Boolean = isStopping.get()

    /** C3: the engine's only apply path — reuses the existing prepare->swap reload. */
    internal fun reloadForTuning(): Boolean = reloadCore()

    /**
     * Phase 3: the user still wants the tunnel (a quiet-window recovery may run only then).
     *
     * `IDLE`/`STOPPED` mean nobody asked for a connection, `STOPPING` means the user is tearing it down, and
     * `STARTING`/`RELOADING` mean another transition already owns the lifecycle. `RUNNING` and `FAILED` both mean the
     * user's request is still outstanding.
     */
    internal fun isTunnelStillWanted(): Boolean =
        !isStopping.get() &&
                lifecycle.state != CoreLifecycleState.IDLE &&
                lifecycle.state != CoreLifecycleState.STOPPED &&
                lifecycle.state != CoreLifecycleState.STOPPING

    /**
     * Gets the name of the currently running server.
     */
    fun getRunningServerName() = currentConfig?.remarks.orEmpty()

    /**
     * Starts the V2Ray core service.
     */
    fun startCoreLoop(vpnInterface: ParcelFileDescriptor?): Boolean {
        val service = getService()
        if (service == null) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Service is null")
            return false
        }

        if (!lifecycle.beginStart()) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-Manager: start ignored in state ${lifecycle.state} (running=${isRunning()})"
            )
            return false
        }

        return coreLock.withLock {
            if (isRunning()) {
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Core already running")
                lifecycle.markRunning()
                return@withLock false
            }

            isStopping.set(false)
            try {
                doStartCoreLoop(service, vpnInterface)
                lifecycle.markRunning()
                true
            } catch (e: Exception) {
                val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
                LogUtil.e(AppConfig.TAG, "StartCore-Manager: $message", e)
                lifecycle.markFailed()
                cleanupFailedStart(service)
                AdaptiveTuningEngine.onStartFailure()
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
                false
            }
        }
    }

    @Throws(Exception::class)
    private fun doStartCoreLoop(service: Service, vpnInterface: ParcelFileDescriptor?) {
        currentVpnInterface = vpnInterface
        launchCore(service, vpnInterface, isReload = false)
        registerReceiverSafely(service)
        startNetworkMonitor(service)
        AdaptiveTuningEngine.onCoreStarted(service)
    }

    @Throws(Exception::class)
    private fun launchCore(
        service: Service,
        vpnInterface: ParcelFileDescriptor?,
        isReload: Boolean = false,
        prebuilt: ConfigResult? = null,
    ) {
        val guid = MmkvManager.getSelectServer() ?: error("No server selected")
        val config = MmkvManager.decodeServerConfig(guid) ?: error("Failed to decode server config")

        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Starting core loop for ${config.remarks}")

        currentConfig = config
        val rawFd = try {
            vpnInterface?.fd ?: 0
        } catch (_: Exception) {
            0
        }
        val tunFd = if (SettingsManager.isUsingHevTun() || rawFd <= 0) 0 else rawFd

        val dialerMode = BrowserDialerMode.from(config.browserDialerMode)
        val dialerAddr = if (dialerMode != null) {
            "127.0.0.1:${Utils.findRandomFreePort()}"
        } else {
            ""
        }

        NotificationManager.showNotification(currentConfig)
        if (dialerAddr.isNotNullEmpty()) {
            CoreNativeManager.reconcileBrowserDialer(dialerAddr)
        } else {
            CoreNativeManager.reconcileBrowserDialer("")
        }

        // The Aether core must be serving its loopback listener before Xray is handed a config that
        // dials it, otherwise Xray starts against a closed port and the profile looks broken.
        ensureAetherCore(service, guid)

        if (prebuilt != null) {
            // Handover reload: the config was built before the swap (see reloadCore) so the blackhole
            // window is just stop + start.
            startLoopWithCapabilityFallback(service, guid, tunFd, attempt = 0, initial = prebuilt)
        } else {
            startLoopWithCapabilityFallback(service, guid, tunFd, attempt = 0)
        }

        stopBrowserDialerSafely()
        when (dialerMode) {
            BrowserDialerMode.OKHTTP -> {
                val dialer = DialerNativeService()
                if (!dialer.start(service, dialerAddr)) {
                    error("Browser dialer (OkHttp) could not start")
                }
                browserDialer = dialer
            }

            BrowserDialerMode.WEBVIEW -> {
                val dialer = DialerWebviewService()
                if (!dialer.start(service, dialerAddr)) {
                    error("Browser dialer (WebView) could not start")
                }
                browserDialer = dialer
            }

            else -> Unit
        }

        if (!isReload) {
            saveConnectionTimerState(service)
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")
        }
        NotificationManager.startSpeedNotification()
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core started successfully")
    }

    /**
     * Starts the Aether core this run needs, if any, and stops a stale one when it needs none.
     *
     * Aether is a separate process that serves the tunnel on a loopback SOCKS5 port; the Xray config
     * reaches it as an ordinary `socks` outbound. It is therefore started here — the one place that
     * already owns "bring the core up" — so that the start, the network-handover reload and the stop
     * keep a single order: tunnel first, Xray second.
     *
     * A profile that cannot run, or two profiles that need different cores, abort the start with a
     * readable reason instead of leaving Xray dialling a port nothing listens on.
     */
    private fun ensureAetherCore(service: Service, guid: String) {
        when (val resolution = AetherDependency.resolveFor(guid)) {
            is AetherDependency.Resolution.None -> AetherCoreManager.stop()

            is AetherDependency.Resolution.Unusable ->
                error("Aether profile cannot run: ${resolution.message}")

            is AetherDependency.Resolution.Conflicting ->
                error(resolution.message)

            is AetherDependency.Resolution.Single -> {
                if (!AetherCoreManager.ensureStarted(service, resolution.core)) {
                    error("Aether core did not start; see the log for the reason")
                }
            }
        }
    }

    /**
     * Starts the core and, if it refuses to start because of an unproven config knob, retries once without it.
     *
     * Only two knobs are unproven for this core build (see `CORE_CAPABILITY_AUDIT.md`): `dns.queryStrategy`
     * values and the `-udp443` flow variant. The DECOY phase adds the `Decoy222` dialMode as a third one.
     * Each is tried optimistically once, then gated by the verdict that is cached in [CoreConfigCapabilities],
     * so a profile can never stay unbootable because of them.
     *
     * DECOY-PTR: before the decoy dialMode is dropped, the pointer cache is invalidated and resolved **once**
     * again (the owner may have just changed the CNAME target). The refresh is one-shot
     * ([decoyRefreshed]) and does not add an attempt; the bounded capability budget below is unchanged.
     */
    private fun startLoopWithCapabilityFallback(
        service: Service,
        guid: String,
        tunFd: Int,
        attempt: Int,
        initial: ConfigResult? = null,
        decoyRefreshed: Boolean = false,
    ) {
        val result = initial ?: CoreConfigManager.getV2rayConfig(service, guid)
        if (BuildConfig.DEBUG) {
            LogUtil.d(AppConfig.TAG, result.content)
        }
        if (!result.status) {
            error(result.errorMessage.ifBlank { "Failed to get V2Ray config" })
        }

        coreController.startLoop(result.content, tunFd)
        if (isRunning()) {
            // The config that just started proves every optimistically emitted knob it contains.
            if (result.content.contains("\"queryStrategy\"")) {
                CoreConfigCapabilities.markDnsQueryStrategy(true)
            }
            if (result.content.contains("xtls-rprx-vision-udp443")) {
                CoreConfigCapabilities.markVlessUdp443(true)
            }
            return
        }

        if (attempt >= MAX_CAPABILITY_FALLBACK_ATTEMPTS) {
            error("Core failed to start")
        }

        if (result.content.contains("\"queryStrategy\"") &&
            CoreConfigCapabilities.isDnsQueryStrategySupported() != false
        ) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-Manager: core rejected the config, retrying without dns.queryStrategy"
            )
            CoreConfigCapabilities.markDnsQueryStrategy(false)
            startLoopWithCapabilityFallback(
                service, guid, tunFd, attempt + 1, decoyRefreshed = decoyRefreshed
            )
            return
        }

        if (result.content.contains("xtls-rprx-vision-udp443") &&
            CoreConfigCapabilities.isVlessUdp443Supported() != false
        ) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-Manager: core rejected the config, retrying with plain xtls-rprx-vision"
            )
            CoreConfigCapabilities.markVlessUdp443(false)
            startLoopWithCapabilityFallback(
                service, guid, tunFd, attempt + 1, decoyRefreshed = decoyRefreshed
            )
            return
        }

        // DECOY phase: the dialMode itself is the acceptance check. A core that refuses `Decoy222.*` (or this
        // dialect variant) can never be handed it again — the verdict is version-keyed, so a later `.aar`
        // swap re-probes instead of inheriting this answer.
        if (result.content.contains("Decoy222.") &&
            CoreConfigCapabilities.isDecoy222Supported() != false
        ) {
            // DECOY-PTR safety net: the cached CNAME answer may be stale/broken (the owner may have just
            // changed the record), so forget it and resolve once more before giving the decoy up. One shot,
            // no loop; the refreshed answer is what the next build after a re-probe would use.
            if (!decoyRefreshed) {
                val networkKey = NetworkEnvironment.currentKey(service)
                DecoySniResolver.refresh(networkKey)
                LogUtil.w(
                    AppConfig.TAG,
                    "StartCore-Manager: decoy start failed; refreshed the pointer cache once " +
                            "(${NetworkIdentity.redact(networkKey)})"
                )
            }
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-Manager: core rejected the config, retrying without the Decoy222 dialMode"
            )
            CoreConfigCapabilities.markDecoy222(false)
            startLoopWithCapabilityFallback(
                service, guid, tunFd, attempt + 1, decoyRefreshed = true
            )
            return
        }

        error("Core failed to start")
    }

    /**
     * Stops the V2Ray core service.
     *
     * The stop is *verified*: the native loop is asked to stop, then `isRunning()` is polled within a bounded
     * budget. A fixed 400 ms wait (the previous behaviour) could tear the interface down while the core was
     * still alive, which then made the next start fail with "core already running".
     *
     * @return true when the core is confirmed stopped
     */
    fun stopCoreLoop(): Boolean {
        isStopping.set(true)
        lifecycle.beginStop()
        val service = getService()

        delayTestJob?.cancel()
        delayTestJob = null

        try {
            networkMonitor?.unregister()
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to unregister network monitor", e)
        }
        networkMonitor = null
        currentVpnInterface = null
        currentConfig = null

        clearConnectionTimerState()

        var coreStopped = true
        if (isRunning()) {
            managerScope.launch {
                try {
                    coreLock.withLock {
                        if (isRunning()) {
                            coreController.stopLoop()
                        }
                    }
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to stop V2Ray loop", e)
                }
            }
            coreStopped = StopVerification.awaitStopped({ isRunning() })
            if (!coreStopped) {
                LogUtil.e(
                    AppConfig.TAG,
                    "StartCore-Manager: core still running after the stop budget; keeping the interface open " +
                            "so the tunnel cannot blackhole silently"
                )
            }
        }

        if (coreStopped) {
            CoreNativeManager.reconcileBrowserDialer("")
            stopBrowserDialerSafely()

            // The Aether core outlives nothing: it is stopped with the Xray loop it feeds (and its PID file
            // is removed there, see CR-06).
            AetherCoreManager.stop()
            lifecycle.markStopped()
        } else {
            lifecycle.markFailed()
        }

        if (service != null) {
            if (coreStopped) {
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
            }
            unregisterReceiverSafely(service)
        } else {
            isReceiverRegistered.set(false)
        }

        NotificationManager.cancelNotification()
        AdaptiveTuningEngine.stop()
        return coreStopped
    }

    private fun cleanupFailedStart(service: Service) {
        AdaptiveTuningEngine.stop()
        delayTestJob?.cancel()
        delayTestJob = null

        try {
            networkMonitor?.unregister()
        } catch (_: Exception) {
        }
        networkMonitor = null
        currentVpnInterface = null
        currentConfig = null

        clearConnectionTimerState()
        CoreNativeManager.reconcileBrowserDialer("")
        stopBrowserDialerSafely()
        AetherCoreManager.stop()
        unregisterReceiverSafely(service)
        NotificationManager.cancelNotification()
    }

    private fun registerReceiverSafely(service: Service) {
        if (!isReceiverRegistered.compareAndSet(false, true)) return
        try {
            val filter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            Utils.registerInternalReceiver(service, mMsgReceive, filter)
        } catch (e: Exception) {
            isReceiverRegistered.set(false)
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to register receiver", e)
        }
    }

    private fun unregisterReceiverSafely(service: Service) {
        if (!isReceiverRegistered.compareAndSet(true, false)) return
        try {
            service.unregisterReceiver(mMsgReceive)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to unregister receiver", e)
        }
    }

    private fun stopBrowserDialerSafely() {
        val dialer = browserDialer
        browserDialer = null
        if (dialer != null) {
            try {
                dialer.stop()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to stop browser dialer", e)
            }
        }
    }

    private fun saveConnectionTimerState(context: Context) {
        try {
            ConnectionTimerStore.save(context)
            // ME-007: the UI process reads this claim plus daemon-process liveness; it never touches
            // this object (which would load the native core in the UI process).
            DaemonStatus.markRunning(true)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to save timer state", e)
        }
    }

    private fun clearConnectionTimerState() {
        try {
            ConnectionTimerStore.clear()
            DaemonStatus.markRunning(false)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to clear timer state", e)
        }
    }

    /**
     * Subscribes to upstream network changes for whichever run mode is active.
     */
    private fun startNetworkMonitor(service: Service) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (networkMonitor != null) return

        val connectivity = service.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        networkMonitor = NetworkMonitor(
            connectivity = connectivity,
            onUnderlyingNetworksChanged = { networks -> serviceControl?.setUnderlyingNetworks(networks) },
            onHandover = { reloadCore() },
            onNetworkChanged = { AdaptiveTuningEngine.onNetworkChanged(service) },
            isStillWanted = { isTunnelStillWanted() },
            lifecycleGeneration = { currentLifecycleGeneration() },
        ).also { it.register() }
    }

    /**
     * Restarts the core in place after the upstream network changed.
     *
     * Prepare → swap: the config is built **outside** `coreLock` under a watchdog, so a blocked resolver
     * cannot hold the tunnel down; only the short stop+start runs under the lock. A newer handover (or a
     * user stop) bumps the generation, which supersedes the build instead of swapping a stale config.
     */
    private fun reloadCore(): Boolean {
        if (isReloading || isStopping.get()) return false
        val service = getService() ?: return false

        val reloadGeneration = lifecycle.beginReload() ?: run {
            LogUtil.d(
                AppConfig.TAG,
                "StartCore-Manager: reload skipped in state ${lifecycle.state} (running=${isRunning()})"
            )
            return false
        }

        val guid = MmkvManager.getSelectServer() ?: return lifecycle.completeReload(reloadGeneration, isRunning())

        // 1) Build outside the lock, bounded: this is the part that used to hold the tunnel hostage while a
        //    blocked resolver was timing out.
        val prebuilt = buildConfigWithWatchdog(service, guid)
        if (isStopping.get() || !lifecycle.isCurrent(reloadGeneration)) {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: reload superseded by a newer request; keeping the core")
            lifecycle.completeReload(reloadGeneration, isRunning())
            return false
        }
        if (prebuilt == null) {
            // The old core keeps running untouched: a failed build must not create a blackhole. Reporting a
            // start failure here would show the UI a dead tunnel while it is still up, so the state is
            // completed as-is and only a running tunnel is announced again.
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: reload build failed/timed out; keeping the running core")
            val stillRunning = isRunning()
            lifecycle.completeReload(reloadGeneration, stillRunning)
            if (stillRunning) {
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, lifecycleState().name)
            }
            return false
        }

        // 2) Swap: short lock, verified stop, start with the prebuilt config.
        val reloaded = coreLock.withLock {
            if (isStopping.get() || !isRunning()) return@withLock false

            isReloading = true
            try {
                val vpnInterface = currentVpnInterface
                LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload start...")

                coreController.stopLoop()
                if (!StopVerification.awaitStopped({ isRunning() })) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Manager: reload stop not confirmed; aborting the swap")
                    return@withLock false
                }
                if (isStopping.get()) return@withLock false

                launchCore(service, vpnInterface, isReload = true, prebuilt = prebuilt)

                LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload finished")
                true
            } catch (e: Exception) {
                val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
                LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to reload core: $message", e)
                clearConnectionTimerState()
                stopBrowserDialerSafely()
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
                NotificationManager.cancelNotification()
                managerScope.launch(Dispatchers.Main) {
                    serviceControl?.stopService()
                }
                false
            } finally {
                isReloading = false
            }
        }

        lifecycle.completeReload(reloadGeneration, reloaded)
        return reloaded
    }

    /**
     * Builds the runtime config with a hard time bound.
     *
     * The build itself is blocking (MMKV reads, DNS) and cannot be cancelled mid-call, so it runs on its own
     * IO coroutine and only the *wait* is bounded: on timeout the caller keeps the running core while the
     * abandoned build finishes in the background and its result is dropped.
     *
     * @return the built config, or null on failure/timeout (the caller keeps the running core)
     */
    private fun buildConfigWithWatchdog(service: Service, guid: String): ConfigResult? {
        val build = managerScope.async(Dispatchers.IO) { CoreConfigManager.getV2rayConfig(service, guid) }
        return try {
            runBlocking { withTimeoutOrNull(RELOAD_BUILD_TIMEOUT_MS) { build.await() } }
                ?.takeIf { it.status }
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: config build failed", e)
            null
        }
    }

    /**
     * Queries and resets all outbound traffic counters in one core call.
     * Go side format: tag,direction,value;tag,direction,value;
     */
    fun queryAllOutboundTrafficStats(): List<OutboundTrafficStat> {
        if (!isRunning() || isStopping.get()) return emptyList()

        val payload = try {
            coreController.queryAllOutboundTrafficStats()
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to query outbound traffic stats", e)
            return emptyList()
        }

        if (payload.isNullOrBlank()) return emptyList()

        val result = ArrayList<OutboundTrafficStat>()
        payload.split(';').forEach { entry ->
            if (entry.isBlank()) return@forEach

            val parts = entry.split(',', limit = 3)
            if (parts.size != 3) return@forEach

            val value = parts[2].toLongOrNull() ?: return@forEach
            result.add(
                OutboundTrafficStat(
                    tag = parts[0],
                    direction = parts[1],
                    value = value,
                )
            )
        }
        return result
    }

    /**
     * Measures the connection delay for the current V2Ray configuration.
     */
    private fun measureV2rayDelay() {
        if (!isRunning() || isStopping.get()) {
            return
        }

        delayTestJob?.cancel()
        delayTestJob = managerScope.launch {
            val service = getService() ?: return@launch
            var time = -1L
            var errorStr = ""

            try {
                time = coreController.measureDelay(SettingsManager.getDelayTestUrl())
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to measure delay", e)
                errorStr = e.message?.substringAfter("\":").orEmpty()
            }
            if (time == -1L && isRunning() && !isStopping.get()) {
                try {
                    time = coreController.measureDelay(SettingsManager.getDelayTestUrl(true))
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to measure delay", e)
                    errorStr = e.message?.substringAfter("\":").orEmpty()
                }
            }

            if (!isRunning() || isStopping.get()) return@launch

            val result = ConnectionTestResult(
                delayMillis = time,
                errorMessage = errorStr,
            )
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT, result)

            if (time >= 0 && isRunning() && !isStopping.get()) {
                SpeedtestManager.getRemoteIPInfo()?.let { ip ->
                    if (!isRunning() || isStopping.get()) return@let
                    MessageHelper.sendMsg2UI(
                        service,
                        AppConfig.MSG_MEASURE_DELAY_RESULT,
                        result.copy(
                            country = ip.country,
                            ipAddress = ip.ipAddress,
                        ),
                    )
                }
            }
        }
    }

    private fun getService(): Service? {
        return serviceControl?.getService()
    }

    private class CoreCallback : CoreCallbackHandler {
        override fun startup(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback startup")
            return 0
        }

        override fun shutdown(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback shutdown")
            return 0
        }

        override fun onEmitStatus(l: Long, s: String?): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback onEmitStatus $s")
            return 0
        }
    }

    private class XrayProcessFinder(context: Context) : ProcessFinder {
        private val cm: ConnectivityManager? =
            context.applicationContext.getSystemService(ConnectivityManager::class.java)

        override fun findProcessByConnection(
            network: String,
            srcIP: String,
            srcPort: Long,
            destIP: String,
            destPort: Long
        ): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1L
            val connectivityManager = cm ?: return -1L
            val proto = when (network) {
                "tcp" -> OsConstants.IPPROTO_TCP
                "udp" -> OsConstants.IPPROTO_UDP
                else -> return -1L
            }

            if (destIP.isBlank() || destPort <= 0L || srcPort !in 0L..65535L || destPort !in 1L..65535L) {
                return -1L
            }

            return try {
                val uid = connectivityManager.getConnectionOwnerUid(
                    proto,
                    InetSocketAddress(srcIP, srcPort.toInt()),
                    InetSocketAddress(destIP, destPort.toInt())
                ).toLong()
                if (BuildConfig.DEBUG) {
                    LogUtil.d(AppConfig.TAG, "ProcessFinder: $network $srcIP:$srcPort -> $destIP:$destPort, uid=$uid")
                }
                uid
            } catch (_: Exception) {
                -1L
            }
        }
    }

    private class ReceiveMessageHandler : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val control = serviceControl ?: return
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_REGISTER_CLIENT -> {
                    if (isRunning()) {
                        MessageHelper.sendMsg2UI(control.getService(), AppConfig.MSG_STATE_RUNNING, lifecycleState().name)
                    } else {
                        MessageHelper.sendMsg2UI(control.getService(), AppConfig.MSG_STATE_NOT_RUNNING, lifecycleState().name)
                    }
                }

                AppConfig.MSG_UNREGISTER_CLIENT,
                AppConfig.MSG_STATE_START -> Unit

                AppConfig.MSG_STATE_STOP -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Stop service")
                    // A newer user command cancels a queued restart.
                    userCommand.incrementAndGet()
                    // Bumps the generation: a queued restart sees this and does not start the tunnel again.
                    lifecycle.beginStop()
                    control.stopService()
                }

                AppConfig.MSG_STATE_RESTART -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Restart service")
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK

                    // Capture the user command token *before* stopping: if the user presses stop (or another
                    // restart arrives) while we wait, the queued start is cancelled instead of overriding the
                    // user. The stop this restart performs itself must not cancel its own start, which is why
                    // the token is [userCommand] and not the lifecycle generation.
                    val restartToken = userCommand.incrementAndGet()
                    lifecycle.beginStop()
                    val appContext = control.getService().applicationContext
                    val pendingResult = goAsync()
                    managerScope.launch(Dispatchers.Default) {
                        try {
                            control.stopService()
                            delay(500L)
                            if (restartToken != userCommand.get()) {
                                LogUtil.i(
                                    AppConfig.TAG,
                                    "StartCore-Manager: restart cancelled by a newer request"
                                )
                                return@launch
                            }
                            LauncherManager.startService(appContext)
                        } finally {
                            pendingResult.finish()
                        }
                    }
                }

                AppConfig.MSG_MEASURE_DELAY -> {
                    measureV2rayDelay()
                }
            }

            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen off")
                    NotificationManager.stopSpeedNotification()
                }

                Intent.ACTION_SCREEN_ON -> {
                    if (isRunning() && !isStopping.get()) {
                        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen on")
                        NotificationManager.startSpeedNotification()
                    }
                }
            }
        }
    }
}

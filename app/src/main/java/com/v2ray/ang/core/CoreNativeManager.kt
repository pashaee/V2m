package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import go.Seq
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.concurrent.atomic.AtomicBoolean

/**
 * V2Ray Native Library Manager
 *
 * Thread-safe singleton wrapper for Libv2ray native methods.
 * Provides initialization protection and unified API for V2Ray core operations.
 */
object CoreNativeManager {
    private val initialized = AtomicBoolean(false)

    /**
     * Initialize V2Ray core environment.
     * This method is thread-safe and ensures initialization happens only once.
     * Subsequent calls will be ignored silently.
     *
     */
    fun initCoreEnv(context: Context?) {
        if (initialized.compareAndSet(false, true)) {
            try {
                Seq.setContext(context?.applicationContext)
                val assetPath = Utils.userAssetPath(context)
                val deviceId = Utils.getDeviceIdForXUDPBaseKey()
                Libv2ray.initCoreEnv(assetPath, deviceId)
                LogUtil.i(AppConfig.TAG, "V2Ray core environment initialized successfully")
                // Cache the version for the UI process: About/CheckUpdate must not load libgojni themselves.
                val liveVersion = cacheCoreVersion()
                // DECOY phase: decide the build-keyed `decoy222` capability once per core build (a plain
                // file scan of the installed library, no core start) so config generation knows whether it
                // may emit `sockopt.dialMode = "Decoy222.auto.…"`.
                Decoy222CapabilityProbe.ensureVerdict(context, liveVersion)
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to initialize V2Ray core environment", e)
                initialized.set(false)
                throw e
            }
        } else {
            LogUtil.d(AppConfig.TAG, "V2Ray core environment already initialized, skipping")
        }
    }

    /**
     * Stores the core version in MMKV so screens can display it without touching the native library.
     *
     * @return the version the running library reported, or [CapabilityKeyCodec.UNKNOWN_VERSION] when it could not
     *         be read — a failing probe must never escape into [initCoreEnv] and undo the initialisation.
     */
    private fun cacheCoreVersion(): String {
        val version = try {
            getLibVersion()
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Failed to cache core version", e)
            return CapabilityKeyCodec.UNKNOWN_VERSION
        }
        if (CapabilityKeyCodec.sanitizeVersion(version) != CapabilityKeyCodec.UNKNOWN_VERSION) {
            runCatching { MmkvManager.encodeSettings(AppConfig.PREF_CORE_VERSION, version) }
                .onFailure { LogUtil.w(AppConfig.TAG, "Failed to cache core version", it) }
        }
        return version
    }

    fun reconcileBrowserDialer(dialerAddr: String) {
        try {
            Libv2ray.reconcileBrowserDialer(dialerAddr)
            LogUtil.i(AppConfig.TAG, "Browser dialer reconciled successfully with address: $dialerAddr")
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to reconcile browser dialer with address: $dialerAddr", e)
        }
    }


    /**
     * Version string of the bundled core, read from the value cached by [initCoreEnv].
     *
     * The UI process must not load the Go runtime just to display a version string.
     */
    fun cachedVersion(): String =
        MmkvManager.decodeSettingsString(AppConfig.PREF_CORE_VERSION)?.takeIf { it.isNotBlank() }
            ?: "Unknown"

    /**
     * Get V2Ray core version.
     *
     * @return Version string of the V2Ray core
     */
    fun getLibVersion(): String {
        return try {
            Libv2ray.checkVersionX()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to check V2Ray version", e)
            "Unknown"
        }
    }

    /**
     * Measure outbound connection delay.
     *
     * @param config The configuration JSON string
     * @param testUrl The URL to test against
     * @return Delay in milliseconds, or -1 if test failed
     */
    fun measureOutboundDelay(config: String, testUrl: String): Long {
        return try {
            Libv2ray.measureOutboundDelay(config, testUrl)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to measure outbound delay", e)
            -1L
        }
    }

    /**
     * Create a new core controller instance.
     *
     * @param handler The callback handler for core events
     * @return A new CoreController instance
     */
    fun newCoreController(handler: CoreCallbackHandler): CoreController {
        return try {
            Libv2ray.newCoreController(handler)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to create core controller", e)
            throw e
        }
    }
}
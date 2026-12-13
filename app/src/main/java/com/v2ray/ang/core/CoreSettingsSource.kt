package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager

/**
 * Read-only view of the settings that [CoreOutboundBuilder] needs.
 *
 * Production reads go to MMKV through [MmkvCoreSettingsSource]; JVM tests inject a fake, which keeps the
 * builder testable without the MMKV native library (that library cannot be initialised on a plain JVM).
 */
internal interface CoreSettingsSource {
    fun bool(key: String, default: Boolean = false): Boolean
    fun string(key: String, default: String? = null): String?
    fun int(key: String, default: Int, min: Int, max: Int, label: String): Int
}

internal object MmkvCoreSettingsSource : CoreSettingsSource {
    override fun bool(key: String, default: Boolean): Boolean =
        MmkvManager.decodeSettingsBool(key, default)

    override fun string(key: String, default: String?): String? =
        MmkvManager.decodeSettingsString(key, default)

    override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int {
        // C3: a per-network learned keep-alive wins over the stored preference (still bounded the same way).
        val tuned = when (key) {
            AppConfig.PREF_TCP_KEEPALIVE_IDLE -> TuningOverlay.int(TuningPolicy.Param.KEEPALIVE_IDLE)
            AppConfig.PREF_TCP_KEEPALIVE_INTERVAL -> TuningOverlay.int(TuningPolicy.Param.KEEPALIVE_INTERVAL)
            else -> null
        }
        if (tuned != null) return tuned.coerceIn(min, max)
        return SettingsManager.getIntSetting(key, default, min, max, label)
    }
}

/**
 * C3 wiring: the learned values the config builder must overlay for the current build.
 *
 * Only values the engine actually accepted (or the single value under observation) appear here; with no learned
 * values the user's settings are used exactly as before.
 */
internal object TuningOverlay {
    @Volatile
    var values: Map<TuningPolicy.Param, String> = emptyMap()

    fun int(param: TuningPolicy.Param): Int? = values[param]?.toIntOrNull()
}

/**
 * Holds the active settings source for outbound generation.
 */
internal object CoreSettings {

    @Volatile
    var source: CoreSettingsSource = MmkvCoreSettingsSource

    /** Restores the MMKV-backed source (used by tests to avoid leaking a fake into other cases). */
    fun reset() {
        source = MmkvCoreSettingsSource
    }
}

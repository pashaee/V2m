package com.v2ray.ang.core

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
        // ME-012: learned values reach the builder through the immutable BuildTuning snapshot; this
        // source only reads the user's stored setting.
        return SettingsManager.getIntSetting(key, default, min, max, label)
    }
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

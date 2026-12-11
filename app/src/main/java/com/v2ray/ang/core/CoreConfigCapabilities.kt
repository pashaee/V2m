package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil

/**
 * Remembers which *unproven* config knobs the bundled core actually accepts.
 *
 * The capability audit (`CORE_CAPABILITY_AUDIT.md`) proves most keys by their presence in `libgojni.so`, but two
 * values cannot be proven statically (`dns.queryStrategy` = "UseIPv4"/"UseIP" and the `-udp443` flow variant).
 * They are emitted optimistically once; if the core refuses to start with them, the capability is marked
 * unsupported and the config is rebuilt without them, so a profile never stays in a state where it cannot connect.
 *
 * State is stored in MMKV, therefore shared by the UI process, the daemon and the `:bg` worker, and it survives
 * restarts.
 */
internal object CoreConfigCapabilities {

    private const val KEY_DNS_QUERY_STRATEGY = "core-cap-dns-query-strategy"
    private const val KEY_VLESS_UDP443 = "core-cap-vless-udp443"

    private const val SUPPORTED = "supported"
    private const val UNSUPPORTED = "unsupported"

    /** `null` means "never tried". */
    fun isDnsQueryStrategySupported(): Boolean? = read(KEY_DNS_QUERY_STRATEGY)

    fun markDnsQueryStrategy(supported: Boolean) = write(KEY_DNS_QUERY_STRATEGY, supported)

    /** `null` means "never tried". */
    fun isVlessUdp443Supported(): Boolean? = read(KEY_VLESS_UDP443)

    fun markVlessUdp443(supported: Boolean) = write(KEY_VLESS_UDP443, supported)

    private fun read(key: String): Boolean? = try {
        when (MmkvManager.decodeSettingsString(key)) {
            SUPPORTED -> true
            UNSUPPORTED -> false
            else -> null
        }
    } catch (e: Exception) {
        // Never let capability bookkeeping break config generation.
        null
    }

    private fun write(key: String, supported: Boolean) {
        try {
            MmkvManager.encodeSettings(key, if (supported) SUPPORTED else UNSUPPORTED)
            LogUtil.i(AppConfig.TAG, "CoreConfigCapabilities: $key = $supported")
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "CoreConfigCapabilities: failed to persist $key", e)
        }
    }
}

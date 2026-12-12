package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.enums.EConfigType

/**
 * Decides whether a profile must go through the fork's hand-written VLESS+TLS builder.
 *
 * That builder is a parallel config generator: it hardcodes DNS and routing, ignores the user's
 * rulesets/mux/fragment/fingerprint and emits `dns.queryStrategy` without asking
 * [CoreConfigCapabilities], so the capability fallback can never remove it. The unified builder handles
 * the same shape correctly, so the legacy path is now off by default and kept only as a one-release
 * kill switch (`PREF_LEGACY_CUSTOM_VLESS`, inverted: it used to default to on).
 */
internal object LegacyVlessPolicy {

    /** Networks the legacy hand-written builder knows how to emit. */
    val NETWORKS = setOf("ws", "xhttp", "httpupgrade")

    /**
     * @param legacyEnabled value of [AppConfig.PREF_LEGACY_CUSTOM_VLESS] (default false after the fix)
     */
    fun shouldUseLegacy(
        configType: EConfigType?,
        security: String?,
        network: String?,
        legacyEnabled: Boolean,
    ): Boolean {
        if (!legacyEnabled) return false
        if (configType != EConfigType.VLESS) return false
        if (!security.equals(AppConfig.TLS, ignoreCase = true)) return false
        val normalized = network?.trim()?.lowercase() ?: return false
        return normalized in NETWORKS
    }
}

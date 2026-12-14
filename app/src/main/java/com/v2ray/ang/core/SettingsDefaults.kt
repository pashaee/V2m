package com.v2ray.ang.core

/**
 * ME-002: one source of truth for the four settings whose UI default disagreed with the value the
 * runtime actually used on a fresh install.
 *
 * The values below are **the current runtime behaviour**, kept unchanged on purpose: switching a
 * default silently would change routing/DNS/UDP behaviour for every user who never touched the
 * setting. The UI now reads the same constants, so what the row shows is what the core does.
 *
 * Explicit user values always win, including `"0"` and `false`. The helpers take the *stored* value
 * (nullable) and only substitute the default when the key is genuinely absent.
 */
internal object SettingsDefaults {

    /** `0` = do not resolve, `1` = resolve to hosts, `2` = resolve and replace the domain. */
    const val OUTBOUND_DOMAIN_RESOLVE_METHOD = "1"

    /** `0` = follow config, `1` = bypass LAN, `2` = do not bypass LAN. */
    const val VPN_BYPASS_LAN = "1"

    /** UDP over the local SOCKS inbound. */
    const val SOCKS_ENABLE_UDP = true

    /** XUDP policy for UDP:443 (`skip`, `reject` or `allow`). */
    const val MUX_XUDP_QUIC = "skip"

    /**
     * The value the QUIC/UDP-443 row shows when the user never chose one.
     *
     * `auto` is not a fourth behaviour: it is exactly "no stored choice", so [QuicRoutingPolicy] falls back to its
     * Cloudflare default (block on a CDN transport, proxy everywhere else). The key is deliberately **not seeded**
     * (`SettingsManager.ensureDefaultSettings`), because any stored value — including the old `proxy` seed — counts
     * as an explicit override.
     */
    const val QUIC_POLICY = QuicRoutingPolicy.POLICY_AUTO

    fun outboundDomainResolveMethod(stored: String?): String =
        stored ?: OUTBOUND_DOMAIN_RESOLVE_METHOD

    fun vpnBypassLan(stored: String?): String =
        stored ?: VPN_BYPASS_LAN

    fun socksEnableUdp(stored: Boolean?): Boolean =
        stored ?: SOCKS_ENABLE_UDP

    fun muxXudpQuic(stored: String?): String =
        stored ?: MUX_XUDP_QUIC

    /** A fresh install (absent/empty key) gets the seeded default; an explicit value is kept. */
    fun shouldSeedString(stored: String?): Boolean = stored.isNullOrEmpty()

    /** `null` means the key is absent; an explicit `false` must never be overwritten. */
    fun shouldSeedBool(stored: Boolean?): Boolean = stored == null
}

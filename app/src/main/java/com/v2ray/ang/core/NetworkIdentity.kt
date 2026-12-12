package com.v2ray.ang.core

import java.security.MessageDigest

/**
 * Privacy-preserving identity of the network the tunnel is running on.
 *
 * The adaptive engine learns per network, so it needs a *stable* key — but an SSID, an IMSI or a location would be
 * a privacy disaster and would need new permissions. The key is therefore a truncated SHA-256 over information the
 * app already has, and nothing raw is ever stored or logged:
 *
 * - cellular: MCC+MNC (`TelephonyManager.networkOperator`, no permission) + the transport class,
 * - Wi-Fi/ethernet: the gateway/subnet hint taken from `LinkProperties` (no permission) + the transport class,
 * - anything else: the transport class alone.
 *
 * The result is 12 hex chars, e.g. `n_3f9a1c2b7de4`. Two SIMs on the same operator in the same country deliberately
 * share a key: they share the middleboxes that decide what works.
 */
internal object NetworkIdentity {

    const val PREFIX = "n_"

    /** Storage prefix for the per-network tuning records; excluded from backups. */
    const val STORE_PREFIX = "net_tune_"

    /** Fallback key when nothing identifying is available (e.g. VPN-only device, no SIM). */
    const val UNKNOWN = "n_unknown"

    enum class Transport { CELLULAR, WIFI, ETHERNET, OTHER,
        ;

        companion object {
            fun of(raw: String?): Transport = when (raw?.trim()?.lowercase()) {
                "cellular", "cell", "mobile" -> CELLULAR
                "wifi", "wi-fi" -> WIFI
                "ethernet" -> ETHERNET
                else -> OTHER
            }
        }
    }

    /**
     * Builds the key.
     *
     * @param operator  MCC+MNC digits (`310260`); ignored when blank/short
     * @param transport transport class
     * @param wifiHint  gateway/subnet hint; only used for Wi-Fi, ignored when blank
     */
    fun of(operator: String?, transport: Transport, wifiHint: String? = null): String {
        val op = operator?.trim()?.takeIf { it.length in 5..6 && it.all { c -> c.isDigit() } }
        val hint = if (transport == Transport.WIFI) wifiHint?.trim()?.takeIf { it.isNotEmpty() } else null
        val material = listOfNotNull(op, transport.name, hint).joinToString("|")
        if (material.isEmpty()) return UNKNOWN
        return PREFIX + hash(material)
    }

    /** Storage key for the record of [networkKey]. */
    fun storeKey(networkKey: String): String = STORE_PREFIX + networkKey.removePrefix(PREFIX)

    /** Short form for logs: enough to correlate lines, not enough to reconstruct anything. */
    fun redact(networkKey: String?): String {
        val value = networkKey?.trim().orEmpty()
        if (value.isEmpty()) return "?"
        if (value == UNKNOWN) return UNKNOWN
        val body = value.removePrefix(PREFIX)
        return PREFIX + body.take(4) + "…" + (body.length)
    }

    private fun hash(material: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(12)
        for (i in 0 until 6) {
            sb.append("%02x".format(digest[i]))
        }
        return sb.toString()
    }
}

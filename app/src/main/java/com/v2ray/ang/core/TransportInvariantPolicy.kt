package com.v2ray.ang.core

/**
 * Hard-wired constants for profiles that reach the internet through Cloudflare.
 *
 * These are **global invariants, not tuning knobs**: they do not vary by region, and the adaptive engine may never
 * explore them. They exist because each of them has exactly one value that works through the free CDN:
 *
 * - ALPN is per transport: WebSocket and HTTPUpgrade are HTTP/1.1 upgrades, while gRPC/H2/xhttp ride HTTP/2.
 * - A CF-fronted profile is always plain TLS with a valid certificate: no REALITY (the CDN terminates TLS itself,
 *   so `pbk`/`shortId` cannot work), no `xtls-rprx-vision` flow (it needs XTLS splicing end-to-end), never
 *   `allowInsecure` (the certificate is valid and skipping verification is what middleboxes exploit).
 * - WebSocket early data stays 0: `maxEarlyData` makes the first request arrive before the upgrade completes, and
 *   CF rejects/mangles it often enough that the retry cost dominates the saving.
 * - `tcpFastOpen` stays off: Iranian middleboxes drop data-carrying SYNs (this also covers the CF path).
 * - QUIC/UDP-443 is blocked on these profiles: Cloudflare only proxies HTTP(S)/WS/gRPC, so a UDP/443 flow that
 *   leaves the tunnel is either dropped by the carrier or bypasses the CDN entirely.
 */
internal object TransportInvariantPolicy {

    const val ALPN_HTTP1_1 = "http/1.1"
    const val ALPN_H2 = "h2"

    const val SECURITY_TLS = "tls"

    /** Transports Cloudflare can actually carry. */
    private val CF_TRANSPORTS = setOf("ws", "grpc", "xhttp", "httpupgrade", "h2", "http")

    /** Transports that speak HTTP/1.1 on the wire. */
    private val HTTP1_TRANSPORTS = setOf("ws", "httpupgrade")

    /** Transports that require HTTP/2. */
    private val H2_TRANSPORTS = setOf("grpc", "xhttp", "h2", "http")

    fun isCloudflareTransport(transport: String?): Boolean =
        transport?.trim()?.lowercase() in CF_TRANSPORTS

    /**
     * The ALPN list that must be offered for [transport].
     *
     * A non-empty profile value wins (the server may be configured differently), but an *incompatible* value is
     * replaced: offering `h2` on a WebSocket upgrade makes the origin answer with a protocol the upgrade cannot use.
     */
    fun alpnFor(transport: String?, configured: List<String>?): List<String>? {
        val key = transport?.trim()?.lowercase()
        val required = when (key) {
            in HTTP1_TRANSPORTS -> ALPN_HTTP1_1
            in H2_TRANSPORTS -> ALPN_H2
            else -> null
        } ?: return configured?.takeIf { it.isNotEmpty() }

        val cleaned = configured?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (cleaned.isEmpty()) return listOf(required)
        return if (cleaned.contains(required)) cleaned else listOf(required) + cleaned
    }

    /** Everything that must be normalised before an outbound is emitted. */
    data class Normalized(
        val transport: String?,
        val security: String?,
        val alpn: List<String>?,
        val flow: String?,
        val allowInsecure: Boolean,
        val tcpFastOpen: Boolean,
        val blockUdp443: Boolean,
        val cloudflare: Boolean,
    ) {
        /** Human-readable list of the hard bans that changed something; used for the one-time log line. */
        val appliedRules: List<String>
            get() = buildList {
                if (cloudflare) {
                    if (security == SECURITY_TLS) add("security->tls")
                    if (!allowInsecure) add("allowInsecure->false")
                    if (flow == null) add("flow->none")
                    add("udp443->block")
                }
                if (!tcpFastOpen) add("tcpFastOpen->false")
                if (alpn != null) add("alpn->${alpn.joinToString(",")}")
            }
    }

    /**
     * Normalises one outbound against the invariants above.
     *
     * @param transport   `profileItem.network`
     * @param security    `profileItem.security` (`tls`, `reality`, ... or blank)
     * @param flow        resolved VLESS flow, if any
     * @param alpn        ALPN from the profile, if any
     * @param insecure    `profileItem.insecure`
     * @param tcpFastOpen `profileItem`/settings TFO flag
     */
    fun normalize(
        transport: String?,
        security: String?,
        flow: String?,
        alpn: List<String>?,
        insecure: Boolean,
        tcpFastOpen: Boolean,
    ): Normalized {
        val key = transport?.trim()?.lowercase()
        val cloudflare = isCloudflareTransport(key)
        val normalizedSecurity = when {
            !cloudflare -> security?.trim()?.takeIf { it.isNotEmpty() }
            // REALITY cannot terminate at the CDN; the profile is still served over TLS.
            security?.trim()?.equals(SECURITY_TLS, ignoreCase = true) == true -> SECURITY_TLS
            security.isNullOrBlank() -> null
            else -> SECURITY_TLS
        }
        return Normalized(
            transport = key,
            security = normalizedSecurity,
            alpn = alpnFor(key, alpn),
            // Vision needs end-to-end XTLS; the CDN terminates TLS, so the flow would be silently ignored.
            flow = if (cloudflare) null else flow?.takeIf { it.isNotBlank() },
            allowInsecure = if (cloudflare) false else insecure,
            tcpFastOpen = false,
            blockUdp443 = cloudflare,
            cloudflare = cloudflare,
        )
    }
}

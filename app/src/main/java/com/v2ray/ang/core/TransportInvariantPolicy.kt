package com.v2ray.ang.core

/**
 * Hard-wired constants for profiles that reach the internet **through Cloudflare**.
 *
 * These are global invariants, not tuning knobs: they do not vary by region and the adaptive engine may never
 * explore them. Each has exactly one value that works through the free CDN:
 *
 * - ALPN is per transport: WebSocket/HTTPUpgrade are HTTP/1.1 upgrades, gRPC/H2/xhttp ride HTTP/2.
 * - A CF-fronted profile is plain TLS with a valid certificate: REALITY cannot terminate at the CDN, vision needs
 *   end-to-end XTLS splicing, and skipping verification is what middleboxes exploit.
 * - WebSocket early data stays 0 (`WsSettingsBean.maxEarlyData` is a `val` that is never assigned).
 * - `tcpFastOpen` stays off everywhere: Iranian middleboxes drop data-carrying SYNs.
 * - QUIC/UDP-443 is blocked on CF transports: Cloudflare proxies HTTP(S)/WS/gRPC only.
 *
 * **Scope (C0.6):** the *destructive* rules (allowInsecure, QUIC block, flow removal) apply **only** to a profile
 * that is genuinely CF-fronted — a TLS-secured transport the CDN can carry. REALITY on `xhttp`/`ws`/`grpc` is a
 * self-hosted node (the main Iranian setup), so it is left exactly as the user wrote it: no `reality → tls`
 * rewrite, no flow strip, no ALPN rewrite. Breaking those nodes would be worse than any tuning win.
 */
internal object TransportInvariantPolicy {

    const val ALPN_HTTP1_1 = "http/1.1"
    const val ALPN_H2 = "h2"

    const val SECURITY_TLS = "tls"
    const val SECURITY_REALITY = "reality"

    /**
     * Transports Cloudflare can carry **and** that we are willing to treat as CF when TLS-secured.
     *
     * `xhttp` is deliberately absent: it is the one transport Iranian providers pair with REALITY on self-hosted
     * servers, and there is no way to tell "CF-fronted xhttp" from "my own xhttp+reality" without guessing.
     */
    private val CF_TRANSPORTS = setOf("ws", "grpc", "httpupgrade", "h2", "http")

    /** Transports that speak HTTP/1.1 on the wire. */
    private val HTTP1_TRANSPORTS = setOf("ws", "httpupgrade")

    /** Transports that require HTTP/2. */
    private val H2_TRANSPORTS = setOf("grpc", "xhttp", "h2", "http")

    fun isCloudflareTransport(transport: String?): Boolean =
        transport?.trim()?.lowercase() in CF_TRANSPORTS

    /**
     * True only for a CF-fronted profile: a CDN-carriable transport **with TLS**.
     *
     * REALITY (or a bare `tcp` transport) means a self-hosted node, which must not be touched.
     */
    fun isCloudflareProfile(transport: String?, security: String?): Boolean =
        isCloudflareTransport(transport) &&
                security?.trim()?.equals(SECURITY_TLS, ignoreCase = true) == true

    /**
     * The ALPN list that must be offered for [transport].
     *
     * An incompatible profile value is replaced: offering `h2` on a WebSocket upgrade makes the origin answer with
     * a protocol the upgrade cannot use. A compatible value is kept as-is.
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
        /** Human-readable list of the changes; used for the one-time log line. */
        val appliedRules: List<String>
            get() = buildList {
                if (cloudflare) {
                    if (!allowInsecure) add("allowInsecure->false")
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
     * @param security    `profileItem.security` (`tls`, `reality`, ... or blank) — **never rewritten**
     * @param flow        resolved VLESS flow, if any — dropped only for CF profiles (never for REALITY+TCP)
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
        val cloudflare = isCloudflareProfile(key, security)
        return Normalized(
            transport = key,
            // C0.6: security is never rewritten. REALITY on any transport stays REALITY.
            security = security?.trim()?.takeIf { it.isNotEmpty() },
            alpn = alpnFor(key, alpn),
            // Vision needs end-to-end XTLS; a CDN terminates TLS, so the flow would be silently ignored there.
            flow = if (cloudflare) null else flow?.takeIf { it.isNotBlank() },
            allowInsecure = if (cloudflare) false else insecure,
            tcpFastOpen = false,
            blockUdp443 = cloudflare,
            cloudflare = cloudflare,
        )
    }
}

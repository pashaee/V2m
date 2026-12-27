package com.v2ray.ang.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig.OutboundBean
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.extension.resolvedPort
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils

/**
 * Centralizes ProfileItem -> OutboundBean conversion.
 * Most protocol builders mirror the previous *Fmt.toOutbound behavior.
 */
object CoreOutboundBuilder {

    private const val VISION_FLOW = "xtls-rprx-vision"
    private const val VISION_FLOW_UDP443 = "xtls-rprx-vision-udp443"

    /**
     * G-AVAIL: how often the decoy came from the resolved pointer and how often from the static default.
     *
     * Debug-only bookkeeping for the on-device matrix: no name is ever recorded, nothing is persisted and the
     * emitted configuration is not affected.
     */
    private val decoyEmitPointer = java.util.concurrent.atomic.AtomicLong()
    private val decoyEmitDefault = java.util.concurrent.atomic.AtomicLong()

    /** Defaults come from [KeepAlivePolicy] so the builder, the settings seed and the engine agree. */

    /** Dispatches a profile to protocol-specific outbound builder. */
    fun convert(profileItem: ProfileItem): OutboundBean? = convert(profileItem, tuning = null)

    internal fun convert(profileItem: ProfileItem, tuning: BuildTuning?): OutboundBean? {
        val outbound = when (profileItem.configType) {
            EConfigType.VMESS -> toOutboundVmess(profileItem)
            EConfigType.SHADOWSOCKS -> toOutboundShadowsocks(profileItem)
            EConfigType.SOCKS -> toOutboundSocks(profileItem)
            EConfigType.VLESS -> toOutboundVless(profileItem)
            EConfigType.TROJAN -> toOutboundTrojan(profileItem)
            EConfigType.WIREGUARD -> toOutboundWireguard(profileItem)
            EConfigType.HYSTERIA2 -> toOutboundHysteria2(profileItem)
            EConfigType.HTTP -> toOutboundHttp(profileItem)
            EConfigType.AETHER -> toOutboundAether(profileItem)
            else -> null
        }

        outbound ?: return null
        val ret = updateOutboundWithGlobalSettings(outbound, tuning)
        if (!ret) return null
        // DECOY phase: after the global socket options exist, so the decoy only adds `dialMode` to a
        // sockopt that already carries keep-alive/TFO. An Aether outbound only dials loopback and is
        // never given a decoy (see applyGlobalDecoy222).
        if (profileItem.configType != EConfigType.AETHER) {
            applyGlobalDecoy222(
                outbound = outbound,
                profileItem = profileItem,
                capabilitySupported = Decoy222Capability.isSupported(),
                networkKey = tuning?.networkKey,
                resolvePointer = tuning?.decoyPointer ?: true,
                buildTarget = tuning?.decoyTarget,
            )
        }
        return outbound
    }

    /**
     * Resolves the port of a profile and logs a warning when it is unusable.
     *
     * Guarding the port here keeps one malformed profile (empty/garbage port, e.g. from a broken share
     * link or subscription entry) from aborting the whole configuration with a NumberFormatException.
     */
    private fun resolvePortOrSkip(profileItem: ProfileItem): Int? {
        val port = profileItem.resolvedPort()
        if (port == null) {
            LogUtil.w(
                AppConfig.TAG,
                "${profileItem.configType} '${profileItem.remarks}' has invalid port, skipped " +
                        "(value='${profileItem.serverPort.orEmpty()}')"
            )
        }
        return port
    }

    /** Applies global outbound options (mux, protocol-specific tweaks, etc.). */
    private fun updateOutboundWithGlobalSettings(outbound: OutboundBean, tuning: BuildTuning?): Boolean {
        try {
            var muxEnabled = CoreSettings.source.bool(AppConfig.PREF_MUX_ENABLED, false)
            val protocol = outbound.protocol
            if (protocol.equals(EConfigType.SHADOWSOCKS.name, true)
                || protocol.equals(EConfigType.SOCKS.name, true)
                || protocol.equals(EConfigType.HTTP.name, true)
                || protocol.equals(EConfigType.TROJAN.name, true)
                || protocol.equals(EConfigType.WIREGUARD.name, true)
                || protocol.equals(EConfigType.HYSTERIA2.name, true)
                || protocol.equals(EConfigType.HYSTERIA.name, true)
            ) {
                muxEnabled = false
            } else if (outbound.streamSettings?.network == NetworkType.XHTTP.type) {
                muxEnabled = false
            }

            if (muxEnabled) {
                outbound.mux?.enabled = true
                outbound.mux?.concurrency = CoreSettings.source.int(
                    key = AppConfig.PREF_MUX_CONCURRENCY,
                    default = 4,
                    min = -1,
                    max = 1024,
                    label = "Mux concurrency"
                )
                outbound.mux?.xudpConcurrency = CoreSettings.source.int(
                    key = AppConfig.PREF_MUX_XUDP_CONCURRENCY,
                    default = 16,
                    min = -1,
                    max = 1024,
                    label = "Mux XUDP concurrency"
                )
                outbound.mux?.xudpProxyUDP443 = SettingsDefaults.muxXudpQuic(
                    CoreSettings.source.string(AppConfig.PREF_MUX_XUDP_QUIC)
                )
                if (protocol.equals(EConfigType.VLESS.name, true) && outbound.settings?.flow?.isNotEmpty() == true) {
                    outbound.mux?.concurrency = -1
                }
            } else {
                outbound.mux?.enabled = false
                outbound.mux?.concurrency = -1
            }

            // Keep-alive keeps long-lived media/MTProto connections alive through aggressive carrier NAT.
            // tcpFastOpen stays off by default: Iranian middleboxes frequently drop SYNs that carry data.
            // ME-012: a build-scoped snapshot wins over the global overlay so two overlapping builds
            // cannot read each other's learned keep-alive values.
            // C4-1: the default (30 s idle / 15 s interval) and its bounds live in KeepAlivePolicy; for a
            // WS/xhttp profile this socket is the only heartbeat the connection has.
            val keepAliveIdle = tuning?.int(TuningPolicy.Param.KEEPALIVE_IDLE)
            val keepAliveInterval = tuning?.int(TuningPolicy.Param.KEEPALIVE_INTERVAL)
            val sockopt = outbound.ensureSockopt()
            sockopt.tcpKeepAliveIdle = KeepAlivePolicy.idle(
                configured = CoreSettings.source.int(
                    key = AppConfig.PREF_TCP_KEEPALIVE_IDLE,
                    default = KeepAlivePolicy.DEFAULT_IDLE_SECONDS,
                    min = KeepAlivePolicy.IDLE_RANGE.first,
                    max = KeepAlivePolicy.IDLE_RANGE.last,
                    label = "TCP keep-alive idle"
                ),
                tuned = keepAliveIdle,
            )
            sockopt.tcpKeepAliveInterval = KeepAlivePolicy.interval(
                configured = CoreSettings.source.int(
                    key = AppConfig.PREF_TCP_KEEPALIVE_INTERVAL,
                    default = KeepAlivePolicy.DEFAULT_INTERVAL_SECONDS,
                    min = KeepAlivePolicy.INTERVAL_RANGE.first,
                    max = KeepAlivePolicy.INTERVAL_RANGE.last,
                    label = "TCP keep-alive interval"
                ),
                tuned = keepAliveInterval,
            )
            // P1 hard ban: TFO is never emitted (middleboxes drop data-carrying SYNs); the pref is read only to log it.
            if (CoreSettings.source.bool(AppConfig.PREF_TCP_FAST_OPEN, false)) {
                LogUtil.w(AppConfig.TAG, "tcpFastOpen is permanently disabled in this build; the setting was ignored")
            }
            sockopt.tcpFastOpen = false

        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to update outbound with global settings", e)
            return false
        }
        return true
    }

    // ── DECOY phase: global SNI-spoofing (Decoy222) ──────────────────────────────────────────────────────

    /** The core's dialMode dialect name: `Decoy222.[strict.][<method>.]<drop>.<decoy>`. */
    private const val DECOY222_DIAL_MODE = "Decoy222"

    /** Longest legal name in presentation form. */
    private const val DECOY222_MAX_NAME_LENGTH = 253

    /** One DNS label: 1–63 chars, ASCII alphanumerics with inner hyphens only. */
    private val decoy222DomainLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")

    /**
     * Validates a decoy name exactly the way the core does before it accepts `Decoy222.*`.
     *
     * The core rejects an invalid name at **config load** time, not at dial time, so a bad name would cost
     * the user the whole tunnel. Empty/blank means "use the default"; a trailing dot is dropped.
     *
     * @return the name to emit, or `null` when it is not a plain ASCII host name (IP literal, empty label,
     *         label longer than 63, name longer than 253, non-ASCII).
     */
    internal fun decoy222SniOrNull(raw: String?): String? {
        val decoy = (raw?.trim().nullIfBlank() ?: AppConfig.DEFAULT_DECOY222_SNI).removeSuffix(".")
        if (decoy.isEmpty() || decoy.length > DECOY222_MAX_NAME_LENGTH) return null
        if (Utils.isPureIpAddress(decoy)) return null
        if (!decoy.split('.').all { decoy222DomainLabel.matches(it) }) return null
        return decoy
    }

    /**
     * The decoy name to emit, with the documented fallback to [AppConfig.DEFAULT_DECOY222_SNI].
     *
     * There is deliberately no user preference for this in the DECOY phase (no UI, no settings row, no
     * backup key), so the source is a build constant. The validation and the fallback are kept so that a
     * future source (a profile field, an imported setting) cannot hand the core a name it rejects.
     */
    internal fun decoy222DecoyOrNull(raw: String? = null): String? {
        decoy222SniOrNull(raw)?.let { return it }
        // The name itself is deliberately not logged: it is only ever a diagnostic.
        LogUtil.d(AppConfig.TAG, "Decoy222: invalid decoy SNI, falling back to the default")
        return decoy222SniOrNull(AppConfig.DEFAULT_DECOY222_SNI)
    }

    /**
     * Adds the global Decoy222 dialMode to a VLESS outbound that carries stream settings.
     *
     * The core only acts on a TCP dial whose first write is a ClientHello; a profile that has no transport
     * of its own (WireGuard) or that only dials a loopback listener (Aether) is left untouched. It replaces
     * a profile's `oob`/`ttl` dialMode, which the core refuses beside `Decoy222`, and keeps a profile's own
     * `Decoy222`.
     *
     * DECOY-PTR: the decoy is the **CNAME target** of [AppConfig.DECOY_POINTER_DOMAIN], resolved cache-first
     * per network by [DecoySniResolver]. A failed resolution falls back to [AppConfig.DEFAULT_DECOY222_SNI]
     * (the tunnel must never depend on the pointer being reachable); a core that still refuses the result is
     * handled by the start watchdog, which retries without the dialMode.
     *
     * @param capabilitySupported the version-keyed `decoy222` verdict; `false` means the bundled core does
     *        not know the dialect and nothing is emitted, so the tunnel stays healthy.
     * @param networkKey the build's network identity (cache scope); `null` uses [NetworkIdentity.UNKNOWN].
     * @param resolvePointer `false` for the derived configs that strip the decoy anyway (share/speedtest), so
     *        they never pay for a lookup they do not use.
     * @param buildTarget the build's one-shot decision ([BuildTuning.decoyTarget]); when present it replaces the
     *        per-outbound lookup, so one build pays for one confirmation instead of one per outbound.
     */
    internal fun applyGlobalDecoy222(
        outbound: OutboundBean,
        profileItem: ProfileItem,
        capabilitySupported: Boolean = Decoy222Capability.isSupported(),
        networkKey: String? = null,
        resolvePointer: Boolean = true,
        buildTarget: Lazy<String?>? = null,
    ) {
        if (!AppConfig.DECOY222_ENABLED_FOR_VLESS) return
        if (!capabilitySupported) return
        // Aether runs outside Xray: its outbound only reaches its own core on loopback.
        if (profileItem.configType == EConfigType.AETHER) return
        // DECOY phase scope: VLESS only. VMess/Trojan/SS/… keep exactly the config they had.
        if (profileItem.configType != EConfigType.VLESS) return
        // REALITY carries its own camouflage; the path must stay byte-for-byte as written.
        if (profileItem.security?.trim()?.equals(AppConfig.REALITY, ignoreCase = true) == true) return
        // WireGuard outbounds are built without stream settings and stay that way.
        val stream = outbound.streamSettings ?: return

        // A profile's own Decoy222 wins; its oob or ttl gives way, as the core refuses them beside it.
        val own = stream.sockopt?.dialMode
        if (own != null && own.contains(DECOY222_DIAL_MODE, ignoreCase = true)) return

        val resolved = when {
            !resolvePointer -> null
            buildTarget != null -> buildTarget.value
            else -> DecoySniResolver.resolve(networkKey)
        }
        if (resolvePointer && resolved == null) {
            // The name itself is deliberately not logged; only the fact that the pointer did not answer.
            LogUtil.w(
                AppConfig.TAG,
                "Decoy222: the pointer did not resolve to a usable CNAME target; using the default decoy"
            )
        }
        val decoy = decoy222DecoyOrNull(resolved) ?: return
        // G-AVAIL: debug-only, name-free counters of the real emit rate (resolved pointer vs. static default).
        if (resolved != null) decoyEmitPointer.incrementAndGet() else decoyEmitDefault.incrementAndGet()
        LogUtil.d(
            AppConfig.TAG,
            "Decoy222: emit=${if (resolved != null) "pointer" else "default"} " +
                "pointer=${decoyEmitPointer.get()} default=${decoyEmitDefault.get()}"
        )
        val createdSockopt = stream.sockopt == null
        val sockopt = outbound.ensureSockopt()
        val dialMode = "$DECOY222_DIAL_MODE.auto.$decoy"
        sockopt.globalDecoy222ReplacedDialMode = sockopt.dialMode
        sockopt.dialMode = dialMode
        sockopt.globalDecoy222DialMode = dialMode
        sockopt.globalDecoy222CreatedSockopt = createdSockopt
    }

    /**
     * Takes the global Decoy222 dialMode back out (share, speedtest, proxy-chain hops, latency tests).
     *
     * Restores the profile's own dialMode, drops a sockopt that only existed for the decoy, and is
     * idempotent: a second and third call leave the outbound untouched.
     */
    internal fun removeGlobalDecoy222(outbound: OutboundBean) {
        val stream = outbound.streamSettings ?: return
        val sockopt = stream.sockopt ?: return
        val addedDialMode = sockopt.globalDecoy222DialMode ?: return
        if (sockopt.dialMode == addedDialMode) {
            // Give back the profile's oob or ttl that the global setting replaced.
            sockopt.dialMode = sockopt.globalDecoy222ReplacedDialMode
            if (sockopt.globalDecoy222CreatedSockopt &&
                sockopt == OutboundBean.StreamSettingsBean.SockoptBean()
            ) {
                stream.sockopt = null
            }
        }
        sockopt.globalDecoy222DialMode = null
        sockopt.globalDecoy222ReplacedDialMode = null
        sockopt.globalDecoy222CreatedSockopt = false
    }

    /** Creates an initial outbound template for a protocol type. */
    fun createInitOutbound(configType: EConfigType): OutboundBean? {
        return when (configType) {
            EConfigType.VMESS,
            EConfigType.VLESS,
            EConfigType.SHADOWSOCKS,
            EConfigType.SOCKS,
            EConfigType.HTTP,
            EConfigType.TROJAN -> OutboundBean(
                protocol = configType.name.lowercase(),
                settings = OutboundBean.OutSettingsBean(),
                streamSettings = OutboundBean.StreamSettingsBean()
            )

            EConfigType.WIREGUARD -> OutboundBean(
                protocol = configType.name.lowercase(),
                settings = OutboundBean.OutSettingsBean(
                    secretKey = "",
                    peers = listOf(OutboundBean.OutSettingsBean.WireGuardBean())
                )
            )

            EConfigType.HYSTERIA,
            EConfigType.HYSTERIA2 -> OutboundBean(
                protocol = EConfigType.HYSTERIA.name.lowercase(),
                settings = OutboundBean.OutSettingsBean(),
                streamSettings = OutboundBean.StreamSettingsBean()
            )

            // Aether runs outside Xray: the core is a process with a loopback SOCKS5 listener, so
            // the outbound is a plain `socks` one and carries no transport of its own.
            EConfigType.AETHER -> OutboundBean(
                protocol = EConfigType.SOCKS.name.lowercase(),
                settings = OutboundBean.OutSettingsBean()
            )

            else -> null
        }
    }

    // ── Per-protocol builders — implementations are identical to each *Fmt.toOutbound ──

    private fun toOutboundVmess(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.VMESS)

        outboundBean?.settings?.let { settings ->
            settings.address = getServerAddress(profileItem)
            settings.port = port
            settings.id = profileItem.password.orEmpty()
            settings.security = profileItem.method
            settings.level = AppConfig.DEFAULT_LEVEL
        }

        val sni = outboundBean?.streamSettings?.let {
            populateTransportSettings(it, profileItem)
        }

        outboundBean?.streamSettings?.let {
            populateTlsSettings(it, profileItem, sni)
        }

        return outboundBean
    }

    /**
     * Resolves the value written to `settings.flow`.
     *
     * - `flow` is only meaningful for VLESS over TLS/REALITY with `network = tcp`; anything else must drop it,
     *   otherwise the core rejects the outbound or silently ignores the setting.
     * - XTLS-Vision drops UDP/443 unless the `-udp443` variant is used, which is what Instagram's HTTP/3 needs.
     *   It is opt-in per profile ([ProfileItem.allowUdp443]) because the server must accept the variant too.
     */
    private fun resolveVlessFlow(profileItem: ProfileItem): String? {
        val flow = profileItem.flow?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val network = profileItem.network?.trim()?.lowercase() ?: NetworkType.TCP.type
        val security = profileItem.security?.trim()?.lowercase()

        if (network != NetworkType.TCP.type) {
            LogUtil.w(
                AppConfig.TAG,
                "VLESS '${profileItem.remarks}': flow '$flow' dropped (network=$network requires tcp)"
            )
            return null
        }
        if (security != AppConfig.TLS && security != AppConfig.REALITY) {
            LogUtil.w(
                AppConfig.TAG,
                "VLESS '${profileItem.remarks}': flow '$flow' dropped (security=$security needs tls/reality)"
            )
            return null
        }
        if (flow == VISION_FLOW && profileItem.allowUdp443) {
            // Emitted optimistically: `CoreServiceManager` retries once without it if the core refuses to start.
            if (CoreConfigCapabilities.isVlessUdp443Supported() == false) {
                LogUtil.w(
                    AppConfig.TAG,
                    "VLESS '${profileItem.remarks}': -udp443 disabled by the capability cache, using plain vision"
                )
                return flow
            }
            LogUtil.i(
                AppConfig.TAG,
                "VLESS '${profileItem.remarks}': using $VISION_FLOW_UDP443 (server must support it)"
            )
            return VISION_FLOW_UDP443
        }
        if (flow == VISION_FLOW) {
            LogUtil.i(
                AppConfig.TAG,
                "VLESS '${profileItem.remarks}': plain vision (allowUdp443=false, UDP/443 will be dropped)"
            )
        }
        return flow
    }

    /**
     * VLESS `encryption` must be `none`; any other value is rejected by the core.
     */
    private fun resolveVlessEncryption(profileItem: ProfileItem): String {
        val encryption = profileItem.method?.trim()?.takeIf { it.isNotEmpty() } ?: "none"
        if (!encryption.equals("none", ignoreCase = true)) {
            LogUtil.w(
                AppConfig.TAG,
                "VLESS '${profileItem.remarks}': encryption '$encryption' is invalid, using 'none'"
            )
            return "none"
        }
        return "none"
    }

    private fun toOutboundVless(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.VLESS)

        outboundBean?.settings?.let { settings ->
            settings.address = getServerAddress(profileItem)
            settings.port = port
            settings.id = profileItem.password.orEmpty()
            settings.encryption = resolveVlessEncryption(profileItem)
            settings.flow = resolveVlessFlow(profileItem)
            settings.level = AppConfig.DEFAULT_LEVEL
        }

        val sni = outboundBean?.streamSettings?.let {
            populateTransportSettings(it, profileItem)
        }

        outboundBean?.streamSettings?.let {
            populateTlsSettings(it, profileItem, sni)
        }

        return outboundBean
    }

    private fun toOutboundShadowsocks(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.SHADOWSOCKS)

        outboundBean?.settings?.let { settings ->
            settings.address = getServerAddress(profileItem)
            settings.port = port
            settings.password = profileItem.password
            settings.method = profileItem.method
            settings.level = AppConfig.DEFAULT_LEVEL
        }

        val sni = outboundBean?.streamSettings?.let {
            populateTransportSettings(it, profileItem)
        }

        outboundBean?.streamSettings?.let {
            populateTlsSettings(it, profileItem, sni)
        }

        return outboundBean
    }

    private fun toOutboundTrojan(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.TROJAN)

        outboundBean?.settings?.let { settings ->
            settings.address = getServerAddress(profileItem)
            settings.port = port
            settings.password = profileItem.password
            settings.flow = profileItem.flow
            settings.level = AppConfig.DEFAULT_LEVEL
        }

        val sni = outboundBean?.streamSettings?.let {
            populateTransportSettings(it, profileItem)
        }

        outboundBean?.streamSettings?.let {
            populateTlsSettings(it, profileItem, sni)
        }

        return outboundBean
    }

    private fun toOutboundSocks(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.SOCKS)

        outboundBean?.settings?.let { settings ->
            settings.address = getServerAddress(profileItem)
            settings.port = port
            settings.level = AppConfig.DEFAULT_LEVEL
            if (profileItem.username.isNotNullEmpty()) {
                settings.user = profileItem.username.orEmpty()
                settings.pass = profileItem.password.orEmpty()
            }
        }

        return outboundBean
    }

    private fun toOutboundHttp(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.HTTP)

        outboundBean?.settings?.let { settings ->
            settings.address = getServerAddress(profileItem)
            settings.port = port
            settings.level = AppConfig.DEFAULT_LEVEL
            if (profileItem.username.isNotNullEmpty()) {
                settings.user = profileItem.username.orEmpty()
                settings.pass = profileItem.password.orEmpty()
            }
        }

        return outboundBean
    }

    /**
     * Builds the outbound that reaches an Aether profile.
     *
     * The Aether core owns the tunnel and serves it on a loopback SOCKS5 listener, so Xray dials that
     * listener and routes everything else as before. The profile's own server and port describe the
     * WARP peer the core dials, never something Xray connects to, which is why they are not used
     * here — [AetherDependency.dialPort] is.
     */
    private fun toOutboundAether(profileItem: ProfileItem): OutboundBean? {
        val outboundBean = createInitOutbound(EConfigType.AETHER) ?: return null

        outboundBean.settings?.let { settings ->
            settings.address = AppConfig.LOOPBACK
            settings.port = AetherDependency.dialPort(profileItem)
            settings.level = AppConfig.DEFAULT_LEVEL
        }

        return outboundBean
    }

    private fun toOutboundWireguard(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.WIREGUARD)

        val rawAddresses = profileItem.localAddress
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.ifEmpty { null }
            ?: listOf(AppConfig.WIREGUARD_LOCAL_ADDRESS_V4)

        val addresses = if (CoreSettings.source.bool(AppConfig.PREF_IPV6_ENABLED)) {
            rawAddresses
        } else {
            val ipv4Addresses = rawAddresses.filter { !it.contains(":") }
            ipv4Addresses.ifEmpty { listOf(AppConfig.WIREGUARD_LOCAL_ADDRESS_V4) }
        }

        outboundBean?.settings?.let { wireguard ->
            wireguard.secretKey = profileItem.secretKey
            wireguard.address = addresses
            wireguard.peers?.firstOrNull()?.let { peer ->
                peer.publicKey = profileItem.publicKey.orEmpty()
                peer.preSharedKey = profileItem.preSharedKey?.nullIfBlank()
                peer.endpoint = "${Utils.getIpv6Address(profileItem.server)}:$port"
            }
            wireguard.mtu = profileItem.mtu
            wireguard.reserved = profileItem.reserved
                ?.split(",")
                ?.mapNotNull { it.trim().toIntOrNull()?.takeIf { value -> value in 0..255 } }
                ?.takeIf { it.size == 3 }
        }

        if (!profileItem.finalMask.isNullOrBlank()) {
            outboundBean?.streamSettings = OutboundBean.StreamSettingsBean()
            outboundBean?.streamSettings?.let {
                updateOutboundFinalMask(it, profileItem)
                it.network = null
            }
        }
        return outboundBean
    }

    private fun toOutboundHysteria2(profileItem: ProfileItem): OutboundBean? {
        val port = resolvePortOrSkip(profileItem) ?: return null
        val outboundBean = createInitOutbound(EConfigType.HYSTERIA2) ?: return null
        profileItem.network = NetworkType.HYSTERIA.type
        profileItem.alpn = "h3"

        outboundBean.settings?.let { server ->
            server.address = getServerAddress(profileItem)
            server.port = port
            server.version = 2
        }

        val sni = outboundBean.streamSettings?.let {
            populateTransportSettings(it, profileItem)
        }

        outboundBean.streamSettings?.let {
            populateTlsSettings(it, profileItem, sni)
        }

        return outboundBean
    }

    private fun createTcpHttpRequest(
        host: String?,
        path: String?
    ): OutboundBean.StreamSettingsBean.TcpSettingsBean.HeaderBean.RequestBean {
        val requestString =
            """{"version":"1.1","method":"GET","headers":{"User-Agent":["Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"],"Accept-Encoding":["gzip, deflate"],"Connection":["keep-alive"],"Pragma":"no-cache"}}"""
        val request = JsonUtil.fromJson(
            requestString,
            OutboundBean.StreamSettingsBean.TcpSettingsBean.HeaderBean.RequestBean::class.java
        ) ?: OutboundBean.StreamSettingsBean.TcpSettingsBean.HeaderBean.RequestBean()

        val parsedHost = host.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        request.headers.Host = parsedHost.ifEmpty { null }
        request.path = path.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("/") }
        return request
    }

    /**
     * Configures transport settings for an outbound connection.
     *
     * Sets up protocol-specific transport options based on the profile settings.
     *
     * @param streamSettings The stream settings to configure
     * @param profileItem The profile containing transport configuration
     * @return The Server Name Indication (SNI) value to use, or null if not applicable
     */
    /**
     * uTLS fingerprint used for TLS/REALITY.
     *
     * A missing `fp` makes the core use the plain Go TLS stack, which strict REALITY servers reject and which is
     * easier to fingerprint; `chrome` is a safe default that is only applied when the profile has none.
     */
    private fun resolveFingerprint(profileItem: ProfileItem): String? {
        val security = profileItem.security?.trim()?.lowercase()
        if (security != AppConfig.TLS && security != AppConfig.REALITY) {
            return profileItem.fingerPrint.nullIfBlank()
        }
        val fingerprint = profileItem.fingerPrint?.trim()?.takeIf { it.isNotEmpty() }
        if (fingerprint == null) {
            LogUtil.i(
                AppConfig.TAG,
                "${profileItem.configType} '${profileItem.remarks}': no fingerprint, using chrome"
            )
            return "chrome"
        }
        return fingerprint
    }

    fun populateTransportSettings(streamSettings: OutboundBean.StreamSettingsBean, profileItem: ProfileItem): String? {
        val transport = profileItem.network.orEmpty()
        val headerType = profileItem.headerType
        val host = profileItem.host
        val path = profileItem.path
        val seed = profileItem.seed
//        val quicSecurity = profileItem.quicSecurity
//        val key = profileItem.quicKey
        val mode = profileItem.mode
        val serviceName = profileItem.serviceName
        val authority = profileItem.authority
        val xhttpMode = profileItem.xhttpMode
        val xhttpExtra = profileItem.xhttpExtra
        val finalMask = profileItem.finalMask
        var sni: String? = null
        streamSettings.network = transport.ifEmpty { NetworkType.TCP.type }
        when (streamSettings.network) {
            NetworkType.TCP.type -> {
                val tcpSetting = OutboundBean.StreamSettingsBean.TcpSettingsBean()
                if (headerType == AppConfig.HEADER_TYPE_HTTP) {
                    tcpSetting.header.type = AppConfig.HEADER_TYPE_HTTP
                    val requestObj = createTcpHttpRequest(host, path)
                    tcpSetting.header.request = requestObj
                    sni = requestObj.headers.Host?.getOrNull(0)
                } else {
                    tcpSetting.header.type = "none"
                    sni = host
                }
                streamSettings.tcpSettings = tcpSetting
            }

            NetworkType.KCP.type -> {
                val kcpSetting = OutboundBean.StreamSettingsBean.KcpSettingsBean()
                profileItem.kcpMtu?.let { kcpSetting.mtu = it }
                profileItem.kcpTti?.let { kcpSetting.tti = it }
                streamSettings.kcpSettings = kcpSetting
                val udpMaskList =
                    mutableListOf<OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean>()
                if (!headerType.isNullOrEmpty() && headerType != "none") {
                    val kcpHeaderType = when {
                        headerType == "wechat-video" -> "wechat"
                        else -> headerType
                    }
                    udpMaskList.add(
                        OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean(
                            type = "mkcp-legacy",
                            settings =
                                OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean.MaskSettingsBean(
                                    header = kcpHeaderType,
                                    value = if (headerType == "dns" && !host.isNullOrEmpty()) {
                                        host
                                    } else {
                                        null
                                    }
                                )
                        )
                    )
                }
                if (seed.isNullOrEmpty()) {
                    udpMaskList.add(
                        OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean(
                            type = "mkcp-legacy"
                        )
                    )
                } else {
                    udpMaskList.add(
                        OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean(
                            type = "mkcp-legacy",
                            settings = OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean.MaskSettingsBean(
                                value = seed
                            )
                        )
                    )
                }
                udpMaskList.reverse()
                streamSettings.finalmask = OutboundBean.StreamSettingsBean.FinalMaskBean(
                    udp = udpMaskList.toList()
                )
            }

            NetworkType.WS.type -> {
                val wssetting = OutboundBean.StreamSettingsBean.WsSettingsBean()
                wssetting.host = host.orEmpty()
                sni = host
                wssetting.path = path ?: "/"
                streamSettings.wsSettings = wssetting
            }

            NetworkType.HTTP_UPGRADE.type -> {
                val httpupgradeSetting = OutboundBean.StreamSettingsBean.HttpupgradeSettingsBean()
                httpupgradeSetting.host = host.orEmpty()
                sni = host
                httpupgradeSetting.path = path ?: "/"
                streamSettings.httpupgradeSettings = httpupgradeSetting
            }

            NetworkType.XHTTP.type -> {
                val xhttpSetting = OutboundBean.StreamSettingsBean.XhttpSettingsBean()
                xhttpSetting.host = host.orEmpty()
                sni = host
                xhttpSetting.path = path ?: "/"
                xhttpSetting.mode = xhttpMode
                xhttpSetting.extra = JsonUtil.parseString(xhttpExtra)
                streamSettings.xhttpSettings = xhttpSetting
            }

            NetworkType.H2.type, NetworkType.HTTP.type -> {
                streamSettings.network = NetworkType.H2.type
                val h2Setting = OutboundBean.StreamSettingsBean.HttpSettingsBean()
                h2Setting.host = host.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
                sni = h2Setting.host.getOrNull(0)
                h2Setting.path = path ?: "/"
                streamSettings.httpSettings = h2Setting
            }

//                    "quic" -> {
//                        val quicsetting = QuicSettingBean()
//                        quicsetting.security = quicSecurity ?: "none"
//                        quicsetting.key = key.orEmpty()
//                        quicsetting.header.type = headerType ?: "none"
//                        quicSettings = quicsetting
//                    }

            NetworkType.GRPC.type -> {
                val grpcSetting = OutboundBean.StreamSettingsBean.GrpcSettingsBean()
                grpcSetting.multiMode = mode == "multi"
                grpcSetting.serviceName = serviceName.orEmpty()
                grpcSetting.authority = authority.orEmpty()
                grpcSetting.idle_timeout = CoreSettings.source.int(
                    key = AppConfig.PREF_GRPC_IDLE_TIMEOUT,
                    default = 60,
                    min = 10,
                    max = 3600,
                    label = "gRPC idle timeout"
                )
                grpcSetting.health_check_timeout = CoreSettings.source.int(
                    key = AppConfig.PREF_GRPC_HEALTH_TIMEOUT,
                    default = 20,
                    min = 5,
                    max = 600,
                    label = "gRPC health timeout"
                )
                sni = authority
                streamSettings.grpcSettings = grpcSetting
            }

            NetworkType.HYSTERIA.type -> {
                val hysteriaSetting = OutboundBean.StreamSettingsBean.HysteriaSettingsBean(
                    version = 2,
                    auth = profileItem.password.orEmpty(),
                )
                val quicParams = OutboundBean.StreamSettingsBean.FinalMaskBean.QuicParamsBean(
                    brutalUp = profileItem.bandwidthUp?.nullIfBlank(),
                    brutalDown = profileItem.bandwidthDown?.nullIfBlank(),
                )
                quicParams.congestion = if (quicParams.brutalUp != null || quicParams.brutalDown != null) "brutal" else null
                if (profileItem.portHopping.isNotNullEmpty()) {
                    val rawInterval = profileItem.portHoppingInterval?.trim().nullIfBlank()
                    val interval = if (rawInterval == null) {
                        "30"
                    } else {
                        val singleValue = rawInterval.toIntOrNull()
                        if (singleValue != null) {
                            if (singleValue < 5) {
                                "30"
                            } else {
                                rawInterval
                            }
                        } else {
                            val parts = rawInterval.split('-')
                            if (parts.size == 2) {
                                val start = parts[0].trim().toIntOrNull()
                                val end = parts[1].trim().toIntOrNull()
                                if (start != null && end != null) {
                                    val minStart = maxOf(5, start)
                                    val minEnd = maxOf(minStart, end)
                                    "$minStart-$minEnd"
                                } else {
                                    "30"
                                }
                            } else {
                                "30"
                            }
                        }
                    }
                    quicParams.udpHop = OutboundBean.StreamSettingsBean.FinalMaskBean.QuicParamsBean.UdpHopBean(
                        ports = profileItem.portHopping,
                        interval = interval
                    )
                }
                val finalmask = OutboundBean.StreamSettingsBean.FinalMaskBean(
                    quicParams = quicParams
                )
                if (profileItem.obfsPassword.isNotNullEmpty()) {
                    finalmask.udp = listOf(
                        OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean(
                            type = "salamander",
                            settings = OutboundBean.StreamSettingsBean.FinalMaskBean.MaskBean.MaskSettingsBean(
                                password = profileItem.obfsPassword.orEmpty()
                            )
                        )
                    )
                }
                streamSettings.hysteriaSettings = hysteriaSetting
                streamSettings.finalmask = finalmask
            }
        }
        finalMask?.let {
            val parsedFinalMask = JsonUtil.parseString(finalMask)
            // PERF hard ban: a profile may carry fragment/noise masks; they are stripped before emission.
            val cleanedFinalMask = FinalMaskSanitizer.sanitize(parsedFinalMask)
            if (parsedFinalMask != null && cleanedFinalMask == null) {
                LogUtil.w(AppConfig.TAG, "Profile finalMask contained only banned fragment/noise masks, dropped")
            }
            if (cleanedFinalMask != null) {
                streamSettings.finalmask = cleanedFinalMask
            } else if (parsedFinalMask == null) {
                LogUtil.w("V2rayConfigManager", "Invalid finalMask JSON, keeping previously generated finalmask")
            }
        }
        return sni
    }

    /**
     * Configures TLS or REALITY security settings for an outbound connection.
     *
     * Sets up security-related parameters like certificates, fingerprints, and SNI.
     *
     * @param streamSettings The stream settings to configure
     * @param profileItem The profile containing security configuration
     * @param sniExt An external SNI value to use if the profile doesn't specify one
     */
    fun populateTlsSettings(streamSettings: OutboundBean.StreamSettingsBean, profileItem: ProfileItem, sniExt: String?) {
        val streamSecurity = profileItem.security.orEmpty()
        val configuredAlpn = profileItem.alpn?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
        // P1 invariants: ALPN per transport, TLS-only + verified certificate on CF, TFO always off.
        val invariants = TransportInvariantPolicy.normalize(
            transport = streamSettings.network,
            security = streamSecurity,
            flow = profileItem.flow,
            alpn = configuredAlpn,
            insecure = profileItem.insecure == true && profileItem.pinnedCA256.isNullOrEmpty(),
            tcpFastOpen = CoreSettings.source.bool(AppConfig.PREF_TCP_FAST_OPEN, false),
        )
        val allowInsecure = invariants.allowInsecure
        if (invariants.cloudflare) {
            val changed = allowInsecure != (profileItem.insecure == true && profileItem.pinnedCA256.isNullOrEmpty()) ||
                    (invariants.flow == null && !profileItem.flow.isNullOrBlank())
            if (changed) {
                LogUtil.i(
                    AppConfig.TAG,
                    "${profileItem.configType} '${profileItem.remarks}': CF invariants applied " +
                            "(${invariants.appliedRules.joinToString(", ")})"
                )
            }
        }
        val sni = if (profileItem.sni.isNullOrEmpty()) {
            when {
                sniExt.isNotNullEmpty() && Utils.isDomainName(sniExt) -> sniExt
                profileItem.server.isNotNullEmpty() && Utils.isDomainName(profileItem.server) -> profileItem.server
                else -> sniExt
            }
        } else {
            profileItem.sni
        }

        // C0.6: the security scheme always comes from the profile, never from the policy.
        streamSettings.security = streamSecurity.nullIfBlank()
        if (streamSettings.security == null) return
        val tlsSetting = OutboundBean.StreamSettingsBean.TlsSettingsBean(
            allowInsecure = allowInsecure,
            serverName = sni.nullIfBlank(),
            fingerprint = resolveFingerprint(profileItem),
            alpn = invariants.alpn,
            cipherSuites = profileItem.cipherSuites.nullIfBlank(),
            echConfigList = profileItem.echConfigList.nullIfBlank(),
            verifyPeerCertByName = profileItem.verifyPeerCertByName.nullIfBlank(),
            pinnedPeerCertSha256 = profileItem.pinnedCA256.nullIfBlank(),
            publicKey = profileItem.publicKey.nullIfBlank(),
            shortId = profileItem.shortId.nullIfBlank(),
            spiderX = profileItem.spiderX.nullIfBlank(),
            mldsa65Verify = profileItem.mldsa65Verify.nullIfBlank(),
        )
        if (streamSettings.security == AppConfig.TLS) {
            streamSettings.tlsSettings = tlsSetting
            streamSettings.realitySettings = null
        } else if (streamSettings.security == AppConfig.REALITY) {
            streamSettings.tlsSettings = null
            streamSettings.realitySettings = tlsSetting
        }

        if (profileItem.finalMask.isNullOrEmpty()) {
            updateOutboundFragment(streamSettings)
        }
    }

    /**
     * Former fragment/noise emitter — now a permanent kill switch (PERF hard ban).
     *
     * Fragmentation and UDP noise are never emitted in this fork: on Iranian mobile networks the former gets the
     * ClientHello dropped/reordered and the latter corrupts QUIC and Telegram voice. The settings keys still exist
     * (an upgraded install may carry `true`), so they are read only to log why nothing happened, and any mask that
     * a profile or a user-supplied JSON already carries is stripped by [FinalMaskSanitizer].
     *
     * @return always true; a banned mask is not an error condition.
     */
    private fun updateOutboundFragment(streamSettings: OutboundBean.StreamSettingsBean): Boolean {
        try {
            if (CoreSettings.source.bool(AppConfig.PREF_FRAGMENT_ENABLED, false) ||
                CoreSettings.source.bool(AppConfig.PREF_FRAGMENT_UDP_NOISE, false)
            ) {
                LogUtil.w(
                    AppConfig.TAG,
                    "Fragment/UDP-noise is permanently disabled in this build; the settings were ignored"
                )
            }
            when (val existing = streamSettings.finalmask) {
                is OutboundBean.StreamSettingsBean.FinalMaskBean ->
                    streamSettings.finalmask = FinalMaskSanitizer.sanitize(existing)

                is JsonObject -> streamSettings.finalmask = FinalMaskSanitizer.sanitize(existing)
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to enforce the fragment ban", e)
            return false
        }
        return true
    }

    private fun getServerAddress(profileItem: ProfileItem): String {
        if (Utils.isPureIpAddress(profileItem.server.orEmpty())) {
            return profileItem.server.orEmpty()
        }

        val domain = HttpUtil.toIdnDomain(profileItem.server.orEmpty())
        val resolveMethod = SettingsDefaults.outboundDomainResolveMethod(
            CoreSettings.source.string(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD)
        )
        if (resolveMethod != "2") {
            return domain
        }
        //Resolve and replace domain
        val resolvedIps = HttpUtil.resolveHostToIP(domain, CoreSettings.source.bool(AppConfig.PREF_PREFER_IPV6))
        if (resolvedIps.isNullOrEmpty()) {
            return domain
        }
        return resolvedIps.first()
    }

    fun updateOutboundFinalMask(streamSettings: OutboundBean.StreamSettingsBean, profileItem: ProfileItem) {
        val finalMask = profileItem.finalMask
        finalMask?.let {
            val parsedFinalMask = JsonUtil.parseString(profileItem.finalMask)
            val cleanedFinalMask = FinalMaskSanitizer.sanitize(parsedFinalMask)
            if (cleanedFinalMask != null) {
                streamSettings.finalmask = cleanedFinalMask
            } else {
                LogUtil.w("V2rayConfigManager", "Invalid finalMask JSON, keeping previously generated finalmask")
            }
        }
    }
}

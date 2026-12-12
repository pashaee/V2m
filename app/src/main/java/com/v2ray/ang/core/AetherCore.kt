package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.AetherEndpoint
import com.v2ray.ang.dto.AetherWarpKeys
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.AetherProtocol
import com.v2ray.ang.enums.AetherTor
import com.v2ray.ang.enums.AetherTransport

/**
 * One Aether core process, as the arguments it is started with and the listeners it holds.
 *
 * Aether has no config file: everything is a command-line argument, and an argument the binary does
 * not understand makes it exit. [arguments] is therefore built only from the options modelled in
 * [com.v2ray.ang.enums] and validated here; [problem] names the first reason these arguments cannot
 * describe a working tunnel, and a core with a problem is never started.
 *
 * Two profiles with the same [identity] are the same process, which is how one Aether core serves
 * several profiles and routing targets at once.
 */
data class AetherCore(
    val arguments: List<String>,
    val socksPort: Int = AppConfig.PORT_AETHER_SOCKS.toInt(),
    val torPort: Int? = null,
    /** The peer the tunnel is pinned to, when these arguments name one. */
    val peer: AetherEndpoint? = null,
    /** WARP identity the configuration pinned; recorded only, see [com.v2ray.ang.dto.AetherWarpKeys]. */
    val pinnedKeys: AetherWarpKeys? = null,
    val problem: String? = null,
) {

    /**
     * The loopback port the app dials.
     *
     * The core's own listener carries the tunnel's exit; with `--tor` it adds a second listener that
     * comes out of Tor, and that second one is the reason the mode was chosen, so it is what the app
     * reaches.
     */
    val dialPort: Int get() = torPort ?: socksPort

    /** Stable identity of the process: same arguments, same core. */
    fun identity(): String = arguments.joinToString("\u0000")

    companion object {

        /**
         * Builds the core a profile describes.
         *
         * A profile with no endpoint is valid: the core discovers one itself, which is what
         * WARP-first profiles rely on.
         */
        fun of(
            profileItem: ProfileItem,
            socksPort: Int = AppConfig.PORT_AETHER_SOCKS.toInt(),
            torPort: Int = AppConfig.PORT_AETHER_TOR.toInt(),
        ): AetherCore {
            val protocol = AetherProtocol.fromString(profileItem.aetherProtocol)
            val transport = AetherTransport.fromString(profileItem.aetherTransport)
            val tor = AetherTor.fromString(profileItem.aetherTor)
            val endpoint = endpointOf(profileItem)

            val problem = when {
                endpoint == null && hasPartialEndpoint(profileItem) ->
                    "Aether endpoint '${profileItem.server.orEmpty()}:${profileItem.serverPort.orEmpty()}' " +
                            "is not a valid host and port"

                // PERF-11: the Tor PT binary is not shipped in this build. The profile still loads (no crash) and
                // says why it cannot start, instead of silently dropping the user's anonymity chain.
                !tor.supportedInThisBuild ->
                    "Aether Tor mode '${tor.type}' is not supported in this build " +
                            "(the Tor transport binary is not bundled); set tor=off to use WARP"

                tor.reachesTorDirectly && !protocol.overMasque ->
                    "Tor can carry the tunnel only over MASQUE: " +
                            "'${tor.type}' does not work with '${protocol.type}'"

                else -> null
            }

            return AetherCore(
                arguments = buildArguments(protocol, transport, endpoint, tor),
                socksPort = socksPort,
                torPort = if (tor == AetherTor.CHAIN || tor == AetherTor.REVERSE) torPort else null,
                peer = endpoint,
                problem = problem,
            )
        }

        /**
         * Builds the core a MASQUE outbound of a Custom JSON describes.
         *
         * Such a config carries a `"protocol": "masque"` outbound Xray itself cannot load; the app
         * replaces it with a loopback SOCKS outbound and runs the same tunnel here instead, so what
         * the config said about its endpoint and ALPN is carried over unchanged.
         *
         * A peer is pinned only when it is an address the core can read — an IP and a port. A
         * hostname is not one, and does not need to be: with no peer the core discovers an endpoint
         * itself, which is how a WARP-first tunnel works anyway.
         */
        fun ofMasque(
            address: String?,
            port: Int?,
            transport: AetherTransport = AetherTransport.HTTP3,
            keys: AetherWarpKeys? = null,
            socksPort: Int = AppConfig.PORT_AETHER_SOCKS.toInt(),
        ): AetherCore {
            val endpoint = AetherEndpoint.of(address, port?.toString())

            val problem = if (port != null && port !in 1..65535) {
                "MASQUE endpoint port '$port' is not a valid port"
            } else {
                null
            }

            return AetherCore(
                arguments = buildArguments(AetherProtocol.MASQUE, transport, endpoint, AetherTor.OFF),
                socksPort = socksPort,
                peer = endpoint,
                pinnedKeys = keys,
                problem = problem,
            )
        }

        /**
         * The peer the tunnel is pinned to, when the profile names one.
         *
         * `null` means either "discover an endpoint" or "the endpoint is broken"; [hasPartialEndpoint]
         * tells the two apart.
         */
        fun endpointOf(profileItem: ProfileItem): AetherEndpoint? {
            val host = profileItem.server?.takeIf { it.isNotBlank() } ?: return null
            val port = profileItem.serverPort?.takeIf { it.isNotBlank() } ?: return null
            return AetherEndpoint.of(host, port)
        }

        private fun hasPartialEndpoint(profileItem: ProfileItem): Boolean =
            !profileItem.server.isNullOrBlank() || !profileItem.serverPort.isNullOrBlank()

        private fun buildArguments(
            protocol: AetherProtocol,
            transport: AetherTransport,
            endpoint: AetherEndpoint?,
            tor: AetherTor,
        ): List<String> = buildList {
            add(protocol.argument)
            // --h2 selects the MASQUE carrier's transport; it means nothing to a WireGuard tunnel.
            if (protocol.overMasque) {
                transport.argument?.let(::add)
            }
            endpoint?.let {
                add("--peer")
                add(it.toString())
            }
            tor.argument?.let(::add)
        }
    }
}

package com.v2ray.ang.enums

/**
 * The Aether core's command-line vocabulary that this app can vouch for.
 *
 * Aether is configured entirely through arguments, and an argument the bundled binary does not know
 * makes it exit at startup. So only the options whose flag is documented for the core we ship are
 * modelled here; every other knob a PattNG profile or link carries is ignored on import and the core
 * applies its own default, which keeps such a profile usable instead of broken.
 *
 * Options deliberately **not** modelled for that reason: scan mode, obfuscation profile, Psiphon
 * mode, TLS fingerprint presets and IP-version selection.
 */

/**
 * Which tunnel the core builds, named the way it names it on the command line.
 *
 * [type] is what a profile and an `aether://` link hold; [argument] is what the process is started
 * with.
 */
enum class AetherProtocol(val type: String, val argument: String) {
    /** Plain WireGuard (WARP). */
    WIREGUARD("wg", "--wg"),

    /** MASQUE over HTTP/3, or HTTP/2 with [AetherTransport.HTTP2]. */
    MASQUE("masque", "--masque"),

    /** WireGuard carried inside MASQUE, so the exit address differs from the MASQUE edge. */
    GOOL("gool", "--gool"),

    /** WireGuard carried inside WireGuard: two hops, the older `gool`. */
    GOOL_CLASSIC("gool-classic", "--gool-classic"),

    /** MASQUE carried inside MASQUE. */
    MIM("mim", "--mim");

    /** Whether MASQUE carries the tunnel, which then uses the MASQUE transport and fragmentation. */
    val overMasque: Boolean get() = this == MASQUE || this == MIM || this == GOOL

    /** Whether the tunnel is two hops, an outer and an inner one, in place of one endpoint. */
    val twoHops: Boolean get() = this == GOOL || this == GOOL_CLASSIC || this == MIM

    companion object {
        /** The protocol [type] names, WireGuard when it names none this app knows. */
        fun fromString(type: String?): AetherProtocol {
            val token = type?.trim().orEmpty()
            return entries.firstOrNull { it.type.equals(token, ignoreCase = true) }
                ?: entries.firstOrNull { it.argument.trimStart('-').equals(token, ignoreCase = true) }
                ?: WIREGUARD
        }
    }
}

/** The transport the core carries MASQUE over; HTTP/3 unless a profile says otherwise. */
enum class AetherTransport(val type: String, val argument: String?) {
    HTTP3("h3", null),
    HTTP2("h2", "--h2");

    companion object {
        fun fromString(type: String?): AetherTransport {
            val token = type?.trim().orEmpty()
            return entries.firstOrNull { it.type.equals(token, ignoreCase = true) } ?: HTTP3
        }
    }
}

/**
 * Where Tor stands in the tunnel, named the way the core names it.
 *
 * Tor carries TCP only, so [REVERSE] — the tunnel reached *through* Tor — needs MASQUE over HTTP/2
 * and is refused for `--wg` and `--gool-classic`.
 */
enum class AetherTor(val type: String, val argument: String?) {
    /** No Tor. */
    OFF("off", null),

    /** The tunnel carries Tor: WARP first, Tor second, so the exit address is a Tor exit. */
    CHAIN("chain", "--tor"),

    /** Tor carries the tunnel: Tor first, WARP second, so the exit address is a WARP one. */
    REVERSE("reverse", "--tor-reverse"),

    /** No WARP: the app dials Tor itself. */
    ONLY("only", "--tor-only");

    /** Whether this mode dials out of Tor rather than through the tunnel, which needs HTTP/2. */
    val reachesTorDirectly: Boolean get() = this == REVERSE || this == ONLY

    /**
     * Whether this build can actually run the mode (PERF-11).
     *
     * The Tor pluggable-transport binary (`liblyrebird.so`, ~15 MB per ABI) is no longer shipped: it was the single
     * largest avoidable payload and Tor is not the path this fork optimises. Every enum value is kept so a stored
     * profile still *parses*; using a removed mode is reported instead of crashing.
     */
    val supportedInThisBuild: Boolean get() = this == OFF

    companion object {
        fun fromString(type: String?): AetherTor {
            val token = type?.trim().orEmpty()
            return entries.firstOrNull { it.type.equals(token, ignoreCase = true) }
                ?: entries.firstOrNull { it.argument?.trimStart('-').equals(token, ignoreCase = true) }
                ?: OFF
        }
    }
}

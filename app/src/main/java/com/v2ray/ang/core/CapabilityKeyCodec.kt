package com.v2ray.ang.core

/**
 * Key scheme for capability verdicts (ME-17).
 *
 * The bundled core is a custom `libgojni.so` that changes between releases, so a verdict learned against one
 * build says nothing about the next one. Every verdict is therefore keyed by the core version that produced it:
 *
 * ```
 * core-cap@<core-version>@<capability>
 * ```
 *
 * A verdict whose version differs from the running core is treated as *unknown* (re-probe), never as
 * "supported"/"unsupported". This is what stops a `.so` swap from silently inheriting an optimistic verdict that
 * no longer holds.
 *
 * Pure on purpose: the MMKV read/write lives in [CoreConfigCapabilities], so the encode/parse rules can be tested
 * on a plain JVM.
 */
internal object CapabilityKeyCodec {

    /** Prefix shared with the legacy (unversioned) keys, which are ignored on read. */
    const val PREFIX = "core-cap"

    private const val SEPARATOR = '@'

    /** Placeholder used when the version could not be read (the native library is not loaded yet). */
    const val UNKNOWN_VERSION = "unknown"

    /** Capability identifiers. A name is stable across core versions; the version lives in the key. */
    const val CAP_DNS_QUERY_STRATEGY = "dns-query-strategy"
    const val CAP_VLESS_UDP443 = "vless-udp443"
    const val CAP_MUX_XUDP = "mux-xudp"
    const val CAP_CONGESTION_BBR = "congestion-bbr"
    const val CAP_XHTTP_XMUX = "xhttp-xmux"

    /**
     * DECOY phase: the core understands the `Decoy222.*` dialect of `sockopt.dialMode`.
     *
     * A core that does not know the name rejects the whole config at load time
     * (`unsupported dialMode: Decoy222.auto.…`), so this verdict is never optimistic — it is only `true`
     * when the bundled `libgojni.so` proved it carries the dialect.
     */
    const val CAP_DECOY222 = "decoy222"

    /** All capabilities the app can probe today. */
    val ALL = listOf(
        CAP_DNS_QUERY_STRATEGY,
        CAP_VLESS_UDP443,
        CAP_MUX_XUDP,
        CAP_CONGESTION_BBR,
        CAP_XHTTP_XMUX,
        CAP_DECOY222,
    )

    /** Builds the storage key for one verdict. */
    fun key(version: String?, name: String): String =
        "$PREFIX$SEPARATOR${sanitizeVersion(version)}$SEPARATOR$name"

    /** Parses a stored key; `null` for anything that is not a versioned capability key. */
    fun parse(key: String): Pair<String, String>? {
        val parts = key.split(SEPARATOR)
        if (parts.size != 3 || parts[0] != PREFIX) return null
        val version = parts[1].takeIf { it.isNotEmpty() } ?: return null
        val name = parts[2].takeIf { it.isNotEmpty() } ?: return null
        return version to name
    }

    /** True when the key belongs to the running core version. */
    fun isCurrent(key: String, version: String?): Boolean =
        parse(key)?.first == sanitizeVersion(version)

    /**
     * Normalises a version string.
     *
     * Core versions look like `26.3.27`; anything blank / `Unknown` (the value the native probe returns before
     * the library is usable) collapses to [UNKNOWN_VERSION] so the key is still well formed.
     */
    fun sanitizeVersion(version: String?): String {
        val trimmed = version?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("unknown", ignoreCase = true)) return UNKNOWN_VERSION
        // Keep the key parser unambiguous and log-friendly.
        return trimmed.replace(SEPARATOR, '-').replace(Regex("\\s+"), "-")
    }
}

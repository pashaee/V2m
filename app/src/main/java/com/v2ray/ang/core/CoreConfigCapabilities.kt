package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil

/**
 * Remembers which *unproven* config knobs the bundled core actually accepts.
 *
 * The capability audit (`CORE_CAPABILITY_AUDIT.md`) proves most keys by their presence in `libgojni.so`, but a few
 * values can only be proven by trying them (`dns.queryStrategy` = "UseIPv4"/"UseIP", the `-udp443` flow variant,
 * `mux.xudpConcurrency`, `bbr`, xhttp `xmux`). They are emitted optimistically once; if the core refuses to start
 * with them, the capability is marked unsupported and the config is rebuilt without them, so a profile never stays
 * in a state where it cannot connect.
 *
 * **Version keyed (ME-17):** every verdict is stored under [CapabilityKeyCodec.key] with the core version that
 * produced it. The bundled core is a custom `.so`, so a verdict from build N must never be trusted by build N+1 —
 * a mismatch reads as "never tried" and the capability is re-probed. Legacy unversioned keys are ignored on read.
 *
 * State is stored in MMKV, therefore shared by the UI process, the daemon and the `:bg` worker, and it survives
 * restarts.
 */
internal object CoreConfigCapabilities {

    private const val SUPPORTED = "supported"
    private const val UNSUPPORTED = "unsupported"

    /**
     * The core version the verdicts are keyed by.
     *
     * Read from MMKV rather than `CoreNativeManager.cachedVersion()` on purpose: touching that object can trigger
     * the native library load, and config generation also runs in the UI process where the `.so` must stay unloaded.
     * The daemon caches the version at start-up ([AppConfig.PREF_CORE_VERSION]).
     */
    fun currentVersion(): String = CapabilityKeyCodec.sanitizeVersion(
        try {
            MmkvManager.decodeSettingsString(AppConfig.PREF_CORE_VERSION)
        } catch (e: Exception) {
            null
        }
    )

    /** `null` means "never tried **against this core version**". */
    fun isSupported(name: String): Boolean? = read(name)

    fun markSupported(name: String, supported: Boolean) = write(name, supported)

    /** True when a verdict exists for the running core version (used by the diagnostic screen). */
    fun isKnown(name: String): Boolean = isSupported(name) != null

    // ── Typed accessors used by the config builders ────────────────────────────────────────────────────────────

    /** `null` means "never tried". */
    fun isDnsQueryStrategySupported(): Boolean? = isSupported(CapabilityKeyCodec.CAP_DNS_QUERY_STRATEGY)

    fun markDnsQueryStrategy(supported: Boolean) =
        markSupported(CapabilityKeyCodec.CAP_DNS_QUERY_STRATEGY, supported)

    /** `null` means "never tried". */
    fun isVlessUdp443Supported(): Boolean? = isSupported(CapabilityKeyCodec.CAP_VLESS_UDP443)

    fun markVlessUdp443(supported: Boolean) =
        markSupported(CapabilityKeyCodec.CAP_VLESS_UDP443, supported)

    /**
     * `null` means "no build bound / never probed for this core build".
     *
     * Unlike the two knobs above this verdict is **not** emitted optimistically: a core that does not know
     * `Decoy222.*` rejects the whole config, so the app only writes the dialMode once this reads `true`.
     *
     * Keyed by the *build identity* rather than the version alone: [bindDecoyBuild] is called by the probe with
     * `version:updateTime:fileLength`, so a same-version reinstall does not inherit an answer. Without a bound
     * dependency the answer is always `null`.
     */
    fun isDecoy222Supported(): Boolean? {
        val key = decoyKey ?: return null
        if (rejectedKey == key) return false
        return runCatching {
            when (MmkvManager.decodeSettingsString(key)) {
                SUPPORTED -> true
                UNSUPPORTED -> false
                else -> null
            }
        }.getOrNull()
    }

    fun markDecoy222(supported: Boolean) {
        val key = decoyKey ?: return
        // A rejected build stays rejected for the rest of this process even when the write below fails.
        if (!supported) rejectedKey = key
        if (supported && rejectedKey == key) return
        runCatching { MmkvManager.encodeSettings(key, if (supported) SUPPORTED else UNSUPPORTED) }
    }

    /** The core build the decoy verdict is keyed to; the probe sets it, a failed probe clears it. */
    @Volatile
    private var decoyKey: String? = null

    @Volatile
    private var rejectedKey: String? = null

    fun bindDecoyBuild(identity: String?) {
        decoyKey = identity?.let { CapabilityKeyCodec.key(it, CapabilityKeyCodec.CAP_DECOY222) }
    }

    /**
     * `true` only when the running core proved it accepts the key.
     *
     * Used by the adaptive engine, which must never emit a key on a guess: `null` (never tried) and `false`
     * (refused) both mean "do not emit".
     */
    fun isSupportedStrictly(name: String): Boolean = isSupported(name) == true

    // ── Storage ───────────────────────────────────────────────────────────────────────────────────────────────

    private fun read(name: String): Boolean? = try {
        when (MmkvManager.decodeSettingsString(CapabilityKeyCodec.key(currentVersion(), name))) {
            SUPPORTED -> true
            UNSUPPORTED -> false
            else -> null
        }
    } catch (e: Exception) {
        // Never let capability bookkeeping break config generation.
        null
    }

    private fun write(name: String, supported: Boolean) {
        try {
            val version = currentVersion()
            val key = CapabilityKeyCodec.key(version, name)
            MmkvManager.encodeSettings(key, if (supported) SUPPORTED else UNSUPPORTED)
            LogUtil.i(AppConfig.TAG, "CoreConfigCapabilities: $name = $supported (core $version)")
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "CoreConfigCapabilities: failed to persist $name", e)
        }
    }
}

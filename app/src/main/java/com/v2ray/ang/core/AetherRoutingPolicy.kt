package com.v2ray.ang.core

import com.v2ray.ang.enums.EConfigType

/**
 * The user-triggered Aether policy (W3 / this phase's replacement for the earlier "Aether offload" idea).
 *
 * **Aether runs only because the user chose it.** The `libaether.so` process is started by the profile lifecycle
 * (an `AETHER` profile, or a custom JSON whose `masque` outbound the app converts), never by the adaptive engine and
 * never as a fallback. Everything below follows from that one rule:
 *
 * - no media→Aether rule, no ranking/policy-group fallback to Aether, no availability probe that would spawn it in
 *   the background; `aetherMode` is **not** a tuning parameter any more (it was removed from `TuningPolicy.Param`),
 * - while an Aether outbound is the active one, **UDP is blocked**: Aether's listener is a SOCKS5 proxy, and letting
 *   QUIC/DNS-over-UDP/voice enter it is neither supported nor desirable,
 * - while an Aether outbound is the active one, **DNS must not be hijacked into it**: the dns-module rule targets a
 *   non-Aether path (direct/domestic). This is a documented, temporary limitation until a DNS-over-Aether design
 *   exists; the alternative (queries silently dropped by the proxy) is worse.
 *
 * The CR-06 reaper (PID file + same-UID `/proc` check + kill) is unaffected: cleaning up an orphan is not traffic and
 * never spawns anything.
 */
internal object AetherRoutingPolicy {

    /** The outbound tag Aether profiles are published under (`proxy`), i.e. the SOCKS outbound to the local core. */
    const val AETHER_IS_SELECTABLE = true

    /** True when the profile the user selected is an Aether one. */
    fun isAetherActive(activeType: EConfigType?): Boolean = activeType == EConfigType.AETHER

    /** True when any resolved outbound of this config is an Aether profile. */
    fun isAetherActive(types: Iterable<EConfigType?>): Boolean = types.any { it == EConfigType.AETHER }

    /** What the guard must add to the executable routing. */
    data class Guards(
        /** Block UDP entirely: the Aether listener is a TCP SOCKS proxy. */
        val blockAllUdp: Boolean,
        /** Send DNS to a non-Aether path instead of the proxy outbound. */
        val dnsToNonAether: Boolean,
        /** Refuse to build a media→Aether rule (kept as an explicit, testable "never"). */
        val allowMediaOffload: Boolean,
    )

    fun guards(aetherActive: Boolean): Guards = if (aetherActive) {
        Guards(blockAllUdp = true, dnsToNonAether = true, allowMediaOffload = false)
    } else {
        Guards(blockAllUdp = false, dnsToNonAether = false, allowMediaOffload = false)
    }

    /**
     * The tag a DNS query must use while [aetherActive].
     *
     * `direct` keeps the resolver local; the core still resolves through the system/domestic resolver, which is what
     * the tunnel's own bootstrap already uses (`DnsBootstrapPolicy`).
     */
    fun dnsOutboundTag(aetherActive: Boolean, proxyTag: String, directTag: String): String =
        if (aetherActive) directTag else proxyTag

    /**
     * Never true, in any mode: Aether is not a routing target the engine may pick.
     *
     * Expressed as a function so the rule is enforced (and testable) rather than a comment.
     */
    fun allowsAutomaticAetherTarget(): Boolean = false
}

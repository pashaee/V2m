package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig

/**
 * The UDP/443 (QUIC) routing decision (PERF-06, phase-3 priority).
 *
 * Cloudflare only proxies HTTP(S)/WS/gRPC, so a QUIC flow to a CF-fronted profile can never be carried by it: it
 * either dies in the carrier or leaves the tunnel unproxied. Forcing Instagram/Facebook onto TCP/TLS is therefore a
 * *global* rule on those profiles, not a preference — while the user may still override it explicitly (with a
 * warning in the log), because a domestic QUIC service may be worth keeping on the direct path.
 *
 * **Priority, highest first (verified against the emitted table):**
 * 1. the Aether guard — `udp → block` for *every* UDP flow, emitted before every destination rule
 *    (`CoreConfigManager.appendUdpGuards`); it supersedes this preference entirely, because the Aether listener is a
 *    TCP SOCKS proxy and cannot carry UDP at all,
 * 2. the stored `pref_quic_policy` — absent/empty/`auto`/unknown fall through to the CF default below; `block` and
 *    `direct` emit their rule **before** the Telegram/Instagram/user rules, so they also win over those,
 * 3. the CF default — a TLS-secured CDN transport with `auto` gets `udp/443 → block` in the same early position,
 * 4. user rulesets and the Telegram/Instagram pre-rules — a *destination-only* row (the seeded `X/Twitter Proxy`,
 *    `geoip:ir → direct`, a Telegram CIDR) is **not** an explicit QUIC exception and no longer shadows 1–3
 *    (decision 2c). The only aware product choice that can allow QUIC on a CF profile is `proxy` in the QUIC row,
 * 5. the IPv6 drop and, last, the implicit catch-all (`outbounds[0]`).
 *
 * The explicit `proxy` value emits no rule, which restores the pre-phase-3 behaviour for UDP/443 (destination rules
 * decide). Installs that stored `proxy` before this build therefore keep exactly what they had; they must re-select
 * `auto` to get the automatic policy (the settings row's summary now says so).
 *
 * **CF detection is a heuristic, not proof.** [TransportInvariantPolicy.isCloudflareProfile] is "CDN-carriable
 * transport + TLS"; TLS, port 443, ALPN or fingerprint alone are not evidence of Cloudflare and no classifier is
 * invented here. A self-hosted `ws`/`grpc` node behind plain TLS is indistinguishable from a CF edge by these fields
 * alone, so it would also get the block — `proxy` in the QUIC row is the documented escape hatch. An explicit
 * "this profile is CF" flag does not exist in the profile format, which is why the heuristic and its risk are
 * recorded in the phase-3 report.
 */
internal object QuicRoutingPolicy {

    /**
     * "Never chosen explicitly" — the value the UI shows for a fresh install.
     *
     * This must stay the *default*: the Cloudflare profile gets the UDP/443 block only while the stored value is
     * unset/auto. Seeding `proxy` here (as `SettingsManager.ensureDefaultSettings` used to) turned "unset" into an
     * explicit override and silently disabled the block on every fresh install.
     */
    const val POLICY_AUTO = "auto"

    const val POLICY_PROXY = "proxy"
    const val POLICY_BLOCK = "block"
    const val POLICY_DIRECT = "direct"

    enum class Action { PROXY, BLOCK, DIRECT }

    /**
     * Resolves the action for one config build.
     *
     * @param userPolicy      the stored `pref_quic_policy`; `null`/`auto` means "never chosen", which is what makes
     *                        the CF default apply
     * @param cloudflareProfile whether the active profile is a TLS-secured CDN transport
     */
    fun actionFor(userPolicy: String?, cloudflareProfile: Boolean): Action =
        when (userPolicy?.trim()?.lowercase()) {
            POLICY_BLOCK -> Action.BLOCK
            POLICY_DIRECT -> Action.DIRECT
            POLICY_PROXY -> Action.PROXY
            // Unset, "auto" (or a value from a future build): the CF default wins, everything else keeps proxying.
            else -> if (cloudflareProfile) Action.BLOCK else Action.PROXY
        }

    /** True when the stored choice overrides the CF default; used for the one-time warning. */
    fun isExplicitOverride(userPolicy: String?, cloudflareProfile: Boolean): Boolean =
        cloudflareProfile && userPolicy?.trim()?.lowercase() in setOf(POLICY_PROXY, POLICY_DIRECT)

    /** The routing rule for [action], or `null` when the QUIC path must stay untouched. */
    fun ruleFor(action: Action): V2rayConfig.RoutingBean.RulesBean? = when (action) {
        Action.BLOCK -> V2rayConfig.RoutingBean.RulesBean(
            network = "udp",
            port = "443",
            outboundTag = AppConfig.TAG_BLOCKED,
        )

        Action.DIRECT -> V2rayConfig.RoutingBean.RulesBean(
            network = "udp",
            port = "443",
            outboundTag = AppConfig.TAG_DIRECT,
        )

        Action.PROXY -> null
    }
}

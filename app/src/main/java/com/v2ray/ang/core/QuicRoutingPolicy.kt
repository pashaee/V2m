package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig

/**
 * The UDP/443 (QUIC) routing decision (PERF-06).
 *
 * Cloudflare only proxies HTTP(S)/WS/gRPC, so a QUIC flow to a CF-fronted profile can never be carried by it: it
 * either dies in the carrier or leaves the tunnel unproxied. Forcing Instagram/Facebook onto TCP/TLS is therefore a
 * *global* rule on those profiles, not a preference — while the user may still override it explicitly (with a
 * warning in the log), because a domestic QUIC service may be worth keeping on the direct path.
 *
 * The rule is emitted into the executable routing JSON, not merely kept as a flag, and it is placed **after** the
 * user/aether media rules so an explicit media carve-out still wins (see `CoreConfigManager.configureRouting`).
 */
internal object QuicRoutingPolicy {

    const val POLICY_PROXY = "proxy"
    const val POLICY_BLOCK = "block"
    const val POLICY_DIRECT = "direct"

    enum class Action { PROXY, BLOCK, DIRECT }

    /**
     * Resolves the action for one config build.
     *
     * @param userPolicy      the stored `pref_quic_policy`; `null` means "never chosen", which is what makes the
     *                        CF default apply
     * @param cloudflareProfile whether the active profile is a TLS-secured CDN transport
     */
    fun actionFor(userPolicy: String?, cloudflareProfile: Boolean): Action =
        when (userPolicy?.trim()?.lowercase()) {
            POLICY_BLOCK -> Action.BLOCK
            POLICY_DIRECT -> Action.DIRECT
            POLICY_PROXY -> Action.PROXY
            // Unset (or a value from a future build): the CF default wins, everything else keeps proxying QUIC.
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

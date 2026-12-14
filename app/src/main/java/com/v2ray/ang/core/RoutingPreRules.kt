package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig

/**
 * C2 wiring: the executable routing pre-rules, the UDP guards and the IPv6 tail, kept pure so their order can be
 * unit-tested.
 *
 * Required order (phase-3 decision, see `audit-v2m/remediation/vless-mobile-policy-final.md`):
 * 1. the dns-module rules are inserted at index 0 later in the build (`configureDns`/`configureLocalDns`), so they
 *    stay ahead of everything below and the internal DNS dispatch cannot loop,
 * 2. **UDP guards** ([headRules]): the Aether blanket UDP block, or the QUIC/UDP-443 rule when the resolved action is
 *    block/direct. They must win over destination rules: a destination-only proxy ruleset for Instagram/Telegram/X is
 *    *not* an explicit QUIC exception (decision 2c), so it must not shadow the CF block,
 * 3. Telegram + Instagram/Meta (proxy, never Aether, never direct),
 * 4. user rulesets,
 * 5. the IPv6 drop ([ipv6TailRules]) and then the catch-all (implicit `outbounds[0]`).
 *
 * Telegram carries no SNI (MTProto), so it must be matched by IP; Instagram/Meta is matched by domain.
 */
internal object RoutingPreRules {

    /** Instagram + the Meta CDNs its app actually talks to (fbcdn/cdninstagram/scontent). */
    val INSTAGRAM_DOMAINS = listOf(
        "geosite:instagram",
        "domain:instagram.com",
        "domain:cdninstagram.com",
        "domain:fbcdn.net",
        "domain:scontent.fbcdn.net",
    )

    fun telegramRules(): List<V2rayConfig.RoutingBean.RulesBean> = listOf(
        // Two rules on purpose: a replaced geoip.dat without the TELEGRAM category must not take the
        // explicit CIDR rule down with it.
        V2rayConfig.RoutingBean.RulesBean(
            ip = arrayListOf("geoip:telegram"),
            outboundTag = AppConfig.TAG_PROXY,
        ),
        V2rayConfig.RoutingBean.RulesBean(
            ip = ArrayList(AppConfig.TELEGRAM_CIDRS),
            outboundTag = AppConfig.TAG_PROXY,
        ),
    )

    fun instagramRules(): List<V2rayConfig.RoutingBean.RulesBean> = listOf(
        V2rayConfig.RoutingBean.RulesBean(
            domain = ArrayList(INSTAGRAM_DOMAINS),
            outboundTag = AppConfig.TAG_PROXY,
        ),
    )

    /** Telegram + Instagram pre-rules, in the order they must win over user/direct rules. */
    fun preRules(telegramEnabled: Boolean): List<V2rayConfig.RoutingBean.RulesBean> = buildList {
        if (telegramEnabled) addAll(telegramRules())
        addAll(instagramRules())
    }

    /**
     * The UDP guards, emitted **before** every destination rule.
     *
     * Two mutually exclusive shapes:
     * - Aether active: one blanket `udp → block`. The Aether listener is a TCP SOCKS proxy, so letting Telegram or
     *   Instagram UDP reach it would be a silent failure (the old tail order did exactly that); the guard now wins
     *   over the pre-rules, and no QUIC duplicate is added because every UDP flow is already dropped.
     * - otherwise: the QUIC/UDP-443 rule for the resolved action (`block` on a CF profile with `auto`, or the user's
     *   explicit `block`/`direct`), or nothing when the action is `proxy`.
     */
    fun headRules(
        aetherActive: Boolean,
        quicAction: QuicRoutingPolicy.Action,
    ): List<V2rayConfig.RoutingBean.RulesBean> = buildList {
        if (aetherActive) {
            add(
                V2rayConfig.RoutingBean.RulesBean(
                    network = "udp",
                    outboundTag = AppConfig.TAG_BLOCKED,
                )
            )
        } else {
            QuicRoutingPolicy.ruleFor(quicAction)?.let { add(it) }
        }
    }

    /**
     * The only rule left at the end of the table: the IPv6 drop.
     *
     * It is deliberately **not** moved to the front with the UDP guards: `::/0` matches every IPv6 flow, so putting
     * it before the pre-rules/rulesets would take Telegram/Instagram/X over IPv6 away from their own rules. It only
     * has to lose against the DNS dispatch (index 0) and win over nothing else, which is what the tail gives it.
     */
    fun ipv6TailRules(blockIpv6: Boolean): List<V2rayConfig.RoutingBean.RulesBean> =
        if (blockIpv6) {
            listOf(
                V2rayConfig.RoutingBean.RulesBean(
                    network = "tcp,udp",
                    ip = arrayListOf("::/0"),
                    outboundTag = AppConfig.TAG_BLOCKED,
                )
            )
        } else {
            emptyList()
        }
}

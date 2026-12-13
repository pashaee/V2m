package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig

/**
 * C2 wiring: the executable routing pre-rules and tail, kept pure so their order can be unit-tested.
 *
 * Required order (G1.4):
 * 1. the dns-module rule is inserted at index 0 by `configureDns`,
 * 2. Telegram + Instagram/Meta (proxy, never Aether, never direct),
 * 3. user rulesets,
 * 4. tail: while Aether is active a blanket UDP block **and return** (no QUIC duplicate); otherwise the
 *    QUIC/UDP-443 rule and the IPv6 drop,
 * 5. the catch-all (already last in the template).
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
     * The tail rules.
     *
     * While Aether is active the only tail rule is the blanket UDP block; adding the CF QUIC block on top would
     * be a duplicate and the IPv6 drop is pointless once every UDP flow is already dropped.
     */
    fun tailRules(
        aetherActive: Boolean,
        quicAction: QuicRoutingPolicy.Action,
        blockIpv6: Boolean,
    ): List<V2rayConfig.RoutingBean.RulesBean> {
        if (aetherActive) {
            return listOf(
                V2rayConfig.RoutingBean.RulesBean(
                    network = "udp",
                    outboundTag = AppConfig.TAG_BLOCKED,
                )
            )
        }
        return buildList {
            QuicRoutingPolicy.ruleFor(quicAction)?.let { add(it) }
            if (blockIpv6) {
                add(
                    V2rayConfig.RoutingBean.RulesBean(
                        network = "tcp,udp",
                        ip = arrayListOf("::/0"),
                        outboundTag = AppConfig.TAG_BLOCKED,
                    )
                )
            }
        }
    }
}

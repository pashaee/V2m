package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.RulesetItem

/**
 * The routing rulesets a fresh install is seeded with (and that "restore defaults" re-installs).
 *
 * They are **user-editable rows**, not code-level rules, which is the whole point: X/Twitter coverage belongs here
 * and not inside [RoutingPreRules], so the user can disable, reorder or delete it without a build. The executable
 * order stays what [CoreConfigManager.configureRouting] documents:
 *
 * 1. Telegram (IP) + Instagram/Meta (domain) pre-rules — always proxy,
 * 2. these rows, in list order,
 * 3. the QUIC/UDP-443 block and the IPv6 drop,
 * 4. no explicit catch-all: an unmatched flow falls through to `outbounds[0]` (the proxy outbound).
 *
 * **Why an explicit X/Twitter row at all** (the catch-all already proxies it): the seeded list also contains
 * `geoip:ir`/`geoip:cn`/`geoip:ru` → direct rows. A CDN address that ends up in one of those categories would move
 * X to the direct path without any visible reason. A domain rule placed *before* the direct rows pins the app's
 * heavy traffic (Instagram/Telegram/X) to the proxy regardless of how the geo databases are updated.
 *
 * `geosite:twitter` is emitted together with the explicit domains for the same reason Telegram gets
 * `geoip:telegram` *and* the CIDR list: a replaced geo asset must not take the rule down.
 */
internal object DefaultRulesets {

    /** Remarks shown in the routing screen; the value is user-facing, not a key. */
    const val X_REMARKS = "X/Twitter Proxy"

    /**
     * Suffix domains of the X/Twitter clients (api, media and link-shortener included).
     *
     * `domain:` matches the name and every subdomain, so `twimg.com` covers `abs.`/`video.`/`pbs.`.
     */
    val X_DOMAINS = listOf(
        "geosite:twitter",
        "domain:x.com",
        "domain:twitter.com",
        "domain:t.co",
        "domain:twimg.com",
    )

    /** The seeded X/Twitter rule (proxy, enabled, before the direct rows). */
    fun xRule(): RulesetItem = RulesetItem(
        remarks = X_REMARKS,
        domain = ArrayList(X_DOMAINS),
        outboundTag = AppConfig.TAG_PROXY,
        enabled = true,
    )

    /**
     * The full default list, in emission order.
     *
     * `id` is left blank on purpose: [com.v2ray.ang.ui.routing.RoutingSettingsViewModel.reload] assigns UUIDs to
     * blank ids on the next read, so both the install-time seed and the "restore defaults" button produce rows
     * with stable identities without duplicating that logic here.
     */
    fun v2mDefaults(): MutableList<RulesetItem> = mutableListOf(
        xRule(),
        RulesetItem(remarks = "Iran IP Direct", ip = listOf("geoip:ir"), outboundTag = AppConfig.TAG_DIRECT),
        RulesetItem(remarks = "China IP Direct", ip = listOf("geoip:cn"), outboundTag = AppConfig.TAG_DIRECT),
        RulesetItem(remarks = "Russia IP Direct", ip = listOf("geoip:ru"), outboundTag = AppConfig.TAG_DIRECT),
        RulesetItem(
            remarks = "Block Porn",
            domain = listOf("geosite:category-porn"),
            outboundTag = AppConfig.TAG_BLOCKED,
            enabled = false,
        ),
        RulesetItem(
            remarks = "Block Ads",
            domain = listOf("geosite:category-ads-all"),
            outboundTag = AppConfig.TAG_BLOCKED,
        ),
    )
}

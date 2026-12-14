package com.v2ray.ang.core

/**
 * Phase-3: `dns.queryStrategy` for one config build.
 *
 * The DNS module's `queryStrategy` decides which address family the core returns to the applications. Three separate
 * things must not be confused (see the phase-3 report):
 *
 * 1. the family the **outbound dial to the server** uses — decided by the core's `sockopt.domainStrategy` /
 *    happy-eyeballs, not here,
 * 2. this value — the family of the **DNS answers** the tunnel hands out,
 * 3. the IPv6 **traffic inside the VPN** — decided by `VpnRoutePlan` and the `::/0` routing rule.
 *
 * `UseIP` is right on a dual-stack link. On a link the carrier reports as IPv4-only, an AAAA answer is not usable:
 * applications that try it first wait for their own fallback and the connection looks slow or stalled. That is the
 * one case this policy changes, and only for the current build — the user's IPv6 setting is never rewritten and a
 * single IPv4-only sample is never persisted as a verdict for other networks.
 *
 * An unknown link state (`null`) keeps the previous behaviour (`UseIP` when IPv6 is enabled): guessing "IPv4-only"
 * would silently drop AAAA for every user whose platform does not answer.
 */
internal object DnsQueryStrategyPolicy {

    const val USE_IP = "UseIP"
    const val USE_IPV4 = "UseIPv4"

    fun of(ipv6Enabled: Boolean, linkHasIpv6DefaultRoute: Boolean?): String =
        if (ipv6Enabled && linkHasIpv6DefaultRoute != false) USE_IP else USE_IPV4
}

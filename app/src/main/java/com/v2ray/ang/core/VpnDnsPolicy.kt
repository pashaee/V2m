package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.Utils

/**
 * Which resolver addresses the VPN interface advertises to the platform (`Builder.addDnsServer`).
 *
 * This is **not** the resolver the core uses (that one is the remote DNS module, always inside the tunnel). It is
 * the address the OS hands to apps that ask the *system* resolver, and it only exists while the TUN is up.
 *
 * Rules, in the order they matter on an Iranian mobile network:
 *
 * 1. Only literal IPs are usable here — `addDnsServer` rejects a hostname and Android would silently fall back to
 *    the underlying network's resolver (i.e. a DNS leak). A configured entry that is not an IP is dropped.
 * 2. At most [MAX_SERVERS] entries are advertised. Android queries them in order with its own timeout, so three
 *    blocked resolvers turn every lookup into three stacked timeouts; two is the most that is ever useful.
 * 3. When the user's setting contains no usable IP, [AppConfig.DNS_VPN] is used **only** to keep the interface
 *    valid. It is a placeholder, not a promise: if that address is blocked from the tunnel (routine in Iran), DNS
 *    inside the tunnel simply times out. The fix is a resolver the user knows is reachable, entered in the VPN DNS
 *    row — this policy deliberately does not invent a new default.
 * 4. The placeholder must stay **globally reachable** (V2-DNS-002 / G5): with the local DNS hijack off, port 53
 *    leaves through the proxy, so this exact address is what the foreign exit dials. An Iranian resolver would see
 *    a non-domestic client and drop the query, which breaks DNS for the whole tunnel; domestic resolvers stay in
 *    the pre-tunnel bootstrap path ([AppConfig.DNS_BOOTSTRAP_TIERS]) only.
 */
internal object VpnDnsPolicy {

    const val MAX_SERVERS = 2

    /**
     * @param configured parsed `pref_vpn_dns` entries (may contain hostnames or blanks)
     * @param fallback the single documented placeholder; injected so the policy stays pure
     */
    data class Plan(
        /** Addresses to advertise, in the user's order. Empty only when even the fallback is unusable. */
        val servers: List<String>,
        /** Entries that were not literal IPs and were therefore dropped. */
        val rejected: List<String>,
        /** True when no configured entry survived and [servers] holds the placeholder. */
        val usedFallback: Boolean,
    )

    fun plan(configured: List<String>, fallback: String = AppConfig.DNS_VPN): Plan {
        val cleaned = configured.map { it.trim() }.filter { it.isNotEmpty() }
        val usable = cleaned.filter { Utils.isPureIpAddress(it) }.distinct()
        val rejected = cleaned.filterNot { Utils.isPureIpAddress(it) }
        if (usable.isNotEmpty()) {
            return Plan(servers = usable.take(MAX_SERVERS), rejected = rejected, usedFallback = false)
        }
        val placeholder = fallback.trim().takeIf { Utils.isPureIpAddress(it) }
        return Plan(
            servers = listOfNotNull(placeholder),
            rejected = rejected,
            usedFallback = placeholder != null,
        )
    }
}

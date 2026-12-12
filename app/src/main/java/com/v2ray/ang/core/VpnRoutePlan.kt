package com.v2ray.ang.core

/**
 * Route plan for the VpnService interface, kept pure so it can be unit-tested on a plain JVM.
 *
 * Iran-specific rule: when the user has IPv6 turned off the tunnel still has to *receive* IPv6, or the
 * family escapes through the underlying network (the classic IPv6 leak). So `::/0` is installed either
 * way; with IPv6 off the core drops what it receives instead of routing it.
 */
internal object VpnRoutePlan {

    data class Route(val address: String, val prefix: Int) {
        override fun toString(): String = "$address/$prefix"
    }

    private val DEFAULT_IPV4 = listOf(Route("0.0.0.0", 0))
    private val DEFAULT_IPV6 = listOf(Route("::", 0))
    private val BYPASS_LAN_IPV6 = listOf(Route("2000::", 3), Route("fc00::", 18))

    /** IPv4 routes: everything, or the LAN-bypass list when that option is on. */
    fun ipv4Routes(bypassLan: Boolean, routedIpList: List<String>): List<Route> {
        if (!bypassLan) return DEFAULT_IPV4
        val parsed = routedIpList.mapNotNull { cidr ->
            val parts = cidr.split('/')
            if (parts.size != 2) return@mapNotNull null
            val prefix = parts[1].toIntOrNull() ?: return@mapNotNull null
            if (prefix !in 0..32) return@mapNotNull null
            Route(parts[0], prefix)
        }
        return parsed.ifEmpty { DEFAULT_IPV4 }
    }

    /**
     * IPv6 routes.
     *
     * @param ipv6Enabled when false the route exists only to capture (and drop) IPv6 inside the tunnel
     */
    fun ipv6Routes(ipv6Enabled: Boolean, bypassLan: Boolean): List<Route> = when {
        !ipv6Enabled -> DEFAULT_IPV6
        bypassLan -> BYPASS_LAN_IPV6
        else -> DEFAULT_IPV6
    }

    /** Full plan, IPv4 first (the order used by [android.net.VpnService.Builder]). */
    fun routes(ipv6Enabled: Boolean, bypassLan: Boolean, routedIpList: List<String>): List<Route> =
        ipv4Routes(bypassLan, routedIpList) + ipv6Routes(ipv6Enabled, bypassLan)
}

package com.v2ray.ang.core

/**
 * Decides whether a network callback may be adopted as the tunnel's upstream.
 *
 * HI-06: the `NetworkRequest` did not ask for `NOT_VPN`, so the app's own VPN network could be returned and
 * passed to `setUnderlyingNetworks` — binding the core's sockets back into the TUN. Both the request and this
 * predicate now reject VPN networks.
 */
internal object NetworkFilter {

    fun isUsableUpstream(isVpn: Boolean, hasInternet: Boolean, notRestricted: Boolean): Boolean =
        !isVpn && hasInternet && notRestricted
}

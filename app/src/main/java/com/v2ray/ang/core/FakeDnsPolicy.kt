package com.v2ray.ang.core

/**
 * C2 wiring: per-network fake DNS.
 *
 * Fake DNS is only safe when the DNS module is on, and it must never be applied to the proxy server's own
 * hostname (the core would hand a fake address to the socket that carries the tunnel). The engine may enable it
 * per network through `TuningPolicy.Param.FAKE_DNS`; the user preference stays an explicit opt-in on top.
 */
internal object FakeDnsPolicy {

    /** The user pref or a learned `FAKE_DNS=true` enables it, but only while the DNS module itself is on. */
    fun isActive(localDnsEnabled: Boolean, userEnabled: Boolean, tunedEnabled: Boolean): Boolean =
        localDnsEnabled && (userEnabled || tunedEnabled)

    /**
     * True when [domain] may receive a fake address.
     *
     * The server's own hostname (and loopback/LAN names) never may: the tunnel's socket must resolve to a real
     * address, otherwise the connection cannot start.
     */
    fun mayFakeDomain(domain: String?, serverHosts: Set<String>): Boolean {
        val value = domain?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (value.isEmpty()) return false
        if (value in serverHosts) return false
        if (value == "localhost" || value.endsWith(".local") || value.endsWith(".lan")) return false
        // An IP literal is not a domain and is never faked.
        if (value.contains(':')) return false
        val parts = value.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull()?.let { octet -> octet in 0..255 } == true }) return false
        return true
    }

    /** The normalized hostnames of every proxy outbound (never faked). */
    fun serverHosts(hosts: Iterable<String?>): Set<String> = hosts
        .mapNotNull { it?.trim()?.lowercase()?.trimEnd('.')?.takeIf { host -> host.isNotEmpty() } }
        .toSet()
}

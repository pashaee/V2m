package com.v2ray.ang.core

/**
 * Pure DNS-bootstrap decisions (HI-05 / HI-04).
 *
 * A resolver is a *hostname* only when the entry is a URL/DoT style address; the core must resolve that host
 * to dial it, and if the only resolver configured is itself, the query loops back into the module that is
 * starting. The same applies to a profile whose `server` is a domain: pinning a **poisoned** answer (which is
 * routine on Iranian resolvers) makes the profile dial the wrong address forever. This object decides what may
 * be pinned; the callers do the I/O.
 */
internal object DnsBootstrapPolicy {

    data class Plan(
        val servers: List<String>,
        /** hostname -> validated addresses that may be pinned before the hijack */
        val pins: Map<String, List<String>>,
        /** resolver hostnames that could not be resolved to a usable address */
        val unresolvedHosts: List<String>,
    )

    /** True when [entry] is a resolver that needs a hostname bootstrap (DoH/DoT/DoQ URL). */
    fun hostOf(entry: String?): String? {
        if (entry.isNullOrBlank()) return null
        val value = entry.trim()
        if (!value.contains("://")) return null
        val authority = value.substringAfter("://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('@')
        if (authority.isEmpty()) return null
        val host = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }
        if (host.isEmpty() || host.equals("localhost", ignoreCase = true)) return null
        // An IP literal needs no bootstrap.
        if (isIpLiteral(host)) return null
        // Anything without a dot is not a public hostname.
        if (!host.contains('.')) return null
        return host.lowercase()
    }

    /** True for addresses that must never be dialled from a public DNS/host pin. */
    fun isBogon(ip: String?): Boolean {
        val value = ip?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return true
        if (value.isEmpty()) return true

        if (value.contains(':')) return isBogonV6(value)

        val parts = value.split('.')
        if (parts.size != 4) return true
        val octets = parts.map { it.toIntOrNull() ?: return true }
        if (octets.any { it !in 0..255 }) return true

        return when {
            octets[0] == 0 -> true
            octets[0] == 10 -> true
            octets[0] == 127 -> true
            octets[0] == 169 && octets[1] == 254 -> true
            octets[0] == 172 && octets[1] in 16..31 -> true
            octets[0] == 192 && octets[1] == 168 -> true
            octets[0] >= 224 -> true
            else -> false
        }
    }

    private fun isBogonV6(value: String): Boolean {
        val lower = value.lowercase()
        return lower == "::" || lower == "::1" ||
                lower.startsWith("fe80") || lower.startsWith("fec0") ||
                lower.startsWith("fc") || lower.startsWith("fd") ||
                lower.startsWith("ff") ||
                lower.startsWith("::ffff:0.") // v4-mapped, let the v4 path handle the intent
    }

    /** Filters a resolver answer down to addresses that are safe to pin. */
    fun validPins(ips: List<String>?): List<String> =
        ips.orEmpty().map { it.trim() }.filter { it.isNotEmpty() && !isBogon(it) }.distinct()

    /**
     * Builds the bootstrap plan for the configured resolvers.
     *
     * @param lookup injected resolver (the app-side system/DoH lookup); tests pass a fake
     */
    fun plan(entries: List<String>, lookup: (String) -> List<String>?): Plan {
        val pins = linkedMapOf<String, List<String>>()
        val unresolved = mutableListOf<String>()

        entries.forEach { entry ->
            val host = hostOf(entry) ?: return@forEach
            if (pins.containsKey(host)) return@forEach
            val valid = validPins(lookup(host))
            if (valid.isEmpty()) {
                unresolved.add(host)
            } else {
                pins[host] = valid
            }
        }

        return Plan(servers = entries, pins = pins, unresolvedHosts = unresolved)
    }

    private fun isIpLiteral(value: String): Boolean {
        if (value.contains(':')) return true
        val parts = value.split('.')
        return parts.size == 4 && parts.all { it.toIntOrNull()?.let { octet -> octet in 0..255 } == true }
    }
}

/**
 * Last-good pin cache (HI-04).
 *
 * A validated address is remembered for a day so a later poisoned answer cannot break a profile that connected
 * before. Pure encode/decode (MMKV access is a thin wrapper) so TTL behaviour is testable.
 */
internal object DnsPinCache {

    const val TTL_MS = 24L * 60 * 60 * 1000
    private const val SEPARATOR = "|"

    data class Entry(val ips: List<String>, val expiresAt: Long)

    fun encode(ips: List<String>, now: Long, ttlMs: Long = TTL_MS): String =
        "${ips.joinToString(",")}$SEPARATOR${now + ttlMs}"

    fun decode(raw: String?, now: Long): List<String>? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split(SEPARATOR)
        if (parts.size != 2) return null
        val expiresAt = parts[1].toLongOrNull() ?: return null
        if (expiresAt <= now) return null
        val ips = parts[0].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return ips.ifEmpty { null }
    }
}

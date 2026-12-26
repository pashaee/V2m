package com.v2ray.ang.core

import com.v2ray.ang.util.Utils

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

    /**
     * True for addresses that must never be dialled from a public DNS/host pin.
     *
     * Delegates to the dual-stack [Utils.isPrivateAddress] so a poisoned AAAA answer (ULA/link-local/loopback)
     * is rejected exactly like a poisoned A answer (ME-03); malformed values count as bogons.
     */
    fun isBogon(ip: String?): Boolean {
        val value = ip?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return true
        if (value.isEmpty()) return true
        if (!Utils.isIpAddress(value)) return true
        // Limited broadcast is not inside 224/4, so the private-range helper does not cover it.
        if (value == "255.255.255.255") return true
        return Utils.isPrivateAddress(value)
    }

    /** Filters a resolver answer down to addresses that are safe to pin. */
    fun validPins(ips: List<String>?): List<String> =
        ips.orEmpty().map { it.trim() }.filter { it.isNotEmpty() && !isBogon(it) }.distinct()

    /**
     * Drops resolver hostnames the built config pins through `dns.hosts` (DNS-001).
     *
     * A host that is always present in `dns.hosts` needs no app-side answer to be dialable, so reporting it as
     * unresolved would switch the local DNS hijack off (and with it the `53 → dns-out` rule) for a resolver
     * that in fact works. Only the unresolved list is narrowed: the pins and the server list are untouched.
     */
    fun withoutStaticHosts(plan: Plan, staticHosts: Set<String>): Plan =
        plan.copy(unresolvedHosts = plan.unresolvedHosts.filterNot { it in staticHosts })

    /**
     * How long the *whole* bootstrap may spend resolving resolver hostnames.
     *
     * Each lookup is already bounded by `HttpUtil` (1.5 s), but three blocked DoH hosts would still add 4.5 s
     * to every tunnel start. The budget stops after the first couple of attempts and marks the rest unresolved,
     * which only means "the local DNS hijack stays off for this start" — the port-53 → proxy rule keeps DNS
     * working through the tunnel.
     *
     * The budget is a bound on **this plan's caller-visible waiting**, not on the whole tunnel start and not on
     * the lifetime of the resolver task: cancelling a future ends the wait, but `InetAddress.getAllByName` may
     * keep running in its background thread until the platform returns.
     */
    const val DEFAULT_LOOKUP_BUDGET_MS = 2_000L

    /**
     * Builds the bootstrap plan for the configured resolvers.
     *
     * @param lookup injected resolver (the app-side system/DoH lookup); tests pass a fake
     */
    fun plan(entries: List<String>, lookup: (String) -> List<String>?): Plan =
        plan(entries, System::currentTimeMillis, DEFAULT_LOOKUP_BUDGET_MS, lookup)

    /**
     * [plan] with an explicit clock and budget, so the bound on start-up cost is testable.
     *
     * Once [budgetMs] has elapsed every remaining resolver host is reported as unresolved **without** a lookup
     * (a blocked resolver must not stack timeouts) and the caller disables the hijack for this build.
     *
     * This overload keeps the historical one-argument lookup signature; it cannot tighten the lookup itself, so
     * production uses the [perLookupMs] overload below.
     */
    fun plan(
        entries: List<String>,
        now: () -> Long,
        budgetMs: Long,
        lookup: (String) -> List<String>?,
    ): Plan = plan(entries, now, budgetMs, budgetMs) { host, _ -> lookup(host) }

    /**
     * Builds the plan while capping **each lookup** to the smaller of [perLookupMs] and the budget left at that
     * moment.
     *
     * The previous implementation only refused to *start* a lookup after the budget had elapsed. That was not
     * enough: with a 2 s budget, 1.5 s per lookup and two hosts, the first lookup could take 1.5 s and the second
     * still got a fresh 1.5 s, so the caller waited 3 s. The timeout is now computed before every wait, and once
     * no time remains, the remaining hosts are reported unresolved without calling the resolver at all.
     */
    fun plan(
        entries: List<String>,
        now: () -> Long,
        budgetMs: Long,
        perLookupMs: Long,
        lookup: (String, Long) -> List<String>?,
    ): Plan {
        val pins = linkedMapOf<String, List<String>>()
        val unresolved = mutableListOf<String>()
        val startedAt = now()
        val perLookupLimit = perLookupMs.coerceAtLeast(1L)

        entries.forEach { entry ->
            val host = hostOf(entry) ?: return@forEach
            if (pins.containsKey(host)) return@forEach
            val remaining = budgetMs - (now() - startedAt)
            if (remaining <= 0L) {
                unresolved.add(host)
                return@forEach
            }
            val lookupTimeout = minOf(perLookupLimit, remaining)
            val valid = validPins(lookup(host, lookupTimeout))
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

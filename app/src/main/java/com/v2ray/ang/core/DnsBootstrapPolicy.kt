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

    /** Answer from one bootstrap resolver after bogon filtering (V2-DNS-001). */
    data class ResolverAnswer(
        val server: String,
        val ips: List<String>,
        /** True when the wire reply carried a CNAME chain (a reference/redirect answer). */
        val hadCnameChain: Boolean = false,
    )

    /**
     * Outcome of an app-side bootstrap lookup together with its provenance (V2-DNS-001 / G2).
     *
     * [trusted] is true only for an answer that passed [crossValidate]. An untrusted answer may be dialled for
     * the build that resolved it, but it must never be pinned for 24 h or written into `dns.hosts`.
     */
    data class Resolution(val ips: List<String>, val trusted: Boolean)

    /**
     * Share of one lookup's timeout the domestic bootstrap path may spend; the rest stays for the system
     * resolver fallback in `HttpUtil`.
     *
     * V2-DNS-004 budget arithmetic: 3/4 of [DEFAULT_LOOKUP_BUDGET_MS] (2 500 ms) = 1 875 ms for the domestic
     * path. Four UDP tiers cost at most 4 × `BootstrapDns.ROUND_MS` (400 ms) = 1 600 ms, which leaves 275 ms for
     * one bounded TCP attempt on the first tier, and the remaining 625 ms of the lookup for the platform
     * resolver. A lone blocked resolver therefore cannot push the start past 2.5 s.
     */
    const val DOMESTIC_BUDGET_NUM = 3
    const val DOMESTIC_BUDGET_DEN = 4

    /** How long [BootstrapDns] may spend on one host when the whole lookup is bounded by [timeoutMs]. */
    fun domesticBudget(timeoutMs: Long): Long = timeoutMs * DOMESTIC_BUDGET_NUM / DOMESTIC_BUDGET_DEN

    private fun cleaned(answers: List<ResolverAnswer>): List<ResolverAnswer> =
        answers.map { it.copy(ips = validPins(it.ips)) }.filter { it.ips.isNotEmpty() }

    /**
     * True when two independent operators already returned a common address, so a racing round can stop early
     * instead of waiting out its whole window (V2-DNS-001).
     *
     * C-002: "independent" is counted per operator ([ResolverOperators]), not per address. Two addresses of one
     * operator returning the same answer are one vote and may not stop the round or confirm anything.
     */
    fun hasAgreement(answers: List<ResolverAnswer>): Boolean {
        val list = cleaned(answers)
        for (i in list.indices) for (j in i + 1 until list.size) {
            if (ResolverOperators.sameOperator(list[i].server, list[j].server)) continue
            if (list[i].ips.any { it in list[j].ips }) return true
        }
        return false
    }

    /**
     * Cross-validates answers from independent resolvers (extends ME-03 beyond bogon).
     * Accept an IP only when two independent **operators** agree, or when it is the sole
     * available answer and carries no CNAME chain.
     *
     * C-002: the sole-answer branch is chosen by the number of operators as well, so two addresses of one
     * operator are treated exactly like a single unconfirmed resolver — never like two agreeing resolvers.
     */
    fun crossValidate(answers: List<ResolverAnswer>): List<String> {
        val list = cleaned(answers)
        if (ResolverOperators.distinctOperatorCount(list.map { it.server }) < 2) {
            return list.filter { !it.hadCnameChain }.flatMap { it.ips }.distinct()
        }
        val accepted = mutableSetOf<String>()
        for (i in list.indices) for (j in list.indices) {
            if (i == j || ResolverOperators.sameOperator(list[i].server, list[j].server)) continue
            accepted += list[i].ips intersect list[j].ips
        }
        return accepted.toList()
    }

    /**
     * Addresses that may be dialled when [crossValidate] accepted nothing: every non-bogon answer, a CNAME
     * chain included (V2-DNS-001 / G3). They are returned for this build only and are never pinned.
     */
    fun dialableAddresses(answers: List<ResolverAnswer>): List<String> =
        cleaned(answers).flatMap { it.ips }.distinct()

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
     * V2-DNS-004: raised from 2 s to 2.5 s so the four bootstrap tiers can all be tried. The arithmetic with
     * the 3/4 domestic share of `HttpUtil` (1 875 ms) is documented on [DOMESTIC_BUDGET_NUM]. The budget stops
     * after the first attempt and marks the rest unresolved, which only means "the local DNS hijack stays off
     * for this start" — the port-53 → proxy rule keeps DNS working through the tunnel.
     *
     * The budget is a bound on **this plan's caller-visible waiting**, not on the whole tunnel start and not on
     * the lifetime of the resolver task: cancelling a future ends the wait, but `InetAddress.getAllByName` may
     * keep running in its background thread until the platform returns.
     */
    const val DEFAULT_LOOKUP_BUDGET_MS = 2_500L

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

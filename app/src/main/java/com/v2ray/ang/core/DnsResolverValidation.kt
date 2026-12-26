package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.Utils

/**
 * Save-time validation for the remote DNS preference (ME-18 — residual of HI-05).
 *
 * HI-05 refuses to enable the local DNS hijack when a resolver hostname cannot be pinned, but that was only
 * visible in the log. This validator lets the settings dialog reject such a value instead of persisting a
 * configuration that silently loses the hijack; [DnsBootstrapPolicy] does the actual detection/validation.
 */
internal object DnsResolverValidation {

    data class Verdict(val accepted: List<String>, val rejected: List<String>)

    fun validateRaw(raw: String?, lookup: (String) -> List<String>?): Verdict =
        validate(split(raw), lookup)

    fun validate(entries: List<String>, lookup: (String) -> List<String>?): Verdict {
        val accepted = mutableListOf<String>()
        val rejected = mutableListOf<String>()

        entries.forEach { entry ->
            val host = DnsBootstrapPolicy.hostOf(entry)
            if (host == null) {
                // IP literals and localhost need no bootstrap.
                accepted.add(entry)
                return@forEach
            }
            val pins = DnsBootstrapPolicy.validPins(lookup(host))
            if (pins.isEmpty()) rejected.add(entry) else accepted.add(entry)
        }

        return Verdict(accepted = accepted, rejected = rejected)
    }

    fun isValid(raw: String?, lookup: (String) -> List<String>?): Boolean =
        validateRaw(raw, lookup).rejected.isEmpty()

    /**
     * Fast, network-free validation for the settings dialog.
     *
     * A hostname cannot be proven resolvable without I/O, so that check is performed separately and
     * asynchronously. This method only rejects values that can never be a usable resolver entry.
     */
    fun isSyntacticallyValid(raw: String?): Boolean =
        split(raw).all(::isValidEntry)

    private fun isValidEntry(entry: String): Boolean {
        // A hostname that needs a bootstrap; whether it resolves is a separate, cancellable step.
        if (DnsBootstrapPolicy.hostOf(entry) != null) return true
        if (Utils.isPureIpAddress(entry)) return true
        if (!entry.contains("://")) return false

        val authority = entry.substringAfter("://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }
        return host.equals("localhost", ignoreCase = true) ||
                Utils.isPureIpAddress(host) ||
                host.contains('.')
    }

    fun split(raw: String?): List<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Drops AliDNS entries (V2-DNS-005): `223.5.5.5` is unreachable from Iran, so an entry the user picked
     * before is silently removed and the caller's existing fallback (`DNS_PROXY`) takes over.
     *
     * The comparison is on the **host** of the entry, not on the raw string, so a URL whose path or query merely
     * contains "alidns" is a different resolver and stays untouched. [AppConfig.DNS_ALIDNS_ADDRESSES] is kept for
     * source compatibility only and is no longer used by any active path.
     */
    fun withoutAliDns(entries: List<String>): List<String> =
        entries.filterNot { hostKey(it) == AppConfig.DNS_ALIDNS_DOMAIN }

    /** Lowercase host of an entry (the authority of a URL or a bare `host:port`), without a trailing dot. */
    private fun hostKey(entry: String): String? {
        val value = entry.trim()
        if (value.isEmpty()) return null
        val rest = if (value.contains("://")) value.substringAfter("://") else value
        val authority = rest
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
        return host.trim().trimEnd('.').lowercase().takeIf { it.isNotEmpty() }
    }
}

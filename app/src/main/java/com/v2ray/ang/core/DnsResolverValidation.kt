package com.v2ray.ang.core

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
}

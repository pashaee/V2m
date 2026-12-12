package com.v2ray.ang.core

import com.v2ray.ang.util.Utils

/**
 * Parser for the user's DNS `hosts` preference (ME-07).
 *
 * The old parser used `split(":", limit = 2)`, which turned `example.com:2001:db8::1` into
 * `example.com -> "2001"`. A `=` separator is now supported as well, IPv6 values survive intact, and every
 * value must be a real address (the core would otherwise fail the whole config).
 */
internal object DnsHostsPolicy {

    data class Parsed(
        val entries: Map<String, String>,
        /** Entries that were skipped because they are malformed; logged by the caller. */
        val invalid: List<String>,
    )

    fun parse(raw: String?): Parsed {
        val entries = linkedMapOf<String, String>()
        val invalid = mutableListOf<String>()

        raw.orEmpty().split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { item ->
                val equals = item.indexOf('=')
                val colon = item.indexOf(':')
                val separator = when {
                    equals > 0 && (colon <= 0 || equals < colon) -> equals
                    colon > 0 -> colon
                    else -> -1
                }
                if (separator <= 0) {
                    invalid.add(item)
                    return@forEach
                }

                val name = item.substring(0, separator).trim()
                val value = item.substring(separator + 1).trim()
                if (name.isEmpty() || name.contains(' ') || !Utils.isIpAddress(value)) {
                    invalid.add(item)
                    return@forEach
                }
                // A value with a CIDR prefix is a range, not a host address.
                if (value.contains('/')) {
                    invalid.add(item)
                    return@forEach
                }
                entries[name] = value
            }

        return Parsed(entries = entries, invalid = invalid)
    }
}

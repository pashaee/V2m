package com.v2ray.ang.core

import com.v2ray.ang.util.Utils

/**
 * URL/host classification for subscription links (ME-03).
 *
 * `Utils.isValidSubUrl` used to lean on `android.util.Patterns.WEB_URL`, which is strict about bracketed IPv6 and
 * therefore rejected a perfectly usable `http://[fd00::1]/sub` — a LAN resolver/subscription on an IPv6 ULA. The
 * classifier below is pure (no Android), so the under- and over-rejection cases are pinned by JVM tests.
 */
internal object SubscriptionUrlClassifier {

    enum class Verdict {
        /** Usable http(s) subscription URL. */
        VALID,

        /** Not http/https, or missing an authority. */
        INVALID_SCHEME,

        /** Authority present but the host cannot be understood. */
        INVALID_HOST,

        /** Empty input. */
        EMPTY,
    }

    /** The pieces the rest of the app needs. */
    data class Parsed(val scheme: String, val host: String, val port: Int?, val isIpv6Literal: Boolean)

    fun classify(raw: String?): Verdict = when {
        raw.isNullOrBlank() -> Verdict.EMPTY
        else -> {
            val parsed = parse(raw)
            when {
                parsed == null -> {
                    val lower = raw.trim().lowercase()
                    if (!lower.startsWith("http://") && !lower.startsWith("https://")) Verdict.INVALID_SCHEME
                    else Verdict.INVALID_HOST
                }

                else -> Verdict.VALID
            }
        }
    }

    fun isValid(raw: String?): Boolean = classify(raw) == Verdict.VALID

    /**
     * Parses `scheme://[userinfo@]host[:port][/path]`.
     *
     * Bracketed IPv6 literals are accepted as-is (no `Patterns.WEB_URL` involvement), which is the whole point.
     */
    fun parse(raw: String?): Parsed? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val schemeEnd = value.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = value.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null

        var rest = value.substring(schemeEnd + 3)
        // Drop path/query/fragment before looking at the authority.
        rest = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (rest.isEmpty()) return null
        // Drop userinfo.
        val at = rest.lastIndexOf('@')
        if (at >= 0) rest = rest.substring(at + 1)
        if (rest.isEmpty()) return null

        return if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close <= 1) return null
            val host = rest.substring(1, close)
            val after = rest.substring(close + 1)
            val port = when {
                after.isEmpty() -> null
                after.startsWith(":") -> after.drop(1).toIntOrNull() ?: return null
                else -> return null
            }
            Parsed(scheme, host, port, isIpv6Literal = true)
        } else {
            val colon = rest.lastIndexOf(':')
            val host = if (colon > 0) rest.substring(0, colon) else rest
            val port = if (colon > 0) rest.substring(colon + 1).toIntOrNull() ?: return null else null
            if (host.isEmpty()) return null
            val ipv6 = host.count { it == ':' } >= 2
            Parsed(scheme, host, port, isIpv6Literal = ipv6)
        }
    }

    /** True when the host is a LAN/private destination (used to warn, never to reject). */
    fun isPrivateHost(raw: String?): Boolean {
        val host = parse(raw)?.host ?: return false
        // A domain is never a private *address*: only an IP literal can be one, and `isPrivateAddress` is
        // fail-closed for unparseable input, which must not turn every hostname into a LAN warning.
        if (!Utils.isIpAddress(host)) return false
        return Utils.isPrivateAddress(host)
    }

    /**
     * The subscription-URL acceptance rule (W1/ME-03), replacing the `android.util.Patterns`-based check.
     *
     * Semantics kept from the old implementation: **https anywhere**, `http` only for a loopback or LAN host (a
     * local resolver / a subscription server on the same network) — and now an IPv6 ULA such as `[fd00::1]` counts
     * as LAN instead of being rejected because `Patterns.WEB_URL` did not understand the brackets.
     */
    fun isAcceptableSubscriptionUrl(raw: String?): Boolean {
        val parsed = parse(raw) ?: return false
        if (parsed.scheme == "https") return true
        if (parsed.host == LOOPBACK_HOST || parsed.host == "localhost" || parsed.host == "::1") return true
        return isPrivateHost(raw)
    }

    private const val LOOPBACK_HOST = "127.0.0.1"
}

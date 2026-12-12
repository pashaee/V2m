package com.v2ray.ang.core

/**
 * Validation for numeric settings that are stored as free text (ME-08).
 *
 * MTU was written into the TUN/hev config unchecked, so `100` produced a "connected" tunnel that dropped
 * everything and `100000` broke fragmentation. Ports had a similar hole: the HTTP port could equal the SOCKS
 * port while the platform proxy was still advertised.
 */
internal object SettingsValidation {

    const val MIN_MTU = 576
    const val MAX_MTU = 9000

    fun clampMtu(value: Int): Int = value.coerceIn(MIN_MTU, MAX_MTU)

    /** Parses a stored MTU, falling back to [default] (clamped) when it is blank or not a number. */
    fun parseMtu(raw: String?, default: Int): Int {
        val parsed = raw?.trim()?.toIntOrNull()
        return if (parsed == null) clampMtu(default) else clampMtu(parsed)
    }

    /** True when the HTTP inbound would collide with the SOCKS listener. */
    fun portsConflict(httpPort: Int, socksPort: Int): Boolean = httpPort == socksPort
}

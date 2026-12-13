package com.v2ray.ang.core

/**
 * ME-08 wiring: the settings dialog must refuse a SOCKS port that would make the advertised HTTP proxy collide
 * with it.
 *
 * The HTTP listener is derived as `socksPort + 1` (see `SettingsManager.getHttpPort`), so the two can only be
 * equal at the very top of the range. The dialog used to accept any integer and persist it; this adapter mirrors
 * the derivation and hands the collision test to [SettingsValidation.portsConflict] so the rule stays single-sourced.
 */
internal object PortInput {

    const val MIN_PORT = 1
    const val MAX_PORT = 65535

    /** Mirrors `SettingsManager.getHttpPort()`: one above SOCKS, capped at the last port. */
    fun httpPortForSocks(socksPort: Int): Int = if (socksPort >= MAX_PORT) socksPort else socksPort + 1

    /** True when this SOCKS port would collide with the HTTP inbound while the platform proxy is advertised. */
    fun conflictsWithHttp(socksPort: Int, appendHttpProxy: Boolean): Boolean =
        appendHttpProxy && SettingsValidation.portsConflict(httpPortForSocks(socksPort), socksPort)

    /**
     * Validator for the SOCKS-port edit dialog.
     *
     * A blank value means "use the default port" and is accepted; a non-numeric or out-of-range value is
     * rejected, and an equal SOCKS/HTTP port is rejected only when the HTTP proxy is enabled.
     */
    fun isValidSocksPort(raw: String?, appendHttpProxy: Boolean): Boolean {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return true
        val port = text.toIntOrNull() ?: return false
        if (port !in MIN_PORT..MAX_PORT) return false
        return !conflictsWithHttp(port, appendHttpProxy)
    }
}

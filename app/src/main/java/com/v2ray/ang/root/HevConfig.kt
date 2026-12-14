package com.v2ray.ang.root

/**
 * ME-011: the single encoder for SOCKS credentials in generated hev-socks5-tunnel YAML.
 *
 * The root setup script used to interpolate the username/password verbatim inside a heredoc, so a
 * quote could break the YAML and a newline could break out of the heredoc. Both paths (the VPN
 * `TProxyService` and the root `RootProxyManager`) now use this helper:
 *
 * - a credential containing CR/LF or any other control character is **rejected** (never written),
 * - a valid `'` is escaped by doubling it, which keeps the value byte-for-byte in YAML,
 * - Unicode is preserved (only YAML-special characters are escaped).
 */
internal object HevConfig {

    class InvalidCredentialException(message: String) : IllegalArgumentException(message)

    /** Credentials must be present together: a username without a password is not a valid pair. */
    fun validatePair(username: String?, password: String?): Boolean =
        (username == null && password == null) || (username != null && password != null)

    fun isValidCredential(value: String): Boolean =
        value.none { it == '\r' || it == '\n' || it.code < 0x20 || it.code == 0x7f }

    fun requireValid(value: String, field: String) {
        if (!isValidCredential(value)) {
            throw InvalidCredentialException("$field contains a control character")
        }
    }

    /** YAML single-quoted scalar; `'` becomes `''` and everything else is unchanged. */
    fun quote(value: String): String = "'" + value.replace("'", "''") + "'"

    /**
     * Appends the `username`/`password` lines for a credential pair.
     *
     * @throws InvalidCredentialException when either value contains a newline/control character.
     */
    fun appendCredentialLines(sb: StringBuilder, username: String?, password: String?) {
        if (username == null && password == null) return
        if (!validatePair(username, password)) {
            throw InvalidCredentialException("username and password must be provided together")
        }
        requireValid(username!!, "username")
        requireValid(password!!, "password")
        sb.appendLine("  username: ${quote(username)}")
        sb.appendLine("  password: ${quote(password)}")
    }
}

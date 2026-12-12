package com.v2ray.ang.dto

/**
 * The WireGuard identity a MASQUE/WARP configuration pins, taken from
 * `streamSettings.masqueSettings.warp` of a Custom JSON profile.
 *
 * The bundled core registers its own key with WARP over the MASQUE tunnel, and the binary documents
 * no option to hand it a key, so these values are carried for continuity only: they are recorded,
 * never put on the command line, and [describe] is what may reach the log — never the keys
 * themselves, which are secrets.
 */
data class AetherWarpKeys(
    val privateKey: String?,
    val publicKey: String?,
    val address: String?,
) {

    val isEmpty: Boolean
        get() = privateKey.isNullOrBlank() && publicKey.isNullOrBlank() && address.isNullOrBlank()

    /** A description safe to log: says which parts are present, never what they are. */
    fun describe(): String = buildList {
        if (!privateKey.isNullOrBlank()) add("private key")
        if (!publicKey.isNullOrBlank()) add("public key")
        if (!address.isNullOrBlank()) add("address $address")
    }.joinToString(", ").ifEmpty { "none" }
}

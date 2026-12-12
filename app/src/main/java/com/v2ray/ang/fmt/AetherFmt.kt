package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.AetherEndpoint
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.AetherProtocol
import com.v2ray.ang.enums.AetherTor
import com.v2ray.ang.enums.AetherTransport
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import java.net.URI

/**
 * `aether://` share links.
 *
 * ```
 * aether://[peer-host][:port]?protocol=wg&transport=h3&tor=off#remarks
 * ```
 *
 * The authority is the peer the tunnel is pinned to and is optional: without it the core discovers
 * an endpoint itself, which is what a WARP-first profile does.
 *
 * Only the options this app can drive are read (see [AetherProtocol], [AetherTransport],
 * [AetherTor]); every other query parameter a foreign link carries is ignored, so the core applies
 * its own default rather than being handed an argument it would reject. A link naming a tunnel this
 * app cannot drive is refused instead of being imported as a different tunnel than it says.
 */
object AetherFmt : FmtBase() {

    private const val TAG = "AetherFmt"

    /**
     * Parses an `aether://` link.
     *
     * @return the profile, or null when the link is malformed or asks for an unsupported tunnel.
     */
    fun parse(str: String): ProfileItem? {
        val config = ProfileItem.create(EConfigType.AETHER)

        val uri = try {
            URI(Utils.fixIllegalUrl(str))
        } catch (e: Exception) {
            LogUtil.w(TAG, "Malformed aether link: ${e.message}")
            return null
        }

        val queryParam = if (uri.rawQuery.isNullOrEmpty()) emptyMap() else getQueryParam(uri)

        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty()).ifEmpty { "aether" }

        val host = uri.host?.trim()?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() }
        if (host != null) {
            config.server = host
            uri.port.takeIf { it in 1..65535 }?.let { config.serverPort = it.toString() }
        }

        val protocolToken = queryParam["protocol"]?.nullIfBlank()
        if (protocolToken != null && AetherProtocol.entries.none { it.matches(protocolToken) }) {
            LogUtil.w(TAG, "Unsupported Aether protocol '$protocolToken', link skipped")
            return null
        }
        config.aetherProtocol = protocolToken?.let { AetherProtocol.fromString(it).type }

        val transportToken = queryParam["transport"]?.nullIfBlank()
        if (transportToken != null && AetherTransport.entries.none { it.matches(transportToken) }) {
            LogUtil.w(TAG, "Unsupported Aether transport '$transportToken', link skipped")
            return null
        }
        config.aetherTransport = transportToken?.let { AetherTransport.fromString(it).type }

        val torToken = queryParam["tor"]?.nullIfBlank()
        if (torToken != null && AetherTor.entries.none { it.matches(torToken) }) {
            LogUtil.w(TAG, "Unsupported Aether Tor mode '$torToken', link skipped")
            return null
        }
        // PERF-11: an explicit, visible error at import time. Silently dropping a Tor mode would change what the
        // user is buying; the profile is not created and the caller shows why.
        val tor = torToken?.let { AetherTor.fromString(it) } ?: AetherTor.OFF
        if (!tor.supportedInThisBuild) {
            LogUtil.w(TAG, "Aether Tor mode '${tor.type}' is not supported in this build, link rejected")
            return null
        }
        config.aetherTor = torToken?.let { AetherTor.fromString(it).type }

        return config
    }

    /**
     * Converts a profile back into an `aether://` link.
     *
     * The protocol is always written so that the link says what runs even when that is the default.
     */
    fun toUri(config: ProfileItem): String {
        val dicQuery = LinkedHashMap<String, String>()
        dicQuery["protocol"] = AetherProtocol.fromString(config.aetherProtocol).type

        val transport = AetherTransport.fromString(config.aetherTransport)
        if (transport != AetherTransport.HTTP3) {
            dicQuery["transport"] = transport.type
        }

        val tor = AetherTor.fromString(config.aetherTor)
        if (tor != AetherTor.OFF) {
            dicQuery["tor"] = tor.type
        }

        val query = dicQuery.entries.joinToString("&") { (key, value) ->
            "$key=${Utils.encodeURIComponent(value)}"
        }
        val authority = AetherEndpoint.of(config.server, config.serverPort)?.toString()
            ?: config.server?.trim()?.takeIf { it.isNotEmpty() }.orEmpty()

        val suffix = if (query.isEmpty()) "" else "?$query"
        return AppConfig.AETHER + authority + suffix + "#" + Utils.encodeURIComponent(config.remarks)
    }

    private fun AetherProtocol.matches(token: String): Boolean =
        type.equals(token, ignoreCase = true) || argument.trimStart('-').equals(token, ignoreCase = true)

    private fun AetherTransport.matches(token: String): Boolean = type.equals(token, ignoreCase = true)

    private fun AetherTor.matches(token: String): Boolean =
        type.equals(token, ignoreCase = true) || argument?.trimStart('-').equals(token, ignoreCase = true)
}

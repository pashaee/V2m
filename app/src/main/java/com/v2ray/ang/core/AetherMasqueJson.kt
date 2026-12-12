package com.v2ray.ang.core

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.AetherEndpoint
import com.v2ray.ang.dto.AetherWarpKeys
import com.v2ray.ang.enums.AetherTransport
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.LogUtil

/**
 * Reads Custom JSON profiles that carry a MASQUE outbound, and makes them runnable.
 *
 * A config of that shape is a desktop-style Xray config: `proxy` dials out through
 * `sockopt.dialerProxy`, which names a second outbound whose protocol is `masque` —
 * `streamSettings.method: "masque"`, `streamSettings.masqueSettings.warp`, its own `tlsSettings`.
 * The bundled core has no such protocol, so loading the file as it stands fails in
 * `infra/config/serial` and nothing connects.
 *
 * The fix keeps the shape and changes only what the core cannot read:
 *
 * - the MASQUE outbound is replaced, **under its own tag**, by a plain `socks` outbound pointing at
 *   the loopback listener of the Aether core. `dialerProxy` therefore still names the same tag and
 *   the chain becomes `proxy` → chain outbound → loopback SOCKS → Aether → WARP;
 * - its endpoint, ALPN and WARP identity are carried into [AetherCore], which is what the app
 *   starts as a process;
 * - the config's own `udp/443 → block` rules are carved open for that peer, so the core's QUIC
 *   packets are not blocked by the config that asks for MASQUE in the first place.
 *
 * Nothing happens to a JSON that has no MASQUE outbound: [convert] returns null before touching a
 * single field, so every other Custom profile keeps generating exactly the config it always did.
 */
object AetherMasqueJson {

    private const val TAG = "AetherMasqueJson"

    private const val PROTOCOL_MASQUE = "masque"
    private const val KEY_OUTBOUNDS = "outbounds"
    private const val KEY_INBOUNDS = "inbounds"
    private const val KEY_ROUTING = "routing"
    private const val KEY_RULES = "rules"
    private const val KEY_INBOUND_TAG = "inboundTag"
    private const val KEY_OUTBOUND_TAG = "outboundTag"
    private const val KEY_PORT = "port"
    private const val KEY_NETWORK = "network"
    private const val KEY_TAG = "tag"
    private const val KEY_PROTOCOL = "protocol"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_STREAM = "streamSettings"
    private const val KEY_METHOD = "method"
    private const val KEY_MASQUE_SETTINGS = "masqueSettings"
    private const val KEY_WARP = "warp"
    private const val KEY_TLS = "tlsSettings"
    private const val KEY_ALPN = "alpn"
    private const val KEY_ADDRESS = "address"
    private const val KEY_IP = "ip"
    private const val KEY_DOMAIN = "domain"

    /** What a conversion did: the core it needs and the outbound tags it rewrote. */
    data class Conversion(val core: AetherCore, val outboundTags: List<String>)

    /**
     * The peer a MASQUE outbound names, as written.
     *
     * Kept apart from [AetherCore.peer] on purpose: pinning the core takes an IP, while excusing the
     * config's own rules from blocking it works for an IP *or* a hostname. A WARP config usually
     * names a hostname, so the two cannot be the same value.
     */
    private data class MasquePeer(val host: String, val port: Int?)

    private fun peerOf(outbound: JsonObject): MasquePeer? {
        val settings = outbound.obj(KEY_SETTINGS) ?: return null
        val host = settings.string(KEY_ADDRESS)?.takeIf { it.isNotBlank() } ?: return null
        return MasquePeer(host, settings.int(KEY_PORT))
    }

    /** Whether [root] describes a tunnel that only the Aether core can run. */
    fun isMasqueConfig(root: JsonObject?): Boolean {
        val outbounds = root?.array(KEY_OUTBOUNDS) ?: return false
        return outbounds.any { element -> element.asObject()?.let(::isMasqueOutbound) == true }
    }

    /**
     * Whether one outbound is a MASQUE one.
     *
     * All three markers are accepted on their own, because a config written for a newer core may
     * omit the others.
     */
    fun isMasqueOutbound(outbound: JsonObject): Boolean {
        if (outbound.string(KEY_PROTOCOL)?.equals(PROTOCOL_MASQUE, ignoreCase = true) == true) return true

        val stream = outbound.obj(KEY_STREAM) ?: return false
        if (stream.string(KEY_METHOD)?.equals(PROTOCOL_MASQUE, ignoreCase = true) == true) return true
        return stream.obj(KEY_MASQUE_SETTINGS) != null
    }

    /**
     * The core [root] needs, without changing anything.
     *
     * Used at service start, where the config is not being built and must not be touched.
     */
    fun coreOf(root: JsonObject?, socksPort: Int = AppConfig.PORT_AETHER_SOCKS.toInt()): AetherCore? {
        val outbounds = root?.array(KEY_OUTBOUNDS) ?: return null
        val outbound = outbounds.mapNotNull { it.asObject() }.firstOrNull(::isMasqueOutbound) ?: return null
        return coreOfOutbound(outbound, socksPort)
    }

    private fun coreOfOutbound(outbound: JsonObject, socksPort: Int): AetherCore {
        val settings = outbound.obj(KEY_SETTINGS)
        val stream = outbound.obj(KEY_STREAM)
        val warp = stream?.obj(KEY_MASQUE_SETTINGS)?.obj(KEY_WARP)

        val keys = AetherWarpKeys(
            privateKey = warp?.string("privateKey"),
            publicKey = warp?.string("publicKey"),
            address = warp?.string(KEY_ADDRESS),
        ).takeUnless { it.isEmpty }

        return AetherCore.ofMasque(
            address = settings?.string(KEY_ADDRESS),
            port = settings?.int(KEY_PORT),
            transport = transportOf(stream),
            keys = keys,
            socksPort = socksPort,
        )
    }

    /** `h2` when the config's ALPN asks for it, HTTP/3 otherwise — which is the core's default. */
    private fun transportOf(stream: JsonObject?): AetherTransport {
        val alpn = stream?.obj(KEY_TLS)?.array(KEY_ALPN) ?: return AetherTransport.HTTP3
        val names = alpn.mapNotNull { it.asStringOrNull()?.lowercase() }
        return if (names.any { it == "h2" || it.startsWith("h2-") }) AetherTransport.HTTP2 else AetherTransport.HTTP3
    }

    /**
     * Rewrites [root] in place so the bundled core can load it, and reports the core to start.
     *
     * @return null when there is no MASQUE outbound — [root] is then left untouched.
     */
    fun convert(root: JsonObject, socksPort: Int = AppConfig.PORT_AETHER_SOCKS.toInt()): Conversion? {
        val outbounds = root.array(KEY_OUTBOUNDS) ?: return null
        val masqueOutbounds = outbounds.mapNotNull { it.asObject() }.filter(::isMasqueOutbound)
        if (masqueOutbounds.isEmpty()) return null

        val core = coreOfOutbound(masqueOutbounds.first(), socksPort)
        val peer = peerOf(masqueOutbounds.first())

        val tags = mutableListOf<String>()
        for (index in 0 until outbounds.size()) {
            val outbound = outbounds[index].asObject() ?: continue
            if (!isMasqueOutbound(outbound)) continue

            // The tag is kept: `sockopt.dialerProxy` of the main outbound names it, so the chain
            // proxy -> this outbound -> loopback SOCKS -> Aether survives the replacement.
            val tag = outbound.string(KEY_TAG)?.takeIf { it.isNotBlank() } ?: "aether-chain-${tags.size + 1}"
            tags.add(tag)
            outbounds.set(index, socksOutbound(tag, socksPort))
        }

        openThePeerPath(root, peer)
        reportBlockedDns(root)

        LogUtil.i(
            TAG,
            "MASQUE outbound(s) ${tags.joinToString()} run by the Aether core: " +
                    "arguments=${core.arguments.joinToString(" ")}, " +
                    "loopback=${AppConfig.LOOPBACK}:$socksPort, " +
                    "pinned WARP identity=${core.pinnedKeys?.describe() ?: "none"}"
        )
        return Conversion(core, tags)
    }

    /** The loopback SOCKS outbound that takes the place of a MASQUE outbound, keeping its tag. */
    private fun socksOutbound(tag: String, socksPort: Int): JsonObject = JsonObject().apply {
        addProperty(KEY_TAG, tag)
        addProperty(KEY_PROTOCOL, EConfigType.SOCKS.name.lowercase())
        add(KEY_SETTINGS, JsonObject().apply {
            addProperty(KEY_ADDRESS, AppConfig.LOOPBACK)
            addProperty(KEY_PORT, socksPort)
            addProperty("level", AppConfig.DEFAULT_LEVEL)
        })
    }

    /**
     * Lets the core reach its own peer through a config that blocks `udp/443`.
     *
     * A WARP/MASQUE config very often ships `{"network":"udp","port":443,"outboundTag":"block"}`
     * because its author wanted no QUIC on the ordinary path. The core's tunnel *is* QUIC to that
     * peer, so that rule would cut the tunnel it was paired with. A rule pinned to the peer and
     * placed before every other rule sends exactly those packets direct, and leaves every other
     * decision of the config alone.
     */
    private fun openThePeerPath(root: JsonObject, peer: MasquePeer?) {
        if (peer == null) return
        val routing = root.obj(KEY_ROUTING) ?: return
        val rules = routing.array(KEY_RULES) ?: return
        if (!blocksUdp443(rules)) return

        val directTag = directOutboundTag(root)
        if (directTag == null) {
            LogUtil.w(
                TAG,
                "The config blocks udp/443 but has no direct or freedom outbound, so the Aether " +
                        "core's own traffic cannot be excused from that rule"
            )
            return
        }
        if (alreadyExcused(rules, peer, directTag)) return

        val rule = JsonObject().apply {
            addProperty("type", "field")
            addProperty(KEY_NETWORK, "udp")
            addProperty(KEY_OUTBOUND_TAG, directTag)
            if (isAddress(peer.host)) {
                add(KEY_IP, JsonArray().apply { add(peer.host) })
            } else {
                add(KEY_DOMAIN, JsonArray().apply { add("full:${peer.host}") })
            }
            peer.port?.let { addProperty(KEY_PORT, it) }
        }

        val reordered = JsonArray()
        reordered.add(rule)
        rules.forEach { reordered.add(it) }
        routing.add(KEY_RULES, reordered)

        LogUtil.i(TAG, "Excused the Aether peer ${peer.host} from the config's udp/443 block via '$directTag'")
    }

    /** Whether [host] is an address literal, which a rule matches with `ip` rather than `domain`. */
    private fun isAddress(host: String): Boolean = AetherEndpoint.of(host, "1") != null

    private fun alreadyExcused(rules: JsonArray, peer: MasquePeer, directTag: String): Boolean =
        rules.any { element ->
            val rule = element.asObject() ?: return@any false
            if (rule.string(KEY_OUTBOUND_TAG) != directTag) return@any false
            if (rule.string(KEY_NETWORK)?.contains("udp") != true) return@any false
            val targets = (rule.array(KEY_IP)?.mapNotNull { it.asStringOrNull() } ?: emptyList()) +
                    (rule.array(KEY_DOMAIN)?.mapNotNull { it.asStringOrNull() } ?: emptyList())
            targets.any { it == peer.host || it == "full:${peer.host}" }
        }

    private fun blocksUdp443(rules: JsonArray): Boolean = rules.any { element ->
        val rule = element.asObject() ?: return@any false
        if (!rule.outboundTag().equals("block", ignoreCase = true)) return@any false
        val network = rule.string(KEY_NETWORK)
        if (network != null && !network.contains("udp")) return@any false
        portsOf(rule).any { it == 443 }
    }

    /** Warns when the config would leave DNS with nowhere to go; nothing is rewritten. */
    private fun reportBlockedDns(root: JsonObject) {
        val rules = root.obj(KEY_ROUTING)?.array(KEY_RULES) ?: return
        val blocked = rules.any { element ->
            val rule = element.asObject() ?: return@any false
            rule.outboundTag().equals("block", ignoreCase = true) && portsOf(rule).any { it == 53 }
        }
        if (blocked) {
            LogUtil.w(
                TAG,
                "The config blocks port 53, so DNS will not resolve through it; " +
                        "the rule is left as written"
            )
        }
    }

    /**
     * Removes rules that name inbound tags the finished config does not have.
     *
     * Desktop configs are full of them — a `direct-dns` inbound that was never copied across is the
     * usual one. Such a rule can never match, so dropping it changes no decision; it only stops the
     * JSON's DNS rules from looking active when they are not. Call this after the tun inbound has
     * been added, so the tags that add creates count as present.
     */
    fun dropUnreachableInboundRules(root: JsonObject) {
        val inbounds = root.array(KEY_INBOUNDS) ?: return
        val liveTags = inbounds.mapNotNull { it.asObject()?.string(KEY_TAG) }.toSet()
        val rules = root.obj(KEY_ROUTING)?.array(KEY_RULES) ?: return

        for (index in rules.size() - 1 downTo 0) {
            val rule = rules[index].asObject() ?: continue
            val inboundTag = rule.array(KEY_INBOUND_TAG) ?: continue
            val names = inboundTag.mapNotNull { it.asStringOrNull() }.filter { it.isNotBlank() }
            if (names.isEmpty() || names.any { it in liveTags }) continue

            rules.remove(index)
            LogUtil.i(TAG, "Dropped routing rule for missing inbound(s) ${names.joinToString()}")
        }
    }

    // ── JSON helpers ────────────────────────────────────────────────────────────────────────────

    private fun JsonElement.asObject(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonElement.asStringOrNull(): String? =
        takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.obj(key: String): JsonObject? = get(key)?.asObject()

    private fun JsonObject.array(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject.string(key: String): String? =
        get(key)?.asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.int(key: String): Int? {
        val element = get(key) ?: return null
        if (element.isJsonPrimitive && element.asJsonPrimitive.isNumber) return element.asInt
        return string(key)?.toIntOrNull()
    }

    private fun JsonObject.outboundTag(): String = string(KEY_OUTBOUND_TAG).orEmpty()

    /**
     * Every port a rule names.
     *
     * The schema says a string (`"443"`, `"1000-2000"`), but real configs carry a number, a
     * comma-separated string or an array, so all three are read.
     */
    private fun portsOf(rule: JsonObject): List<Int> {
        val element = rule.get(KEY_PORT) ?: return emptyList()
        val texts = when {
            element.isJsonArray -> element.asJsonArray.mapNotNull { it.asPortText() }
            else -> element.asPortText()?.let { listOf(it) } ?: emptyList()
        }
        return texts
            .flatMap { it.split(',') }
            .mapNotNull { it.trim().toIntOrNull() }
    }

    private fun JsonElement.asPortText(): String? = when {
        isJsonPrimitive && asJsonPrimitive.isNumber -> asInt.toString()
        else -> asStringOrNull()
    }

    private fun directOutboundTag(root: JsonObject): String? {
        val outbounds = root.array(KEY_OUTBOUNDS) ?: return null
        val objects = outbounds.mapNotNull { it.asObject() }
        objects.firstOrNull { it.string(KEY_TAG)?.equals("direct", ignoreCase = true) == true }
            ?.let { return it.string(KEY_TAG) }
        return objects
            .firstOrNull { it.string(KEY_PROTOCOL)?.equals(AppConfig.PROTOCOL_FREEDOM, ignoreCase = true) == true }
            ?.string(KEY_TAG)
    }
}

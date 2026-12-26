package com.v2ray.ang.core

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.dto.V2rayConfig.OutboundBean

/**
 * Removes the two masks that are permanently banned in this fork (PERF hard ban).
 *
 * **Why a code-level switch and not a pref default:** on Iranian mobile networks a `fragment` mask makes the TLS
 * ClientHello arrive as several segments that middleboxes either reorder or drop, and a `noise` mask mutates UDP
 * payloads so QUIC/HTTP3 handshakes and Telegram voice calls break. Both are therefore never emitted — not even
 * when an upgraded install still has `pref_fragment_enabled=true` in MMKV, and not even when a user-edited profile
 * carries them inside its `finalMask` JSON.
 *
 * The sanitizer is deliberately narrow: only masks whose `type` is `fragment` or `noise` are dropped. Protocol
 * masks that are required by a transport (KCP `mkcp-legacy`, Hysteria2 `salamander`, `quicParams.udpHop`) are left
 * untouched, because removing them would break those protocols instead of protecting them.
 */
internal object FinalMaskSanitizer {

    const val TYPE_FRAGMENT = "fragment"
    const val TYPE_NOISE = "noise"

    private const val KEY_FINALMASK = "finalmask"
    private const val MAX_DEPTH = 64

    /** Scopes inside a `finalmask` object that carry per-packet masks. */
    private val MASK_SCOPES = listOf("tcp", "udp")

    private val FORBIDDEN_TYPES = setOf(TYPE_FRAGMENT, TYPE_NOISE)
    private val LEGACY_FREEDOM_KEYS = listOf("fragment", "noises")

    /** Sanitizes a typed `finalmask` object; returns `null` when nothing survives. */
    fun sanitize(bean: OutboundBean.StreamSettingsBean.FinalMaskBean?): OutboundBean.StreamSettingsBean.FinalMaskBean? {
        if (bean == null) return null
        val tcp = bean.tcp?.filterNot { isForbidden(it.type) }?.ifEmpty { null }
        val udp = bean.udp?.filterNot { isForbidden(it.type) }?.ifEmpty { null }
        if (tcp == null && udp == null && bean.quicParams == null) return null
        return OutboundBean.StreamSettingsBean.FinalMaskBean(tcp = tcp, udp = udp, quicParams = bean.quicParams)
    }

    /** True for the banned mask types (`fragment`, `noise`). */
    fun isForbidden(type: String?): Boolean = type?.trim()?.lowercase() in FORBIDDEN_TYPES

    /** Returns a copy of [source] without the banned masks; `null` in, `null` out. */
    fun sanitize(source: JsonObject?): JsonObject? {
        if (source == null) return null
        val result = source.deepCopy()
        result.keySet().toList().forEach { key ->
            if (!isMaskScope(key)) return@forEach
            val array = result.get(key) as? JsonArray ?: return@forEach
            val kept = JsonArray()
            array.forEach { element ->
                if (!isForbidden(typeOf(element))) kept.add(element)
            }
            if (kept.size() == 0) result.remove(key) else result.add(key, kept)
        }
        // An empty object would serialise as `{}`, which the core still parses as a mask.
        return result.takeIf { it.size() > 0 }
    }

    /** Sanitizes a JSON string; returns `null` when the input is blank or not a JSON object. */
    fun sanitizeJson(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsed = try {
            JsonParser.parseString(trimmed)
        } catch (e: Exception) {
            return null
        }
        if (!parsed.isJsonObject) return null
        val clean = sanitize(parsed.asJsonObject) ?: return null
        return if (clean.size() == 0) null else clean.toString()
    }

    /** Number of banned masks found in [source]; used for the one-time warning. */
    fun countForbidden(source: JsonObject?): Int {
        if (source == null) return 0
        var count = 0
        source.keySet().forEach { key ->
            if (!isMaskScope(key)) return@forEach
            (source.get(key) as? JsonArray)?.forEach { element ->
                if (isForbidden(typeOf(element))) count++
            }
        }
        return count
    }

    /**
     * Sanitises a **complete config JSON** (C0.6.4).
     *
     * Walks the whole tree so the hard ban holds on every path: hand-written `customConfig`,
     * `xhttp` `extra` (`downloadSettings`), camel/upper-case key spellings and the legacy
     * `freedom` fragment/noises settings.
     *
     * Returns the input untouched when it is not a JSON object or when nothing was stripped, so unrelated
     * formatting is preserved.
     */
    fun sanitizeConfigJson(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return raw.orEmpty()
        val parsed = try {
            JsonParser.parseString(trimmed)
        } catch (e: Exception) {
            return raw.orEmpty()
        }
        if (!parsed.isJsonObject) return raw.orEmpty()
        val root = parsed.asJsonObject
        return if (scrub(root, 0)) root.toString() else raw.orEmpty()
    }

    private fun scrub(element: JsonElement, depth: Int): Boolean {
        if (depth > MAX_DEPTH) return false
        var changed = false
        if (element is JsonObject) {
            for (key in element.keySet().toList()) {
                val child = element.get(key)
                if (key.equals(KEY_FINALMASK, ignoreCase = true) && child is JsonObject && countForbidden(child) > 0) {
                    val cleaned = sanitize(child)
                    if (cleaned == null) element.remove(key) else element.add(key, cleaned)
                    changed = true
                }
            }
            if (isFreedomOutbound(element)) {
                val settings = element.getIgnoreCase("settings") as? JsonObject
                if (settings != null) {
                    for (key in settings.keySet().toList()) {
                        if (LEGACY_FREEDOM_KEYS.any { it.equals(key, ignoreCase = true) }) {
                            settings.remove(key)
                            changed = true
                        }
                    }
                }
            }
            for (child in element.entrySet().map { it.value }) {
                if (scrub(child, depth + 1)) changed = true
            }
        } else if (element is JsonArray) {
            for (child in element) {
                if (scrub(child, depth + 1)) changed = true
            }
        }
        return changed
    }

    private fun isMaskScope(key: String): Boolean = MASK_SCOPES.any { it.equals(key, ignoreCase = true) }

    private fun typeOf(element: JsonElement): String? {
        val type = (element as? JsonObject)?.getIgnoreCase("type") ?: return null
        return if (type.isJsonPrimitive) type.asString else null
    }

    private fun isFreedomOutbound(obj: JsonObject): Boolean {
        val protocol = obj.getIgnoreCase("protocol") ?: return false
        return protocol.isJsonPrimitive && protocol.asString.equals("freedom", ignoreCase = true)
    }

    private fun JsonObject.getIgnoreCase(name: String): JsonElement? =
        entrySet().firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

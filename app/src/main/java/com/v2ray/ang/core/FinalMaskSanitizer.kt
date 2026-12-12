package com.v2ray.ang.core

import com.google.gson.JsonArray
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

    /** Scopes inside a `finalmask` object that carry per-packet masks. */
    private val MASK_SCOPES = listOf("tcp", "udp")

    private val FORBIDDEN_TYPES = setOf(TYPE_FRAGMENT, TYPE_NOISE)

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
        MASK_SCOPES.forEach { scope ->
            val array = result.get(scope) as? JsonArray ?: return@forEach
            val kept = JsonArray()
            array.forEach { element ->
                val type = (element as? JsonObject)?.get("type")?.takeIf { it.isJsonPrimitive }?.asString
                if (type == null || type.lowercase() !in FORBIDDEN_TYPES) {
                    kept.add(element)
                }
            }
            if (kept.size() == 0) {
                result.remove(scope)
            } else {
                result.add(scope, kept)
            }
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
        MASK_SCOPES.forEach { scope ->
            (source.get(scope) as? JsonArray)?.forEach { element ->
                val type = (element as? JsonObject)?.get("type")?.takeIf { it.isJsonPrimitive }?.asString
                if (type?.lowercase() in FORBIDDEN_TYPES) count++
            }
        }
        return count
    }

    /**
     * Sanitises a **complete config JSON** (C0.6.4).
     *
     * The per-builder sanitising covers the unified and legacy-vless paths; a user-authored `customConfig` (and any
     * future builder) bypasses them by definition. This pass walks every `outbounds[].streamSettings.finalmask` so
     * the hard ban holds on *every* path, including a config pasted by hand.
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
        val outbounds = root.get("outbounds") as? JsonArray ?: return raw.orEmpty()
        var changed = false
        outbounds.forEach { element ->
            val outbound = element as? JsonObject ?: return@forEach
            val stream = outbound.get("streamSettings") as? JsonObject ?: return@forEach
            val mask = stream.get("finalmask") as? JsonObject ?: return@forEach
            if (countForbidden(mask) == 0) return@forEach
            changed = true
            val cleaned = sanitize(mask)
            if (cleaned == null) {
                stream.remove("finalmask")
            } else {
                stream.add("finalmask", cleaned)
            }
        }
        return if (changed) root.toString() else raw.orEmpty()
    }
}

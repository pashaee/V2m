package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil

/**
 * Codec for one per-network tuning record.
 *
 * Kept separate from [NetworkTuningStore] so the format can be round-tripped in a plain JVM test, and written
 * defensively: an unknown parameter name, an unknown state or a malformed field is dropped instead of throwing,
 * because losing one learned value is harmless while a crash in config generation is not.
 */
internal object TuningRecordCodec {

    fun encode(record: TuningPolicy.Record): String {
        val json = JsonObject()
        json.addProperty("k", record.networkKey)
        json.addProperty("s", record.state.name)
        json.addProperty("c", record.confidence)
        json.addProperty("lv", record.lastVerified)
        json.addProperty("f", record.failureCount)
        json.addProperty("ph", record.probesThisHour)
        json.addProperty("hb", record.hourBucket)
        json.addProperty("lc", record.lastChangeAt)

        val values = JsonObject()
        record.values.forEach { (param, value) -> values.addProperty(param.name, value) }
        json.add("v", values)

        val demoted = JsonObject()
        record.demoted.forEach { (param, entry) ->
            val item = JsonObject()
            item.addProperty("v", entry.value)
            item.addProperty("u", entry.until)
            demoted.add(param.name, item)
        }
        json.add("d", demoted)
        return json.toString()
    }

    fun decode(networkKey: String, raw: String?): TuningPolicy.Record? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return try {
            val json = JsonParser.parseString(trimmed)
            if (!json.isJsonObject) return null
            val obj = json.asJsonObject

            val values = HashMap<TuningPolicy.Param, String>()
            obj.getAsJsonObject("v")?.entrySet()?.forEach { (name, value) ->
                val param = paramOf(name) ?: return@forEach
                if (value.isJsonPrimitive) values[param] = value.asString
            }

            val demoted = HashMap<TuningPolicy.Param, TuningPolicy.Demoted>()
            obj.getAsJsonObject("d")?.entrySet()?.forEach { (name, value) ->
                val param = paramOf(name) ?: return@forEach
                val item = value.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val heldValue = item.get("v")?.takeIf { it.isJsonPrimitive }?.asString ?: return@forEach
                val until = item.get("u")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
                demoted[param] = TuningPolicy.Demoted(heldValue, until)
            }

            TuningPolicy.Record(
                networkKey = obj.get("k")?.takeIf { it.isJsonPrimitive }?.asString ?: networkKey,
                state = stateOf(obj.get("s")?.takeIf { it.isJsonPrimitive }?.asString),
                values = values,
                demoted = demoted,
                confidence = intOf(obj, "c"),
                lastVerified = longOf(obj, "lv"),
                failureCount = intOf(obj, "f"),
                probesThisHour = intOf(obj, "ph"),
                hourBucket = longOf(obj, "hb"),
                lastChangeAt = longOf(obj, "lc"),
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun paramOf(name: String): TuningPolicy.Param? =
        TuningPolicy.Param.entries.firstOrNull { it.name == name }

    private fun stateOf(name: String?): TuningPolicy.State =
        TuningPolicy.State.entries.firstOrNull { it.name == name } ?: TuningPolicy.State.CONSERVATIVE

    private fun intOf(obj: JsonObject, name: String): Int =
        obj.get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: 0

    private fun longOf(obj: JsonObject, name: String): Long =
        obj.get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() } ?: 0L
}

/**
 * Per-network persistence and the public API of the adaptive engine.
 *
 * Records live in MMKV under `net_tune_<hash>` ([NetworkIdentity.storeKey]) and are never exported: a restored
 * backup must not teach a new device what worked on another network. Losing them is harmless — the engine simply
 * starts from the conservative baseline again.
 *
 * The store stays deliberately thin. Deciding *what* may be explored lives in [TuningPolicy]; deciding *whether* a
 * probe succeeded needs live metrics (stall/TTFB/loss), whose collector is wired in the service layer and is
 * device-pending for this phase.
 */
internal object NetworkTuningStore {

    fun load(networkKey: String): TuningPolicy.Record {
        val stored = runCatching {
            MmkvManager.decodeSettingsString(NetworkIdentity.storeKey(networkKey))
        }.getOrNull()
        return TuningRecordCodec.decode(networkKey, stored) ?: TuningPolicy.Record(networkKey = networkKey)
    }

    fun save(record: TuningPolicy.Record): Boolean = runCatching {
        MmkvManager.encodeSettings(NetworkIdentity.storeKey(record.networkKey), TuningRecordCodec.encode(record))
        LogUtil.d(
            AppConfig.TAG,
            "NetworkTuningStore: saved ${NetworkIdentity.redact(record.networkKey)} " +
                    "state=${record.state} confidence=${record.confidence}"
        )
        true
    }.getOrElse { false }

    /** Forgets everything learned on one network (diagnostic screen / "reset this network"). */
    fun reset(networkKey: String): Boolean = runCatching {
        MmkvManager.encodeSettings(NetworkIdentity.storeKey(networkKey), "")
        true
    }.getOrElse { false }

    /**
     * The capability verdict the engine is allowed to trust.
     *
     * Version-keyed and strict on purpose (ME-17): only a *proven* `supported` verdict for the running core may
     * enable a parameter. `null`/`false` both mean "do not emit".
     */
    fun capabilityVerdict(capability: String): Boolean =
        CoreConfigCapabilities.isSupportedStrictly(capability)

    // The probe being observed right now. Kept in memory (the engine and the config builder run in the same
    // daemon process); it is cleared as soon as the probe is accepted or demoted.
    @Volatile
    private var pendingNetworkKey: String? = null

    @Volatile
    private var pendingParam: TuningPolicy.Param? = null

    @Volatile
    private var pendingValue: String? = null

    /** Marks one parameter/value as "under observation" so the config build emits it before the verdict. */
    fun setPending(networkKey: String, param: TuningPolicy.Param, value: String) {
        pendingNetworkKey = networkKey
        pendingParam = param
        pendingValue = value
    }

    fun clearPending() {
        pendingNetworkKey = null
        pendingParam = null
        pendingValue = null
    }

    fun pendingValueFor(networkKey: String): String? =
        if (pendingNetworkKey == networkKey) pendingValue else null

    /**
     * The learned values the config build must overlay right now, plus the single value under observation.
     * Conservative/manual modes return nothing, so the user's own settings stay in effect.
     */
    fun valuesForBuild(networkKey: String, mode: TuningPolicy.Mode): Map<TuningPolicy.Param, String> {
        // Only *learned* values override the user's settings; the conservative floor is never forced on top of them.
        if (!TuningPolicy.isAdaptive(mode)) return emptyMap()
        val record = load(networkKey)
        val learned = record.values.filter { (param, value) -> record.demoted[param]?.value != value }
        val param = pendingParam
        val value = pendingValue
        return if (param != null && value != null && pendingNetworkKey == networkKey) {
            learned + (param to value)
        } else {
            learned
        }
    }
    /** The values the engine would emit right now for [networkKey] under [mode]. */
    fun effectiveValues(networkKey: String, mode: TuningPolicy.Mode): Map<TuningPolicy.Param, String> =
        TuningPolicy.effectiveValues(load(networkKey), mode)

    /** The next single probe for [networkKey], or `null` when the engine is done / not allowed to probe. */
    fun nextProbe(
        networkKey: String,
        mode: TuningPolicy.Mode,
        now: Long,
        currentValue: (TuningPolicy.Param) -> String? = { null },
    ): Pair<TuningPolicy.Param, String>? =
        TuningPolicy.nextProbe(load(networkKey), mode, now, ::capabilityVerdict, currentValue = currentValue)

    /** Records a successful probe and persists the record. */
    fun recordSuccess(networkKey: String, param: TuningPolicy.Param, value: String, now: Long): TuningPolicy.Record {
        val updated = TuningPolicy.onProbeSuccess(load(networkKey), param, value, now)
        save(updated)
        return updated
    }

    /** Records a failed probe (demote + hold) and persists the record. */
    fun recordFailure(networkKey: String, param: TuningPolicy.Param, value: String, now: Long): TuningPolicy.Record {
        val updated = TuningPolicy.onProbeFailure(load(networkKey), param, value, now)
        save(updated)
        return updated
    }

    /** True while [param] is demoted for [networkKey] (a value that broke on this link). */
    fun isDemoted(networkKey: String, param: TuningPolicy.Param, now: Long): Boolean {
        val held = load(networkKey).demoted[param] ?: return false
        return now < held.until
    }

    /**
     * F4: fake DNS broke on this network — keep it off there for the demote hold.
     *
     * Called when the watchdog demotes a link: the value is removed from the learned set and held as demoted, so the
     * next config build on *this* network leaves fake DNS out (`FakeDnsPolicy.isAutoActive`). Other networks are
     * unaffected, and the automatic decision returns after [TuningPolicy.DEMOTE_HOLD_MS].
     */
    fun demoteFakeDns(networkKey: String, now: Long): Boolean = runCatching {
        val record = load(networkKey)
        val updated = record.copy(
            values = record.values - TuningPolicy.Param.FAKE_DNS,
            demoted = record.demoted + (
                    TuningPolicy.Param.FAKE_DNS to
                            TuningPolicy.Demoted("true", now + TuningPolicy.DEMOTE_HOLD_MS)
                    ),
            lastChangeAt = now,
        )
        save(updated)
    }.getOrElse { false }

    /** Applies a watchdog signal (stall / TTFB spike / CF error spike). */
    fun recordWatchdog(networkKey: String, now: Long): TuningPolicy.Record {
        val updated = TuningPolicy.onWatchdogFailure(load(networkKey), now)
        save(updated)
        return updated
    }
}


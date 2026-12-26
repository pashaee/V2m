package com.v2ray.ang.core

import com.v2ray.ang.handler.MmkvManager

/**
 * C2 wiring: persistence for [DnsPinScope].
 *
 * Replaces the old global `dns_pin_<host>` entry with the per-network key from [DnsPinScope], so a pin learned
 * on one network can never be used on another. A handover bumps a persisted generation, which makes every
 * existing entry unusable until it is revalidated (answers can change across a handover).
 *
 * Storage is injectable so the whole rule is JVM-testable without MMKV.
 */
internal object DnsPinStore {

    private const val GENERATION_KEY = "dns_pin_generation"

    internal interface Storage {
        fun read(key: String): String?
        fun write(key: String, value: String?)
        fun readGeneration(): Long
        fun writeGeneration(generation: Long)
    }

    private object MmkvStorage : Storage {
        override fun read(key: String): String? = MmkvManager.decodeSettingsString(key)
        override fun write(key: String, value: String?) {
            MmkvManager.encodeSettings(key, value.orEmpty())
        }

        override fun readGeneration(): Long = MmkvManager.decodeSettingsLong(GENERATION_KEY, 0L)
        override fun writeGeneration(generation: Long) {
            // The value is read back with `decodeSettingsLong`, so it must be stored as a Long: MMKV keeps the
            // type of a key, and a String-typed entry makes the read fall back to the default (generation stays 1).
            MmkvManager.encodeSettings(GENERATION_KEY, generation)
        }
    }

    @Volatile
    internal var storage: Storage = MmkvStorage

    data class Entry(val ips: List<String>, val validatedAt: Long, val generation: Long)

    fun currentGeneration(): Long = storage.readGeneration()

    /** After a handover every entry is stale, including the ones of the new network. */
    fun invalidateAll(): Long {
        val next = currentGeneration() + 1
        storage.writeGeneration(next)
        return next
    }

    /** The generation-scoped MMKV key used by the config builder's validated outbound pins. */
    fun pinKey(networkKey: String, host: String): String =
        DnsPinScope.storeKey(networkKey, host) + "_g" + currentGeneration()

    fun encode(entry: Entry): String =
        entry.ips.joinToString(",") + "|" + entry.validatedAt + "|" + entry.generation

    fun decode(raw: String?): Entry? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split("|")
        if (parts.size != 3) return null
        val ips = parts[0].split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val validatedAt = parts[1].toLongOrNull() ?: return null
        val generation = parts[2].toLongOrNull() ?: return null
        if (ips.isEmpty()) return null
        return Entry(ips, validatedAt, generation)
    }

    /** The usable pin for [host] on [networkKey] right now, or null. */
    fun load(networkKey: String, host: String, now: Long): List<String>? {
        val decoded = decode(storage.read(DnsPinScope.storeKey(networkKey, host))) ?: return null
        val entry = DnsPinScope.Entry(
            networkKey = networkKey,
            host = host,
            ips = decoded.ips,
            validatedAt = decoded.validatedAt,
            handoverGeneration = decoded.generation,
        )
        if (!DnsPinScope.isUsable(entry, networkKey, now, currentGeneration())) return null
        return decoded.ips
    }

    fun save(networkKey: String, host: String, ips: List<String>, now: Long) {
        if (ips.isEmpty()) return
        val entry = Entry(ips.distinct(), now, currentGeneration())
        storage.write(DnsPinScope.storeKey(networkKey, host), encode(entry))
    }

    /**
     * Stores a validated answer only when no handover happened while the lookup was running.
     *
     * A DNS lookup that started on network A can finish after the tunnel moved to network B. Writing that answer with
     * the *current* generation would make it look fresh on the new network and defeat the whole point of
     * [DnsPinScope] ("a late answer of the previous network" in the phase-3 test list). The caller captures
     * [currentGeneration] before the lookup and passes it here; a mismatch drops the write, which only costs one
     * revalidation.
     *
     * @return true when the answer was stored
     */
    fun saveIfFresh(
        networkKey: String,
        host: String,
        ips: List<String>,
        now: Long,
        lookupGeneration: Long,
    ): Boolean {
        if (ips.isEmpty()) return false
        if (currentGeneration() != lookupGeneration) return false
        save(networkKey, host, ips, now)
        return true
    }

    /** Test hook. */
    fun useStorageForTest(replacement: Storage) {
        storage = replacement
    }
}

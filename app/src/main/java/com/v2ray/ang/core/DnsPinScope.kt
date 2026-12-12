package com.v2ray.ang.core

/**
 * Per-network DNS pinning (PERF-07, builds on HI-04/ME-03).
 *
 * A pinned address is only "the right one" for the network it was learned on: CDN and origin answers differ by
 * region/carrier, so a healthy pin from network A must never be authoritative on network B, and a handover must
 * revalidate rather than keep using it.
 *
 * Two invariants:
 * 1. the store key includes the network identity, so two networks cannot see each other's pins;
 * 2. an entry is usable only when its network matches, it has not expired, and it was **validated** (a bogon or a
 *    poisoned answer is never pinned — that filter lives in `DnsBootstrapPolicy`/`Utils.isPrivateAddress`).
 */
internal object DnsPinScope {

    const val TTL_MS = 24 * 60 * 60 * 1000L

    data class Entry(
        val networkKey: String,
        val host: String,
        val ips: List<String>,
        val validatedAt: Long,
        val handoverGeneration: Long = 0,
    )

    /** Storage key: one namespace per network, host hashed so the key stays short and log-safe. */
    fun storeKey(networkKey: String, host: String): String =
        "dns_pin_" + networkKey.removePrefix(NetworkIdentity.PREFIX) + "_" + shortHash(host)

    /**
     * Whether [entry] may be used for [currentNetworkKey] right now.
     *
     * @param currentGeneration bumped on every handover; an entry from an older generation is revalidated first
     */
    fun isUsable(
        entry: Entry,
        currentNetworkKey: String,
        now: Long,
        currentGeneration: Long,
        ttlMs: Long = TTL_MS,
    ): Boolean {
        if (entry.networkKey != currentNetworkKey) return false
        if (entry.ips.isEmpty()) return false
        if (entry.handoverGeneration != currentGeneration) return false
        return now - entry.validatedAt in 0..ttlMs
    }

    /** After a handover every pin is stale, including the ones of the new network (answers may differ). */
    fun invalidateAll(entries: List<Entry>, newGeneration: Long): List<Entry> =
        entries.map { it.copy(handoverGeneration = newGeneration, validatedAt = 0) }

    private fun shortHash(host: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(host.trim().lowercase().toByteArray(Charsets.UTF_8))
        return buildString(8) { for (i in 0 until 4) append("%02x".format(digest[i])) }
    }
}

package com.v2ray.ang.core

/**
 * DECOY-PTR test doubles.
 *
 * The resolver and its cache are pure seams, so every JVM test injects one of these instead of touching the
 * network or MMKV (the production UDP transport is used only on a device).
 */
internal class FixedDecoyTransport(
    private val replies: List<DecoySniResolver.Reply>,
) : DecoySniResolver.Transport {

    val servers = mutableListOf<String>()
    val timeoutsMs = mutableListOf<Long>()

    override fun lookup(server: String, name: String, timeoutMs: Long): DecoySniResolver.Reply {
        servers += server
        timeoutsMs += timeoutMs
        return replies.getOrElse(servers.size - 1) { replies.lastOrNull() ?: DecoySniResolver.Reply.Failed }
    }
}

/** In-memory stand-in for the MMKV-backed per-network pointer cache. */
internal class InMemoryDecoyPtrStorage : NetworkTuningStore.DecoyPtrStorage {

    val values = mutableMapOf<String, String>()

    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String?) {
        if (value.isNullOrEmpty()) values.remove(key) else values[key] = value
    }
}

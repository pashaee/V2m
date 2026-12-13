package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager

/**
 * ME-18 wiring: "the local DNS hijack was skipped because a resolver could not be pinned" was only a log line.
 *
 * The decision is made while the config is built in the daemon process, but the user is looking at the UI
 * process, so the notice is persisted (MMKV is opened in multi-process mode) and shown as a runtime banner.
 * The storage is injectable so the publish/consume flow is testable on a plain JVM.
 */
internal object HijackSkipNotifier {

    internal interface Storage {
        fun write(message: String?)
        fun read(): String?
    }

    private object MmkvStorage : Storage {
        override fun write(message: String?) {
            MmkvManager.encodeSettings(AppConfig.PREF_DNS_HIJACK_SKIPPED, message.orEmpty())
        }

        override fun read(): String? =
            MmkvManager.decodeSettingsString(AppConfig.PREF_DNS_HIJACK_SKIPPED)?.takeIf { it.isNotBlank() }
    }

    @Volatile
    internal var storage: Storage = MmkvStorage

    /** A stable, user-facing sentence naming the host(s) that could not be pinned. */
    fun messageFor(unresolvedHosts: List<String>): String {
        val hosts = unresolvedHosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val where = if (hosts.isEmpty()) "the configured resolver" else hosts.joinToString(", ")
        return "Local DNS hijack is off: $where could not be pinned, so DNS is sent through the proxy instead."
    }

    /** Parks the notice for the UI (first cause wins until it is consumed/cleared). */
    fun publish(message: String?) {
        val text = message?.takeIf { it.isNotBlank() } ?: return
        storage.write(text)
    }

    /** The notice the UI should show, or `null` when there is nothing to show. */
    fun current(): String? = storage.read()?.takeIf { it.isNotBlank() }

    fun clear() {
        storage.write(null)
    }

    /** Test hook: swap the backing store without touching MMKV. */
    fun useStorageForTest(replacement: Storage) {
        storage = replacement
    }
}

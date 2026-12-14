package com.v2ray.ang.handler

/**
 * ME-003: one logical save for a CUSTOM profile (metadata payload + raw JSON + group index).
 *
 * MMKV writes each key independently, so a failure on the second write used to leave a new
 * metadata record with an old/empty raw payload (or a new profile that the index does not know).
 * The transaction writes raw first, then metadata, then the index; any failure rolls the already
 * written payloads back to their previous values and asks the caller to undo the index change.
 *
 * Pure: storage access is injected so the failure ordering can be unit-tested on a JVM.
 */
internal class ProfileWriteTransaction(
    private val readProfile: (String) -> String?,
    private val readRaw: (String) -> String?,
    private val writeProfile: (String, String) -> Boolean,
    private val writeRaw: (String, String) -> Boolean,
    private val removeProfile: (String) -> Unit,
    private val removeRaw: (String) -> Unit,
) {

    /**
     * @param publishIndex adds the key to the group index; returns false on failure.
     * @param rollbackIndex restores the index/selection captured before [publishIndex].
     * @throws ProfileStorageException after a full best-effort rollback.
     */
    fun execute(
        key: String,
        profileJson: String,
        raw: String?,
        publishIndex: () -> Boolean,
        rollbackIndex: () -> Unit = {},
    ) {
        val oldProfile = readProfile(key)
        val oldRaw = readRaw(key)
        var wroteRaw = false
        var wroteProfile = false
        try {
            if (raw != null) {
                if (!writeRaw(key, raw)) throw ProfileStorageException("Failed to save raw profile payload")
                wroteRaw = true
            }
            if (!writeProfile(key, profileJson)) throw ProfileStorageException("Failed to save profile payload")
            wroteProfile = true
            if (!publishIndex()) throw ProfileStorageException("Failed to publish profile index")
        } catch (e: Exception) {
            runCatching { rollbackIndex() }
            if (wroteProfile) restoreProfile(key, oldProfile)
            if (wroteRaw) restoreRaw(key, oldRaw)
            throw if (e is ProfileStorageException) e else ProfileStorageException(
                "Failed to save profile: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    private fun restoreProfile(key: String, old: String?) {
        runCatching {
            if (old == null) removeProfile(key) else writeProfile(key, old)
        }
    }

    private fun restoreRaw(key: String, old: String?) {
        runCatching {
            if (old == null) removeRaw(key) else writeRaw(key, old)
        }
    }
}

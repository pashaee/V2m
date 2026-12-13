package com.v2ray.ang.core

/**
 * Maps an MMKV store id to a recovery decision (ME-06 wiring).
 *
 * MMKV's own handler returns a *strategy* (`OnErrorRecover` / `OnErrorDiscard`), but which one is right depends on
 * what the store holds — that decision lives in [MmkvRecoveryPolicy] and this object is the bridge. It is pure and
 * kept out of `MmkvManager` so the mapping can be tested on a JVM (the manager drags in the native library).
 *
 * The old code always returned `OnErrorRecover`. For a profile store that is the worst possible answer: MMKV hands
 * back the truncated view, the UI shows an empty list, and the next save persists the emptiness over the file.
 */
internal object MmkvRecoveryDecider {

    /** Store ids, kept in sync with `MmkvManager`'s private constants. */
    const val ID_MAIN = "MAIN"
    const val ID_PROFILE_FULL_CONFIG = "PROFILE_FULL_CONFIG"
    const val ID_SERVER_RAW = "SERVER_RAW"
    const val ID_SERVER_AFF = "SERVER_AFF"
    const val ID_SUB = "SUB"
    const val ID_ASSET = "ASSET"
    const val ID_SETTING = "SETTING"

    fun storeFor(storeId: String): MmkvRecoveryPolicy.Store = when (storeId.trim().uppercase()) {
        ID_MAIN, ID_PROFILE_FULL_CONFIG, ID_SERVER_RAW, ID_SERVER_AFF -> MmkvRecoveryPolicy.Store.PROFILE
        ID_SUB -> MmkvRecoveryPolicy.Store.SUBSCRIPTION
        ID_ASSET -> MmkvRecoveryPolicy.Store.ASSET
        ID_SETTING -> MmkvRecoveryPolicy.Store.SETTINGS
        // The per-network tuning records live in the settings store; treat an unknown id as that.
        else -> MmkvRecoveryPolicy.Store.SETTINGS
    }

    fun decide(storeId: String, failure: MmkvRecoveryPolicy.Failure): MmkvRecoveryPolicy.Action =
        MmkvRecoveryPolicy.decide(storeFor(storeId), failure)

    /**
     * True when MMKV must be told to drop the file instead of handing back a truncated view.
     *
     * MMKV accepts exactly one strategy, so a store that can be *recovered* (asset/settings) must not be discarded
     * even though the policy also drops the in-memory view.
     */
    fun mustDiscard(storeId: String, failure: MmkvRecoveryPolicy.Failure): Boolean {
        val action = decide(storeId, failure)
        return action.discard && !action.recover
    }

    /** Maps a CRC/length failure reason to the policy's failure kind (both are corruption). */
    fun failureFor(reason: String?): MmkvRecoveryPolicy.Failure =
        if (reason?.contains("length", ignoreCase = true) == true) {
            MmkvRecoveryPolicy.Failure.CORRUPT
        } else {
            MmkvRecoveryPolicy.Failure.CORRUPT
        }
}

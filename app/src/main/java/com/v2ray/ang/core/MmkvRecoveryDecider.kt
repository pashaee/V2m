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

    /**
     * Maps a producer's failure reason to the policy's failure kind.
     *
     * What the producers actually pass today: `MmkvManager` invokes the MMKV handler only for a CRC
     * failure or a file-length failure (both corruption), so a real `UNAVAILABLE` signal is not
     * available from that path. The distinction is kept for callers that do have one, but an unknown
     * string is treated as the conservative `CORRUPT` case rather than guessing a destructive
     * recovery from exception text. `MmkvRecoveryPolicy.decide` currently answers the same for both
     * kinds per store, so this classification cannot introduce a new discard path on its own.
     */
    fun failureFor(reason: String?): MmkvRecoveryPolicy.Failure {
        val value = reason?.lowercase().orEmpty()
        return if (value.contains("unavailable") ||
            value.contains("failed to open") ||
            value.contains("locked") ||
            value.contains("permission")
        ) {
            MmkvRecoveryPolicy.Failure.UNAVAILABLE
        } else {
            MmkvRecoveryPolicy.Failure.CORRUPT
        }
    }
}

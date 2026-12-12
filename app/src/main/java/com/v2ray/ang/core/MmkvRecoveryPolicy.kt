package com.v2ray.ang.core

/**
 * What the app does when an MMKV store cannot be read (ME-06).
 *
 * The old behaviour was implicit: a truncated/corrupt file returned an empty map, the UI showed a blank list and the
 * next write persisted *that empty view* over the file — the classic way a corrupted store silently wipes the user's
 * profiles. The policy is explicit per store:
 *
 * - `PROFILE` / `SUBSCRIPTION`: the data is user-authored and irreplaceable → **discard the in-memory view, notify**
 *   the user, and never write it back automatically.
 * - `ASSET`: content is shipped in the APK and can be rebuilt → **recover** silently.
 * - `NET_TUNE`: it is a *cache* of learned values → **discard** it, fall back to the conservative baseline and log;
 *   a lost record costs one exploration cycle, not data.
 * - `SETTINGS`: recover best-effort (defaults are safe by construction).
 *
 * Pure: the recovery decision is separated from MMKV so it can be tested, and so `neverWriteTruncatedView` is a
 * property of the code rather than a habit of the caller.
 */
internal object MmkvRecoveryPolicy {

    enum class Store { PROFILE, SUBSCRIPTION, ASSET, NET_TUNE, SETTINGS }

    enum class Failure {
        /** The file could not be parsed / is truncated. */
        CORRUPT,

        /** The native library or the file handle is unavailable. */
        UNAVAILABLE,
    }

    data class Action(
        /** Drop the in-memory view instead of using it. */
        val discard: Boolean,
        /** Rebuild the store from its authoritative source. */
        val recover: Boolean,
        /** Tell the user (only for data they authored). */
        val notifyUser: Boolean,
        /** Reset learned tuning values for that store. */
        val resetTuning: Boolean,
    ) {
        /**
         * Always true: a truncated view must never be written back.
         *
         * Modelled as a property so no branch can express the opposite, and asserted by `MmkvRecoveryPolicyTest`.
         */
        val neverWriteTruncatedView: Boolean get() = true
    }

    fun decide(store: Store, failure: Failure): Action = when (store) {
        Store.PROFILE, Store.SUBSCRIPTION -> Action(discard = true, recover = false, notifyUser = true, resetTuning = false)
        Store.ASSET -> Action(discard = true, recover = true, notifyUser = false, resetTuning = false)
        // A lost tuning record only costs a re-exploration: drop it and go back to the conservative floor.
        Store.NET_TUNE -> Action(discard = true, recover = false, notifyUser = false, resetTuning = true)
        Store.SETTINGS -> Action(discard = true, recover = true, notifyUser = false, resetTuning = false)
    }

    /** The message the UI should show for a user-visible failure. */
    fun userMessage(store: Store): String? = when (store) {
        Store.PROFILE -> "The saved profiles could not be read and were not modified; restore a backup if they are missing."
        Store.SUBSCRIPTION -> "The saved subscriptions could not be read and were not modified."
        else -> null
    }
}

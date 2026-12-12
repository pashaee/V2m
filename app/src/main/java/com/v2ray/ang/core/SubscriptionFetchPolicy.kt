package com.v2ray.ang.core

/**
 * Whether a subscription may be fetched **outside** the tunnel (ME-16/P0).
 *
 * The default is "no". A direct fetch hands the subscription URL (which embeds the token) to the carrier path the
 * censorship apparatus watches, and on an Iranian mobile link it usually fails anyway. It stays available as an
 * explicit opt-in for users on networks where the tunnel itself cannot start yet.
 */
internal object SubscriptionFetchPolicy {

    /**
     * @param optIn the user's `pref_allow_direct_subscription` (default `false`)
     * @param tunnelRunning whether the core is up; a running tunnel always means the fetch goes through it
     */
    fun canFetchDirectly(optIn: Boolean, tunnelRunning: Boolean): Boolean = optIn && !tunnelRunning

    /** One-line reason for the log, so a failed update is explainable. */
    fun describe(optIn: Boolean, tunnelRunning: Boolean): String = when {
        tunnelRunning -> "tunnel is running, direct fallback not needed"
        optIn -> "tunnel is down and the user opted into a direct fetch"
        else -> "tunnel is down and direct fallback is disabled (pref_allow_direct_subscription=false)"
    }
}

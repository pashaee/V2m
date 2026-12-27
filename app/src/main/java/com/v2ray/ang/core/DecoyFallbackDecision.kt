package com.v2ray.ang.core

/**
 * C-004: may a failed core start be retried once without the **app-owned** dial mode?
 *
 * The exact wording of the core's rejection (`unsupported dialMode: Decoy222.auto.…`) came from a KDoc and is not
 * confirmed on a device, so ownership is decided on this side instead of on the suffix of the message: the error
 * must reject a dial mode (case-insensitive), the configuration we just handed over must carry the
 * `Decoy222.auto.` mode this app adds, and the builder must have supplied the reversible override
 * (`ConfigResult.withoutGlobalDecoy`). Only then is it *our* dial mode that was refused and one bounded attempt
 * may run without it; every other exception stays a real start failure.
 */
internal object DecoyFallbackDecision {

    /** Token of a core rejecting an unknown dial mode, whatever the rest of its message is. */
    const val REJECTION_TOKEN = "unsupported dialMode"

    /** The dial mode this app adds and can strip again. */
    const val OWNED_DIAL_MODE_TOKEN = "Decoy222.auto."

    fun isOwnedDialModeRejection(
        message: String?,
        content: String,
        hasOwnedOverride: Boolean,
        canStrip: Boolean,
        running: Boolean,
        stopping: Boolean,
    ): Boolean =
        canStrip && !running && !stopping && hasOwnedOverride &&
            content.contains(OWNED_DIAL_MODE_TOKEN) &&
            message.orEmpty().contains(REJECTION_TOKEN, ignoreCase = true)
}

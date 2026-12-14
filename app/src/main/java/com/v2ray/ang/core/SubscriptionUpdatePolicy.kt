package com.v2ray.ang.core

import com.v2ray.ang.dto.SubscriptionUpdateResult

/**
 * HI-006: the manual "update" action and the scheduled auto-update are separate decisions.
 *
 * A user-initiated update must fetch even when `pref_update_subscription` is off; that switch only gates the
 * background job. Auto-test is a *post-fetch* step, so it may not replace the fetch, and it must never run
 * against the previous list after a failed fetch.
 */
internal object SubscriptionUpdatePolicy {

    /** True when this request may perform the network fetch. */
    fun shouldFetch(forcedUpdate: Boolean, autoUpdateEnabled: Boolean): Boolean =
        forcedUpdate || autoUpdateEnabled

    /**
     * True when the fetch actually brought a new server list.
     *
     * The profile *count* is irrelevant: a subscription can serve the same number of profiles with different
     * content. Only a real parsed response counts as success.
     */
    fun fetchSucceeded(result: SubscriptionUpdateResult): Boolean =
        result.successCount > 0 && result.configCount > 0

    /**
     * The test/remove/sort phase needs both a successful fetch and the user's auto-test switch.
     *
     * @param fetched whether [shouldFetch] was true and [fetchSucceeded] afterwards
     */
    fun shouldRunPostFetchPhase(fetched: Boolean, autoTestEnabled: Boolean): Boolean =
        fetched && autoTestEnabled
}

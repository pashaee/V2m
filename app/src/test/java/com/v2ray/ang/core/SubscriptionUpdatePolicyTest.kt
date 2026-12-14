package com.v2ray.ang.core

import com.v2ray.ang.dto.SubscriptionUpdateResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-006: the user's manual update must fetch even with the background switch off, and the post-fetch
 * phase may never run against the previous list.
 */
class SubscriptionUpdatePolicyTest {

    @Test
    fun aManualUpdateFetchesInAllFourSwitchCombinations() {
        // (forcedUpdate, autoUpdateEnabled) -> always fetch when the user asked for it
        assertTrue(SubscriptionUpdatePolicy.shouldFetch(forcedUpdate = true, autoUpdateEnabled = true))
        assertTrue(SubscriptionUpdatePolicy.shouldFetch(forcedUpdate = true, autoUpdateEnabled = false))
    }

    @Test
    fun theScheduledJobStillHonoursTheBackgroundSwitch() {
        assertTrue(SubscriptionUpdatePolicy.shouldFetch(forcedUpdate = false, autoUpdateEnabled = true))
        assertFalse(SubscriptionUpdatePolicy.shouldFetch(forcedUpdate = false, autoUpdateEnabled = false))
    }

    @Test
    fun theSameProfileCountWithNewContentIsStillASuccess() {
        // 5 profiles before, 5 now, but the list really was re-fetched and re-parsed.
        assertTrue(
            SubscriptionUpdatePolicy.fetchSucceeded(
                SubscriptionUpdateResult(configCount = 5, successCount = 1)
            )
        )
    }

    @Test
    fun aFailedFetchIsNotASuccess() {
        assertFalse(SubscriptionUpdatePolicy.fetchSucceeded(SubscriptionUpdateResult()))
        assertFalse(
            SubscriptionUpdatePolicy.fetchSucceeded(
                SubscriptionUpdateResult(configCount = 0, successCount = 0, failureCount = 1)
            )
        )
        // A response that parsed to nothing must not be reported as an update.
        assertFalse(
            SubscriptionUpdatePolicy.fetchSucceeded(
                SubscriptionUpdateResult(configCount = 0, successCount = 1)
            )
        )
    }

    @Test
    fun autoTestNeverReplacesTheFetchAndNeverRunsAfterAFailure() {
        assertTrue(SubscriptionUpdatePolicy.shouldRunPostFetchPhase(fetched = true, autoTestEnabled = true))
        // Auto-test on, no fetch: nothing to test, and the old list must not be pinged.
        assertFalse(SubscriptionUpdatePolicy.shouldRunPostFetchPhase(fetched = false, autoTestEnabled = true))
        assertFalse(SubscriptionUpdatePolicy.shouldRunPostFetchPhase(fetched = true, autoTestEnabled = false))
    }
}

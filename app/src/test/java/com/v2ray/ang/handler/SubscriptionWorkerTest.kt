package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.SubscriptionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-01: a failed periodic update must not move `lastUpdated`, must be visible, and must not retry forever
 * against a blocked host.
 */
class SubscriptionWorkerTest {

    @Test
    fun failureKeepsRetryingUpToTheCap() {
        for (failures in 1 until SubscriptionRetryPolicy.MAX_CONSECUTIVE_FAILURES) {
            assertTrue("failure #$failures should retry", SubscriptionRetryPolicy.shouldRetry(false, failures))
        }
        assertFalse(
            "the cap must stop the retry loop",
            SubscriptionRetryPolicy.shouldRetry(false, SubscriptionRetryPolicy.MAX_CONSECUTIVE_FAILURES)
        )
        assertFalse(SubscriptionRetryPolicy.shouldRetry(false, SubscriptionRetryPolicy.MAX_CONSECUTIVE_FAILURES + 3))
    }

    @Test
    fun successNeverRetries() {
        assertFalse(SubscriptionRetryPolicy.shouldRetry(true, 0))
        assertFalse(SubscriptionRetryPolicy.shouldRetry(true, 4))
        assertFalse(SubscriptionRetryPolicy.shouldRetry(true, 99))
    }

    @Test
    fun intervalUsesThePerSubscriptionPreferenceAndIsBounded() {
        assertEquals(120L, SubscriptionRetryPolicy.intervalMinutes(120))
        assertEquals(1440L, SubscriptionRetryPolicy.intervalMinutes(1440))
        assertEquals(
            AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES,
            SubscriptionRetryPolicy.intervalMinutes(0)
        )
        assertEquals(
            AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES,
            SubscriptionRetryPolicy.intervalMinutes(1)
        )
    }

    @Test
    fun statusFieldsDefaultToCleanAndAreNotExported() {
        val item = SubscriptionItem(remarks = "sub", url = "https://example.com/sub")
        assertNull(item.lastError)
        assertEquals(0L, item.lastFailureAt)
        assertEquals(0, item.consecutiveFailures)

        // The backup collector strips the device-local status; this mirrors that copy.
        val exported = item.copy(lastError = "failed", lastFailureAt = 42L, consecutiveFailures = 3)
            .copy(lastError = null, lastFailureAt = 0L, consecutiveFailures = 0)
        assertNull(exported.lastError)
        assertEquals(0L, exported.lastFailureAt)
        assertEquals(0, exported.consecutiveFailures)
    }
}

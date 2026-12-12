package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.BackupManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-16: a subscription is never fetched outside the tunnel unless the user explicitly opted in.
 */
class SubscriptionFallbackTest {

    @Test
    fun directFetchIsDeniedByDefault() {
        assertFalse(SubscriptionFetchPolicy.canFetchDirectly(optIn = false, tunnelRunning = false))
        assertFalse(SubscriptionFetchPolicy.canFetchDirectly(optIn = false, tunnelRunning = true))
    }

    @Test
    fun aRunningTunnelNeverUsesADirectFetch() {
        // Even with the opt-in, a live tunnel means the request goes through it.
        assertFalse(SubscriptionFetchPolicy.canFetchDirectly(optIn = true, tunnelRunning = true))
    }

    @Test
    fun theOptInOnlyMattersWhenTheTunnelIsDown() {
        assertTrue(SubscriptionFetchPolicy.canFetchDirectly(optIn = true, tunnelRunning = false))
    }

    @Test
    fun everyOutcomeIsExplainable() {
        assertTrue(SubscriptionFetchPolicy.describe(true, true).contains("running"))
        assertTrue(SubscriptionFetchPolicy.describe(true, false).contains("opted"))
        assertTrue(SubscriptionFetchPolicy.describe(false, false).contains("disabled"))
    }

    @Test
    fun theOptInIsAUserSettingAndSurvivesABackup() {
        assertTrue(BackupManager.exportsSetting(AppConfig.PREF_ALLOW_DIRECT_SUBSCRIPTION))
    }
}

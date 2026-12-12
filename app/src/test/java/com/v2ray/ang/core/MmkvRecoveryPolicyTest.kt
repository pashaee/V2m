package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-06: a corrupt store never gets its truncated view written back, and the user is told when the data is theirs.
 */
class MmkvRecoveryPolicyTest {

    @Test
    fun userAuthoredStoresAreDiscardedAndSurfaced() {
        val profiles = MmkvRecoveryPolicy.decide(
            MmkvRecoveryPolicy.Store.PROFILE,
            MmkvRecoveryPolicy.Failure.CORRUPT
        )
        assertTrue(profiles.discard)
        assertTrue(profiles.notifyUser)
        assertFalse("profiles cannot be rebuilt from the APK", profiles.recover)
        assertNotNull(MmkvRecoveryPolicy.userMessage(MmkvRecoveryPolicy.Store.PROFILE))

        val subs = MmkvRecoveryPolicy.decide(MmkvRecoveryPolicy.Store.SUBSCRIPTION, MmkvRecoveryPolicy.Failure.CORRUPT)
        assertTrue(subs.notifyUser)
        assertFalse(subs.recover)
    }

    @Test
    fun assetsAreRebuiltSilently() {
        val assets = MmkvRecoveryPolicy.decide(MmkvRecoveryPolicy.Store.ASSET, MmkvRecoveryPolicy.Failure.CORRUPT)
        assertTrue(assets.recover)
        assertFalse(assets.notifyUser)
        assertNull(MmkvRecoveryPolicy.userMessage(MmkvRecoveryPolicy.Store.ASSET))
    }

    @Test
    fun theTuningCacheIsDroppedAndResetsToConservative() {
        val tune = MmkvRecoveryPolicy.decide(MmkvRecoveryPolicy.Store.NET_TUNE, MmkvRecoveryPolicy.Failure.CORRUPT)
        assertTrue(tune.discard)
        assertTrue("losing a learned value must fall back to the floor", tune.resetTuning)
        assertFalse("a lost cache is not worth a scary dialog", tune.notifyUser)
        assertNull(MmkvRecoveryPolicy.userMessage(MmkvRecoveryPolicy.Store.NET_TUNE))
    }

    @Test
    fun settingsRecoverWithSafeDefaults() {
        val settings = MmkvRecoveryPolicy.decide(MmkvRecoveryPolicy.Store.SETTINGS, MmkvRecoveryPolicy.Failure.UNAVAILABLE)
        assertTrue(settings.recover)
        assertFalse(settings.notifyUser)
    }

    @Test
    fun noBranchCanWriteATruncatedViewBack() {
        MmkvRecoveryPolicy.Store.entries.forEach { store ->
            MmkvRecoveryPolicy.Failure.entries.forEach { failure ->
                val action = MmkvRecoveryPolicy.decide(store, failure)
                assertTrue("$store/$failure", action.neverWriteTruncatedView)
                // Whatever the store, the in-memory view of a failed read is never used.
                assertTrue("$store/$failure must discard", action.discard)
            }
        }
    }
}

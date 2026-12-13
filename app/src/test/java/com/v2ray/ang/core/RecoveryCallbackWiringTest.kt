package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-06 wiring: the real MMKV callback path now asks the policy instead of always "recovering".
 *
 * The old handler returned `OnErrorRecover` unconditionally, which is what let a corrupt profile store hand back an
 * empty view that the next save persisted. These tests pin the decision per store id and the one-shot notice.
 */
class RecoveryCallbackWiringTest {

    @Test
    fun theStoreIdMappingMatchesTheManagerConstants() {
        assertEquals(MmkvRecoveryPolicy.Store.PROFILE, MmkvRecoveryDecider.storeFor("MAIN"))
        assertEquals(MmkvRecoveryPolicy.Store.PROFILE, MmkvRecoveryDecider.storeFor("PROFILE_FULL_CONFIG"))
        assertEquals(MmkvRecoveryPolicy.Store.PROFILE, MmkvRecoveryDecider.storeFor("SERVER_RAW"))
        assertEquals(MmkvRecoveryPolicy.Store.PROFILE, MmkvRecoveryDecider.storeFor("SERVER_AFF"))
        assertEquals(MmkvRecoveryPolicy.Store.SUBSCRIPTION, MmkvRecoveryDecider.storeFor("SUB"))
        assertEquals(MmkvRecoveryPolicy.Store.ASSET, MmkvRecoveryDecider.storeFor("ASSET"))
        assertEquals(MmkvRecoveryPolicy.Store.SETTINGS, MmkvRecoveryDecider.storeFor("SETTING"))
        // Case-insensitive, and an unknown id must land on the safe side.
        assertEquals(MmkvRecoveryPolicy.Store.PROFILE, MmkvRecoveryDecider.storeFor("main"))
        assertEquals(MmkvRecoveryPolicy.Store.SETTINGS, MmkvRecoveryDecider.storeFor("who-knows"))
    }

    @Test
    fun aProfileStoreIsDiscardedNeverRecovered() {
        assertTrue(MmkvRecoveryDecider.mustDiscard("MAIN", MmkvRecoveryPolicy.Failure.CORRUPT))
        assertTrue(MmkvRecoveryDecider.mustDiscard("SUB", MmkvRecoveryPolicy.Failure.CORRUPT))
        // Assets and settings are rebuildable.
        assertFalse(MmkvRecoveryDecider.mustDiscard("ASSET", MmkvRecoveryPolicy.Failure.CORRUPT))
        assertFalse(MmkvRecoveryDecider.mustDiscard("SETTING", MmkvRecoveryPolicy.Failure.UNAVAILABLE))
    }

    @Test
    fun bothMmkvFailuresMapToCorruption() {
        assertEquals(MmkvRecoveryPolicy.Failure.CORRUPT, MmkvRecoveryDecider.failureFor("CRC check"))
        assertEquals(MmkvRecoveryPolicy.Failure.CORRUPT, MmkvRecoveryDecider.failureFor("file length check"))
        assertEquals(MmkvRecoveryPolicy.Failure.CORRUPT, MmkvRecoveryDecider.failureFor(null))
    }

    @Test
    fun theUserNoticeIsPublishedOnceAndConsumedOnce() {
        RecoveryNotifier.clear()
        assertFalse(RecoveryNotifier.hasPending())
        RecoveryNotifier.publish(MmkvRecoveryPolicy.userMessage(MmkvRecoveryPolicy.Store.PROFILE))
        RecoveryNotifier.publish(MmkvRecoveryPolicy.userMessage(MmkvRecoveryPolicy.Store.SUBSCRIPTION))
        assertTrue(RecoveryNotifier.hasPending())

        val first = RecoveryNotifier.consume()
        assertNotNull(first)
        assertTrue(first!!.contains("profiles"))
        // The second publish did not queue a second dialog.
        assertNull(RecoveryNotifier.consume())
        assertFalse(RecoveryNotifier.hasPending())
    }

    @Test
    fun aStoreWithoutAMessagePublishesNothing() {
        RecoveryNotifier.clear()
        RecoveryNotifier.publish(MmkvRecoveryPolicy.userMessage(MmkvRecoveryPolicy.Store.ASSET))
        RecoveryNotifier.publish(MmkvRecoveryPolicy.userMessage(MmkvRecoveryPolicy.Store.NET_TUNE))
        RecoveryNotifier.publish("   ")
        assertFalse(RecoveryNotifier.hasPending())
    }
}

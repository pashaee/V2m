package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LO-004: only a real availability signal maps to UNAVAILABLE; unknown text stays conservative. */
class MmkvRecoveryDeciderTest {

    @Test
    fun theProducersCorruptionReasonsMapToCorrupt() {
        assertEquals(MmkvRecoveryPolicy.Failure.CORRUPT, MmkvRecoveryDecider.failureFor("CRC check"))
        assertEquals(MmkvRecoveryPolicy.Failure.CORRUPT, MmkvRecoveryDecider.failureFor("file length check"))
    }

    @Test
    fun aRealAvailabilitySignalMapsToUnavailable() {
        assertEquals(MmkvRecoveryPolicy.Failure.UNAVAILABLE, MmkvRecoveryDecider.failureFor("storage unavailable"))
        assertEquals(MmkvRecoveryPolicy.Failure.UNAVAILABLE, MmkvRecoveryDecider.failureFor("failed to open file"))
        assertEquals(MmkvRecoveryPolicy.Failure.UNAVAILABLE, MmkvRecoveryDecider.failureFor("locked"))
        assertEquals(MmkvRecoveryPolicy.Failure.UNAVAILABLE, MmkvRecoveryDecider.failureFor("permission denied"))
    }

    @Test
    fun anUnknownOrTransientReasonDoesNotInventADestructiveOutcome() {
        // `decide` answers the same for both kinds per store, so classification cannot add a new
        // discard path. Unknown text simply falls back to the corruption callback semantics.
        assertEquals(MmkvRecoveryPolicy.Failure.CORRUPT, MmkvRecoveryDecider.failureFor(null))
        assertEquals(MmkvRecoveryPolicy.Failure.CORRUPT, MmkvRecoveryDecider.failureFor("temporary I/O hiccup"))

        MmkvRecoveryPolicy.Store.entries.forEach { store ->
            assertEquals(
                MmkvRecoveryPolicy.decide(store, MmkvRecoveryPolicy.Failure.CORRUPT),
                MmkvRecoveryPolicy.decide(store, MmkvRecoveryPolicy.Failure.UNAVAILABLE),
            )
        }
    }

    @Test
    fun theProfileStoreIsStillDiscardedWhileTheAssetStoreRecovers() {
        assertTrue(
            MmkvRecoveryDecider.mustDiscard(
                MmkvRecoveryDecider.ID_PROFILE_FULL_CONFIG,
                MmkvRecoveryPolicy.Failure.CORRUPT,
            )
        )
        assertFalse(
            MmkvRecoveryDecider.mustDiscard(
                MmkvRecoveryDecider.ID_ASSET,
                MmkvRecoveryPolicy.Failure.CORRUPT,
            )
        )
    }
}

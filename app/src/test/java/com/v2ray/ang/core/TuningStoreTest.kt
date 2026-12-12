package com.v2ray.ang.core

import com.v2ray.ang.handler.BackupManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2: the per-network record survives a round trip and never travels in a backup.
 */
class TuningStoreTest {

    private fun record(): TuningPolicy.Record = TuningPolicy.Record(
        networkKey = "n_abcdef123456",
        state = TuningPolicy.State.TUNED,
        values = mapOf(
            TuningPolicy.Param.MTU to "1400",
            TuningPolicy.Param.KEEPALIVE_IDLE to "30",
        ),
        demoted = mapOf(TuningPolicy.Param.CONGESTION to TuningPolicy.Demoted("bbr", 1_700_000_000L)),
        confidence = 3,
        lastVerified = 1_699_999_000L,
        failureCount = 1,
        probesThisHour = 2,
        hourBucket = 47_222,
        lastChangeAt = 1_699_998_000L,
    )

    @Test
    fun theRecordRoundTripsExactly() {
        val original = record()
        val decoded = TuningRecordCodec.decode(original.networkKey, TuningRecordCodec.encode(original))!!
        assertEquals(original, decoded)
    }

    @Test
    fun anEmptyOrBrokenRecordDecodesToNull() {
        assertNull(TuningRecordCodec.decode("n_x", null))
        assertNull(TuningRecordCodec.decode("n_x", "   "))
        assertNull(TuningRecordCodec.decode("n_x", "not-json"))
        assertNull(TuningRecordCodec.decode("n_x", "[]"))
    }

    @Test
    fun unknownOrMalformedFieldsAreDroppedNotThrown() {
        val decoded = TuningRecordCodec.decode(
            "n_x",
            """{"k":"n_x","s":"NUKED","v":{"NOT_A_PARAM":"1","MTU":"1500"},"d":{"MTU":{"u":5}},"c":"nan"}"""
        )
        assertEquals("n_x", decoded!!.networkKey)
        // Unknown state falls back to the floor; the known value survives, the unknown one is dropped.
        assertEquals(TuningPolicy.State.CONSERVATIVE, decoded.state)
        assertEquals("1500", decoded.values[TuningPolicy.Param.MTU])
        assertTrue(decoded.demoted.isEmpty())
        assertEquals(0, decoded.confidence)
    }

    @Test
    fun tuningRecordsAreNeverExported() {
        assertFalse(BackupManager.exportsSetting(NetworkIdentity.storeKey("n_abcdef123456")))
        assertFalse(BackupManager.exportsSetting("net_tune_abcdef123456"))
        assertFalse(BackupManager.exportsSetting("core-cap@26.3.27@vless-udp443"))
    }

    @Test
    fun thePresetIsAUserSettingAndSurvivesABackup() {
        // The chosen mode is a user preference (not learned state), so it must be restored.
        assertTrue(BackupManager.exportsSetting(com.v2ray.ang.AppConfig.PREF_TUNING_PRESET))
    }

    @Test
    fun theStoreKeyKeepsTheRecordNamespaced() {
        val key = NetworkIdentity.storeKey("n_abcdef123456")
        assertEquals("net_tune_abcdef123456", key)
    }
}

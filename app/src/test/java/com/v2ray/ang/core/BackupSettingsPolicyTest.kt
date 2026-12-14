package com.v2ray.ang.core

import com.v2ray.ang.handler.BackupSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LO-002: an explicit false is applied; a legacy envelope without the field must not change the target. */
class BackupSettingsPolicyTest {

    @Test
    fun explicitTrueAndFalseAreBothWritten() {
        assertEquals(true, BackupSettingsPolicy.startOnBootToWrite(true))
        assertEquals(false, BackupSettingsPolicy.startOnBootToWrite(false))
    }

    @Test
    fun anAbsentFieldHasNoOpinion() {
        assertNull(BackupSettingsPolicy.startOnBootToWrite(null))
        assertFalse(BackupSettingsPolicy.writesStartOnBoot(BackupSettings(startOnBoot = null)))
        assertTrue(BackupSettingsPolicy.writesStartOnBoot(BackupSettings(startOnBoot = false)))
        assertTrue(BackupSettingsPolicy.writesStartOnBoot(BackupSettings(startOnBoot = true)))
    }

    @Test
    fun theEnvelopeDefaultIsAbsentRatherThanFalse() {
        // A legacy JSON without the field deserialises to null, not to an explicit false.
        assertNull(BackupSettings().startOnBoot)
    }
}

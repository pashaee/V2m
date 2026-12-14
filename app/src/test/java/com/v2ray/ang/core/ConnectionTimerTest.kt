package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LO-003: legacy "" / "0" / corrupt timer values are all "inactive"; durations can never be negative. */
class ConnectionTimerTest {

    @Test
    fun legacyAndCorruptValuesAreInactive() {
        listOf(null, "", "   ", "0", "-1", "not-a-number").forEach { raw ->
            assertNull("start: $raw", ConnectionTimer.parseStartTime(raw))
            assertNull("elapsed: $raw", ConnectionTimer.parseElapsed(raw))
            assertTrue("inactive: $raw", ConnectionTimer.isInactive(raw))
        }
    }

    @Test
    fun aValidSessionIsParsed() {
        assertEquals(1_700_000_000_000L, ConnectionTimer.parseStartTime("1700000000000"))
        assertEquals(42_000L, ConnectionTimer.parseElapsed(" 42000 "))
        assertFalse(ConnectionTimer.isInactive("1700000000000"))
    }

    @Test
    fun theStoredBootCountIsCompatible() {
        assertEquals(-1, ConnectionTimer.parseBootCount(null))
        assertEquals(-1, ConnectionTimer.parseBootCount("garbage"))
        assertEquals(7, ConnectionTimer.parseBootCount("7"))
    }

    @Test
    fun aClockThatMovedBackwardsNeverProducesANegativeDuration() {
        assertEquals(0L, ConnectionTimer.elapsedSince(startElapsed = 1000L, nowElapsed = 500L))
        assertEquals(500L, ConnectionTimer.elapsedSince(startElapsed = 1000L, nowElapsed = 1500L))
    }

    @Test
    fun theOnDeviceKeyNamesAreStable() {
        // Renaming these without a migration would lose the running timer; they must stay identical.
        assertEquals("v2m_start_time", ConnectionTimer.KEY_START_TIME)
        assertEquals("v2m_start_elapsed", ConnectionTimer.KEY_START_ELAPSED)
        assertEquals("v2m_start_boot_count", ConnectionTimer.KEY_START_BOOT_COUNT)
    }
}

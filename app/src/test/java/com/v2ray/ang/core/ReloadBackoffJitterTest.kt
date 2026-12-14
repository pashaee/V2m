package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * D-1: the handover reload is bounded, jittered and capped.
 *
 * `LifecycleStateMachineTest` already pins the growth of [ReloadBackoff.delayMs]; this test pins what was added
 * for the "no connection storm" requirement: a ±20 % spread and a hard pause after five consecutive failures,
 * with a single recovery attempt after the quiet window.
 */
class ReloadBackoffJitterTest {

    @Test
    fun jitterStaysWithinTwentyPercentAndNeverExceedsTheCeiling() {
        val random = Random(7)
        for (failures in 1..8) {
            val base = ReloadBackoff.delayMs(failures)
            val spread = (base * ReloadBackoff.JITTER_RATIO).toLong()
            repeat(50) {
                val value = ReloadBackoff.jitteredDelayMs(failures, random)
                assertTrue("value=$value base=$base", value in (base - spread)..(base + spread) || value == ReloadBackoff.MAX_MS)
                assertTrue(value <= ReloadBackoff.MAX_MS)
                assertTrue(value >= 1L)
            }
        }
        assertEquals(0L, ReloadBackoff.jitteredDelayMs(0, random))
    }

    @Test
    fun theCeilingHoldsAtTheTopOfTheLadder() {
        assertEquals(ReloadBackoff.MAX_MS, ReloadBackoff.delayMs(ReloadBackoff.MAX_ATTEMPTS))
        assertEquals(ReloadBackoff.MAX_MS, ReloadBackoff.delayMs(50))
        // The ceiling is an upper bound: jitter may shorten the wait, never stretch it past MAX_MS.
        val jittered = ReloadBackoff.jitteredDelayMs(ReloadBackoff.MAX_ATTEMPTS, Random(1))
        assertTrue(jittered in 1L..ReloadBackoff.MAX_MS)
        assertTrue(jittered >= ReloadBackoff.MAX_MS - (ReloadBackoff.MAX_MS * ReloadBackoff.JITTER_RATIO).toLong())
    }

    @Test
    fun theAttemptCapPausesAfterTheBudgetAndRecoversAfterTheQuietWindow() {
        val t0 = 1_700_000_000_000L
        for (failures in 0 until ReloadBackoff.MAX_ATTEMPTS) {
            assertTrue("failures=$failures", ReloadBackoff.shouldAttempt(failures, t0, t0 - 1))
        }
        assertFalse(ReloadBackoff.shouldAttempt(ReloadBackoff.MAX_ATTEMPTS, t0, t0))
        assertFalse(
            ReloadBackoff.shouldAttempt(
                ReloadBackoff.MAX_ATTEMPTS + 3,
                t0 + ReloadBackoff.QUIET_MS - 1,
                t0,
            )
        )
        assertTrue(ReloadBackoff.shouldAttempt(ReloadBackoff.MAX_ATTEMPTS, t0 + ReloadBackoff.QUIET_MS, t0))
        // No recorded attempt yet: never block the first reload.
        assertTrue(ReloadBackoff.shouldAttempt(ReloadBackoff.MAX_ATTEMPTS, t0, 0L))
    }

    @Test
    fun thePauseIsLongerThanTheLongestBackoff() {
        assertTrue(ReloadBackoff.QUIET_MS > ReloadBackoff.MAX_MS * 5)
    }
}

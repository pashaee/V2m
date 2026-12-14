package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * D-1 follow-up: the five-failure quiet window is a veto on a **network event**, not a scheduled timer.
 *
 * The previous report claimed "after the quiet window one recovery attempt" without saying what triggers it.
 * `NetworkMonitor` only calls the reload path from `onAvailable` (`scheduleHandover`), so with no new callback
 * nothing happens. This test separates the two behaviours:
 * - time passing with no event: no additional attempt (no timer exists),
 * - an event inside the quiet window: denied,
 * - the first event after the window: permitted exactly once.
 *
 * The policy is clock-injected and uses an injected [Random], so the whole scenario is deterministic.
 */
class HandoverRecoveryTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun fiveFailuresEnterTheQuietWindowAndArrivalOfTimeAloneSchedulesNothing() {
        val policy = HandoverReloadPolicy(Random(7))
        var attempts = 0

        // Five real events, each reload failing.
        repeat(ReloadBackoff.MAX_ATTEMPTS) { index ->
            val plan = policy.onNetworkEvent(t0 + index * 1_000L)
            assertTrue("event $index must be allowed", plan != null)
            attempts++
            policy.onResult(false)
        }
        val lastAttempt = t0 + (ReloadBackoff.MAX_ATTEMPTS - 1) * 1_000L
        assertEquals(ReloadBackoff.MAX_ATTEMPTS, policy.consecutiveFailures)

        // Five minutes pass with no network callback. The policy is never invoked, so no attempt happens:
        // this is not "a recovery was scheduled", it is "the next event is allowed after the window".
        assertEquals(ReloadBackoff.MAX_ATTEMPTS, attempts)
        assertNull("an event inside the quiet window is vetoed", policy.onNetworkEvent(lastAttempt + ReloadBackoff.QUIET_MS - 1))
        assertEquals(ReloadBackoff.MAX_ATTEMPTS, attempts)

        // The first event after the window is permitted, and only one attempt is produced for it.
        val recovery = policy.onNetworkEvent(lastAttempt + ReloadBackoff.QUIET_MS)
        assertTrue("the first event after the quiet window must be allowed", recovery != null)
        attempts++
        assertEquals(ReloadBackoff.MAX_ATTEMPTS + 1, attempts)
        policy.onResult(false)
        assertEquals(ReloadBackoff.MAX_ATTEMPTS, policy.consecutiveFailures)
        // A second event right after the recovery attempt is vetoed again.
        assertNull(policy.onNetworkEvent(lastAttempt + ReloadBackoff.QUIET_MS + 1))
        assertEquals(ReloadBackoff.MAX_ATTEMPTS + 1, attempts)
    }

    @Test
    fun aSuccessfulReloadResetsTheLadderAndStaleFailuresDoNotCarryOver() {
        val policy = HandoverReloadPolicy(Random(3))
        repeat(ReloadBackoff.MAX_ATTEMPTS) { index ->
            assertTrue(policy.onNetworkEvent(t0 + index * 1_000L) != null)
            policy.onResult(false)
        }
        val lastAttempt = t0 + (ReloadBackoff.MAX_ATTEMPTS - 1) * 1_000L

        val recovery = policy.onNetworkEvent(lastAttempt + ReloadBackoff.QUIET_MS)
        assertTrue(recovery != null)
        policy.onResult(true)
        assertEquals(0, policy.consecutiveFailures)

        // With a clean ladder a new event is allowed immediately; the first rung has no delay (0 ms).
        val next = policy.onNetworkEvent(lastAttempt + ReloadBackoff.QUIET_MS + 1)
        assertTrue(next != null)
        assertEquals(0L, next!!.delayMs)
    }

    @Test
    fun unregisterResetsTheLedgerSoTheNextTunnelStartsWithNoPendingDecision() {
        val policy = HandoverReloadPolicy(Random(11))
        repeat(ReloadBackoff.MAX_ATTEMPTS) { index ->
            policy.onNetworkEvent(t0 + index * 1_000L)
            policy.onResult(false)
        }
        policy.reset()
        assertEquals(0, policy.consecutiveFailures)
        assertEquals(0L, policy.lastAttemptAt)
        // No quiet window survives a stop/unregister.
        assertTrue(policy.onNetworkEvent(t0 + ReloadBackoff.QUIET_MS + 10_000L) != null)
    }
}

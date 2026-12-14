package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Phase 3, item 7: after five failed reloads the tunnel may need one recovery attempt even when the phone stays on
 * the same tower and no new network callback ever arrives.
 *
 * The scenario is driven entirely by the injected clock and [Random], so "five failures → quiet window → deadline
 * with no event" is deterministic. What is asserted:
 *
 * - exactly **one** eligible attempt per quiet window, and only at/after the deadline,
 * - Stop (`stillWanted = false`), no usable upstream, or a recovered ladder produce **zero** attempts,
 * - a network event and the timer never both execute,
 * - a callback captured for an older lifecycle generation is inert.
 *
 * `NetworkMonitor`'s coroutine wiring itself is not executed here (it needs `ConnectivityManager`); the policy is the
 * decision boundary it delegates to, and the untested connection is documented in the phase-3 report.
 */
class QuietRecoveryTest {

    private val t0 = 1_700_000_000_000L

    private fun atCap(): HandoverReloadPolicy {
        val policy = HandoverReloadPolicy(Random(5))
        repeat(ReloadBackoff.MAX_ATTEMPTS) { index ->
            assertNotNull("event $index must be allowed", policy.onNetworkEvent(t0 + index * 1_000L))
            policy.onResult(false)
        }
        assertEquals(ReloadBackoff.MAX_ATTEMPTS, policy.consecutiveFailures)
        return policy
    }

    private fun context(
        stillWanted: Boolean = true,
        usableNetwork: Boolean = true,
        generation: Long = 7L,
    ) = HandoverReloadPolicy.QuietContext(stillWanted, usableNetwork, generation)

    private fun lastAttempt() = t0 + (ReloadBackoff.MAX_ATTEMPTS - 1) * 1_000L

    @Test
    fun fiveFailuresThenSilenceProducesExactlyOneEligibleAttempt() {
        val policy = atCap()
        val due = policy.dueAt()
        assertEquals("deadline is the last attempt plus the quiet window", lastAttempt() + ReloadBackoff.QUIET_MS, due)

        // Nothing happens before the deadline, and the single attempt is only *permitted* at it.
        assertNull(policy.planQuietRecovery(due!! - 1, context()))
        val planned = policy.planQuietRecovery(due, context())
        assertNotNull(planned)
        // A second plan for the same window is impossible.
        assertNull(policy.planQuietRecovery(due + 1, context()))

        assertTrue("the attempt is claimed once", policy.claimQuietAttempt(7))
        assertFalse("and never twice", policy.claimQuietAttempt(7))

        // A failed recovery re-arms the same window instead of retrying immediately.
        policy.onResult(false)
        assertEquals(due + ReloadBackoff.QUIET_MS, policy.dueAt())
        assertNull(policy.planQuietRecovery(due + ReloadBackoff.QUIET_MS - 1, context()))
        assertNotNull(policy.planQuietRecovery(due + ReloadBackoff.QUIET_MS, context()))
    }

    @Test
    fun stopDuringTheQuietWindowProducesNoAttempt() {
        val policy = atCap()
        val due = policy.dueAt()!!
        assertNull("a stop must win over the timer", policy.planQuietRecovery(due, context(stillWanted = false)))
        assertNull("no upstream means nothing to recover", policy.planQuietRecovery(due, context(usableNetwork = false)))
        // A later unregister leaves no armed attempt behind.
        policy.reset()
        assertNull(policy.dueAt())
        assertFalse(policy.claimQuietAttempt(7))
    }

    @Test
    fun aRecoveryBeforeTheDeadlineMakesTheTimerANoOp() {
        val policy = atCap()
        // A real event arrives after the quiet window and the reload succeeds.
        val recovery = policy.onNetworkEvent(lastAttempt() + ReloadBackoff.QUIET_MS)
        assertNotNull(recovery)
        policy.onResult(true)
        assertEquals(0, policy.consecutiveFailures)
        assertNull("a recovered ladder has no quiet window", policy.dueAt())
        assertNull(
            "the timer must not reload a healthy tunnel",
            policy.planQuietRecovery(lastAttempt() + ReloadBackoff.QUIET_MS + 60_000, context()),
        )
    }

    @Test
    fun anEventAndTheTimerProduceOneAttemptNotTwo() {
        // Timer planned first: the event is vetoed while that attempt owns the window.
        val timerFirst = atCap()
        val due = timerFirst.dueAt()!!
        assertNotNull(timerFirst.planQuietRecovery(due, context()))
        assertNull("the event must not add a second attempt", timerFirst.onNetworkEvent(due + 1))
        assertTrue(timerFirst.claimQuietAttempt(7))
        timerFirst.onResult(false)

        // Event first: it moves the deadline, so the timer's plan is a no-op.
        val eventFirst = atCap()
        val due2 = eventFirst.dueAt()!!
        assertNotNull(eventFirst.onNetworkEvent(due2))
        assertNull("the timer must not add a second attempt", eventFirst.planQuietRecovery(due2 + 1, context()))
    }

    @Test
    fun aNewGenerationMakesTheCapturedCallbackInert() {
        val policy = atCap()
        val due = policy.dueAt()!!
        assertNotNull(policy.planQuietRecovery(due, context(generation = 7)))
        assertFalse("generation 8 must not execute a plan captured for 7", policy.claimQuietAttempt(8))
        // The stale claim cleared the slot; a new window can be planned for the new generation.
        assertEquals(due + ReloadBackoff.QUIET_MS, policy.dueAt())
        assertNotNull(policy.planQuietRecovery(due + ReloadBackoff.QUIET_MS, context(generation = 8)))
        assertTrue(policy.claimQuietAttempt(8))
    }

    @Test
    fun theAttemptUsesTheCappedJitteredBackoffInsteadOfAnImmediateRetry() {
        val policy = atCap()
        val due = policy.dueAt()!!
        val planned = policy.planQuietRecovery(due, context())!!
        assertTrue("a recovery must not fire immediately", planned.delayMs > 0L)
        assertTrue(planned.delayMs <= ReloadBackoff.MAX_MS)
    }
}


package com.v2ray.ang.root

import com.v2ray.ang.core.SessionTeardownGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V2-HIGH-001: the VPN stop path must not block the main thread, and the root teardown must not be dropped.
 *
 * The suspending stop is exercised directly: with nothing running it is a no-op that never touches the root
 * teardown, and an in-flight setup is cancelled inside the 3 s join budget. The wiring rule — no `runBlocking`
 * in the VPN service stop path and a teardown scope that `onDestroy` does not cancel — is guarded on the source.
 */
class RootLanSharingStopTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @After
    fun tearDown() {
        RootLanSharing.useSharingStateForTest(null, false)
        scope.cancel()
    }

    @Test
    fun withNothingRunningTheSuspendStopIsANoOpAndNeverTouchesTheRules() = runBlocking {
        RootLanSharing.useSharingStateForTest(null, false)
        var tornDown = 0
        val stopped = RootLanSharing.stopSharingSuspend { tornDown++ }
        assertFalse("nothing was running, so there is nothing to tear down", stopped)
        assertEquals("the root teardown must not run for an inactive sharing", 0, tornDown)
    }

    @Test
    fun anInFlightSetupIsCancelledInsideTheJoinBudgetAndThenTheRulesAreRemoved() = runBlocking {
        // A setup stuck on a slow `su`: it ignores nothing, it simply never finishes on its own.
        val setup = scope.launch { delay(60_000) }
        RootLanSharing.useSharingStateForTest(setup, started = false)
        val order = mutableListOf<String>()
        val startedAt = System.nanoTime()
        val stopped = RootLanSharing.stopSharingSuspend { order.add("teardown") }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertTrue(stopped)
        assertTrue("the in-flight setup must be cancelled", setup.isCancelled)
        assertEquals("the teardown runs after the join", listOf("teardown"), order)
        assertTrue("the wait must stay inside the 3 s join budget, took ${elapsedMs}ms", elapsedMs < 3_000)
        // The state is cleared, so a second stop is a no-op.
        assertFalse(RootLanSharing.stopSharingSuspend { order.add("again") })
        assertEquals(listOf("teardown"), order)
    }

    @Test
    fun theVpnStopPathNeverBlocksItsCallerAndKeepsATeardownScopeThatSurvivesOnDestroy() {
        val service = source("app/src/main/java/com/v2ray/ang/service/CoreVpnService.kt")
        // The report's ANR came from `runBlocking` on the main thread; the VPN service must not contain one.
        assertFalse("no blocking wait in the VPN service stop path", service.contains("runBlocking"))

        val stopPath = service.substringAfter("private fun stopAllService(")
        assertTrue("the teardown runs on the process-level scope", stopPath.contains("teardownScope.launch"))
        assertTrue(stopPath.contains("RootLanSharing.stopClientSharingSuspend(this@CoreVpnService)"))
        assertTrue("the teardown is bounded", stopPath.contains("withTimeoutOrNull(TEARDOWN_TIMEOUT_MS)"))
        assertFalse(
            "the blocking variant must not be called from the stop path",
            stopPath.contains("RootLanSharing.stopClientSharing(this)"),
        )

        // G1: `worker` is cancelled at the top of onDestroy, so the teardown scope must be process-level and must
        // never be cancelled on destroy.
        assertTrue(service.contains("val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))"))
        assertFalse(service.contains("teardownScope.cancel()"))
        val destroy = service.substringAfter("override fun onDestroy()")
        assertTrue(destroy.indexOf("worker.cancel()") in 0 until destroy.indexOf("stopAllService(isForced = false)"))
    }

    @Test
    fun aStaleTeardownAfterANewSessionStartIsSkipped() {
        val firstSession = SessionTeardownGate.beginSession()
        val queuedToken = SessionTeardownGate.token()
        assertTrue("the teardown queued for the running session is current", SessionTeardownGate.isCurrent(queuedToken))

        // A quick reconnect begins the next session before the queued teardown gets to run.
        val secondSession = SessionTeardownGate.beginSession()
        assertTrue("a start always moves the generation on", secondSession > firstSession)
        assertFalse(
            "the teardown queued for the previous session must not run in the new one",
            SessionTeardownGate.isCurrent(queuedToken),
        )
        assertTrue("the new session's own teardown is current", SessionTeardownGate.isCurrent(SessionTeardownGate.token()))
    }

    @Test
    fun theVpnServiceQueuesTheTeardownWithItsSessionToken() {
        val service = source("app/src/main/java/com/v2ray/ang/service/CoreVpnService.kt")
        val start = service.substringAfter("override fun onStartCommand(")
        assertTrue("a start begins a new session", start.contains("SessionTeardownGate.beginSession()"))

        val stopPath = service.substringAfter("private fun stopAllService(")
        assertTrue(
            "the teardown captures the session it belongs to",
            stopPath.contains("val teardownToken = SessionTeardownGate.token()"),
        )
        assertTrue(
            "a stale teardown is a no-op",
            stopPath.contains("if (!SessionTeardownGate.isCurrent(teardownToken))"),
        )
        assertTrue(
            "the stale check runs before the root teardown",
            stopPath.indexOf("SessionTeardownGate.isCurrent(teardownToken)") in
                1 until stopPath.indexOf("RootLanSharing.stopClientSharingSuspend(this@CoreVpnService)"),
        )
        assertTrue(
            "onRevoke still goes through the same bounded stop path",
            service.substringAfter("override fun onRevoke()").contains("stopAllService(isForced = true)"),
        )
    }

    @Test
    fun theSuspendingStopKeepsTheJoinThenTeardownContract() {
        val sharing = source("app/src/main/java/com/v2ray/ang/root/RootLanSharing.kt")
        val suspendStop = sharing
            .substringAfter("internal suspend fun stopSharingSuspend(")
            .substringBefore("private const val SETUP_JOIN_TIMEOUT_MS")
        assertFalse("the suspend variant must not block", suspendStop.contains("runBlocking"))
        assertTrue(suspendStop.contains("withTimeoutOrNull(SETUP_JOIN_TIMEOUT_MS) { job?.cancelAndJoin() }"))
        assertTrue(
            "the in-flight setup must be joined before the rules are removed",
            suspendStop.indexOf("cancelAndJoin") < suspendStop.indexOf("tearDown()"),
        )
    }
}

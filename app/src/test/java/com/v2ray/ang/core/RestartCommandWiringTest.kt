package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-010: a user restart never started the tunnel again.
 *
 * `stopService()` bumps the lifecycle generation itself, so the "is my generation still current?" check
 * cancelled every queued restart. The manager now owns a separate user-command token that only moves on the
 * STOP and RESTART commands (`isRestartStillWanted` stays in [LifecycleGate] for its own callers).
 *
 * `CoreServiceManager` needs the native core and an Android `Service`, so this guard pins the rules on the
 * real source next to the pure generation tests in [LifecycleStateMachineTest].
 */
class RestartCommandWiringTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    private fun managerSource(): String = source("app/src/main/java/com/v2ray/ang/core/CoreServiceManager.kt")

    private fun stopBranch(source: String): String =
        source.substringAfter("AppConfig.MSG_STATE_STOP -> {")
            .substringBefore("AppConfig.MSG_STATE_RESTART -> {")

    private fun restartBranch(source: String): String =
        source.substringAfter("AppConfig.MSG_STATE_RESTART -> {")
            .substringBefore("AppConfig.MSG_MEASURE_DELAY -> {")

    @Test
    fun stopAndRestartAreTheOnlyCommandsThatMoveTheUserToken() {
        val source = managerSource()
        // A STOP (or a second RESTART) is what cancels a queued restart.
        val stop = stopBranch(source)
        assertTrue("STOP must bump the user command token", stop.contains("userCommand.incrementAndGet()"))
        assertTrue(
            "the STOP token must move before the stop is issued",
            stop.indexOf("userCommand.incrementAndGet()") < stop.indexOf("lifecycle.beginStop()")
        )
        val restart = restartBranch(source)
        assertTrue("RESTART must capture its own token", restart.contains("val restartToken = userCommand.incrementAndGet()"))
        // The Start/Unregister commands must stay no-ops: they describe state, they are not user commands.
        assertTrue(source.contains("AppConfig.MSG_UNREGISTER_CLIENT,\n                AppConfig.MSG_STATE_START -> Unit"))
        assertFalse(stop.contains("restartToken"))
    }

    @Test
    fun theQueuedRestartJudgesItselfByTheUserTokenOnly() {
        val source = managerSource()
        val restart = restartBranch(source)
        // The generation `stopService()` bumps internally must no longer cancel the restart it belongs to.
        assertFalse(restart.contains("isRestartStillWanted"))
        assertTrue(restart.contains("if (restartToken != userCommand.get())"))
        assertTrue(
            "the token is compared after the stop+delay, right before the start",
            restart.indexOf("if (restartToken != userCommand.get())") < restart.indexOf("LauncherManager.startService")
        )
        assertEquals(
            "exactly one restart cancellation test",
            1,
            Regex("restartToken != userCommand\\.get\\(\\)").findAll(restart).count()
        )
    }

    @Test
    fun lifecycleGateKeepsItsOwnRestartCheck() {
        val gate = source("app/src/main/java/com/v2ray/ang/core/LifecycleGate.kt")
        assertTrue(gate.contains("fun isRestartStillWanted(restartGeneration: Long): Boolean"))
        // The gate rule itself is unchanged: a newer transition invalidates the captured generation.
        val lifecycle = LifecycleGate().apply {
            beginStart()
            markRunning()
        }
        val captured = lifecycle.beginStop()
        assertTrue(lifecycle.isRestartStillWanted(captured))
        lifecycle.beginStop()
        assertFalse(lifecycle.isRestartStillWanted(captured))
    }
}

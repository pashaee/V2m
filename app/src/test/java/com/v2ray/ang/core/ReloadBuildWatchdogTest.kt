package com.v2ray.ang.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BUG-011: the reload build timeout was ineffective and the UI was told "start failed" while the tunnel was
 * still up.
 *
 * A config build is blocking and cannot be cancelled, so the watchdog must bound the *wait* (the build runs on
 * its own IO coroutine), and a failed/timed-out build must leave the running core announced as running.
 */
class ReloadBuildWatchdogTest {

    private fun managerSource(): String {
        val relative = "app/src/main/java/com/v2ray/ang/core/CoreServiceManager.kt"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("CoreServiceManager.kt must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    private fun buildFunction(source: String): String = source
        .substringAfter("private fun buildConfigWithWatchdog(")
        .substringBefore("fun queryAllOutboundTrafficStats(")

    private fun failedBuildBranch(source: String): String = source
        .substringAfter("if (prebuilt == null) {")
        .substringBefore("// 2) Swap")

    @Test
    fun aBlockedBuildDoesNotHoldTheCallerPastTheBudget() {
        // The watchdog pattern: run the blocking build on its own IO coroutine and only bound the wait.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val buildStarted = CountDownLatch(1)
        val releaseBuild = CountDownLatch(1)
        try {
            val build = scope.async(Dispatchers.IO) {
                buildStarted.countDown()
                releaseBuild.await(30, TimeUnit.SECONDS)
                "late-answer"
            }
            assertTrue("the build must have started", buildStarted.await(10, TimeUnit.SECONDS))
            val budgetMs = 300L
            val startedAt = System.nanoTime()
            val result = runBlocking { withTimeoutOrNull(budgetMs) { build.await() } }
            val waitedMs = (System.nanoTime() - startedAt) / 1_000_000L

            assertNull("a blocked build must time out instead of returning a late answer", result)
            assertTrue("the caller must return near the budget, waited ${waitedMs}ms", waitedMs < 5_000L)
            assertFalse("the abandoned build is still running and is not cancelled by the wait", build.isCompleted)
        } finally {
            releaseBuild.countDown()
            scope.cancel()
        }
    }

    @Test
    fun theBuildRunsOnItsOwnIoCoroutine() {
        val source = managerSource()
        val build = buildFunction(source)
        assertTrue(
            "the blocking build must run on Dispatchers.IO, not on the caller's thread",
            build.contains("managerScope.async(Dispatchers.IO) { CoreConfigManager.getV2rayConfig(service, guid) }")
        )
        assertTrue(build.contains("withTimeoutOrNull(RELOAD_BUILD_TIMEOUT_MS) { build.await() }"))
        // The old shape bounded nothing: the blocking build sat inside the timeout block.
        assertFalse(build.contains("withContext(Dispatchers.IO)"))
        assertFalse(source.contains("import kotlinx.coroutines.withContext"))
        assertTrue(source.contains("private const val RELOAD_BUILD_TIMEOUT_MS = 6_000L"))
        assertTrue(source.contains("import kotlinx.coroutines.async"))
    }

    @Test
    fun aFailedReloadBuildNeverReportsAStartFailure() {
        val source = managerSource()
        val branch = failedBuildBranch(source)
        assertTrue(branch.contains("val stillRunning = isRunning()"))
        assertTrue(branch.contains("lifecycle.completeReload(reloadGeneration, stillRunning)"))
        assertTrue(branch.contains("MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, lifecycleState().name)"))
        assertTrue(
            "the running state is only announced while the old core is really up",
            branch.contains("if (stillRunning) {")
        )
        assertFalse("the UI must not be told the start failed", branch.contains("MSG_STATE_START_FAILURE"))
        assertEquals(
            "the build result is null on timeout/failure and the core is kept",
            0,
            Regex("Config build timed out").findAll(source).count()
        )
    }
}

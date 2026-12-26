package com.v2ray.ang.handler

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OPT-003: a manual subscription update gets one extra attempt with a longer timeout inside the same turn, so a
 * throttled Iranian mobile link does not fail on a single 15 s window. A closed local proxy port fails instantly,
 * so the extra attempt costs nothing when the tunnel is down.
 */
class SubscriptionRetryAttemptTest {

    private fun managerSource(): String {
        val relative = "app/src/main/java/com/v2ray/ang/handler/AngConfigManager.kt"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertNotNull("AngConfigManager.kt must be reachable from the test working directory", found)
        return found!!.readText()
    }

    @Test
    fun theTunnelFetchTriesFifteenThenThirtySeconds() {
        val source = managerSource()
        val update = source.substringAfter("private fun performUpdate(it: SubscriptionCache): SubscriptionUpdateResult {")
            .substringBefore("// ME-16: a direct (outside the tunnel) subscription fetch")
        assertTrue(update.contains("intArrayOf(15000, 30000)"))
        assertTrue(update.contains("timeout = attemptTimeoutMs"))
        assertTrue("a successful attempt must stop the loop", update.contains("if (configText.isNotEmpty()) break"))
    }

    @Test
    fun theDirectOptInPathKeepsItsSingleAttempt() {
        val source = managerSource()
        val direct = source.substringAfter("// ME-16: a direct (outside the tunnel) subscription fetch")
            .substringBefore("Subscription updated:")
        assertTrue(direct.contains("SubscriptionFetchPolicy.canFetchDirectly("))
        assertTrue("the direct fetch stays opt-in gated", direct.contains("optIn = SettingsManager.isDirectSubscriptionFetchAllowed()"))
    }
}

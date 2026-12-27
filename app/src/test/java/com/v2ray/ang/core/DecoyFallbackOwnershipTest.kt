package com.v2ray.ang.core

import com.v2ray.ang.dto.ConfigResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * SNI-005: the bounded start may only drop an override the app itself added, and only once.
 *
 * The start path needs Android and the native core, so the ownership rules are pinned where they are decided:
 * the single-use override on [ConfigResult] and the source of the two files that own the fallback.
 */
class DecoyFallbackOwnershipTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun theCopyOfAResultNeverCarriesTheOwnedOverride() {
        val result = ConfigResult(status = true, guid = "g", content = "with-global")
        result.withoutGlobalDecoy = lazyOf("without-global")

        val copy = result.copy()
        assertNull("copy() must not carry the owned override", copy.withoutGlobalDecoy)
        assertEquals("with-global", copy.content)
        assertNull(ConfigResult(true, "g", "with-global").withoutGlobalDecoy)
        assertEquals("without-global", result.withoutGlobalDecoy?.value)
    }

    @Test
    fun theOverrideIsEvaluatedAtMostOnce() {
        var runs = 0
        val result = ConfigResult(true, "g", "with-global")
        result.withoutGlobalDecoy = lazy {
            runs++
            "without-global"
        }

        assertEquals("without-global", result.withoutGlobalDecoy?.value)
        assertEquals("without-global", result.withoutGlobalDecoy?.value)
        assertEquals("a second consumer must reuse the first result", 1, runs)
    }

    @Test
    fun onlyTheUnifiedBuilderSuppliesTheOverride() {
        val manager = source("app/src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        assertEquals(
            "only toConfigResult may attach the override",
            1,
            Regex("withoutGlobalDecoy").findAll(manager).count(),
        )
        assertTrue(
            "the override strips this build's own outbounds and renders them again",
            manager.contains("result.withoutGlobalDecoy = lazy {"),
        )
        assertTrue(
            "the share path strips before the result is built",
            manager.contains("if (forShare) stripGlobalDecoy222(v2rayConfig.outbounds)"),
        )
        assertTrue(
            "the speedtest path strips in its post-processing",
            manager.contains("stripGlobalDecoy222(v2rayConfig.outbounds)\n        v2rayConfig.outbounds.forEach { key -> key.mux = null }"),
        )
    }

    @Test
    fun theBoundedStartDropsOnlyAnExplicitRejectionOfItsOwnDialMode() {
        val manager = source("app/src/main/java/com/v2ray/ang/core/CoreServiceManager.kt")
        assertTrue(
            "the retry decision is taken by the ownership predicate",
            manager.contains("DecoyFallbackDecision.isOwnedDialModeRejection("),
        )
        assertTrue(
            "the predicate gets the config that was emitted",
            manager.contains("content = content,"),
        )
        assertTrue(
            "and the override the builder supplied",
            manager.contains("hasOwnedOverride = strip != null,"),
        )
        assertEquals(
            "a negative decoy verdict is recorded in exactly one place",
            1,
            Regex("markDecoy222\\(false\\)").findAll(manager).count(),
        )
        assertTrue(
            "and only for an explicit rejection",
            manager.contains("if (explicitRejection) CoreConfigCapabilities.markDecoy222(false)"),
        )
        assertTrue(
            "the retry needs an owned override and a remaining attempt",
            manager.contains("val canStrip = !omitGlobal && strip != null && canRetry"),
        )
        assertTrue(
            "a stop or an exhausted budget ends the start",
            manager.contains("if (!canRetry || isStopping.get()) error(\"Core failed to start\")"),
        )
        assertTrue(
            "any other exception is rethrown, not hidden",
            manager.contains(") throw e"),
        )
        assertFalse(
            "no pointer refresh is paid before the decoy is given up",
            manager.contains("DecoySniResolver.refresh"),
        )
        assertFalse(
            "the full config dump must not come back",
            manager.contains("LogUtil.d(AppConfig.TAG, result.content)"),
        )
        // The two knobs that were already there keep their own bounded retry.
        assertTrue(manager.contains("CoreConfigCapabilities.markDnsQueryStrategy(false)"))
        assertTrue(manager.contains("CoreConfigCapabilities.markVlessUdp443(false)"))
        assertTrue(manager.contains("MAX_CAPABILITY_FALLBACK_ATTEMPTS"))
    }

    // ── C-004: ownership decides the retry, not the exact suffix of the core's message ─────────────────────

    @Test
    fun aRejectionOfOurOwnDialModeIsRetriedWhateverItsSuffix() {
        assertTrue(
            "a differently worded rejection of our dial mode must still get the one bounded retry",
            DecoyFallbackDecision.isOwnedDialModeRejection(
                message = "failed to load config: unsupported dialmode: Decoy222.auto. other-dialect",
                content = "{\"sockopt\":{\"dialMode\":\"Decoy222.auto.edge.example\"}}",
                hasOwnedOverride = true,
                canStrip = true,
                running = false,
                stopping = false,
            ),
        )
    }

    @Test
    fun aRejectionWithoutTheAppsOwnGlobalDialModeIsNotRetried() {
        assertFalse(
            "nothing to strip means the refusal is not about our dial mode",
            DecoyFallbackDecision.isOwnedDialModeRejection(
                message = "unsupported dialMode: Decoy222.auto.edge.example",
                content = "{\"sockopt\":{\"dialMode\":\"Decoy222.auto.edge.example\"}}",
                hasOwnedOverride = false,
                canStrip = false,
                running = false,
                stopping = false,
            ),
        )
        assertFalse(
            "the emitted config must carry the dial mode this app adds",
            DecoyFallbackDecision.isOwnedDialModeRejection(
                message = "unsupported dialMode: Decoy222.auto.edge.example",
                content = "{\"outbounds\":[]}",
                hasOwnedOverride = true,
                canStrip = true,
                running = false,
                stopping = false,
            ),
        )
        assertFalse(
            "an unrelated start error is never a dial-mode rejection",
            DecoyFallbackDecision.isOwnedDialModeRejection(
                message = "address already in use",
                content = "{\"sockopt\":{\"dialMode\":\"Decoy222.auto.edge.example\"}}",
                hasOwnedOverride = true,
                canStrip = true,
                running = false,
                stopping = false,
            ),
        )
        assertFalse(
            "a core that is already running is not retried",
            DecoyFallbackDecision.isOwnedDialModeRejection(
                message = "unsupported dialMode: Decoy222.auto.edge.example",
                content = "{\"sockopt\":{\"dialMode\":\"Decoy222.auto.edge.example\"}}",
                hasOwnedOverride = true,
                canStrip = true,
                running = true,
                stopping = false,
            ),
        )
        assertFalse(
            "a stop in progress is not retried",
            DecoyFallbackDecision.isOwnedDialModeRejection(
                message = "unsupported dialMode: Decoy222.auto.edge.example",
                content = "{\"sockopt\":{\"dialMode\":\"Decoy222.auto.edge.example\"}}",
                hasOwnedOverride = true,
                canStrip = true,
                running = false,
                stopping = true,
            ),
        )
    }
}

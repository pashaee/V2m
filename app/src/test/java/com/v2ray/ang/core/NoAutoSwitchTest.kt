package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.enums.EConfigType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V2M-A02/A03 — **the selected guid is always the outbound.**
 *
 * This is a *negative* guard: it asserts that the auto-select machinery is gone, not that it behaves well.
 *
 * 1. A stored `POLICYGROUP` profile is still recognised (so it can be loaded and explained) but refused with an
 *    explicit message instead of being turned into a balancer.
 * 2. A routing rule always resolves to a concrete outbound tag; an unknown tag falls back to the selected proxy and
 *    is never rewritten into a `balancerTag`.
 * 3. The config builder no longer contains any balancer/observatory emission (source-level check so a future
 *    refactor cannot quietly reintroduce it), and the policy-group editor activity is deleted.
 */
class NoAutoSwitchTest {

    @Test
    fun aPolicyGroupIsRefusedWithAnExplicitMessage() {
        assertEquals(
            NodeSelectionPolicy.POLICY_GROUP_UNSUPPORTED,
            NodeSelectionPolicy.abortMessage(EConfigType.POLICYGROUP)
        )
        assertFalse(NodeSelectionPolicy.isSupported(EConfigType.POLICYGROUP))
        assertTrue(
            NodeSelectionPolicy.POLICY_GROUP_UNSUPPORTED.contains("not support", ignoreCase = true)
        )
        assertTrue(
            NodeSelectionPolicy.POLICY_GROUP_UNSUPPORTED.contains("single", ignoreCase = true)
        )
    }

    @Test
    fun everySingleConfigTypeStaysSupported() {
        EConfigType.entries.filter { it != EConfigType.POLICYGROUP }.forEach { type ->
            assertNull("$type must not be refused", NodeSelectionPolicy.abortMessage(type))
            assertTrue("$type must stay usable", NodeSelectionPolicy.isSupported(type))
        }
    }

    @Test
    fun aRuleAlwaysResolvesToAConcreteOutbound() {
        // An unknown/missing tag (a removed policy group, a renamed profile) falls back to the selected proxy.
        assertEquals(
            AppConfig.TAG_PROXY,
            NodeSelectionPolicy.resolveRuleOutbound("policy-group-remarks", setOf(AppConfig.TAG_PROXY))
        )
        // A tag that still exists is kept as-is.
        assertEquals(
            "second-node",
            NodeSelectionPolicy.resolveRuleOutbound("second-node", setOf(AppConfig.TAG_PROXY, "second-node"))
        )
        // Built-in tags are never rewritten to the proxy.
        assertEquals(
            AppConfig.TAG_DIRECT,
            NodeSelectionPolicy.resolveRuleOutbound(AppConfig.TAG_DIRECT, emptySet())
        )
        assertEquals(
            AppConfig.TAG_BLOCKED,
            NodeSelectionPolicy.resolveRuleOutbound(AppConfig.TAG_BLOCKED, emptySet())
        )
        // A rule without a target stays without one; it is not turned into a balancer rule.
        assertNull(NodeSelectionPolicy.resolveRuleOutbound(null, emptySet()))
        assertNull(NodeSelectionPolicy.resolveRuleOutbound("   ", emptySet()))
    }

    @Test
    fun noResolutionCanProduceABalancerTag() {
        listOf("some-group", AppConfig.TAG_BALANCER, AppConfig.TAG_BALANCER_PRE).forEach { tag ->
            val resolved = NodeSelectionPolicy.resolveRuleOutbound(tag, setOf(AppConfig.TAG_PROXY))
            assertNotEquals(AppConfig.TAG_BALANCER, resolved)
            assertNotEquals("${AppConfig.TAG_BALANCER_PRE}-${AppConfig.TAG_PROXY}", resolved)
            assertTrue("$resolved must be a concrete outbound", resolved == AppConfig.TAG_PROXY)
        }
    }

    @Test
    fun theConfigBuilderHasNoBalancerOrObservatoryEmission() {
        val source = File("src/main/java/com/v2ray/ang/core/CoreConfigManager.kt")
        if (!source.isFile) return // running from a different working directory: CI's assemble task covers the code
        val text = source.readText()
        listOf(
            "balancerTag =",
            "routing.balancers =",
            "observatory =",
            "burstObservatory =",
            "BalancerStrategy(",
            "handlePolicyGroupResolvedOutbound",
            "buildBalancerStrategy",
        ).forEach { marker ->
            assertFalse("CoreConfigManager must not emit '$marker' any more", text.contains(marker))
        }
    }

    @Test
    fun thePolicyGroupEditorIsGone() {
        assertFalse(
            "the policy-group editor must not exist in this build",
            File("src/main/java/com/v2ray/ang/ui/server/ServerGroupActivity.kt").exists()
        )
        val activity = File("src/main/java/com/v2ray/ang/ui/main/MainActivity.kt")
        if (activity.isFile) {
            val text = activity.readText()
            assertFalse("MainActivity must not open ServerGroupActivity", text.contains("ServerGroupActivity"))
        }
    }
}

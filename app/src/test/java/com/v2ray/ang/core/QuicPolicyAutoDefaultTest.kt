package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A-4: the QUIC/UDP-443 block on a Cloudflare profile must actually be emitted on a fresh install.
 *
 * The policy code always said "unset ⇒ block on CF", but `SettingsManager.ensureDefaultSettings` seeded
 * `pref_quic_policy = "proxy"`; a stored value counts as an explicit override, so every fresh install silently ran
 * with the block disabled and the snapshot of the routing table had no UDP/443 rule. The seed is gone, the settings
 * row now shows `auto` (= no stored choice), and this test locks both halves: the resolved action and the emitted
 * rule. The last test is a source guard so the seed cannot come back unnoticed.
 */
class QuicPolicyAutoDefaultTest {

    @Test
    fun theSettingsRowDefaultIsAutoAndAutoIsNotAnOverride() {
        assertEquals(QuicRoutingPolicy.POLICY_AUTO, SettingsDefaults.QUIC_POLICY)
        assertEquals("auto", SettingsDefaults.QUIC_POLICY)
        assertFalse(QuicRoutingPolicy.isExplicitOverride(SettingsDefaults.QUIC_POLICY, cloudflareProfile = true))
        assertFalse(QuicRoutingPolicy.isExplicitOverride(null, cloudflareProfile = true))
    }

    @Test
    fun aCloudflareProfileBlocksUdp443WhileNothingIsStored() {
        listOf(null, "", "   ", SettingsDefaults.QUIC_POLICY).forEach { stored ->
            assertEquals(
                "stored='$stored'",
                QuicRoutingPolicy.Action.BLOCK,
                QuicRoutingPolicy.actionFor(stored, cloudflareProfile = true)
            )
        }
        // ... and the guard really carries the rule for that action.
        val guard = RoutingPreRules.headRules(
            aetherActive = false,
            quicAction = QuicRoutingPolicy.actionFor(SettingsDefaults.QUIC_POLICY, cloudflareProfile = true),
        )
        assertTrue(guard.any { it.network == "udp" && it.port == "443" && it.outboundTag == AppConfig.TAG_BLOCKED })
    }

    @Test
    fun aSelfHostedProfileKeepsProxyingQuicInAutoMode() {
        assertEquals(
            QuicRoutingPolicy.Action.PROXY,
            QuicRoutingPolicy.actionFor(SettingsDefaults.QUIC_POLICY, cloudflareProfile = false)
        )
        assertTrue(
            RoutingPreRules.headRules(
                aetherActive = false,
                quicAction = QuicRoutingPolicy.actionFor(SettingsDefaults.QUIC_POLICY, cloudflareProfile = false),
            ).isEmpty()
        )
    }

    @Test
    fun anExplicitUserChoiceStillWinsOverAuto() {
        assertEquals(QuicRoutingPolicy.Action.PROXY, QuicRoutingPolicy.actionFor("proxy", true))
        assertEquals(QuicRoutingPolicy.Action.DIRECT, QuicRoutingPolicy.actionFor("direct", true))
        assertEquals(QuicRoutingPolicy.Action.BLOCK, QuicRoutingPolicy.actionFor("block", false))
        assertTrue(QuicRoutingPolicy.isExplicitOverride("proxy", true))
        assertTrue(QuicRoutingPolicy.isExplicitOverride("DIRECT", true))
    }

    @Test
    fun theQuicPolicyKeyIsNeverSeededWithAnExplicitValue() {
        val source = File("src/main/java/com/v2ray/ang/handler/SettingsManager.kt")
        assertTrue("source not found at ${source.absolutePath}", source.isFile)
        val text = source.readText()
        assertFalse(
            "ensureDefaultSettings must not seed PREF_QUIC_POLICY: any stored value is an explicit override",
            Regex("""ensureDefaultValue\(\s*AppConfig\.PREF_QUIC_POLICY""").containsMatchIn(text)
        )
        assertFalse(
            "the QUIC policy key must not be written by a bare encodeSettings either",
            Regex("""encodeSettings\(\s*AppConfig\.PREF_QUIC_POLICY""").containsMatchIn(text)
        )
    }
}

package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.util.JsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A-1: the executable routing table of a VLESS-over-TCP profile, locked by a JSON snapshot.
 *
 * The order is the contract (`CoreConfigManager.configureRouting` builds exactly this, phase 3):
 * UDP guard (QUIC/UDP-443, or the Aether blanket block) → Telegram (IP) → Instagram/Meta (domain) → user rulesets →
 * IPv6 drop, with the implicit catch-all being `outbounds[0]` (the proxy outbound). The DNS dispatch rules are
 * inserted at index 0 later in the build and are not part of this fixture. The snapshot makes any reordering a
 * reviewed change.
 */
class VlessTcpPathTest {

    /** One row standing in for every enabled user ruleset (`SettingsManager.decodeRoutingRulesets`). */
    private fun userRule(): V2rayConfig.RoutingBean.RulesBean = V2rayConfig.RoutingBean.RulesBean(
        domain = arrayListOf("domain:user-ruleset.example"),
        outboundTag = AppConfig.TAG_PROXY,
    )

    private fun buildRules(
        aether: Boolean = false,
        quic: QuicRoutingPolicy.Action = QuicRoutingPolicy.Action.BLOCK,
        blockIpv6: Boolean = true,
    ): List<V2rayConfig.RoutingBean.RulesBean> = buildList {
        addAll(RoutingPreRules.headRules(aether, quic))
        addAll(RoutingPreRules.preRules(telegramEnabled = true))
        add(userRule())
        addAll(RoutingPreRules.ipv6TailRules(blockIpv6))
    }

    @Test
    fun theOrderIsUdpGuardThenPreRulesThenUserRulesThenIpv6() {
        val rules = buildRules()
        assertEquals(6, rules.size) // 1 UDP guard + 3 pre-rules + 1 user row + 1 IPv6 tail

        // The QUIC guard is first so a destination-only proxy rule cannot shadow it.
        assertEquals("udp", rules[0].network)
        assertEquals("443", rules[0].port)
        assertEquals(AppConfig.TAG_BLOCKED, rules[0].outboundTag)

        assertTrue(rules[1].ip!!.contains("geoip:telegram"))
        assertEquals(AppConfig.TELEGRAM_CIDRS, rules[2].ip)
        assertTrue(rules[3].domain!!.contains("geosite:instagram"))

        assertEquals("domain:user-ruleset.example", rules[4].domain!!.single())

        assertEquals("tcp,udp", rules[5].network)
        assertTrue(rules[5].ip!!.contains("::/0"))
        assertEquals(AppConfig.TAG_BLOCKED, rules[5].outboundTag)

        // The IPv6 drop stays last: it must not take IPv6 flows away from the pre-rules above it.
        assertTrue(RoutingPreRules.ipv6TailRules(false).isEmpty())
    }

    @Test
    fun theRoutingTableSerialisesInTheOrderTheCoreEvaluatesIt() {
        val json = JsonUtil.toJsonPretty(buildRules()) ?: ""
        val golden = File(GOLDEN_DIR, "routing-vless-cf.json")
        if (!golden.exists()) {
            golden.parentFile?.mkdirs()
            golden.writeText(json)
            println("[snapshot] recorded baseline for routing-vless-cf")
            return
        }
        assertEquals(
            "routing rules changed (delete the golden file to re-record)",
            golden.readText().trim(),
            json.trim()
        )
    }

    @Test
    fun anAetherProfileGetsTheBlanketUdpGuardInsteadOfTheQuicRule() {
        val rules = buildRules(aether = true)
        val guard = rules.first()
        assertEquals("udp", guard.network)
        assertNull("the Aether block must not duplicate the QUIC rule", guard.port)
        assertEquals(AppConfig.TAG_BLOCKED, guard.outboundTag)
        assertFalse(rules.any { it.network == "udp" && it.port == "443" })
        // The guard is ahead of the Telegram/Instagram pre-rules: UDP cannot enter the TCP-only Aether listener.
        assertTrue(rules.drop(1).any { it.ip?.contains("geoip:telegram") == true })
    }

    @Test
    fun aCloudflareVlessProfileKeepsItsDataPathOnTcpTls() {
        // The profile's own transport is what carries the data; the QUIC rule only removes the UDP/443 flow
        // Cloudflare cannot proxy. Nothing in the tail may move TCP traffic off the proxy outbound.
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("ws", "tls"))
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("grpc", "tls"))
        assertTrue(TransportInvariantPolicy.isCloudflareProfile("httpupgrade", "tls"))
        assertFalse(TransportInvariantPolicy.isCloudflareProfile("tcp", "reality"))
        assertEquals(QuicRoutingPolicy.Action.BLOCK, QuicRoutingPolicy.actionFor(null, true))
        assertEquals(QuicRoutingPolicy.Action.PROXY, QuicRoutingPolicy.actionFor(null, false))

        val rules = buildRules()
        assertTrue("no rule may block TCP", rules.none { it.network == "tcp" && it.outboundTag == AppConfig.TAG_BLOCKED })
        assertTrue("no rule may redirect port 443 TCP", rules.none { it.port == "443" && it.network == "tcp" })
    }

    @Test
    fun anExplicitUserQuicChoiceStillWinsOverTheCloudflareDefault() {
        val direct = RoutingPreRules.headRules(
            aetherActive = false,
            quicAction = QuicRoutingPolicy.Action.DIRECT,
        )
        assertEquals(1, direct.size)
        assertEquals(AppConfig.TAG_DIRECT, direct.single().outboundTag)
        val proxied = RoutingPreRules.headRules(
            aetherActive = false,
            quicAction = QuicRoutingPolicy.Action.PROXY,
        )
        assertTrue("an explicit proxy emits no QUIC rule at all", proxied.isEmpty())
        assertTrue(RoutingPreRules.ipv6TailRules(true).single().ip!!.contains("::/0"))
    }

    private companion object {
        val GOLDEN_DIR = File("src/test/resources/core-snapshots")
    }
}

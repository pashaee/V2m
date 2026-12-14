package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.util.JsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Item 2 of the pre-phase-3 verification: QUIC/UDP-443 rules exist **and** the order decides whether they apply.
 *
 * **Evidence boundary.** The real `ConfigResult.content` path (`CoreConfigManager.getV2rayConfig` →
 * `buildUnifiedConfig` → `configureRouting`) cannot run on the plain JVM used by `testFdroidDebugUnitTest`: it reads
 * MMKV through JNI and an Android `Context`. This test therefore exercises the nearest production boundary:
 * [RoutingPreRules], [QuicRoutingPolicy], [TransportInvariantPolicy] and [DefaultRulesets], converted with the same
 * `JsonUtil` call `appendRoutingUserRule` uses, in the same documented order. The untested connection is exactly
 * `configureRouting`'s MMKV reads and its write into the full `ConfigResult.content` JSON. It is **not** an Xray
 * runtime proof.
 *
 * The walker below is a fixture-level first-match approximation of the documented rule order. It does not execute
 * Xray's router, its GeoIP asset lookup or its sniffing. Every scenario that depends on a sniffed domain says so:
 * if the QUIC/TLS ClientHello domain is not available to the router, the domain rule cannot match and the flow
 * falls through to the next rule.
 */
class QuicRoutingScenariosTest {

    private data class Dest(
        val network: String = "udp",
        val port: String = "443",
        val ip: String? = null,
        val domain: String? = null,
        val isTelegram: Boolean = false,
        val isInstagram: Boolean = false,
        val isTwitter: Boolean = false,
        val isIran: Boolean = false,
    )

    private data class LabeledRule(val label: String, val rule: V2rayConfig.RoutingBean.RulesBean)

    private data class Match(val index: Int, val label: String, val outboundTag: String)

    private val normalV4 = Dest(ip = "198.51.100.27")
    private val normalV6 = Dest(ip = "2001:db8::27")

    /** Same conversion call as `CoreConfigManager.appendRoutingUserRule`. */
    private fun toRule(item: RulesetItem): V2rayConfig.RoutingBean.RulesBean? {
        if (!item.enabled) return null
        return JsonUtil.fromJson(JsonUtil.toJson(item), V2rayConfig.RoutingBean.RulesBean::class.java)
    }

    private fun labelOf(rule: V2rayConfig.RoutingBean.RulesBean): String {
        val ip = rule.ip.orEmpty()
        val domain = rule.domain.orEmpty()
        return when {
            ip.any { it.contains("telegram") } -> "pre:telegram-geoip"
            ip == AppConfig.TELEGRAM_CIDRS -> "pre:telegram-cidrs"
            domain.any { it.contains("instagram") || it.contains("cdninstagram") || it.contains("fbcdn") } ->
                "pre:instagram-meta"
            domain.any { it.contains("twitter") || it.contains("x.com") } -> "user:x-twitter"
            ip.any { it == "geoip:ir" } -> "user:iran-direct"
            ip.any { it == "::/0" } -> "tail:ipv6-drop"
            rule.network == "udp" && rule.port == "443" && rule.outboundTag == AppConfig.TAG_BLOCKED ->
                "guard:udp443-block"
            rule.network == "udp" && rule.port == "443" && rule.outboundTag == AppConfig.TAG_DIRECT ->
                "guard:udp443-direct"
            rule.network == "udp" && rule.port == null -> "guard:aether-udp-block"
            else -> "user:${rule.outboundTag}:${rule.domain ?: rule.ip ?: rule.port ?: rule.network}"
        }
    }

    /**
     * Fresh-install rules in the exact production order (phase 3): UDP guard → pre-rules → seeded user rows → IPv6
     * drop. The implicit catch-all is `outbounds[0]` (proxy), so it is represented by the walker's fallback rather
     * than a rule row. The DNS dispatch rules are inserted at index 0 later in the build and are not part of this
     * fixture.
     */
    private fun freshRules(
        cloudflare: Boolean,
        quicPolicy: String?,
        aether: Boolean,
        extraUserRows: List<RulesetItem> = emptyList(),
    ): List<LabeledRule> {
        val action = QuicRoutingPolicy.actionFor(quicPolicy, cloudflare)
        val rows = DefaultRulesets.v2mDefaults().filter { it.enabled } + extraUserRows.filter { it.enabled }
        return buildList {
            RoutingPreRules.headRules(aether, action)
                .forEach { add(LabeledRule(labelOf(it), it)) }
            RoutingPreRules.preRules(telegramEnabled = true).forEach { add(LabeledRule(labelOf(it), it)) }
            rows.forEach { item -> toRule(item)?.let { add(LabeledRule("ruleset:${item.remarks}", it)) } }
            RoutingPreRules.ipv6TailRules(blockIpv6 = true).forEach { add(LabeledRule(labelOf(it), it)) }
        }
    }

    private fun matches(rule: V2rayConfig.RoutingBean.RulesBean, dest: Dest): Boolean {
        if (rule.network != null && dest.network !in rule.network.split(",")) return false
        if (rule.port != null && dest.port !in rule.port!!.split(",")) return false

        if (!rule.ip.isNullOrEmpty()) {
            val ipMatch = rule.ip!!.any { entry ->
                when (entry) {
                    "geoip:telegram" -> dest.isTelegram
                    "geoip:ir" -> dest.isIran
                    "::/0" -> dest.ip?.contains(":") == true
                    else -> entry == dest.ip
                }
            }
            if (!ipMatch) return false
        }

        if (!rule.domain.isNullOrEmpty()) {
            val domain = dest.domain?.lowercase().orEmpty()
            val domainMatch = rule.domain!!.any { entry ->
                when {
                    entry == "geosite:instagram" -> dest.isInstagram
                    entry == "geosite:twitter" -> dest.isTwitter
                    entry.startsWith("domain:") -> {
                        val suffix = entry.removePrefix("domain:").lowercase()
                        domain == suffix || domain.endsWith(".$suffix")
                    }
                    entry.startsWith("geosite:") -> false // ad categories are irrelevant to these fixtures
                    else -> entry == domain
                }
            }
            if (!domainMatch) return false
        }

        // A rule whose matchers did not reject is a match. The fresh-install fixture produces no empty catch-all.
        return rule.ip != null || rule.domain != null || rule.port != null || rule.network != null
    }

    private fun firstMatch(rules: List<LabeledRule>, dest: Dest): Match {
        rules.forEachIndexed { index, labeled ->
            if (matches(labeled.rule, dest)) {
                return Match(index, labeled.label, labeled.rule.outboundTag.orEmpty())
            }
        }
        // The template's catch-all is outbounds[0], whose tag is proxy.
        return Match(rules.size, "implicit:outbounds[0]", AppConfig.TAG_PROXY)
    }

    private fun unreached(rules: List<LabeledRule>, match: Match): List<String> =
        rules.drop(match.index + 1).map { it.label }

    @Test
    fun theFreshInstallFixtureIsProducedByTheProductionHelpers() {
        val rules = freshRules(cloudflare = true, quicPolicy = null, aether = false)
        val json = JsonUtil.toJsonPretty(rules.map { it.rule }) ?: ""
        val golden = File("src/test/resources/core-snapshots", "routing-quic-fresh-install.json")
        if (!golden.exists()) {
            golden.parentFile?.mkdirs()
            golden.writeText(json)
            println("[snapshot] recorded baseline for routing-quic-fresh-install")
            return
        }
        assertEquals(
            "fresh-install routing fixture changed (delete the golden file to re-record)",
            golden.readText().trim(),
            json.trim(),
        )
    }

    @Test
    fun cfAutoBlocksUdp443ForEveryDestinationIncludingInstagramTelegramAndX() {
        val rules = freshRules(cloudflare = true, quicPolicy = null, aether = false)
        // The guard is the first rule, so no destination rule below it can shadow it.
        assertEquals("guard:udp443-block", rules.first().label)

        listOf(
            "ordinary IPv4" to normalV4,
            "telegram CIDR" to Dest(ip = AppConfig.TELEGRAM_CIDRS.first(), isTelegram = true),
            "instagram (sniffed)" to Dest(ip = "157.240.0.35", domain = "www.instagram.com", isInstagram = true),
            "instagram (unsniffed)" to Dest(ip = "157.240.0.35"),
            "x/twitter (sniffed)" to Dest(ip = "104.244.42.1", domain = "abs.twimg.com", isTwitter = true),
            "x/twitter (unsniffed)" to Dest(ip = "104.244.42.1"),
        ).forEach { (name, dest) ->
            val match = firstMatch(rules, dest)
            assertEquals("$name must reach the QUIC guard", "guard:udp443-block", match.label)
            assertEquals(AppConfig.TAG_BLOCKED, match.outboundTag)
            assertTrue("the IPv6 drop is after the guard", "tail:ipv6-drop" in unreached(rules, match))
        }
    }

    @Test
    fun theSameDestinationsOverTcpKeepTheExistingRouting() {
        val rules = freshRules(cloudflare = true, quicPolicy = null, aether = false)

        val telegram = firstMatch(
            rules,
            Dest(network = "tcp", port = "443", ip = AppConfig.TELEGRAM_CIDRS.first(), isTelegram = true),
        )
        assertTrue("first match was ${telegram.label}", telegram.label.startsWith("pre:telegram"))
        assertEquals(AppConfig.TAG_PROXY, telegram.outboundTag)

        val instagram = firstMatch(
            rules,
            Dest(network = "tcp", port = "443", ip = "157.240.0.35", domain = "www.instagram.com", isInstagram = true),
        )
        assertEquals("pre:instagram-meta", instagram.label)
        assertEquals(AppConfig.TAG_PROXY, instagram.outboundTag)

        val x = firstMatch(
            rules,
            Dest(network = "tcp", port = "443", ip = "104.244.42.1", domain = "abs.twimg.com", isTwitter = true),
        )
        assertEquals("ruleset:X/Twitter Proxy", x.label)
        assertEquals(AppConfig.TAG_PROXY, x.outboundTag)

        val plain = firstMatch(rules, Dest(network = "tcp", port = "443", ip = "198.51.100.27"))
        assertEquals("implicit:outbounds[0]", plain.label)
        assertEquals(AppConfig.TAG_PROXY, plain.outboundTag)
    }

    @Test
    fun udpOnAnyOtherPortIsNotTouchedByTheQuicPolicy() {
        val rules = freshRules(cloudflare = true, quicPolicy = null, aether = false)
        listOf("53", "123", "3478", "8443").forEach { port ->
            val match = firstMatch(rules, Dest(port = port, ip = "198.51.100.27"))
            assertEquals("udp/$port must keep the existing routing", "implicit:outbounds[0]", match.label)
            assertEquals(AppConfig.TAG_PROXY, match.outboundTag)
        }
    }

    @Test
    fun aDestinationOnlyProxyRowCannotShadowTheGuard() {
        // A user row that only says "this destination goes through the proxy" is not an explicit QUIC exception.
        val row = RulesetItem(
            remarks = "user-example-proxy",
            domain = arrayListOf("domain:example.org"),
            outboundTag = AppConfig.TAG_PROXY,
        )
        val rules = freshRules(cloudflare = true, quicPolicy = null, aether = false, extraUserRows = listOf(row))
        val match = firstMatch(rules, Dest(ip = "198.51.100.44", domain = "example.org"))
        assertEquals("guard:udp443-block", match.label)
        assertEquals(AppConfig.TAG_BLOCKED, match.outboundTag)
        // The same row still wins for TCP, which is the control.
        assertEquals(
            "ruleset:user-example-proxy",
            firstMatch(
                rules,
                Dest(network = "tcp", port = "443", ip = "198.51.100.44", domain = "example.org"),
            ).label,
        )
    }

    @Test
    fun aUserRowThatTriesToAllowUdp443IsStillNotTheProductQuicChoice() {
        val allowRow = RulesetItem(
            remarks = "user-udp443-direct",
            network = "udp",
            port = "443",
            outboundTag = AppConfig.TAG_DIRECT,
        )
        // On a CF profile in auto, the aware product choice (the QUIC row) decides: block.
        val blocked = firstMatch(
            freshRules(cloudflare = true, quicPolicy = null, aether = false, extraUserRows = listOf(allowRow)),
            normalV4,
        )
        assertEquals("guard:udp443-block", blocked.label)
        assertEquals(AppConfig.TAG_BLOCKED, blocked.outboundTag)

        // With the documented escape hatch (stored `proxy`) the same row is reached again.
        val explicitlyAllowed = firstMatch(
            freshRules(cloudflare = true, quicPolicy = "proxy", aether = false, extraUserRows = listOf(allowRow)),
            normalV4,
        )
        assertEquals("ruleset:user-udp443-direct", explicitlyAllowed.label)
        assertEquals(AppConfig.TAG_DIRECT, explicitlyAllowed.outboundTag)
    }

    @Test
    fun aStoredQuicOverrideIsEmittedBeforeTheDestinationRules() {
        val proxy = firstMatch(freshRules(true, "proxy", false), normalV4)
        assertEquals("implicit:outbounds[0]", proxy.label)
        assertEquals(AppConfig.TAG_PROXY, proxy.outboundTag)

        val direct = firstMatch(freshRules(true, "direct", false), normalV4)
        assertEquals("guard:udp443-direct", direct.label)
        assertEquals(AppConfig.TAG_DIRECT, direct.outboundTag)

        val block = firstMatch(freshRules(true, "block", false), normalV4)
        assertEquals("guard:udp443-block", block.label)
        assertEquals(AppConfig.TAG_BLOCKED, block.outboundTag)
    }

    @Test
    fun aNonCfProfileKeepsQuicOnTheProxyPath() {
        val rules = freshRules(cloudflare = false, quicPolicy = null, aether = false)
        val v4 = firstMatch(rules, normalV4)
        assertEquals("implicit:outbounds[0]", v4.label)
        assertEquals(AppConfig.TAG_PROXY, v4.outboundTag)
        assertFalse(rules.any { it.label == "guard:udp443-block" })
        // The IPv6 drop is still the last rule and only matches an IPv6 destination.
        val v6 = firstMatch(rules, normalV6)
        assertEquals("tail:ipv6-drop", v6.label)
        assertEquals(AppConfig.TAG_BLOCKED, v6.outboundTag)
    }

    @Test
    fun aetherBlocksEveryUdpFlowIncludingTheTelegramAndInstagramPreRules() {
        val rules = freshRules(cloudflare = false, quicPolicy = null, aether = true)
        assertEquals("guard:aether-udp-block", rules.first().label)

        listOf(
            "ordinary" to normalV4,
            "telegram" to Dest(ip = AppConfig.TELEGRAM_CIDRS.first(), isTelegram = true),
            "instagram (sniffed)" to Dest(ip = "157.240.0.35", domain = "www.instagram.com", isInstagram = true),
            "instagram (unsniffed)" to Dest(ip = "157.240.0.35"),
            "x (sniffed)" to Dest(ip = "104.244.42.1", domain = "abs.twimg.com", isTwitter = true),
        ).forEach { (name, dest) ->
            val match = firstMatch(rules, dest)
            assertEquals("$name", "guard:aether-udp-block", match.label)
            assertEquals(AppConfig.TAG_BLOCKED, match.outboundTag)
        }

        // TCP still reaches the media pre-rules: the guard is UDP only.
        val tcp = firstMatch(
            rules,
            Dest(network = "tcp", port = "443", ip = AppConfig.TELEGRAM_CIDRS.first(), isTelegram = true),
        )
        assertTrue("first match was ${tcp.label}", tcp.label.startsWith("pre:telegram"))
        assertEquals(AppConfig.TAG_PROXY, tcp.outboundTag)
    }

    @Test
    fun tcp443IsTheControlAndIsNeverMatchedByTheUdp443Rule() {
        val rules = freshRules(cloudflare = true, quicPolicy = null, aether = false)
        val control = firstMatch(rules, Dest(network = "tcp", port = "443", ip = "198.51.100.27"))
        assertEquals("implicit:outbounds[0]", control.label)
        assertEquals(AppConfig.TAG_PROXY, control.outboundTag)
        assertTrue(
            "no rule may block TCP/443",
            rules.none { it.rule.network == "tcp" && it.rule.outboundTag == AppConfig.TAG_BLOCKED },
        )
    }
}


package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.util.JsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-1: Instagram/Telegram already have code-level pre-rules; X/Twitter is deliberately **not** one of them.
 *
 * The seeded list must carry an editable X/Twitter row (proxy, enabled, placed before the `geoip:*` direct
 * rows), every seeded row must target a builtin outbound and use exactly one matcher family, and the same list
 * must be the single source for both the install-time seed and the "restore defaults" button.
 */
class DefaultRulesetsTest {

    @Test
    fun xTwitterIsASeededProxyRulePlacedBeforeTheDirectRows() {
        val rules = DefaultRulesets.v2mDefaults()
        val x = rules.first()
        assertEquals(DefaultRulesets.X_REMARKS, x.remarks)
        assertEquals(AppConfig.TAG_PROXY, x.outboundTag)
        assertTrue(x.enabled)
        assertNull(x.ip)
        val domains = x.domain.orEmpty()
        assertTrue(domains.contains("domain:x.com"))
        assertTrue(domains.contains("domain:twitter.com"))
        assertTrue(domains.contains("domain:t.co"))
        assertTrue(domains.contains("domain:twimg.com"))
        assertTrue("the geo category is the fallback when the explicit domains miss", domains.contains("geosite:twitter"))

        val firstDirect = rules.indexOfFirst { it.outboundTag == AppConfig.TAG_DIRECT }
        assertTrue(firstDirect > 0)
        assertTrue("X must win over geoip direct rows", rules.indexOf(x) < firstDirect)
    }

    @Test
    fun xTwitterIsNotHardcodedInTheRuleEngine() {
        val codeRules = RoutingPreRules.preRules(telegramEnabled = true) +
                RoutingPreRules.headRules(false, QuicRoutingPolicy.Action.BLOCK) +
                RoutingPreRules.ipv6TailRules(true)
        codeRules.forEach { rule ->
            rule.domain.orEmpty().forEach { domain ->
                val lower = domain.lowercase()
                assertFalse(
                    "X/Twitter must stay a user ruleset, not a code rule: $domain",
                    lower.contains("twitter") || lower == "domain:x.com"
                )
            }
        }
    }

    @Test
    fun everySeededRowTargetsABuiltinOutboundWithOneMatcherFamily() {
        DefaultRulesets.v2mDefaults().forEach { rule ->
            assertTrue(rule.outboundTag in AppConfig.BUILTIN_OUTBOUND_TAGS)
            assertFalse(rule.remarks.isNullOrBlank())
            val hasIp = !rule.ip.isNullOrEmpty()
            val hasDomain = !rule.domain.isNullOrEmpty()
            assertTrue("${rule.remarks} must match exactly one family", hasIp.xor(hasDomain))
            // The id is assigned by the routing screen on first read (or by the restore path).
            assertTrue(rule.id.isEmpty())
        }
    }

    @Test
    fun theSeedRoundTripsThroughTheJsonTheRestorePathUses() {
        val expected = DefaultRulesets.v2mDefaults()
        val json = JsonUtil.toJson(expected)
        val parsed: Array<RulesetItem>? = JsonUtil.fromJsonSafe(json, Array<RulesetItem>::class.java)
        assertNotNull(parsed)
        assertEquals(expected.size, parsed!!.size)
        assertEquals(DefaultRulesets.X_REMARKS, parsed.first().remarks)
        assertEquals(DefaultRulesets.X_DOMAINS, parsed.first().domain)
        assertEquals(AppConfig.TAG_BLOCKED, parsed.last().outboundTag)
    }
}

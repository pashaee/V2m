package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C0.6.4 — the hard ban must hold on **every** config path, including a user-authored `customConfig` that never
 * goes through [CoreOutboundBuilder].
 */
class CustomPathSanitizerTest {

    private fun config(mask: String): String = """
        {
          "outbounds": [
            {"protocol": "vless", "streamSettings": {"network": "ws", "security": "tls", "finalmask": $mask}},
            {"protocol": "freedom", "tag": "direct"}
          ],
          "routing": {"rules": []}
        }
    """.trimIndent()

    @Test
    fun aHandWrittenFragmentMaskIsRemoved() {
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(
            config("""{"tcp": [{"type": "fragment", "settings": {"packets": "tlshello"}}]}""")
        )
        assertFalse(cleaned.contains("fragment"))
        assertFalse("an empty mask object must not survive either", cleaned.contains("finalmask"))
        // The rest of the config is untouched.
        assertTrue(cleaned.contains("\"protocol\":\"freedom\""))
    }

    @Test
    fun aHandWrittenNoiseMaskIsRemoved() {
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(
            config("""{"udp": [{"type": "noise", "settings": {"noise": [{"rand": "10-20"}]}}]}""")
        )
        assertFalse(cleaned.contains("noise"))
    }

    @Test
    fun aProtocolMaskSurvivesOnTheCustomPath() {
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(
            config("""{"udp": [{"type": "salamander", "settings": {"password": "x"}}]}""")
        )
        assertTrue(cleaned.contains("salamander"))
    }

    @Test
    fun aMixedMaskKeepsOnlyTheAllowedEntries() {
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(
            config("""{"tcp": [{"type": "fragment"}, {"type": "mkcp-legacy"}], "udp": [{"type": "noise"}]}""")
        )
        assertTrue(cleaned.contains("mkcp-legacy"))
        assertFalse(cleaned.contains("fragment"))
        assertFalse(cleaned.contains("noise"))
    }

    @Test
    fun aCleanOrBrokenConfigIsReturnedUnchanged() {
        val clean = config("""{"tcp": [{"type": "mkcp-legacy"}]}""")
        assertEquals(clean, FinalMaskSanitizer.sanitizeConfigJson(clean))
        assertEquals("not-json", FinalMaskSanitizer.sanitizeConfigJson("not-json"))
        assertEquals("[]", FinalMaskSanitizer.sanitizeConfigJson("[]"))
        assertEquals("", FinalMaskSanitizer.sanitizeConfigJson(null))
    }

    @Test
    fun everyOutboundIsWalked() {
        val raw = """
            {"outbounds": [
              {"protocol": "a", "streamSettings": {"finalmask": {"tcp": [{"type": "fragment"}]}}},
              {"protocol": "b", "streamSettings": {"finalmask": {"udp": [{"type": "noise"}]}}}
            ]}
        """.trimIndent()
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertFalse(cleaned.contains("fragment"))
        assertFalse(cleaned.contains("noise"))
    }

    @Test
    fun legacyFreedomFragmentAndNoisesAreRemoved() {
        val raw = """
            {"outbounds": [
              {"protocol": "vless", "tag": "proxy", "streamSettings": {"sockopt": {"dialerProxy": "fragment"}}},
              {"protocol": "freedom", "tag": "fragment", "settings": {"domainStrategy": "AsIs",
                "fragment": {"packets": "tlshello", "length": "100-200", "interval": "10-20"},
                "noises": [{"type": "rand", "packet": "10-20", "delay": "10-16"}]}}
            ]}
        """.trimIndent()
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertFalse(cleaned.contains("tlshello"))
        assertFalse(cleaned.contains("noises"))
        assertTrue(cleaned.contains("domainStrategy"))
        assertTrue(cleaned.contains("dialerProxy"))
    }

    @Test
    fun finalmaskInsideXhttpExtraIsCleaned() {
        val raw = """
            {"outbounds":[{"protocol":"vless","streamSettings":{"network":"xhttp","xhttpSettings":{"extra":
            {"downloadSettings":{"finalmask":{"tcp":[{"type":"fragment"}]}}}}}}]}
        """.trimIndent()
        assertFalse(FinalMaskSanitizer.sanitizeConfigJson(raw).contains("fragment"))
    }

    @Test
    fun camelCaseFinalMaskKeyIsCleaned() {
        val raw = """{"outbounds":[{"protocol":"vless","streamSettings":{"finalMask":{"udp":[{"type":"noise"}]}}}]}"""
        assertFalse(FinalMaskSanitizer.sanitizeConfigJson(raw).contains("noise"))
    }
}

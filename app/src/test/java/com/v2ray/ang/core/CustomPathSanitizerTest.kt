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

    @Test
    fun mixedCaseTypesWithPaddingAreStillBanned() {
        val raw = """
            {"outbounds":[{"protocol":"vless","streamSettings":{"finalmask":{
              "TCP":[{"type":" Fragment ","settings":{"packets":"tlshello"}}],
              "udp":[{"type":"NOISE"}]}}}]}
        """.trimIndent()
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertFalse(cleaned.contains("tlshello"))
        assertFalse(cleaned.contains("NOISE"))
        assertFalse("the emptied mask object must be dropped as well", cleaned.contains("finalmask"))
    }

    @Test
    fun protocolMasksSurviveInsideANestedMask() {
        val raw = """
            {"outbounds":[{"protocol":"hysteria2","streamSettings":{
              "xhttpSettings":{"extra":{"downloadSettings":{"finalmask":{
                "tcp":[{"type":"fragment"},{"type":"mkcp-legacy"}],
                "udp":[{"type":"noise"},{"type":"salamander"}],
                "quicParams":{"udpHop":{"port":"20000-30000"}}}}}}}}]}
        """.trimIndent()
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertFalse(cleaned.contains("fragment"))
        assertFalse(cleaned.contains("noise"))
        assertTrue(cleaned.contains("mkcp-legacy"))
        assertTrue(cleaned.contains("salamander"))
        assertTrue(cleaned.contains("udpHop"))
    }

    @Test
    fun legacyFreedomKeysAreMatchedCaseInsensitively() {
        val raw = """
            {"outbounds":[{"protocol":"Freedom","settings":{"domainStrategy":"AsIs",
              "FRAGMENT":{"packets":"tlshello"},"Noises":[{"type":"rand"}]}}]}
        """.trimIndent()
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertFalse(cleaned.contains("tlshello"))
        assertFalse(cleaned.lowercase().contains("noises"))
        assertTrue(cleaned.contains("domainStrategy"))
    }

    @Test
    fun anEmptyOrMaskFreeObjectIsLeftAlone() {
        val emptyArray = """{"outbounds":[{"protocol":"vless","streamSettings":{"finalmask":{"tcp":[]}}}]}"""
        assertEquals(emptyArray, FinalMaskSanitizer.sanitizeConfigJson(emptyArray))
        val emptyObject = """{"outbounds":[{"protocol":"vless","streamSettings":{"finalmask":{}}}]}"""
        assertEquals(emptyObject, FinalMaskSanitizer.sanitizeConfigJson(emptyObject))
    }

    @Test
    fun aCleanConfigKeepsItsUnsafeFingerprintAndOtherFields() {
        val raw = """
            {"outbounds":[{"protocol":"vless","streamSettings":{"security":"reality",
              "realitySettings":{"fingerprint":"unsafe"},"finalmask":{"udp":[{"type":"salamander"}]}}}]}
        """.trimIndent()
        val cleaned = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertEquals("a config without banned content must come back untouched", raw, cleaned)
        assertTrue(cleaned.contains("\"fingerprint\":\"unsafe\""))
    }
}

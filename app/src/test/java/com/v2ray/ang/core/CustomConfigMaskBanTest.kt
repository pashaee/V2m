package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-3 / ME-008: the fragment/noise ban must hold on the **custom** VLESS path as well.
 *
 * `CoreConfigManager.finalizeCustomConfig` is the single boundary every Custom JSON passes through, on both
 * `needTun() == true` and `needTun() == false` (it is called from `buildV2rayCustomConfig` on both branches).
 * The test feeds both shapes and asserts only the banned mask elements disappear.
 */
class CustomConfigMaskBanTest {

    private fun customVless(withTun: Boolean): JsonObject = JsonParser.parseString(
        """
        {
          "outbounds": [
            {
              "tag": "proxy",
              "protocol": "vless",
              "settings": {"vnext": [{"address": "198.51.100.7", "port": 443,
                "users": [{"id": "11111111-2222-3333-4444-555555555555", "encryption": "none"}]}]},
              "streamSettings": {
                "network": "ws",
                "security": "tls",
                "wsSettings": {"path": "/ws", "host": "cdn.example.com"},
                "finalmask": {
                  "tcp": [{"type": "fragment", "settings": {"packets": "tlshello"}}],
                  "udp": [{"type": "noise"}, {"type": "mkcp-legacy"}]
                }
              }
            }
          ],
          "inbounds": [
            ${if (withTun) "{\"tag\": \"tun\", \"protocol\": \"tun\", \"settings\": {\"mtu\": 1500}}"
            else "{\"tag\": \"socks\", \"port\": 10808, \"protocol\": \"socks\"}"}
          ]
        }
        """.trimIndent()
    ).asJsonObject

    private fun assertBannedMasksAreGone(withTun: Boolean) {
        val out: String? = CoreConfigManager.finalizeCustomConfig(customVless(withTun))
        assertNotNull(out)
        assertFalse("fragment must never reach the core", out!!.contains("\"fragment\""))
        assertFalse("noise must never reach the core", out.contains("\"noise\""))
        assertTrue("an allowed mask must survive", out.contains("mkcp-legacy"))
        assertTrue(out.contains("\"finalmask\""))
        // The rest of the custom config is preserved verbatim.
        assertTrue(out.contains("198.51.100.7"))
        assertTrue(out.contains(if (withTun) "\"tun\"" else "\"socks\""))
    }

    @Test
    fun theFinalBoundaryStripsFragmentAndNoiseOnTheTunPath() = assertBannedMasksAreGone(withTun = true)

    @Test
    fun theFinalBoundaryStripsFragmentAndNoiseOnTheNoTunPath() = assertBannedMasksAreGone(withTun = false)

    @Test
    fun aCustomConfigWhoseOnlyMaskIsBannedLosesTheWholeKey() {
        val raw = """
            {"outbounds":[{"tag":"proxy","protocol":"vless",
            "streamSettings":{"network":"tcp","finalmask":{"tcp":[{"type":"fragment"}]}}}]}
        """.trimIndent()
        val out = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertFalse(out.contains("finalmask"))
        assertFalse(out.contains("fragment"))
    }

    @Test
    fun aCustomConfigWithoutBannedMasksIsReturnedByteForByte() {
        val raw = """{"outbounds":[{"tag":"proxy","protocol":"vless"}]}"""
        assertEquals(raw, FinalMaskSanitizer.sanitizeConfigJson(raw))
    }

    @Test
    fun everyOutboundIsWalkedNotOnlyTheFirstOne() {
        val raw = """
            {"outbounds":[
              {"tag":"direct","protocol":"freedom"},
              {"tag":"proxy","protocol":"vless","streamSettings":{"finalmask":{"udp":[{"type":"noise"}]}}}
            ]}
        """.trimIndent()
        val out = FinalMaskSanitizer.sanitizeConfigJson(raw)
        assertFalse(out.contains("\"noise\""))
        assertFalse(out.contains("finalmask"))
    }
}

package com.v2ray.ang.core

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ME-008: both Custom JSON paths (needTun true/false) end at the same sanitising boundary. */
class CustomConfigFinalizerTest {

    private val raw = """
        {
          "dns": {"hosts": {"example.com": "1.2.3.4"}},
          "outbounds": [
            {
              "tag": "proxy",
              "protocol": "vless",
              "x-unknown-field": {"keep": true},
              "streamSettings": {
                "finalmask": {
                  "tcp": [{"type": "fragment", "settings": {"packets": "tlshello"}}, {"type": "mkcp-legacy"}],
                  "udp": [{"type": "noise"}]
                }
              }
            }
          ]
        }
    """.trimIndent()

    @Test
    fun theFinalBoundaryStripsOnlyTheBannedMasks() {
        val output = CoreConfigManager.finalizeCustomConfig(JsonParser.parseString(raw).asJsonObject)
        assertNotNull(output)
        val text = output!!
        assertFalse("fragment must be removed", text.contains("\"fragment\""))
        assertFalse("noise must be removed", text.contains("\"noise\""))
        assertTrue("allowed protocol mask must survive", text.contains("mkcp-legacy"))
        assertTrue("unknown stream field must survive", text.contains("x-unknown-field"))
        assertTrue("dns section must survive", text.contains("\"dns\""))
        assertTrue("other outbound fields must survive", text.contains("\"protocol\":\"vless\""))
    }

    @Test
    fun aConfigWithoutBannedMasksKeepsItsContent() {
        val clean = """{"outbounds":[{"tag":"p","streamSettings":{"finalmask":{"udp":[{"type":"salamander"}]}}}]}"""
        val output = CoreConfigManager.finalizeCustomConfig(JsonParser.parseString(clean).asJsonObject)!!
        assertTrue(output.contains("salamander"))
    }

    @Test
    fun aMaskObjectThatBecomesEmptyIsRemoved() {
        val onlyBanned = """{"outbounds":[{"tag":"p","streamSettings":{"finalmask":{"udp":[{"type":"noise"}]}}}]}"""
        val output = CoreConfigManager.finalizeCustomConfig(JsonParser.parseString(onlyBanned).asJsonObject)!!
        assertFalse(output.contains("finalmask"))
    }
}

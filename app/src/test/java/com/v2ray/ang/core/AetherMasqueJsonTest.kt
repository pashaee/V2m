package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.v2ray.ang.util.JsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Custom JSON profile written for a WARP/MASQUE client, and what the app has to do with it: the
 * `masque` outbound is not a protocol the bundled core has, so it is replaced under its own tag by
 * the loopback SOCKS outbound that reaches the Aether core, while `dialerProxy`, the config's own
 * routing and every other Custom profile stay exactly as they were.
 */
class AetherMasqueJsonTest {

    private fun json(text: String): JsonObject =
        JsonUtil.parseString(text)!!.asJsonObject

    private fun masqueConfig(): JsonObject = json(
        """
        {
          "log": { "loglevel": "warning" },
          "inbounds": [
            { "tag": "socks", "port": 10808, "listen": "127.0.0.1", "protocol": "socks",
              "settings": { "auth": "noauth", "udp": true } },
            { "tag": "tun", "protocol": "tun", "settings": { "mtu": 1500 } }
          ],
          "outbounds": [
            { "tag": "proxy", "protocol": "vless",
              "settings": { "vnext": [ { "address": "203.0.113.10", "port": 443,
                              "users": [ { "id": "11111111-2222-3333-4444-555555555555",
                                           "encryption": "none" } ] } ] },
              "streamSettings": { "network": "ws", "security": "tls",
                "wsSettings": { "path": "/ws", "headers": { "Host": "cdn.example.com" } },
                "sockopt": { "dialerProxy": "chain-proxy-1-zsx" } } },
            { "tag": "chain-proxy-1-zsx", "protocol": "masque",
              "settings": { "address": "162.159.192.1", "port": 443 },
              "streamSettings": { "method": "masque", "network": "masque", "security": "tls",
                "tlsSettings": { "serverName": "c", "alpn": [ "h2" ] },
                "masqueSettings": { "warp": { "privateKey": "PRIV", "publicKey": "PUB",
                                              "address": "172.16.0.2/32" } } } },
            { "tag": "direct", "protocol": "freedom", "settings": {} },
            { "tag": "block", "protocol": "blackhole", "settings": {} }
          ],
          "dns": { "servers": [ "1.1.1.1" ] },
          "routing": { "domainStrategy": "IPIfNonMatch", "rules": [
            { "type": "field", "inboundTag": [ "direct-dns" ], "outboundTag": "direct" },
            { "type": "field", "network": "udp", "port": 443, "outboundTag": "block" },
            { "type": "field", "network": "tcp,udp", "outboundTag": "proxy" }
          ] }
        }
        """.trimIndent()
    )

    private fun plainConfig(): JsonObject = json(
        """
        {
          "inbounds": [ { "tag": "socks", "port": 10808, "protocol": "socks" } ],
          "outbounds": [
            { "tag": "proxy", "protocol": "vless", "settings": {} },
            { "tag": "direct", "protocol": "freedom", "settings": {} }
          ],
          "routing": { "domainStrategy": "AsIs", "rules": [] }
        }
        """.trimIndent()
    )

    private fun JsonObject.outbound(index: Int): JsonObject =
        get("outbounds").asJsonArray[index].asJsonObject

    private fun JsonObject.rules(): List<JsonObject> =
        get("routing").asJsonObject.get("rules").asJsonArray.map { it.asJsonObject }

    @Test
    fun aMasqueOutboundIsRecognised() {
        assertTrue(AetherMasqueJson.isMasqueConfig(masqueConfig()))
        assertFalse(AetherMasqueJson.isMasqueConfig(plainConfig()))
        assertFalse(AetherMasqueJson.isMasqueConfig(null))
    }

    @Test
    fun aPlainCustomConfigIsLeftExactlyAsItWas() {
        val root = plainConfig()
        val before = JsonUtil.toJson(root)

        assertNull(AetherMasqueJson.convert(root, 1819))
        assertEquals(before, JsonUtil.toJson(root))
    }

    @Test
    fun theMasqueOutboundBecomesLoopbackSocksUnderItsOwnTag() {
        val root = masqueConfig()

        val conversion = AetherMasqueJson.convert(root, 1819)

        assertNotNull(conversion)
        assertEquals(listOf("chain-proxy-1-zsx"), conversion!!.outboundTags)

        val replaced = root.outbound(1)
        assertEquals("chain-proxy-1-zsx", replaced.get("tag").asString)
        assertEquals("socks", replaced.get("protocol").asString)
        assertEquals("127.0.0.1", replaced.getAsJsonObject("settings").get("address").asString)
        assertEquals(1819, replaced.getAsJsonObject("settings").get("port").asInt)
        // The transport the core cannot read must be gone, not merely ignored.
        assertNull(replaced.get("streamSettings"))
        assertNull(replaced.get("mux"))
    }

    @Test
    fun theChainStillNamesTheSameOutbound() {
        val root = masqueConfig()

        AetherMasqueJson.convert(root, 1819)

        val dialerProxy = root.outbound(0)
            .getAsJsonObject("streamSettings")
            .getAsJsonObject("sockopt")
            .get("dialerProxy").asString
        assertEquals("chain-proxy-1-zsx", dialerProxy)
        root.outbounds()
            .first { it.get("tag").asString == dialerProxy }
            .let { assertEquals("socks", it.get("protocol").asString) }
    }

    @Test
    fun theEndpointAndAlpnBecomeTheCoreArguments() {
        val conversion = AetherMasqueJson.convert(masqueConfig(), 1819)

        val core = conversion!!.core
        assertEquals(listOf("--masque", "--h2", "--peer", "162.159.192.1:443"), core.arguments)
        assertEquals(1819, core.dialPort)
        assertNull(core.problem)
        assertEquals("172.16.0.2/32", core.pinnedKeys?.address)
        assertEquals("PRIV", core.pinnedKeys?.privateKey)
    }

    @Test
    fun http3IsTheDefaultWhenTheAlpnDoesNotAskForH2() {
        val root = json(
            """
            {
              "outbounds": [
                { "tag": "chain", "protocol": "masque",
                  "settings": { "address": "162.159.192.1", "port": 443 },
                  "streamSettings": { "masqueSettings": { "warp": {} },
                    "tlsSettings": { "alpn": [ "h3" ] } } }
              ]
            }
            """.trimIndent()
        )

        val core = AetherMasqueJson.coreOf(root, 1819)

        assertEquals(listOf("--masque", "--peer", "162.159.192.1:443"), core?.arguments)
        assertNull(core?.pinnedKeys)
    }

    @Test
    fun aBrokenEndpointIsReportedRatherThanStarted() {
        val root = json(
            """
            {
              "outbounds": [
                { "tag": "chain", "protocol": "masque",
                  "settings": { "address": "162.159.192.1", "port": 70000 },
                  "streamSettings": { "method": "masque" } }
              ]
            }
            """.trimIndent()
        )

        assertNotNull(AetherMasqueJson.coreOf(root, 1819)?.problem)
    }

    @Test
    fun aHostnamePeerIsDiscoveredRatherThanPinned() {
        val root = json(
            """
            {
              "outbounds": [
                { "tag": "chain", "protocol": "masque",
                  "settings": { "address": "engage.cloudflareclient.com", "port": 443 } }
              ]
            }
            """.trimIndent()
        )

        val core = AetherMasqueJson.coreOf(root, 1819)

        // --peer takes an address literal; a hostname is left to the core's own discovery.
        assertEquals(listOf("--masque"), core?.arguments)
        assertNull(core?.problem)
    }

    @Test
    fun theCorePeerIsExcusedFromTheConfigsOwnUdp443Block() {
        val root = masqueConfig()

        AetherMasqueJson.convert(root, 1819)

        val carve = root.rules().first()
        assertEquals("udp", carve.get("network").asString)
        assertEquals("direct", carve.get("outboundTag").asString)
        assertEquals("162.159.192.1", carve.getAsJsonArray("ip").first().asString)
        // Everything the config decided is still there, after the new first rule.
        assertEquals(4, root.rules().size)
        assertTrue(
            root.rules().any { it.get("outboundTag")?.asString == "block" && it.get("port")?.asInt == 443 }
        )
    }

    @Test
    fun aHostnamePeerIsExcusedByDomain() {
        val root = json(
            """
            {
              "outbounds": [
                { "tag": "chain", "protocol": "masque",
                  "settings": { "address": "engage.cloudflareclient.com", "port": 443 } },
                { "tag": "direct", "protocol": "freedom" },
                { "tag": "block", "protocol": "blackhole" }
              ],
              "routing": { "domainStrategy": "AsIs", "rules": [
                { "type": "field", "network": "udp", "port": "443", "outboundTag": "block" }
              ] }
            }
            """.trimIndent()
        )

        AetherMasqueJson.convert(root, 1819)

        val carve = root.rules().first()
        assertEquals("full:engage.cloudflareclient.com", carve.getAsJsonArray("domain").first().asString)
    }

    @Test
    fun theExceptionIsNotAddedWhenTheChainCannotUseIt() {
        val root = json(
            """
            {
              "outbounds": [
                { "tag": "chain", "protocol": "masque",
                  "settings": { "address": "162.159.192.1", "port": 443 } },
                { "tag": "block", "protocol": "blackhole" }
              ],
              "routing": { "domainStrategy": "AsIs", "rules": [
                { "type": "field", "network": "udp", "port": 443, "outboundTag": "block" }
              ] }
            }
            """.trimIndent()
        )

        // No freedom/direct outbound exists, so no rule may name one.
        AetherMasqueJson.convert(root, 1819)

        assertEquals(1, root.rules().size)
        assertEquals("block", root.rules().first().get("outboundTag").asString)
    }

    @Test
    fun rulesForInboundsTheFinishedConfigDoesNotHaveAreDropped() {
        val root = masqueConfig()
        AetherMasqueJson.convert(root, 1819)

        // The config's `direct-dns` inbound was never carried over; `socks` and `tun` exist.
        AetherMasqueJson.dropUnreachableInboundRules(root)

        assertTrue(root.rules().none { rule ->
            rule.get("inboundTag")?.asJsonArray?.any { it.asString == "direct-dns" } == true
        })
        assertEquals(3, root.rules().size)
    }

    @Test
    fun aRuleNamingALiveInboundIsKept() {
        val root = masqueConfig()
        AetherMasqueJson.convert(root, 1819)
        root.getAsJsonObject("routing").getAsJsonArray("rules").add(
            json("""{ "type": "field", "inboundTag": [ "socks" ], "outboundTag": "direct" }""")
        )

        AetherMasqueJson.dropUnreachableInboundRules(root)

        assertTrue(root.rules().any { rule ->
            rule.get("inboundTag")?.asJsonArray?.any { it.asString == "socks" } == true
        })
    }

    private fun JsonObject.outbounds(): List<JsonObject> =
        get("outbounds").asJsonArray.map { it.asJsonObject }
}

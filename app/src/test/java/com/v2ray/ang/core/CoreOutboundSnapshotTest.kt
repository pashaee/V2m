package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * JSON snapshots of the outbound generated for the six profile shapes this fork actually ships.
 *
 * The builder reads its settings through [CoreSettings], so the test runs on a plain JVM (no MMKV, no Android).
 * The golden files live in `src/test/resources/core-snapshots` and are created on the first run; every later run
 * compares against them, which is how behavioural changes to the emitted JSON are reviewed.
 */
class CoreOutboundSnapshotTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int {
            val parsed = (values[key] as? String)?.trim()?.toIntOrNull() ?: default
            return parsed.coerceIn(min, max)
        }
    }

    /** DECOY phase: the existing shapes are recorded with the decoy capability unproven (no dialMode). */
    private class FakeCapability(private val supported: Boolean) : Decoy222CapabilityProvider {
        override fun isSupported(): Boolean = supported
    }

    private val settings = mapOf(
        AppConfig.PREF_MUX_ENABLED to true,
        AppConfig.PREF_MUX_CONCURRENCY to "8",
        AppConfig.PREF_MUX_XUDP_CONCURRENCY to "8",
        AppConfig.PREF_MUX_XUDP_QUIC to "skip",
        AppConfig.PREF_FRAGMENT_ENABLED to false,
        AppConfig.PREF_IPV6_ENABLED to false,
        AppConfig.PREF_PREFER_IPV6 to false,
        AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
    )

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(settings)
        // DECOY phase: nothing is emitted until the bundled core proves it knows the dialect.
        Decoy222Capability.provider = FakeCapability(false)
        // DECOY-PTR: the pointer never answers on a plain JVM; the decoy goldens keep the default name.
        NetworkTuningStore.useDecoyPtrStorageForTest(InMemoryDecoyPtrStorage())
        DecoySniResolver.reset()
        DecoySniResolver.useTransportForTest(FixedDecoyTransport(listOf(DecoySniResolver.Reply.Failed)))
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
        Decoy222Capability.reset()
        DecoySniResolver.reset()
        NetworkTuningStore.useDecoyPtrStorageForTest(null)
    }

    private fun vlessRealityVision() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "vless-reality-vision",
        server = "203.0.113.10",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        flow = "xtls-rprx-vision",
        network = "tcp",
        security = "reality",
        sni = "masquerade.example.com",
        fingerPrint = "chrome",
        publicKey = "PUBKEY_PLACEHOLDER_43_CHARS_BASE64URL_XXXXXX",
        shortId = "0123456789abcdef",
        spiderX = "/",
        allowUdp443 = true,
    )

    private fun vlessRealityVisionNoUdp443() = vlessRealityVision().copy(
        remarks = "vless-reality-vision-no-udp443",
        allowUdp443 = false,
    )

    private fun vlessTlsWs() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "vless-tls-ws",
        server = "203.0.113.11",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "ws",
        security = "tls",
        host = "cdn.example.com",
        path = "/ws",
        sni = "cdn.example.com",
    )

    private fun vlessTlsXhttp() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "vless-tls-xhttp",
        server = "203.0.113.12",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "xhttp",
        security = "tls",
        host = "cdn.example.com",
        path = "/xhttp",
        xhttpMode = "auto",
        sni = "cdn.example.com",
    )

    private fun vmessWs() = ProfileItem(
        configType = EConfigType.VMESS,
        remarks = "vmess-ws",
        server = "203.0.113.13",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "auto",
        network = "ws",
        security = "tls",
        host = "cdn.example.com",
        path = "/vm",
        sni = "cdn.example.com",
    )

    private fun trojan() = ProfileItem(
        configType = EConfigType.TROJAN,
        remarks = "trojan-tls",
        server = "203.0.113.14",
        serverPort = "443",
        password = "trojan-password",
        network = "tcp",
        security = "tls",
        sni = "trojan.example.com",
    )

    private fun customProfile() = ProfileItem(
        configType = EConfigType.CUSTOM,
        remarks = "custom-json",
    )

    private fun snapshot(name: String, profile: ProfileItem) {
        val outbound = CoreOutboundBuilder.convert(profile)
        val json = outbound?.let { JsonUtil.toJsonPretty(it) }
        val golden = File(GOLDEN_DIR, "$name.json")
        if (!golden.exists()) {
            golden.parentFile?.mkdirs()
            golden.writeText(json ?: "null")
            println("[snapshot] recorded baseline for $name")
            return
        }
        assertEquals(
            "outbound JSON changed for $name (delete the golden file to re-record)",
            normalized(golden.readText()),
            normalized(json ?: "null")
        )
    }

    /**
     * Git may check a golden out with CRLF on Windows while Gson emits LF; the bytes are the same JSON, so
     * the comparison ignores the line-ending style instead of failing on the checkout's `core.autocrlf`.
     */
    private fun normalized(text: String): String = text.replace("\r\n", "\n").trim()

    @Test
    fun vlessRealityVisionSnapshot() = snapshot("vless-reality-vision", vlessRealityVision())

    @Test
    fun vlessRealityVisionNoUdp443Snapshot() =
        snapshot("vless-reality-vision-no-udp443", vlessRealityVisionNoUdp443())

    @Test
    fun vlessTlsWsSnapshot() = snapshot("vless-tls-ws", vlessTlsWs())

    @Test
    fun vlessTlsXhttpSnapshot() = snapshot("vless-tls-xhttp", vlessTlsXhttp())

    @Test
    fun vmessWsSnapshot() = snapshot("vmess-ws", vmessWs())

    @Test
    fun trojanSnapshot() = snapshot("trojan", trojan())

    /**
     * DECOY phase: the one intentional new golden — the same VLESS+TLS+ws profile with a core that proved it
     * understands the Decoy222 dialect. Every other golden stays untouched.
     */
    @Test
    fun vlessTlsDecoy222Snapshot() {
        Decoy222Capability.provider = FakeCapability(true)
        snapshot("vless-tls-decoy222", vlessTlsWs())
    }

    /**
     * DECOY-PTR: the second intentional golden — the same VLESS+TLS+ws profile with a supported core and a
     * pointer that answers with a CNAME target. Only the decoy name differs from the DECOY phase golden.
     */
    @Test
    fun vlessTlsDecoyPtrSnapshot() {
        Decoy222Capability.provider = FakeCapability(true)
        DecoySniResolver.useTransportForTest(
            FixedDecoyTransport(listOf(DecoySniResolver.Reply.Alias("decoy.example.com", 300)))
        )
        DecoySniResolver.clearMemoryForTest()
        snapshot("vless-tls-decoy-ptr", vlessTlsWs())
    }

    @Test
    fun customProfileIsNotConverted() {
        assertNull(CoreOutboundBuilder.convert(customProfile()))
    }

    @Test
    fun muxSettingsReachTheOutbound() {
        val outbound = CoreOutboundBuilder.convert(vlessTlsWs())
        assertTrue(outbound?.mux?.enabled == true)
        assertEquals(8, outbound?.mux?.concurrency)
        assertEquals(8, outbound?.mux?.xudpConcurrency)
    }

    private companion object {
        val GOLDEN_DIR = File("src/test/resources/core-snapshots")
    }
}

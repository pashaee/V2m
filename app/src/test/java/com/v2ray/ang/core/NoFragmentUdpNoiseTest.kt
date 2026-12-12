package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * PERF hard ban: fragment and UDP-noise masks are never emitted — not even when an upgraded install still has the
 * settings enabled, and not even when a profile carries them in its `finalMask` JSON.
 */
class NoFragmentUdpNoiseTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    /** Worst case on purpose: every banned switch is turned on. */
    private val bannedSettings = mapOf(
        AppConfig.PREF_FRAGMENT_ENABLED to true,
        AppConfig.PREF_FRAGMENT_UDP_NOISE to true,
        AppConfig.PREF_FRAGMENT_PACKETS to "tlshello",
        AppConfig.PREF_FRAGMENT_LENGTH to "50-100",
        AppConfig.PREF_FRAGMENT_INTERVAL to "10-20",
        AppConfig.PREF_FRAGMENT_MAXSPLIT to "10",
        AppConfig.PREF_TCP_FAST_OPEN to true,
        AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
    )

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(bannedSettings)
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
    }

    private fun vlessTls(sni: String = "cf.example.com") = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "guard",
        server = "cf.example.com",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "tcp",
        security = "tls",
        sni = sni,
    )

    @Test
    fun noFragmentIsEmittedEvenWhenTheSettingIsOn() {
        val outbound = CoreOutboundBuilder.convert(vlessTls())
        assertNotNull(outbound)
        assertNull("fragment must never be emitted", outbound!!.streamSettings?.finalmask)
        assertFalse(
            JsonUtil.toJson(outbound).contains("\"fragment\"")
        )
        assertFalse(
            JsonUtil.toJson(outbound).contains("\"noise\"")
        )
    }

    @Test
    fun tcpFastOpenIsAlwaysOff() {
        val outbound = CoreOutboundBuilder.convert(vlessTls())!!
        assertTrue(outbound.streamSettings?.sockopt?.tcpFastOpen != true)
        assertFalse(JsonUtil.toJson(outbound).contains("\"tcpFastOpen\":true"))
    }

    @Test
    fun aProfileFinalMaskWithBannedTypesIsStripped() {
        val profile = vlessTls().apply {
            finalMask = """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello"}}],"udp":[{"type":"noise"}]}"""
        }
        val outbound = CoreOutboundBuilder.convert(profile)!!
        val json = JsonUtil.toJson(outbound)
        assertFalse(json.contains("\"fragment\""))
        assertFalse(json.contains("\"noise\""))
        // Nothing valid survived, so the whole mask is dropped instead of emitting an empty object.
        assertNull(outbound.streamSettings?.finalmask)
    }

    @Test
    fun protocolMasksThatAreRequiredByATransportSurvive() {
        val kept: String? = FinalMaskSanitizer.sanitizeJson("""{"udp":[{"type":"mkcp-legacy"},{"type":"noise"}]}""")
        assertNotNull(kept)
        assertTrue(kept!!.contains("mkcp-legacy"))
        assertFalse(kept.contains("\"noise\""))
    }

    @Test
    fun sanitizerCountsWhatItRemoved() {
        val json = com.google.gson.JsonParser.parseString(
            """{"tcp":[{"type":"fragment"},{"type":"mkcp-legacy"}],"udp":[{"type":"noise"},{"type":"salamander"}]}"""
        ).asJsonObject
        assertTrue(FinalMaskSanitizer.countForbidden(json) == 2)
        assertTrue(FinalMaskSanitizer.isForbidden("Fragment"))
        assertTrue(FinalMaskSanitizer.isForbidden(" noise "))
        assertFalse(FinalMaskSanitizer.isForbidden("salamander"))
        assertFalse(FinalMaskSanitizer.isForbidden(null))
    }

    @Test
    fun invalidJsonIsRejectedInsteadOfThrowing() {
        assertNull(FinalMaskSanitizer.sanitizeJson("not-json"))
        assertNull(FinalMaskSanitizer.sanitizeJson(""))
        assertNull(FinalMaskSanitizer.sanitizeJson(null))
        // A valid object with nothing banned is preserved verbatim.
        val untouched: String? = FinalMaskSanitizer.sanitizeJson("""{"tcp":[{"type":"mkcp-legacy"}]}""")
        assertNotNull(untouched)
        assertTrue(untouched!!.contains("mkcp-legacy"))
    }
}

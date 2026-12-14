package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * DECOY phase: the decoy name validator is the only thing standing between a bad name and an unloadable
 * config (the core rejects an invalid `Decoy222.*` at load time), so its decision table is pinned here.
 */
class Decoy222SniOrNullTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int = default
    }

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(mapOf(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1"))
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
    }

    @Test
    fun aPlainNameIsAccepted() {
        assertEquals("chatgpt.com", CoreOutboundBuilder.decoy222SniOrNull("chatgpt.com"))
    }

    @Test
    fun surroundingSpaceAndATrailingDotAreDropped() {
        assertEquals("chatgpt.com", CoreOutboundBuilder.decoy222SniOrNull("  chatgpt.com.  "))
    }

    @Test
    fun blankFallsBackToTheDefault() {
        assertEquals(AppConfig.DEFAULT_DECOY222_SNI, CoreOutboundBuilder.decoy222SniOrNull(null))
        assertEquals(AppConfig.DEFAULT_DECOY222_SNI, CoreOutboundBuilder.decoy222SniOrNull(""))
        assertEquals(AppConfig.DEFAULT_DECOY222_SNI, CoreOutboundBuilder.decoy222SniOrNull("   "))
    }

    @Test
    fun ipLiteralsAreRejected() {
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("1.1.1.1"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("203.0.113.7"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("::1"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("2606:4700::1111"))
    }

    @Test
    fun anEmptyLabelIsRejected() {
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("a..b"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull(".a.b"))
        // A single trailing dot is the root label and is simply dropped, exactly like the core does.
        assertEquals("a.b", CoreOutboundBuilder.decoy222SniOrNull("a.b."))
    }

    @Test
    fun aLabelLongerThan63IsRejected() {
        val label63 = "a".repeat(63)
        val label64 = "a".repeat(64)
        assertNotNull(CoreOutboundBuilder.decoy222SniOrNull("$label63.com"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("$label64.com"))
    }

    @Test
    fun aNameLongerThan253IsRejected() {
        val label = "a".repeat(63)
        val tooLong = (1..4).joinToString(".") { label } // 4 * 63 + 3 = 255
        assertNull(CoreOutboundBuilder.decoy222SniOrNull(tooLong))
    }

    @Test
    fun nonAsciiAndIllegalCharactersAreRejected() {
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("مثال.ir"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("chat gpt.com"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("chat_gpt.com"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("-chatgpt.com"))
        assertNull(CoreOutboundBuilder.decoy222SniOrNull("chatgpt-.com"))
    }

    @Test
    fun theDecoyHelperFallsBackToTheDefaultForAnInvalidName() {
        assertEquals(AppConfig.DEFAULT_DECOY222_SNI, CoreOutboundBuilder.decoy222DecoyOrNull("1.1.1.1"))
        assertEquals(AppConfig.DEFAULT_DECOY222_SNI, CoreOutboundBuilder.decoy222DecoyOrNull("a..b"))
        assertEquals("example.com", CoreOutboundBuilder.decoy222DecoyOrNull("example.com"))
        assertEquals(AppConfig.DEFAULT_DECOY222_SNI, CoreOutboundBuilder.decoy222DecoyOrNull())
        assertEquals("chatgpt.com", AppConfig.DEFAULT_DECOY222_SNI)
    }
}

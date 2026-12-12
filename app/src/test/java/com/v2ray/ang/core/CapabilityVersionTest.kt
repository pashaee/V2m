package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-17: a capability verdict belongs to the core build that produced it.
 *
 * The bundled core is a custom `.so`; when it is replaced, a verdict learned against the previous build must be
 * treated as unknown and re-probed, otherwise an optimistic "supported" silently survives an incompatible upgrade.
 */
class CapabilityVersionTest {

    @Test
    fun keysCarryTheCoreVersion() {
        val key = CapabilityKeyCodec.key("26.3.27", CapabilityKeyCodec.CAP_VLESS_UDP443)
        assertEquals("core-cap@26.3.27@vless-udp443", key)
        assertEquals("26.3.27" to "vless-udp443", CapabilityKeyCodec.parse(key))
    }

    @Test
    fun verdictsOfAnotherCoreVersionAreNotCurrent() {
        val key = CapabilityKeyCodec.key("25.1.1", CapabilityKeyCodec.CAP_DNS_QUERY_STRATEGY)
        assertFalse(CapabilityKeyCodec.isCurrent(key, "26.3.27"))
        assertTrue(CapabilityKeyCodec.isCurrent(key, "25.1.1"))
    }

    @Test
    fun aCoreSwapInvalidatesEveryVerdict() {
        val oldVerdicts = CapabilityKeyCodec.ALL.associateWith { CapabilityKeyCodec.key("1.0.0", it) }
        oldVerdicts.values.forEach { key ->
            assertFalse(
                "verdict $key must not be trusted after a core swap",
                CapabilityKeyCodec.isCurrent(key, "2.0.0")
            )
        }
    }

    @Test
    fun legacyUnversionedKeysAreIgnored() {
        // The pre-ME-17 scheme: `core-cap-<name>`. It must parse as unknown, never as a current verdict.
        assertNull(CapabilityKeyCodec.parse("core-cap-vless-udp443"))
        assertNull(CapabilityKeyCodec.parse("core-cap-dns-query-strategy"))
        assertNull(CapabilityKeyCodec.parse("v2m_start_time"))
        assertNull(CapabilityKeyCodec.parse(""))
    }

    @Test
    fun unknownVersionsStillProduceAWellFormedKey() {
        listOf(null, "", "   ", "Unknown", "unknown").forEach { version ->
            val key = CapabilityKeyCodec.key(version, CapabilityKeyCodec.CAP_MUX_XUDP)
            assertEquals(CapabilityKeyCodec.UNKNOWN_VERSION to CapabilityKeyCodec.CAP_MUX_XUDP, CapabilityKeyCodec.parse(key))
        }
        assertEquals("unknown", CapabilityKeyCodec.sanitizeVersion(null))
    }

    @Test
    fun separatorsInAVersionCannotBreakParsing() {
        val key = CapabilityKeyCodec.key("26.3@27 beta", CapabilityKeyCodec.CAP_CONGESTION_BBR)
        val parsed = CapabilityKeyCodec.parse(key)
        assertEquals(CapabilityKeyCodec.CAP_CONGESTION_BBR, parsed?.second)
        assertTrue(parsed!!.first.isNotEmpty())
        assertFalse(parsed.first.contains("@"))
    }

    @Test
    fun everyCapabilityNameIsUniqueAndNonEmpty() {
        assertEquals(CapabilityKeyCodec.ALL.size, CapabilityKeyCodec.ALL.toSet().size)
        CapabilityKeyCodec.ALL.forEach { name ->
            assertTrue(name.isNotBlank())
            assertFalse(name.contains("@"))
        }
    }
}

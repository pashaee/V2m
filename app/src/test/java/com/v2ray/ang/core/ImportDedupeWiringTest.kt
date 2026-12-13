package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-02 wiring: [AngConfigManager] now builds its storage keys through [ImportDedupePlanner], so a re-import
 * updates the existing profile (keeping its GUID) instead of creating a duplicate row.
 */
class ImportDedupeWiringTest {

    private fun fp(
        server: String = "edge.example.com",
        port: String = "443",
        type: String = "VLESS",
        network: String = "ws",
        security: String = "tls",
        sni: String = "edge.example.com",
        path: String = "/ws",
        credential: String = "uuid-1",
    ) = ImportDedupe.fingerprint(type, server, port, network, security, sni, path, credential)

    @Test
    fun importingTheSameLinkTwiceCollapsesToOneRow() {
        val keys = ImportDedupePlanner.plan(listOf(fp(), fp()), existing = emptyList())
        assertEquals(2, keys.size)
        assertEquals(1, keys.distinct().size)
        assertTrue(keys[0].startsWith("v2m-"))
    }

    @Test
    fun aLegacyRandomGuidIsPreservedSoItsAffiliationIsNotOrphaned() {
        val existing = listOf(ImportDedupe.Existing("legacy-random-guid", fp()))
        val keys = ImportDedupePlanner.plan(listOf(fp(server = "EDGE.example.com")), existing)
        assertEquals("legacy-random-guid", keys.single())
    }

    @Test
    fun aNewServerGetsTheDeterministicStableId() {
        val first = ImportDedupePlanner.plan(listOf(fp()), existing = emptyList()).single()
        val second = ImportDedupePlanner.plan(listOf(fp()), existing = emptyList()).single()
        assertEquals("re-import must land on the same id", first, second)
        assertTrue(first.startsWith("v2m-"))
        assertEquals(28, first.length)
    }

    @Test
    fun aSubscriptionRefreshKeepsMatchingGuidsAndReplacesTheRest() {
        val keep = fp(server = "keep.example.com")
        val gone = fp(server = "gone.example.com")
        val fresh = fp(server = "fresh.example.com")
        val existing = listOf(
            ImportDedupe.Existing("g-keep", keep),
            ImportDedupe.Existing("g-gone", gone),
        )
        val keys = ImportDedupePlanner.plan(listOf(keep, fresh), existing)
        assertEquals("g-keep", keys[0])
        assertNotEquals("g-gone", keys[1])
        assertTrue(keys[1].startsWith("v2m-"))
    }

    @Test
    fun identicalLinesInsideOnePayloadDoNotDuplicate() {
        val differentRemarksSameServer = listOf(fp(server = "a.example.com"), fp(server = "a.example.com"))
        val keys = ImportDedupePlanner.plan(differentRemarksSameServer, existing = emptyList())
        assertEquals(1, keys.distinct().size)
    }

    @Test
    fun distinctIdentitiesStayDistinct() {
        val keys = ImportDedupePlanner.plan(
            listOf(fp(server = "a.example.com"), fp(server = "b.example.com"), fp(credential = "uuid-2")),
            existing = emptyList(),
        )
        assertEquals(3, keys.distinct().size)
    }

    @Test
    fun anUnfingerprintableProfileKeepsTheLegacyRandomId() {
        var counter = 0
        val keys = ImportDedupePlanner.plan(
            incoming = listOf(null, null),
            existing = emptyList(),
            newId = { "random-${counter++}" },
        )
        assertEquals(listOf("random-0", "random-1"), keys)
    }
}

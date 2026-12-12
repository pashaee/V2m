package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-02: a re-import updates the existing profile and keeps its GUID, so the transport history is not split between
 * two copies of the same server.
 */
class ImportDedupeTest {

    private fun fp(
        server: String = "Example.COM.",
        port: String = "443",
        type: String = "VLESS",
        network: String = "ws",
        security: String = "tls",
        sni: String = "example.com",
        path: String = "/ws/",
        credential: String = "uuid-1",
    ) = ImportDedupe.fingerprint(type, server, port, network, security, sni, path, credential)

    @Test
    fun presentationDifferencesDoNotCreateADuplicate() {
        val a = fp(server = "example.com", path = "/ws")
        val b = fp(server = "  EXAMPLE.COM.  ", path = "/ws/")
        assertEquals(a, b)
    }

    @Test
    fun identityDifferencesDoCreateOne() {
        assertNotEquals(fp(), fp(port = "8443"))
        assertNotEquals(fp(), fp(server = "other.example.com"))
        assertNotEquals(fp(), fp(credential = "uuid-2"))
        assertNotEquals(fp(), fp(security = "reality"))
        assertNotEquals(fp(), fp(network = "grpc"))
    }

    @Test
    fun aMatchingImportUpdatesTheExistingGuid() {
        val existing = listOf(ImportDedupe.Existing("legacy-random-guid", fp()))
        val result = ImportDedupe.decide(fp(server = "example.com", path = "/ws"), existing)
        assertEquals(ImportDedupe.Decision.UPDATE, result.decision)
        assertEquals("legacy-random-guid", result.existingGuid)
    }

    @Test
    fun aNewServerIsInserted() {
        val existing = listOf(ImportDedupe.Existing("g1", fp()))
        val result = ImportDedupe.decide(fp(server = "new.example.com"), existing)
        assertEquals(ImportDedupe.Decision.INSERT, result.decision)
        assertNull(result.existingGuid)
    }

    @Test
    fun theStableGuidIsDeterministicAndCredentialSafe() {
        val a = ImportDedupe.stableGuid(fp())
        val b = ImportDedupe.stableGuid(fp(server = "EXAMPLE.com", path = "/ws"))
        assertEquals("re-import must land on the same id", a, b)
        assertTrue(a.startsWith("v2m-"))
        assertEquals(28, a.length)
        // The raw credential never appears in the id or the fingerprint.
        assertTrue(!a.contains("uuid-1"))
        assertTrue(!fp().credential.contains("uuid-1"))
        assertNotEquals(a, ImportDedupe.stableGuid(fp(credential = "uuid-2")))
    }

    @Test
    fun theDefaultTransportAndSecurityAreNormalised() {
        val tcp = ImportDedupe.fingerprint("vless", "h", "443", null, null, null, null, "c")
        assertEquals("tcp", tcp.network)
        assertEquals("none", tcp.security)
        assertEquals("", tcp.path)
        assertEquals("", tcp.sniHost)
    }
}

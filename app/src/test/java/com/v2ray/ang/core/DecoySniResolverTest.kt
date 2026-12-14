package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * DECOY-PTR: the resolver's decision table.
 *
 * The pointer domain is fixed; a resolver only contributes a **CNAME target**. Everything else (a timeout, an
 * A-only answer from a proxied/flattened pointer, an IP or a bogon name) moves on to the next resolver and
 * finally ends as `null`, which the builder turns into [AppConfig.DEFAULT_DECOY222_SNI].
 */
class DecoySniResolverTest {

    private lateinit var storage: InMemoryDecoyPtrStorage
    private lateinit var dns: FixedDecoyTransport

    @Before
    fun setUp() {
        storage = InMemoryDecoyPtrStorage()
        NetworkTuningStore.useDecoyPtrStorageForTest(storage)
        DecoySniResolver.reset()
    }

    @After
    fun tearDown() {
        DecoySniResolver.reset()
        NetworkTuningStore.useDecoyPtrStorageForTest(null)
    }

    private fun install(vararg replies: DecoySniResolver.Reply): FixedDecoyTransport {
        dns = FixedDecoyTransport(replies.toList())
        DecoySniResolver.useTransportForTest(dns)
        return dns
    }

    @Test
    fun aCnameTargetIsAcceptedAndNormalized() {
        install(DecoySniResolver.Reply.Alias("Decoy.Example.COM.", 60))
        assertEquals("decoy.example.com", DecoySniResolver.resolve("n_ptr_accept", 1_000L))
        assertEquals(AppConfig.DECOY_RESOLVERS.first(), dns.servers.first())
    }

    @Test
    fun anAddressOnlyAnswerIsNotADecoyAndTheChainMovesOn() {
        install(DecoySniResolver.Reply.AddressOnly)
        assertNull(DecoySniResolver.resolve("n_ptr_address_only", 1_000L))
        assertEquals(
            "every resolver gets its own turn",
            AppConfig.DECOY_RESOLVERS.size,
            dns.servers.size,
        )
    }

    @Test
    fun aTimeoutMovesToTheNextResolver() {
        install(
            DecoySniResolver.Reply.Failed,
            DecoySniResolver.Reply.Alias("decoy.example.com", 60),
        )
        assertEquals("decoy.example.com", DecoySniResolver.resolve("n_ptr_timeout", 1_000L))
        assertEquals(
            listOf(AppConfig.DECOY_RESOLVERS[0], AppConfig.DECOY_RESOLVERS[1]),
            dns.servers.take(2),
        )
    }

    @Test
    fun everyResolverFailingFallsBackToTheDefault() {
        install(DecoySniResolver.Reply.Failed)
        assertNull(DecoySniResolver.resolve("n_ptr_fail", 1_000L))
        assertEquals(AppConfig.DECOY_RESOLVERS.size, dns.servers.size)
        assertEquals(
            AppConfig.DEFAULT_DECOY222_SNI,
            CoreOutboundBuilder.decoy222DecoyOrNull(null),
        )
        assertTrue(dns.timeoutsMs.all { it <= AppConfig.DECOY_RESOLVE_TIMEOUT_MS })
    }

    @Test
    fun invalidTargetsAreRejected() {
        val label64 = "a".repeat(64)
        val longName = (1..4).joinToString(".") { "a".repeat(63) }
        val invalid = listOf(
            "1.1.1.1",
            "::1",
            "a..b",
            ".a.b",
            "-a.com",
            "a-.com",
            "$label64.com",
            longName,
            "مثال.ir",
            "chat gpt.com",
            "chat_gpt.com",
            "localhost",
            "router.local",
        )
        invalid.forEachIndexed { index, target ->
            install(DecoySniResolver.Reply.Alias(target, 60))
            assertNull("target '$target' must be rejected", DecoySniResolver.resolve("n_ptr_bad_$index", 1_000L))
        }
    }

    @Test
    fun aValidPublicNameIsAccepted() {
        assertTrue(DecoySniResolver.isValidTarget("chatgpt.com"))
        assertTrue(DecoySniResolver.isValidTarget("cdn.decoy.example.co.uk"))
        assertEquals("chatgpt.com", DecoySniResolver.normalizeTarget(" CHATGPT.com. "))
        assertNull(DecoySniResolver.normalizeTarget("localhost"))
    }

    @Test
    fun theCacheTtlIsMinRecordAndCap() {
        assertEquals(60_000L, DecoySniResolver.cacheTtlMs(60))
        assertEquals(AppConfig.DECOY_PTR_TTL_CAP_MS, DecoySniResolver.cacheTtlMs(3_600))
        assertEquals(0L, DecoySniResolver.cacheTtlMs(0))
        assertEquals(0L, DecoySniResolver.cacheTtlMs(-5))
    }

    @Test
    fun theWireParserReadsACompressedCname() {
        val id = 0x2A2A
        val bytes = response(
            id = id,
            questionName = AppConfig.DECOY_POINTER_DOMAIN,
            answerType = DecoyDnsWire.TYPE_CNAME,
            rdata = nameBytes("chatgpt.com"),
            ttl = 300,
        )
        val reply = DecoyDnsWire.parseReply(bytes, id)
        assertTrue(reply is DecoySniResolver.Reply.Alias)
        assertEquals("chatgpt.com", (reply as DecoySniResolver.Reply.Alias).target)
        assertEquals(300L, reply.ttlSeconds)
    }

    @Test
    fun anAddressAnswerIsAddressOnly() {
        val id = 7
        val bytes = response(
            id = id,
            questionName = AppConfig.DECOY_POINTER_DOMAIN,
            answerType = DecoyDnsWire.TYPE_A,
            rdata = byteArrayOf(104, 16, 0, 1),
        )
        assertEquals(DecoySniResolver.Reply.AddressOnly, DecoyDnsWire.parseReply(bytes, id))
    }

    @Test
    fun foreignTruncatedAndMalformedRepliesAreRejected() {
        val id = 9
        val valid = response(
            id = id,
            questionName = AppConfig.DECOY_POINTER_DOMAIN,
            answerType = DecoyDnsWire.TYPE_CNAME,
            rdata = nameBytes("chatgpt.com"),
        )
        assertEquals(DecoySniResolver.Reply.Failed, DecoyDnsWire.parseReply(valid, id + 1))
        assertEquals(DecoySniResolver.Reply.Failed, DecoyDnsWire.parseReply(valid.copyOf(8), id))
        assertEquals(DecoySniResolver.Reply.Failed, DecoyDnsWire.parseReply(null, id))
        val truncated = valid.copyOf(valid.size - 3)
        assertEquals(DecoySniResolver.Reply.Failed, DecoyDnsWire.parseReply(truncated, id))
    }

    @Test
    fun theQueryAsksForThePointerWithTheCnameType() {
        val query = DecoyDnsWire.encodeQuery(0x1234, AppConfig.DECOY_POINTER_DOMAIN, DecoyDnsWire.TYPE_CNAME)
        assertEquals(0x12, query[0].toInt() and 0xFF)
        assertEquals(0x34, query[1].toInt() and 0xFF)
        assertEquals(1, u16(query, 4))

        var offset = 12
        val labels = mutableListOf<String>()
        while (query[offset].toInt() != 0) {
            val length = query[offset].toInt() and 0xFF
            labels += String(query, offset + 1, length, Charsets.US_ASCII)
            offset += 1 + length
        }
        offset += 1
        assertEquals(listOf("sni", "v2masters", "ru"), labels)
        assertEquals(DecoyDnsWire.TYPE_CNAME, u16(query, offset))
        assertEquals(1, u16(query, offset + 2))
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────────────────────

    private fun nameBytes(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        name.split('.').forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        return out.toByteArray()
    }

    private fun response(
        id: Int,
        questionName: String,
        answerType: Int,
        rdata: ByteArray,
        ttl: Int = 300,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeU16(value: Int) {
            out.write((value ushr 8) and 0xFF)
            out.write(value and 0xFF)
        }

        writeU16(id)
        writeU16(0x8180) // response, RD+RA, NOERROR
        writeU16(1)      // QDCOUNT
        writeU16(1)      // ANCOUNT
        writeU16(0)
        writeU16(0)
        out.write(nameBytes(questionName))
        writeU16(DecoyDnsWire.TYPE_CNAME)
        writeU16(1)
        out.write(byteArrayOf(0xC0.toByte(), 0x0C.toByte())) // owner name -> question name at offset 12
        writeU16(answerType)
        writeU16(1)
        out.write((ttl ushr 24) and 0xFF)
        out.write((ttl ushr 16) and 0xFF)
        out.write((ttl ushr 8) and 0xFF)
        out.write(ttl and 0xFF)
        writeU16(rdata.size)
        out.write(rdata)
        return out.toByteArray()
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
}

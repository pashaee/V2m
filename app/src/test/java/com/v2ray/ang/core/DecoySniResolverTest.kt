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
            "the chain stops once a confirmation is impossible",
            AppConfig.DECOY_RESOLVERS.distinct().size - 1,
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
        assertEquals(AppConfig.DECOY_RESOLVERS.distinct().size - 1, dns.servers.size)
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
        assertEquals(decodeDecoyPointer().split('.'), labels)
        assertEquals(DecoyDnsWire.TYPE_CNAME, u16(query, offset))
        assertEquals(1, u16(query, offset + 2))
    }

    // ── SNI-001: the reply must answer this question and carry records it owns ───────────────────────────────

    @Test
    fun aReplyForAnotherQuestionIsRejected() {
        val id = 0x3001
        val bytes = reply(
            id = id,
            questionName = alias("other"),
            answers = listOf(
                Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, nameBytes(alias("alt")))
            ),
        )
        assertEquals(DecoySniResolver.Reply.Failed, DecoyDnsWire.parseReply(bytes, id))
    }

    @Test
    fun aReplyMustCarryExactlyOneQuestionOfTheAskedTypeAndClass() {
        val id = 0x3002
        val target = nameBytes(alias("alt"))
        fun answer(ownerClass: Int = 1) = listOf(
            Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, target, ownerClass = ownerClass)
        )

        assertTrue(DecoyDnsWire.parseReply(reply(id = id, answers = answer()), id) is DecoySniResolver.Reply.Alias)
        assertEquals(
            "two questions",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(reply(id = id, questionCount = 2, answers = answer()), id),
        )
        assertEquals(
            "question class CH",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(reply(id = id, questionClass = 3, answers = answer()), id),
        )
        assertEquals(
            "question type A",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(reply(id = id, questionType = DecoyDnsWire.TYPE_A, answers = answer()), id),
        )
        assertEquals(
            "record class CH",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(reply(id = id, answers = answer(ownerClass = 3)), id),
        )
    }

    @Test
    fun theFlagMaskCoversResponseOpcodeTruncationZAndRcode() {
        val id = 0x3003
        val target = nameBytes(alias("alt"))
        fun status(flags: Int) = DecoyDnsWire.parseReply(
            reply(
                id = id,
                flags = flags,
                answers = listOf(Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, target)),
            ),
            id,
        )

        assertTrue("the authoritative bit is ignored", status(0x8580) is DecoySniResolver.Reply.Alias)
        assertTrue("the authenticated-data bit is ignored", status(0x81A0) is DecoySniResolver.Reply.Alias)
        assertEquals("QR=0 is not a response", DecoySniResolver.Reply.Failed, status(0x0180))
        assertEquals("opcode=1", DecoySniResolver.Reply.Failed, status(0x8980))
        assertEquals("TC=1", DecoySniResolver.Reply.Failed, status(0x8380))
        assertEquals("Z=1", DecoySniResolver.Reply.Failed, status(0x81C0))
        assertEquals("RCODE=SERVFAIL", DecoySniResolver.Reply.Failed, status(0x8182))
    }

    @Test
    fun aDirectAliasInAnAddressReplyIsAccepted() {
        val id = 0x3004
        val target = alias("alt")
        val bytes = reply(
            id = id,
            questionType = DecoyDnsWire.TYPE_A,
            answers = listOf(Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, nameBytes(target))),
        )
        val parsed = DecoyDnsWire.parseReply(bytes, id, AppConfig.DECOY_POINTER_DOMAIN, DecoyDnsWire.TYPE_A)
        assertEquals(target, (parsed as DecoySniResolver.Reply.Alias).target)
        assertEquals(300L, parsed.ttlSeconds)
    }

    @Test
    fun aRecordOwnedByAnotherNameIsIgnored() {
        val id = 0x3005
        val target = alias("alt")
        val unrelated = reply(
            id = id,
            answers = listOf(
                Answer(nameBytes(alias("other")), DecoyDnsWire.TYPE_CNAME, nameBytes(target))
            ),
        )
        assertEquals(DecoySniResolver.Reply.Failed, DecoyDnsWire.parseReply(unrelated, id))

        val mixed = reply(
            id = id,
            answers = listOf(
                Answer(nameBytes(alias("other")), DecoyDnsWire.TYPE_CNAME, nameBytes(target)),
                Answer(pointerToQuestion(), DecoyDnsWire.TYPE_A, byteArrayOf(104, 16, 0, 1)),
            ),
        )
        assertEquals(DecoySniResolver.Reply.AddressOnly, DecoyDnsWire.parseReply(mixed, id))
    }

    @Test
    fun anAliasThatPointsAtTheQuestionItselfIsRejected() {
        val id = 0x3006
        // A name that passes normalizeTarget, so the self-reference check is the one that rejects it.
        val name = alias("self")
        val bytes = reply(
            id = id,
            questionName = name,
            answers = listOf(Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, nameBytes(name))),
        )
        assertEquals(
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(bytes, id, name, DecoyDnsWire.TYPE_CNAME),
        )
    }

    @Test
    fun contradictoryOrMixedRecordsAreRejected() {
        val id = 0x3007
        val first = nameBytes(alias("first"))
        val second = nameBytes(alias("second"))
        fun answers(vararg answer: Answer) = reply(id = id, answers = answer.toList())

        assertEquals(
            "two different aliases for the same owner",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                answers(
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, first),
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, second),
                ),
                id,
            ),
        )
        assertEquals(
            "an alias followed by an address for the same owner",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                answers(
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, first),
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_A, byteArrayOf(104, 16, 0, 1)),
                ),
                id,
            ),
        )
        assertEquals(
            "an address before the alias",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                answers(
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_A, byteArrayOf(104, 16, 0, 1)),
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, first),
                ),
                id,
            ),
        )
        assertEquals(
            "the same alias twice",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                answers(
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, first),
                    Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, first),
                ),
                id,
            ),
        )
    }

    @Test
    fun aCnameWhoseRdataIsNotExactlyOneNameIsRejected() {
        val id = 0x3008
        val target = nameBytes(alias("alt"))
        assertEquals(
            "trailing bytes inside RDLENGTH",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                reply(
                    id = id,
                    answers = listOf(
                        Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, target + byteArrayOf(0, 0))
                    ),
                ),
                id,
            ),
        )
        assertEquals(
            "RDLENGTH shorter than the encoded name",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                reply(
                    id = id,
                    answers = listOf(
                        Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, target.copyOf(target.size - 2))
                    ),
                ),
                id,
            ),
        )
    }

    @Test
    fun aDotInsideALabelIsRejected() {
        val id = 0x3009
        val dotted = rawNameBytes(listOf("alt", "chat.gpt", "com"))
        assertEquals(
            "a dot inside the alias label",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                reply(
                    id = id,
                    answers = listOf(Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, dotted)),
                ),
                id,
            ),
        )
        assertEquals(
            "a dot inside the owner label",
            DecoySniResolver.Reply.Failed,
            DecoyDnsWire.parseReply(
                reply(
                    id = id,
                    answers = listOf(Answer(dotted, DecoyDnsWire.TYPE_CNAME, nameBytes(alias("alt")))),
                ),
                id,
            ),
        )
    }

    @Test
    fun onlyTheFirstHopOfAMultiHopChainIsTheAlias() {
        val id = 0x300A
        val middle = alias("middle")
        val last = alias("last")
        val bytes = reply(
            id = id,
            answers = listOf(
                Answer(pointerToQuestion(), DecoyDnsWire.TYPE_CNAME, nameBytes(middle)),
                Answer(nameBytes(middle), DecoyDnsWire.TYPE_CNAME, nameBytes(last)),
            ),
        )
        val parsed = DecoyDnsWire.parseReply(bytes, id)
        assertEquals(middle, (parsed as DecoySniResolver.Reply.Alias).target)
    }

    @Test
    fun aForwardCompressionPointerIsRejected() {
        val id = 0x300B
        val target = nameBytes(alias("fwd"))
        val question = nameBytes(AppConfig.DECOY_POINTER_DOMAIN)
        val ownerOffset = 12 + question.size + 4
        // Point the owner at the alias written inside the record's own RDATA, i.e. forward.
        val rdataOffset = ownerOffset + 2 + 10
        val out = ByteArrayOutputStream()
        fun writeU16(value: Int) {
            out.write((value ushr 8) and 0xFF)
            out.write(value and 0xFF)
        }
        writeU16(id)
        writeU16(0x8180)
        writeU16(1)
        writeU16(1)
        writeU16(0)
        writeU16(0)
        out.write(question)
        writeU16(DecoyDnsWire.TYPE_CNAME)
        writeU16(1)
        out.write(0xC0 or (rdataOffset ushr 8))
        out.write(rdataOffset and 0xFF)
        writeU16(DecoyDnsWire.TYPE_CNAME)
        writeU16(1)
        out.write(byteArrayOf(0, 0, 0, 60))
        writeU16(target.size)
        out.write(target)
        assertEquals(DecoySniResolver.Reply.Failed, DecoyDnsWire.parseReply(out.toByteArray(), id))
    }

    // ── SNI-002: a name needs two different operators to agree ───────────────────────────────────────────────

    @Test
    fun aSingleAnswerWithoutAConfirmingOperatorIsRejected() {
        installRaw(
            DecoySniResolver.Reply.Alias(alias("lone"), 60),
            DecoySniResolver.Reply.Failed,
            DecoySniResolver.Reply.Failed,
        )
        assertNull(DecoySniResolver.resolve("n_ptr_single_vote", 1_000L))
        assertTrue("a single vote must never reach the cache", storage.values.isEmpty())
    }

    @Test
    fun aDisagreementThatIsLaterConfirmedUsesTheLowerTtl() {
        installRaw(
            DecoySniResolver.Reply.Alias(alias("first"), 300),
            DecoySniResolver.Reply.Alias(alias("second"), 300),
            DecoySniResolver.Reply.Alias(alias("first"), 120),
        )
        assertEquals(alias("first"), DecoySniResolver.resolve("n_ptr_confirm", 1_000L))
        assertEquals(
            "the lowest TTL of the agreeing answers wins",
            1_000L + 120_000L,
            NetworkTuningStore.loadDecoyPtr("n_ptr_confirm", AppConfig.DECOY_POINTER_DOMAIN, 1_000L)?.expiresAt,
        )
    }

    @Test
    fun threeDifferentNamesAreNeverAccepted() {
        val dns = installRaw(
            DecoySniResolver.Reply.Alias(alias("one"), 300),
            DecoySniResolver.Reply.Alias(alias("two"), 300),
            DecoySniResolver.Reply.Alias(alias("three"), 300),
            DecoySniResolver.Reply.Alias(alias("four"), 300),
        )
        assertNull(DecoySniResolver.resolve("n_ptr_disagree", 1_000L))
        assertEquals(AppConfig.DECOY_RESOLVERS.distinct().size - 1, dns.servers.size)
    }

    @Test
    fun theTwoAddressesOfOneOperatorCountAsOneVote() {
        val dns = installRaw(
            DecoySniResolver.Reply.Alias(alias("agreed"), 300),
            DecoySniResolver.Reply.Alias(alias("agreed"), 300),
        )
        assertEquals(alias("agreed"), DecoySniResolver.resolve("n_ptr_one_operator", 1_000L))
        assertEquals(
            "the second address of the operator that already voted is not asked again",
            0,
            dns.servers.count { it == AppConfig.DECOY_RESOLVERS[1] },
        )
        assertEquals(
            "the confirming vote came from another operator",
            AppConfig.DECOY_RESOLVERS[2],
            dns.servers[1],
        )
    }

    @Test
    fun theChainStopsOnceAgreementIsImpossible() {
        val dns = installRaw(DecoySniResolver.Reply.Failed)
        assertNull(DecoySniResolver.resolve("n_ptr_all_failed", 1_000L))
        assertEquals(
            "the last remaining operator can no longer confirm anything",
            AppConfig.DECOY_RESOLVERS.distinct().size - 1,
            dns.servers.size,
        )
    }

    @Test
    fun aLookupThatOutlivesTheBudgetIsRejected() {
        val seen = mutableListOf<String>()
        DecoySniResolver.useTransportForTest(object : DecoySniResolver.Transport {
            override fun lookup(server: String, name: String, timeoutMs: Long): DecoySniResolver.Reply {
                seen += server
                Thread.sleep(timeoutMs + 5)
                return DecoySniResolver.Reply.Alias(alias("late${seen.size}"), 300)
            }
        })
        assertNull(
            "a name that arrives after the chain budget is gone must not be used",
            DecoySniResolver.resolve("n_ptr_late", 1_000L),
        )
        assertTrue("the chain must not try every resolver", seen.size in 2 until AppConfig.DECOY_RESOLVERS.size)
        assertTrue("a late answer must never reach the cache", storage.values.isEmpty())
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────────────────────

    /** Raw fake: answers each call with the next reply and fails once the list is exhausted (no repeat). */
    private class SequencedTransport(
        private val replies: List<DecoySniResolver.Reply>,
    ) : DecoySniResolver.Transport {

        val servers = mutableListOf<String>()

        override fun lookup(server: String, name: String, timeoutMs: Long): DecoySniResolver.Reply {
            servers += server
            return replies.getOrNull(servers.size - 1) ?: DecoySniResolver.Reply.Failed
        }
    }

    private fun installRaw(vararg replies: DecoySniResolver.Reply): SequencedTransport {
        val raw = SequencedTransport(replies.toList())
        DecoySniResolver.useTransportForTest(raw)
        return raw
    }

    private fun nameBytes(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        name.split('.').forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        return out.toByteArray()
    }

    /** A test name built from a label plus the public default constant, so no name is spelled out here. */
    private fun alias(label: String): String = "$label.${AppConfig.DEFAULT_DECOY222_SNI}"

    private fun rawNameBytes(labels: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        labels.forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        return out.toByteArray()
    }

    private fun pointerToQuestion(): ByteArray = byteArrayOf(0xC0.toByte(), 0x0C.toByte())

    private class Answer(
        val owner: ByteArray,
        val type: Int,
        val rdata: ByteArray,
        val ttl: Int = 300,
        val ownerClass: Int = 1,
    )

    /** Flexible reply builder for the SNI-001 cases (the older [response] stays as it was). */
    private fun reply(
        id: Int,
        answers: List<Answer> = emptyList(),
        questionName: String = AppConfig.DECOY_POINTER_DOMAIN,
        questionType: Int = DecoyDnsWire.TYPE_CNAME,
        questionClass: Int = 1,
        questionCount: Int = 1,
        flags: Int = 0x8180,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeU16(value: Int) {
            out.write((value ushr 8) and 0xFF)
            out.write(value and 0xFF)
        }
        writeU16(id)
        writeU16(flags)
        writeU16(questionCount)
        writeU16(answers.size)
        writeU16(0)
        writeU16(0)
        repeat(questionCount) {
            out.write(nameBytes(questionName))
            writeU16(questionType)
            writeU16(questionClass)
        }
        answers.forEach { answer ->
            out.write(answer.owner)
            writeU16(answer.type)
            writeU16(answer.ownerClass)
            out.write((answer.ttl ushr 24) and 0xFF)
            out.write((answer.ttl ushr 16) and 0xFF)
            out.write((answer.ttl ushr 8) and 0xFF)
            out.write(answer.ttl and 0xFF)
            writeU16(answer.rdata.size)
            out.write(answer.rdata)
        }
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

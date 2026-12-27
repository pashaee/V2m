package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * DECOY-PTR phase: the decoy SNI is the **CNAME target** of the owner-controlled pointer domain
 * [AppConfig.DECOY_POINTER_DOMAIN], not a constant and not the pointer itself.
 *
 * The owner points the pointer at the currently allowed camouflage domain with a plain CNAME and the
 * Cloudflare proxy **off** (a proxied record is flattened to A records and carries no CNAME, so there is
 * nothing to follow). Changing the target in the panel is enough; the app picks the new one up on the next
 * cache miss, without an update.
 *
 * DECOY-OBF: the pointer name itself is never spelled out here or anywhere else in the tree; it is decoded
 * from an encoded constant (see [DecoyPointerObf]) at runtime.
 *
 * Invariants of this seam:
 * 1. **Direct and before the tunnel.** The lookup is a plain UDP query to [AppConfig.DECOY_RESOLVERS] from the
 *    daemon's config build, so it does not depend on the core and does not run per packet.
 * 2. **Bounded.** Each resolver gets [AppConfig.DECOY_RESOLVE_TIMEOUT_MS], the whole chain gets
 *    [AppConfig.DECOY_RESOLVE_BUDGET_MS]; an invalid or missing answer moves on to the next resolver and
 *    finally yields `null`, which the builder turns into [AppConfig.DEFAULT_DECOY222_SNI].
 * 3. **Per network + TTL.** A good answer is cached in [NetworkTuningStore] under a network-scoped key for
 *    `min(recordTTL, DECOY_PTR_TTL_CAP_MS)`. An in-memory entry absorbs the repeated lookups of one build
 *    (one per VLESS outbound), and a short negative entry prevents a blocked resolver chain from being paid
 *    once per outbound.
 * 4. **Pure logic + injected transport.** The DNS wire format and the resolver chain are JVM-testable; only
 *    [UdpDecoyDnsTransport] touches the network.
 */
internal object DecoySniResolver {

    /** One answer of a resolver: only [Alias] may become a decoy. */
    sealed interface Reply {
        /** A CNAME record whose target still has to be validated. */
        data class Alias(val target: String, val ttlSeconds: Long) : Reply

        /** The resolver answered with A/AAAA only (typically a proxied pointer) or with an empty answer. */
        object AddressOnly : Reply

        /** Timeout, transport error, truncated or foreign response. */
        object Failed : Reply
    }

    /** The I/O seam: one bounded lookup of [name] at [server]. */
    interface Transport {
        fun lookup(server: String, name: String, timeoutMs: Long): Reply
    }

    /** Negative cache: a failed chain is retried after this, never per outbound of the same build. */
    private const val NEGATIVE_TTL_MS = 30_000L

    /** Longest legal DNS name in presentation form. */
    private const val MAX_NAME_LENGTH = 253

    /** One DNS label, lowercase form: the same shape the core accepts in `Decoy222.*`. */
    private val LABEL = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

    /**
     * Local-only suffixes: a CNAME target there can never be a public camouflage name, so it is treated as an
     * unusable answer (bogon) instead of being handed to the core.
     */
    private val BOGON_SUFFIXES = setOf(
        "local", "localhost", "lan", "internal", "intranet", "home", "corp", "invalid", "onion", "arpa",
    )

    private data class Memo(val networkKey: String, val target: String?, val expiresAt: Long, val epoch: Long)

    private data class Answer(val target: String, val ttlSeconds: Long)

    private val lock = Any()

    @Volatile
    private var memo: Memo? = null


    @Volatile
    var transport: Transport = UdpDecoyDnsTransport
        private set

    /**
     * The decoy target to emit for [networkKey], cache-first.
     *
     * @return a validated CNAME target, or `null` when no resolver produced one; the caller then falls back to
     *         [AppConfig.DEFAULT_DECOY222_SNI].
     */
    fun resolve(networkKey: String?, now: Long? = null): String? {
        val key = keyOf(networkKey)
        synchronized(lock) {
            val epoch = NetworkTuningStore.decoyEpoch() ?: return null
            val at = now ?: System.currentTimeMillis()
            val ptr = AppConfig.DECOY_POINTER_DOMAIN
            fun fresh() = epoch == NetworkTuningStore.decoyEpoch()
            memo?.let { entry ->
                val maxAge = if (entry.target == null) NEGATIVE_TTL_MS else AppConfig.DECOY_PTR_TTL_CAP_MS
                if (entry.networkKey == key && entry.epoch == epoch && entry.expiresAt - at in 1L..maxAge) {
                    val target = entry.target ?: return null
                    normalizeTarget(target)?.let { return if (fresh()) it else null }
                }
            }
            NetworkTuningStore.loadDecoyPtr(key, ptr, at, epoch)?.let { cached ->
                val target = normalizeTarget(cached.target)
                if (target != null && fresh()) {
                    memo = Memo(key, target, cached.expiresAt, epoch)
                    return target
                }
            }
            if (!fresh()) return null
            val answer = queryChain()
            if (!fresh()) return null
            if (answer == null) {
                memo = Memo(key, null, (now ?: System.currentTimeMillis()) + NEGATIVE_TTL_MS, epoch)
                return null
            }
            val ttl = cacheTtlMs(answer.ttlSeconds)
            if (ttl > 0L) {
                memo = Memo(key, answer.target, at + ttl, epoch)
                NetworkTuningStore.saveDecoyPtr(key, ptr, answer.target, ttl, at, epoch)
            } else {
                memo = null
            }
            return if (fresh()) answer.target else null
        }
    }

    /**
     * Drops the cached answer for [networkKey] and resolves once more (the safety net after a failed start).
     *
     * Deliberately one-shot: the caller continues with the existing bounded capability fallback, so this can
     * never turn into a retry loop.
     */
    fun refresh(networkKey: String?, now: Long = System.currentTimeMillis()): String? {
        val key = keyOf(networkKey)
        synchronized(lock) {
            if (memo?.networkKey == key) memo = null
            NetworkTuningStore.invalidateDecoyPtr(key, AppConfig.DECOY_POINTER_DOMAIN)
            return resolve(key, now)
        }
    }

    /** Forgets the in-memory and the cached answer for [networkKey] without resolving. */
    fun invalidate(networkKey: String?) {
        val key = keyOf(networkKey)
        synchronized(lock) {
            if (memo?.networkKey == key) memo = null
            NetworkTuningStore.invalidateDecoyPtr(key, AppConfig.DECOY_POINTER_DOMAIN)
        }
    }

    /**
     * `TTL = min(recordTTL, cap)`; a zero/negative record TTL means "use it now, do not cache it".
     *
     * The cap ([AppConfig.DECOY_PTR_TTL_CAP_MS], 300 s) is what makes a panel change visible within minutes
     * even when the record itself asks for an hour.
     */
    fun cacheTtlMs(recordTtlSeconds: Long): Long =
        minOf(recordTtlSeconds.coerceAtLeast(0L) * 1_000L, AppConfig.DECOY_PTR_TTL_CAP_MS)

    /**
     * Whether [raw] may become a decoy: a plain ASCII host name with at least two labels, no IP literal and no
     * local/bogon suffix. This mirrors the core's `ValidName` rules (see `CoreOutboundBuilder.decoy222SniOrNull`)
     * and adds the pointer-specific bogon filter.
     */
    fun isValidTarget(raw: String?): Boolean = normalizeTarget(raw) != null

    /**
     * Normalizes a CNAME target to the lowercase presentation form the dialMode carries.
     *
     * A plain ASCII host name with at least two labels, no IP literal and no local/bogon suffix; the pointer
     * name itself is never an acceptable target (a record pointing back at the question would turn the
     * pointer into its own decoy). One pass validates and normalizes, so the checks cannot drift apart.
     */
    fun normalizeTarget(raw: String?): String? {
        val text = raw?.trim()?.removeSuffix(".") ?: return null
        if (text.length !in 1..MAX_NAME_LENGTH || text.any { it.code > 127 }) return null
        val value = text.lowercase()
        if (value.equals(AppConfig.DECOY_POINTER_DOMAIN.removeSuffix("."), true)) return null
        if (com.v2ray.ang.util.Utils.isPureIpAddress(value)) return null
        val labels = value.split('.')
        if (labels.size < 2 || labels.last() in BOGON_SUFFIXES) return null
        return value.takeIf { labels.all { label -> LABEL.matches(label) } }
    }


    // ── The resolver chain ──────────────────────────────────────────────────────────────────────────────────

    /**
     * Configured addresses that belong to one network operator.
     *
     * SNI-002: the two `217.218.0.0/16` addresses of the primary tier are the same operator, so they cannot
     * confirm each other — the answer of one is not independent evidence for the answer of the other.
     */
    private val OPERATOR_GROUPS = listOf(
        listOf("217.218.155.155", "217.218.127.127"),
    )

    /** The operator [server] belongs to; an address outside a known group is its own operator. */
    private fun operatorOf(server: String): String =
        OPERATOR_GROUPS.firstOrNull { server in it }?.first() ?: server

    /**
     * Asks the configured resolvers until two **different operators** name the same target.
     *
     * SNI-002: a single answer is never authoritative — one operator (or one injected packet on its path) must
     * not be able to choose the decoy. Votes are counted per operator, the lowest TTL of the agreeing answers
     * wins, and the chain stops as soon as agreement has become impossible, so a blocked chain cannot cost the
     * whole budget. The target is never logged.
     */
    private fun queryChain(): Answer? {
        val startedAt = System.nanoTime()
        val budget = AppConfig.DECOY_RESOLVE_BUDGET_MS
        fun left() = budget - (System.nanoTime() - startedAt) / 1_000_000L
        val servers = AppConfig.DECOY_RESOLVERS.distinct()
        val votes = mutableMapOf<String, Long>()
        val voters = mutableSetOf<String>()
        for ((index, server) in servers.withIndex()) {
            val operator = operatorOf(server)
            // One vote per operator: a second address of an operator that already voted adds nothing.
            if (operator in voters) continue
            // A confirmation needs two different operators; with fewer left, agreement is impossible.
            if (votes.isEmpty() && servers.drop(index).map { operatorOf(it) }.distinct().size < 2) break
            val timeout = minOf(AppConfig.DECOY_RESOLVE_TIMEOUT_MS, left())
            if (timeout <= 0L) break
            val reply = try {
                transport.lookup(server, AppConfig.DECOY_POINTER_DOMAIN, timeout)
            } catch (_: Exception) {
                Reply.Failed
            }
            if (left() <= 0L) break
            if (reply !is Reply.Alias) continue
            val target = normalizeTarget(reply.target) ?: continue
            val ttl = reply.ttlSeconds.coerceIn(0L, AppConfig.DECOY_PTR_TTL_CAP_MS / 1_000L)
            voters += operator
            val prior = votes.put(target, ttl)
            if (prior != null) return Answer(target, minOf(prior, ttl))
        }
        LogUtil.d(AppConfig.TAG, "Decoy222: no confirmed alias")
        return null
    }

    private fun keyOf(networkKey: String?): String =
        networkKey?.trim()?.takeIf { it.isNotEmpty() } ?: NetworkIdentity.UNKNOWN

    // ── Test hooks ──────────────────────────────────────────────────────────────────────────────────────────

    /** Installs a fake transport (never touches the network). */
    fun useTransportForTest(replacement: Transport) {
        transport = replacement
    }

    /** Drops the in-memory entry only, so a test can prove the persisted cache is what answered. */
    fun clearMemoryForTest() {
        synchronized(lock) { memo = null }
    }

    /** Restores the UDP transport and drops the in-memory entry. */
    fun reset() {
        transport = UdpDecoyDnsTransport
        clearMemoryForTest()
    }
}


/**
 * Minimal DNS wire codec for exactly what this phase needs: a CNAME/A query and the parsing of a CNAME target.
 *
 * Hand-rolled on purpose: the app ships no DNS client and [java.net.InetAddress] cannot be pointed at a
 * specific resolver. It is pure (byte arrays in, data out) and therefore covered by the JVM tests.
 */
internal object DecoyDnsWire {

    const val TYPE_A = 1
    const val TYPE_CNAME = 5
    const val TYPE_AAAA = 28

    private const val HEADER_SIZE = 12
    private const val MAX_POINTER_JUMPS = 16

    /** Builds a recursive query for `name`/`type` with `id`. */
    fun encodeQuery(id: Int, name: String, type: Int): ByteArray {
        val labels = name.trim().removeSuffix(".").split('.').filter { it.isNotEmpty() }
        val size = HEADER_SIZE + labels.sumOf { it.length + 1 } + 1 + 4
        val out = ByteArray(size)
        var position = 0

        fun writeU16(value: Int) {
            out[position++] = (value ushr 8).toByte()
            out[position++] = value.toByte()
        }

        writeU16(id)            // ID
        writeU16(0x0100)        // RD, standard query
        writeU16(1)             // QDCOUNT
        writeU16(0)             // ANCOUNT
        writeU16(0)             // NSCOUNT
        writeU16(0)             // ARCOUNT
        labels.forEach { label ->
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out[position++] = bytes.size.toByte()
            bytes.copyInto(out, position)
            position += bytes.size
        }
        out[position++] = 0     // root label
        writeU16(type)
        writeU16(1)             // IN
        return out
    }

    /**
     * Parses a response for the query `id`: the CNAME target of [expectedName], or "A/AAAA only", or "unusable".
     *
     * The reply must answer **this** question: one question (QDCOUNT = 1) for [expectedName] and [expectedType]
     * in class IN, NOERROR, not truncated (the `0xFA4F` mask covers QR, opcode, TC, Z and RCODE). Every record
     * is bounds-checked, must be class IN, and only records owned by [expectedName] count. A CNAME must consume
     * its RDATA exactly, must carry a name that passes [DecoySniResolver.normalizeTarget], must not point back at
     * the question and must not coexist with a second alias or with address records; the same holds in reverse
     * (an A/AAAA before the alias rejects the reply). Compression pointers must point backwards. Anything else
     * is [DecoySniResolver.Reply.Failed] and the resolver chain moves on.
     */
    fun parseReply(
        bytes: ByteArray?,
        expectedId: Int,
        expectedName: String = AppConfig.DECOY_POINTER_DOMAIN,
        expectedType: Int = TYPE_CNAME,
    ): DecoySniResolver.Reply {
        val bad = DecoySniResolver.Reply.Failed
        if (bytes == null || bytes.size < HEADER_SIZE || u16(bytes, 0) != expectedId) return bad
        if (expectedType != TYPE_A && expectedType != TYPE_CNAME) return bad
        if ((u16(bytes, 2) and 0xFA4F) != 0x8000 || u16(bytes, 4) != 1) return bad
        val name = expectedName.removeSuffix(".").lowercase()
        val question = readName(bytes, HEADER_SIZE, strict = true) ?: return bad
        var offset = question.second
        if (!question.first.equals(name, true) || offset + 4 > bytes.size) return bad
        if (u16(bytes, offset) != expectedType || u16(bytes, offset + 2) != 1) return bad
        offset += 4
        var alias: DecoySniResolver.Reply.Alias? = null
        var address = false
        repeat(u16(bytes, 6)) {
            val owner = readName(bytes, offset, strict = true) ?: return bad
            offset = owner.second
            if (offset + 10 > bytes.size || u16(bytes, offset + 2) != 1) return bad
            val type = u16(bytes, offset)
            val ttl = u32(bytes, offset + 4)
            val size = u16(bytes, offset + 8)
            val start = offset + 10
            offset = start + size
            if (offset > bytes.size) return bad
            if (!owner.first.equals(name, true)) return@repeat
            when (type) {
                TYPE_CNAME -> {
                    val data = readName(bytes, start, strict = true) ?: return bad
                    if (data.second != offset || alias != null || address) return bad
                    val target = DecoySniResolver.normalizeTarget(data.first) ?: return bad
                    if (target == name) return bad
                    alias = DecoySniResolver.Reply.Alias(target, ttl)
                }
                TYPE_A, TYPE_AAAA -> {
                    val required = if (type == TYPE_A) 4 else 16
                    if (size != required || alias != null) return bad
                    address = true
                }
            }
        }
        return alias ?: if (address) DecoySniResolver.Reply.AddressOnly else bad
    }

    /**
     * True when [bytes] is a response to [expectedId] whose answer section carries a CNAME record (type 5).
     *
     * V2-DNS-001: a CNAME chain in an answer from an Iranian resolver is a reference/redirect answer. It needs
     * a second resolver to confirm the address before it may be pinned. Kept as a new, read-only helper so the
     * existing [parseReply] signature is untouched.
     */
    fun replyHasCnameChain(bytes: ByteArray?, expectedId: Int): Boolean {
        if (bytes == null || bytes.size < HEADER_SIZE) return false
        if (u16(bytes, 0) != expectedId) return false
        val flags = u16(bytes, 2)
        if (flags and 0x8000 == 0) return false
        var offset = HEADER_SIZE
        repeat(u16(bytes, 4)) {
            offset = readName(bytes, offset)?.second ?: return false
            if (offset + 4 > bytes.size) return false
            offset += 4
        }
        repeat(u16(bytes, 6)) {
            offset = readName(bytes, offset)?.second ?: return false
            if (offset + 10 > bytes.size) return false
            val type = u16(bytes, offset)
            val dataLength = u16(bytes, offset + 8)
            val dataStart = offset + 10
            if (dataStart + dataLength > bytes.size) return false
            if (type == TYPE_CNAME) return true
            offset = dataStart + dataLength
        }
        return false
    }

    /**
     * Reads one (possibly compressed) name; returns the name and the offset just past it in the original stream.
     *
     * `strict` adds the anti-spoofing rules of [parseReply]: pointers must go backwards into an already parsed
     * region, the name is capped at 253 characters and every label byte must be `[A-Za-z0-9-]`. That charset is
     * a superset of the lowercase `LABEL` regex [DecoySniResolver.normalizeTarget] applies afterwards (neither
     * accepts an underscore), so a strict-read name and the accepted target shape agree.
     */
    private fun readName(bytes: ByteArray, start: Int, strict: Boolean = false): Pair<String, Int>? {
        val builder = StringBuilder()
        var offset = start
        var next = -1
        var jumps = 0
        while (true) {
            if (offset !in bytes.indices) return null
            val length = bytes[offset].toInt() and 0xFF
            if (length == 0) {
                if (next < 0) next = offset + 1
                break
            }
            if (length and 0xC0 == 0xC0) {
                if (offset + 1 >= bytes.size) return null
                val pointer = ((length and 0x3F) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
                if (strict && pointer !in HEADER_SIZE until offset) return null
                if (next < 0) next = offset + 2
                if (++jumps > MAX_POINTER_JUMPS) return null
                offset = pointer
                continue
            }
            if (length and 0xC0 != 0) return null
            if (offset + 1 + length > bytes.size) return null
            if (builder.isNotEmpty()) builder.append('.')
            if (strict) {
                if (builder.length + length > 253) return null
                for (i in offset + 1..offset + length) {
                    val c = (bytes[i].toInt() and 255).toChar()
                    if (c !in 'a'..'z' && c !in 'A'..'Z' && c !in '0'..'9' && c != '-') return null
                }
            }
            builder.append(String(bytes, offset + 1, length, Charsets.US_ASCII))
            offset += 1 + length
        }
        return builder.toString() to next
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
}


/**
 * The production transport: a connected UDP socket per resolver, CNAME first and (only when that answer carried
 * no alias) a second A query so a proxied/flattened pointer is recognised as "address only".
 *
 * The whole call is bounded by `timeoutMs`: the deadline is shared by both queries, so a blocked resolver can
 * never exceed the per-resolver budget the chain granted it.
 */
private object UdpDecoyDnsTransport : DecoySniResolver.Transport {

    private const val DNS_PORT = 53
    private const val MAX_RESPONSE = 1232

    override fun lookup(server: String, name: String, timeoutMs: Long): DecoySniResolver.Reply {
        if (timeoutMs <= 0L) return DecoySniResolver.Reply.Failed
        val startedAt = System.nanoTime()

        fun remainingMs(): Long = timeoutMs - (System.nanoTime() - startedAt) / 1_000_000L

        return try {
            DatagramSocket().use { socket ->
                // SNI-003: a decoy query must not enter the tunnel it is helping to build, so the socket is
                // protected before it is connected or sent on. Unlike the best-effort bootstrap path
                // ([BootstrapDns.protect] swallows a failing protector) this caller lets the failure abort the
                // lookup: an unprotected decoy query would be answered by the module that is starting.
                BootstrapDns.socketProtector?.invoke(socket)
                socket.connect(InetAddress.getByName(server), DNS_PORT)

                val cnameId = randomId()
                val cnameReply = exchange(
                    socket,
                    DecoyDnsWire.encodeQuery(cnameId, name, DecoyDnsWire.TYPE_CNAME),
                    remainingMs(),
                )
                val parsed = DecoyDnsWire.parseReply(cnameReply, cnameId, name, DecoyDnsWire.TYPE_CNAME)
                if (parsed is DecoySniResolver.Reply.Alias) return parsed

                if (remainingMs() <= 0L) return DecoySniResolver.Reply.Failed
                val addressId = randomId()
                val addressReply = exchange(
                    socket,
                    DecoyDnsWire.encodeQuery(addressId, name, DecoyDnsWire.TYPE_A),
                    remainingMs(),
                )
                DecoyDnsWire.parseReply(addressReply, addressId, name, DecoyDnsWire.TYPE_A)
            }
        } catch (e: Exception) {
            DecoySniResolver.Reply.Failed
        }
    }

    private fun exchange(
        socket: DatagramSocket,
        query: ByteArray,
        timeoutMs: Long,
    ): ByteArray? {
        if (timeoutMs <= 0L) return null
        socket.soTimeout = timeoutMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        socket.send(DatagramPacket(query, query.size))
        val buffer = ByteArray(MAX_RESPONSE)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)
        if (packet.length < 12) return null
        return packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
    }

    private fun randomId(): Int = kotlin.random.Random.nextInt(0, 65536)
}


package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.random.Random

/**
 * Domestic bootstrap resolver (DNS-003): resolves a hostname through fixed, publicly reachable Iranian
 * resolvers over plain UDP/TCP 53 before the tunnel is up.
 *
 * **Client only** â€” no listener, no port is opened. It complements the system resolver in
 * `HttpUtil.resolveHostToIP`: when the carrier's DNS is slow or poisoned, the system lookup fails, and the
 * hostnames that must be resolved first are exactly the DoH/DoT resolver hostnames and the profile's server.
 * Every answer passes [DnsBootstrapPolicy.validPins], so a poisoned or injected answer (private, loopback,
 * sinkhole range) is dropped.
 */
internal object BootstrapDns {

    private const val PORT = 53

    /** One racing window: how long a single tier may take before the next tier is tried. */
    internal const val ROUND_MS = 400L

    /**
     * Keeps a bootstrap socket out of the VPN (DNS-003): a socket that enters the TUN would be answered by the
     * very module that is starting. The VPN service installs `VpnService.protect` here; in a process without a
     * VPN service the app's own traffic is excluded from the tunnel, so the lookup stays on the pre-tunnel path.
     *
     * The socket itself (not a file descriptor) is handed over, because `VpnService.protect` has official
     * overloads for `Socket` and `DatagramSocket` only.
     */
    @Volatile
    var socketProtector: ((Any) -> Unit)? = null

    /** True for a public hostname that may be resolved over the bootstrap path. */
    fun isEligible(host: String): Boolean {
        val v = host.trim().lowercase().trimEnd('.')
        return v.contains('.') && !v.contains(':') && !v.endsWith(".local") &&
            !v.endsWith(".lan") && v.all { it.code < 128 }
    }

    /**
     * Resolves [host] to validated addresses within [budgetMs], trying the tiers in order.
     *
     * @param tiers candidate resolver addresses, best tier first (the addresses of one tier race each other)
     * @return the validated addresses, or an empty list when nothing usable answered
     */
    fun lookup(
        host: String,
        ipv6Preferred: Boolean,
        budgetMs: Long,
        tiers: List<List<String>> = AppConfig.DNS_BOOTSTRAP_TIERS,
    ): List<String> = resolve(host, ipv6Preferred, budgetMs, tiers).ips

    /**
     * [lookup] that also keeps the provenance of the answer (V2-DNS-001 / G2).
     *
     * Every answer is tagged with the resolver that produced it, so [DnsBootstrapPolicy.crossValidate] can
     * require two independent resolvers to agree. An answer that fails cross-validation (for example a single
     * resolver's CNAME chain) is still returned — the dial needs it — but with `trusted = false`, and only a
     * trusted answer may be pinned for 24 h.
     */
    fun resolve(
        host: String,
        ipv6Preferred: Boolean,
        budgetMs: Long,
        tiers: List<List<String>> = AppConfig.DNS_BOOTSTRAP_TIERS,
    ): DnsBootstrapPolicy.Resolution {
        if (!isEligible(host) || tiers.isEmpty()) return DnsBootstrapPolicy.Resolution(emptyList(), false)
        val deadline = System.nanoTime() + budgetMs * 1_000_000L
        val v6Answers = if (ipv6Preferred) race(tiers.first(), host, DecoyDnsWire.TYPE_AAAA, deadline) else emptyList()
        val v4Answers = collectV4(host, tiers, deadline)
        val trusted = (
            DnsBootstrapPolicy.crossValidate(v6Answers) + DnsBootstrapPolicy.crossValidate(v4Answers)
            ).distinct()
        if (trusted.isNotEmpty()) return DnsBootstrapPolicy.Resolution(trusted, trusted = true)
        // What reaches here is a CNAME chain no second resolver confirmed: dialable for this build, never pinned.
        val dialable = (
            DnsBootstrapPolicy.dialableAddresses(v6Answers) + DnsBootstrapPolicy.dialableAddresses(v4Answers)
            ).distinct()
        return DnsBootstrapPolicy.Resolution(dialable, trusted = false)
    }

    private fun left(deadline: Long) = (deadline - System.nanoTime()) / 1_000_000L

    /**
     * Runs the tiers in order and keeps every answer with its server (V2-DNS-001).
     *
     * A round stops as soon as two independent resolvers agree ([DnsBootstrapPolicy.hasAgreement]), so
     * cross-validation does not cost a full window per tier once an answer is confirmed. TCP is only tried when
     * UDP produced no usable address at all.
     */
    private fun collectV4(
        host: String,
        tiers: List<List<String>>,
        deadline: Long,
    ): List<DnsBootstrapPolicy.ResolverAnswer> {
        val answers = mutableListOf<DnsBootstrapPolicy.ResolverAnswer>()
        for (tier in tiers) {
            if (left(deadline) <= 0L) break
            answers += race(tier, host, DecoyDnsWire.TYPE_A, deadline)
            if (DnsBootstrapPolicy.hasAgreement(answers)) break
        }
        if (answers.none { it.ips.isNotEmpty() }) {
            // UDP was blocked or answered with something unusable: give TCP a bounded chance on the first tier.
            for (server in tiers.first()) {
                val wait = minOf(ROUND_MS, left(deadline))
                if (wait <= 0L) break
                val answer = runCatching { tcp(server, host, wait.toInt()) }.getOrNull() ?: continue
                answers += answer
                if (DnsBootstrapPolicy.hasAgreement(answers)) break
            }
        }
        return answers
    }


    /**
     * Sends the query to every server of one tier and collects every reply inside the window.
     *
     * Each reply is attributed to the resolver it came from (`packet.address`) and marked with whether its
     * answer section carried a CNAME chain, so [DnsBootstrapPolicy.crossValidate] sees real server identity
     * instead of a first-answer-wins list.
     */
    private fun race(
        servers: List<String>,
        host: String,
        type: Int,
        deadline: Long,
    ): List<DnsBootstrapPolicy.ResolverAnswer> {
        val window = minOf(ROUND_MS, left(deadline))
        if (window <= 0L || servers.isEmpty()) return emptyList()
        return runCatching {
            DatagramSocket().use { socket ->
                val id = Random.nextInt(0, 65536)
                val query = DecoyDnsWire.encodeQuery(id, host, type)
                val targets = linkedMapOf<InetAddress, String>()
                servers.forEach { server ->
                    runCatching { InetAddress.getByName(server) }.getOrNull()?.let { targets[it] = server }
                }
                if (targets.isEmpty()) return@use emptyList()
                // Bind first so the socket owns a descriptor that can be protected before the first packet.
                runCatching { socket.bind(InetSocketAddress(0)) }
                protect(socket)
                targets.keys.forEach { runCatching { socket.send(DatagramPacket(query, query.size, it, PORT)) } }
                val end = System.nanoTime() + window * 1_000_000L
                val buffer = ByteArray(1232)
                val answers = mutableListOf<DnsBootstrapPolicy.ResolverAnswer>()
                val answered = mutableSetOf<InetAddress>()
                while (answered.size < targets.size && left(end) > 0L) {
                    socket.soTimeout = left(end).toInt().coerceAtLeast(1)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    if (packet.port != PORT) continue
                    val server = targets[packet.address] ?: continue
                    if (!answered.add(packet.address)) continue
                    val reply = buffer.copyOf(packet.length)
                    val answer = DnsBootstrapPolicy.ResolverAnswer(
                        server = server,
                        ips = parseAddresses(reply, id, type),
                        hadCnameChain = DecoyDnsWire.replyHasCnameChain(reply, id),
                    )
                    // V2-DNS-003: debug-only diagnostic — which resolver answered what, CNAME chain included,
                    // so the on-device matrix can be filled in from logcat. The default log level (warning) drops
                    // it in release, so behaviour is unchanged there.
                    LogUtil.d(
                        AppConfig.TAG,
                        "BootstrapDns: $host via $server -> ${answer.ips} cname=${answer.hadCnameChain}"
                    )
                    answers += answer
                    if (DnsBootstrapPolicy.hasAgreement(answers)) break
                }
                answers
            }
        }.getOrDefault(emptyList())
    }

    private fun tcp(
        server: String,
        host: String,
        timeoutMs: Int,
    ): DnsBootstrapPolicy.ResolverAnswer? = Socket().use { socket ->
        runCatching { socket.bind(InetSocketAddress(0)) }
        protect(socket)
        socket.connect(InetSocketAddress(server, PORT), timeoutMs)
        socket.soTimeout = timeoutMs
        val id = Random.nextInt(0, 65536)
        val q = DecoyDnsWire.encodeQuery(id, host, DecoyDnsWire.TYPE_A)
        socket.getOutputStream().write(byteArrayOf((q.size ushr 8).toByte(), q.size.toByte()) + q)
        val input = DataInputStream(socket.getInputStream())
        val reply = ByteArray(input.readUnsignedShort())
        input.readFully(reply)
        DnsBootstrapPolicy.ResolverAnswer(
            server = server,
            ips = parseAddresses(reply, id, DecoyDnsWire.TYPE_A),
            hadCnameChain = DecoyDnsWire.replyHasCnameChain(reply, id),
        )
    }

    /**
     * Extracts the addresses of [type] from a DNS reply for [expectedId].
     *
     * A foreign id, a query (not a response), a truncated packet or a non-zero RCODE yields an empty list, so
     * an off-path or injected packet cannot smuggle an answer into the pins.
     */
    fun parseAddresses(bytes: ByteArray, expectedId: Int, type: Int): List<String> {
        if (bytes.size < 12 || u16(bytes, 0) != expectedId) return emptyList()
        val flags = u16(bytes, 2)
        if (flags and 0x8000 == 0 || flags and 0x0200 != 0 || flags and 0x000F != 0) return emptyList()
        var offset = 12
        repeat(u16(bytes, 4)) {
            val end = skipName(bytes, offset)
            if (end < 0) return emptyList()
            offset = end + 4
        }
        val out = mutableListOf<String>()
        repeat(u16(bytes, 6)) {
            val end = skipName(bytes, offset)
            if (end < 0 || end + 10 > bytes.size) return out
            val length = u16(bytes, end + 8)
            val start = end + 10
            if (start + length > bytes.size) return out
            if (u16(bytes, end) == type && (length == 4 || length == 16)) {
                InetAddress.getByAddress(bytes.copyOfRange(start, start + length)).hostAddress?.let(out::add)
            }
            offset = start + length
        }
        return out
    }

    private fun skipName(bytes: ByteArray, start: Int): Int {
        var offset = start
        while (offset in bytes.indices) {
            val length = bytes[offset].toInt() and 0xFF
            if (length == 0) return offset + 1
            if (length and 0xC0 == 0xC0) return offset + 2
            if (length and 0xC0 != 0) return -1
            offset += 1 + length
        }
        return -1
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    /**
     * Hands the socket to the installed protector. It runs before the first packet leaves the process, so the
     * tunnel cannot capture its own bootstrap query. Where no protector is installed the lookup simply stays
     * unprotected instead of failing.
     */
    private fun protect(socket: Any) {
        runCatching { socketProtector?.invoke(socket) }
    }
}


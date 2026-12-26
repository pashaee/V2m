package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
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
    private const val ROUND_MS = 400L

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
    ): List<String> {
        if (!isEligible(host) || tiers.isEmpty()) return emptyList()
        val deadline = System.nanoTime() + budgetMs * 1_000_000L
        val v6 = if (ipv6Preferred) race(tiers.first(), host, DecoyDnsWire.TYPE_AAAA, deadline) else emptyList()
        return (v6 + lookupV4(host, tiers, deadline)).distinct()
    }

    private fun left(deadline: Long) = (deadline - System.nanoTime()) / 1_000_000L

    private fun lookupV4(host: String, tiers: List<List<String>>, deadline: Long): List<String> {
        for (tier in tiers) {
            val answer = race(tier, host, DecoyDnsWire.TYPE_A, deadline)
            if (answer.isNotEmpty()) return answer
        }
        // UDP was blocked or answered with something unusable: give TCP a bounded chance on the first tier.
        for (server in tiers.first()) {
            val wait = minOf(ROUND_MS, left(deadline))
            if (wait <= 0L) break
            val answer = runCatching { tcp(server, host, wait.toInt()) }.getOrDefault(emptyList())
            if (answer.isNotEmpty()) return answer
        }
        return emptyList()
    }

    private fun race(servers: List<String>, host: String, type: Int, deadline: Long): List<String> {
        val window = minOf(ROUND_MS, left(deadline))
        if (window <= 0L) return emptyList()
        return runCatching {
            DatagramSocket().use { socket ->
                val id = Random.nextInt(0, 65536)
                val query = DecoyDnsWire.encodeQuery(id, host, type)
                val targets = servers.map { InetAddress.getByName(it) }
                // Bind first so the socket owns a descriptor that can be protected before the first packet.
                runCatching { socket.bind(InetSocketAddress(0)) }
                protect(socket)
                targets.forEach { runCatching { socket.send(DatagramPacket(query, query.size, it, PORT)) } }
                val end = System.nanoTime() + window * 1_000_000L
                val buffer = ByteArray(1232)
                var result = emptyList<String>()
                while (result.isEmpty() && left(end) > 0L) {
                    socket.soTimeout = left(end).toInt().coerceAtLeast(1)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    if (packet.port == PORT && packet.address in targets) {
                        result = DnsBootstrapPolicy.validPins(parseAddresses(buffer.copyOf(packet.length), id, type))
                    }
                }
                result
            }
        }.getOrDefault(emptyList())
    }

    private fun tcp(server: String, host: String, timeoutMs: Int): List<String> = Socket().use { socket ->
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
        DnsBootstrapPolicy.validPins(parseAddresses(reply, id, DecoyDnsWire.TYPE_A))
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


package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * DNS-003: the domestic bootstrap resolver.
 *
 * The wire codec and the eligibility rules are pure and covered directly; the socket path needs real resolvers
 * (device checklist) and is guarded on the real source for the two rules that must never regress: it is a
 * client only (no listener) and the VPN service protects its sockets from the tunnel.
 */
class BootstrapDnsTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    private fun aReplyTo(id: Int, host: String, rdata: ByteArray, answerType: Int = DecoyDnsWire.TYPE_A): ByteArray {
        val query = DecoyDnsWire.encodeQuery(id, host, answerType)
        query[2] = 0x81.toByte()
        query[3] = 0x80.toByte()
        query[7] = 1
        val header = byteArrayOf(
            0xC0.toByte(), 12, // name: pointer to the question
            0, answerType.toByte(), 0, 1, // type, class IN
            0, 0, 0, 60, // TTL
            0, rdata.size.toByte(), // RDLENGTH
        )
        return query + header + rdata
    }

    @Test
    fun parsesAndRejects() {
        val a = DecoyDnsWire.TYPE_A
        val reply = aReplyTo(7, "a.example.com", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        assertEquals(listOf("93.184.216.34"), BootstrapDns.parseAddresses(reply, 7, a))
        // A reply for another transaction id is not ours.
        assertEquals(emptyList<String>(), BootstrapDns.parseAddresses(reply, 8, a))
        assertFalse(BootstrapDns.isEligible("localhost"))
    }

    @Test
    fun injectedOrBrokenRepliesAreDropped() {
        val a = DecoyDnsWire.TYPE_A
        val good = aReplyTo(0x1234, "a.example.com", byteArrayOf(1, 2, 3, 4))

        val truncated = good.copyOf()
        truncated[2] = (truncated[2].toInt() or 0x02).toByte() // TC bit
        assertEquals(emptyList<String>(), BootstrapDns.parseAddresses(truncated, 0x1234, a))

        val nxdomain = good.copyOf()
        nxdomain[3] = (nxdomain[3].toInt() or 0x03).toByte() // RCODE = NXDOMAIN
        assertEquals(emptyList<String>(), BootstrapDns.parseAddresses(nxdomain, 0x1234, a))

        val queryOnly = good.copyOf().also { it[2] = 0x01 } // QR = 0: not a response
        assertEquals(emptyList<String>(), BootstrapDns.parseAddresses(queryOnly, 0x1234, a))

        assertEquals(emptyList<String>(), BootstrapDns.parseAddresses(good.copyOf(20), 0x1234, a))
        assertEquals(emptyList<String>(), BootstrapDns.parseAddresses(ByteArray(0), 0x1234, a))
    }

    @Test
    fun onlyTheRequestedRecordTypeIsReturned() {
        val aaaa = ByteArray(16).also { it[0] = 0x20; it[1] = 0x01 }
        val reply = aReplyTo(9, "a.example.com", aaaa, DecoyDnsWire.TYPE_AAAA)
        assertEquals(emptyList<String>(), BootstrapDns.parseAddresses(reply, 9, DecoyDnsWire.TYPE_A))
        val addresses = BootstrapDns.parseAddresses(reply, 9, DecoyDnsWire.TYPE_AAAA)
        assertEquals(1, addresses.size)
        assertTrue(addresses[0].startsWith("2001:"))
    }

    @Test
    fun onlyPublicHostnamesAreEligible() {
        listOf("dns.google", "cloudflare-dns.com", "a.example.com.", "one.one.one.one")
            .forEach { assertTrue("$it must be eligible", BootstrapDns.isEligible(it)) }
        listOf("localhost", "printer.local", "nas.lan", "2001:db8::1", "no-dot", "").forEach {
            assertFalse("$it must not be eligible", BootstrapDns.isEligible(it))
        }
    }

    @Test
    fun anEmptyTierListResolvesNothing() {
        assertTrue(BootstrapDns.lookup("dns.google", ipv6Preferred = false, budgetMs = 1_000L, tiers = emptyList()).isEmpty())
        assertTrue(BootstrapDns.lookup("localhost", false, 1_000L, listOf(listOf("127.0.0.1"))).isEmpty())
    }

    @Test
    fun itIsAClientOnlyAndTheVpnServiceProtectsItsSockets() {
        val bootstrap = source("app/src/main/java/com/v2ray/ang/core/BootstrapDns.kt")
        // No listener: the red line for this ticket. Every socket is an unbound client socket.
        assertFalse(bootstrap.contains("ServerSocket"))
        assertFalse(bootstrap.contains("DatagramSocket(PORT"))
        assertTrue(bootstrap.contains("DatagramSocket().use {"))
        assertFalse(bootstrap.contains("accept("))
        // The sockets are handed to the installed protector before any packet leaves the process.
        assertTrue(bootstrap.contains("var socketProtector: ((Any) -> Unit)? = null"))
        assertTrue(bootstrap.indexOf("protect(socket)") < bootstrap.indexOf("socket.send("))
        assertTrue(
            bootstrap.substringAfter("private fun tcp(").indexOf("protect(socket)") <
                    bootstrap.substringAfter("private fun tcp(").indexOf("socket.connect(")
        )
        // The VPN service installs VpnService.protect as the protector and drops it with the service.
        val vpnService = source("app/src/main/java/com/v2ray/ang/service/CoreVpnService.kt")
        assertTrue(vpnService.contains("BootstrapDns.socketProtector = { socket ->"))
        assertTrue(vpnService.contains("BootstrapDns.socketProtector = null"))
        // And the lookup is wired into the bounded resolver before the system resolver.
        val httpUtil = source("app/src/main/java/com/v2ray/ang/util/HttpUtil.kt")
        val task = httpUtil.substringAfter("val task = dnsExecutor.submit<DnsBootstrapPolicy.Resolution?> {")
        // V2-DNS-001: the domestic call now also carries the provenance of the answer (G2).
        assertTrue(task.contains("BootstrapDns.resolve(host, ipv6Preferred, DnsBootstrapPolicy.domesticBudget(timeoutMs))"))
        assertTrue(
            "the domestic resolver must be tried before the system resolver",
            task.indexOf("BootstrapDns.resolve") < task.indexOf("InetAddress.getAllByName(host)"),
        )
    }
}

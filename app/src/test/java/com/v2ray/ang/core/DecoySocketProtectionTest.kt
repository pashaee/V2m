package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * SNI-003: the decoy lookup protects its socket before it connects or sends.
 *
 * The lookup runs on a real UDP socket against real resolvers, so the ordering rule is pinned on the source:
 * create → protect → connect → send. A failing protector must abort the query instead of sending an unprotected
 * datagram into the tunnel that is starting, while the bootstrap resolver keeps its best-effort contract.
 */
class DecoySocketProtectionTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun theDecoySocketIsProtectedBeforeItConnectsOrSends() {
        val resolver = source("app/src/main/java/com/v2ray/ang/core/DecoySniResolver.kt")
        val created = resolver.indexOf("DatagramSocket().use { socket ->")
        val protect = resolver.indexOf("BootstrapDns.socketProtector?.invoke(socket)")
        val connect = resolver.indexOf("socket.connect(InetAddress.getByName(server), DNS_PORT)")
        val send = resolver.indexOf("socket.send(DatagramPacket(query, query.size))")

        assertTrue("the decoy lookup must protect its socket", protect > 0)
        assertTrue("create → protect", created in 0 until protect)
        assertTrue("protect → connect", protect < connect)
        assertTrue("protect → send", protect < send)
        assertFalse(
            "a failing protect must not be swallowed by the decoy lookup",
            resolver.contains("runCatching { BootstrapDns.socketProtector"),
        )
    }

    @Test
    fun aFailingProtectAbortsTheDecoyQueryWithoutSending() {
        val resolver = source("app/src/main/java/com/v2ray/ang/core/DecoySniResolver.kt")
        val protect = resolver.indexOf("BootstrapDns.socketProtector?.invoke(socket)")
        val tryStart = resolver.lastIndexOf("return try {", protect)
        val failure = resolver.indexOf(
            "} catch (e: Exception) {\n            DecoySniResolver.Reply.Failed",
            tryStart,
        )
        assertTrue("the protect call runs inside the guarded block", tryStart in 1 until protect)
        assertTrue("an exception of the protector becomes Reply.Failed", failure > protect)
    }

    @Test
    fun theBootstrapPathStaysBestEffort() {
        val bootstrap = source("app/src/main/java/com/v2ray/ang/core/BootstrapDns.kt")
        assertTrue(
            "the bootstrap resolver still swallows a failing protector",
            bootstrap.contains("runCatching { socketProtector?.invoke(socket) }"),
        )
        assertTrue(
            "and it still protects before the first packet",
            bootstrap.indexOf("protect(socket)") in 1 until bootstrap.indexOf("socket.send("),
        )
    }

    @Test
    fun theVpnServiceReportsAFailedDatagramProtection() {
        val vpnService = source("app/src/main/java/com/v2ray/ang/service/CoreVpnService.kt")
        assertTrue(
            "a failed protect on a datagram socket is reported to the caller",
            vpnService.contains("is DatagramSocket -> check(protect(socket)) { \"VPN protection unavailable\" }"),
        )
        assertTrue(
            "the hook is installed with the service",
            vpnService.contains("BootstrapDns.socketProtector = { socket ->"),
        )
        assertTrue("and dropped when the service goes away", vpnService.contains("BootstrapDns.socketProtector = null"))
    }
}

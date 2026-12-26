package com.v2ray.ang.fmt

import org.junit.Assert.assertEquals
import org.junit.Test

/** BUG-008: a bracketed IPv6 WireGuard endpoint was split at the first colon and could never connect. */
class WireguardEndpointParseTest {

    private fun parse(endpoint: String) = WireguardFmt.parseWireguardConfFile(
        "[Interface]\nPrivateKey = k\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = p\nEndpoint = $endpoint\n"
    )

    @Test
    fun aBracketedIpv6EndpointIsSplitIntoHostAndPort() {
        val config = parse("[2001:db8::1]:51820")
        assertEquals("2001:db8::1", config.server)
        assertEquals("51820", config.serverPort)
    }

    @Test
    fun aHostnameEndpointKeepsWorking() {
        val config = parse("host.example.com:51820")
        assertEquals("host.example.com", config.server)
        assertEquals("51820", config.serverPort)
    }

    @Test
    fun aBareIpv6EndpointWithoutAPortIsNotSplitAtTheFirstColon() {
        val config = parse("2001:db8::1")
        assertEquals("2001:db8::1", config.server)
        assertEquals("", config.serverPort)
    }

    @Test
    fun anEndpointWithoutAPortKeepsTheOldShape() {
        val config = parse("host.example.com")
        assertEquals("host.example.com", config.server)
        assertEquals("", config.serverPort)
    }
}

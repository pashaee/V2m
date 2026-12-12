package com.v2ray.ang.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-03: CIDR and private-address checks must work for IPv4 **and** IPv6.
 *
 * The old implementation converted the address to a 32-bit Long, so an IPv6 ULA/link-local answer was never
 * recognised as private — and `DnsBootstrapPolicy` therefore accepted a poisoned AAAA as a public pin.
 */
class CidrDualStackTest {

    @Test
    fun ipv4CidrBoundaries() {
        assertTrue(Utils.isIpInCidr("192.168.1.1", "192.168.1.0/24"))
        assertTrue(Utils.isIpInCidr("192.168.1.254", "192.168.1.0/24"))
        assertFalse(Utils.isIpInCidr("192.168.2.1", "192.168.1.0/24"))
        assertTrue(Utils.isIpInCidr("10.255.255.255", "10.0.0.0/8"))
        assertTrue(Utils.isIpInCidr("1.2.3.4", "0.0.0.0/0"))
        assertTrue(Utils.isIpInCidr("1.2.3.4", "1.2.3.4/32"))
        assertFalse(Utils.isIpInCidr("1.2.3.5", "1.2.3.4/32"))
    }

    @Test
    fun ipv6CidrBoundaries() {
        assertTrue(Utils.isIpInCidr("fd00::1", "fc00::/7"))
        assertFalse(Utils.isIpInCidr("fd00::1", "fe80::/10"))
        assertTrue(Utils.isIpInCidr("fe80::abcd", "fe80::/10"))
        assertTrue(Utils.isIpInCidr("2001:db8::1", "2001:db8::/32"))
        assertFalse(Utils.isIpInCidr("2001:db9::1", "2001:db8::/32"))
        assertTrue(Utils.isIpInCidr("::1", "::1/128"))
    }

    @Test
    fun familiesNeverMatchEachOther() {
        assertFalse(Utils.isIpInCidr("1.2.3.4", "::/0"))
        assertFalse(Utils.isIpInCidr("2001:db8::1", "0.0.0.0/0"))
    }

    @Test
    fun invalidPrefixesAndAddressesAreRejected() {
        assertFalse(Utils.isIpInCidr("1.2.3.4", "1.2.3.0/99"))
        assertFalse(Utils.isIpInCidr("1.2.3.4", "1.2.3.0/-1"))
        assertFalse(Utils.isIpInCidr("1.2.3.4", "1.2.3.0/abc"))
        assertFalse(Utils.isIpInCidr("2001:db8::1", "2001:db8::/129"))
        assertFalse(Utils.isIpInCidr("not-an-ip", "10.0.0.0/8"))
        assertFalse(Utils.isIpInCidr("1.2.3.4", "not-a-network/8"))
        assertFalse(Utils.isIpInCidr("1.2.3.4", "10.0.0.0"))
    }

    @Test
    fun privateAddressDetectsBothFamilies() {
        listOf("10.1.2.3", "127.0.0.1", "192.168.0.10", "172.20.0.1", "169.254.1.1", "0.0.0.0")
            .forEach { assertTrue("$it must be private", Utils.isPrivateAddress(it)) }

        listOf("::1", "::", "fd00::1", "fc00::abcd", "fe80::1", "ff02::1")
            .forEach { assertTrue("$it must be private", Utils.isPrivateAddress(it)) }

        listOf("1.1.1.1", "8.8.8.8", "2001:db8::1", "2606:4700::1111")
            .forEach { assertFalse("$it must be public", Utils.isPrivateAddress(it)) }

        // Malformed input is treated as unusable/private rather than dialable.
        assertTrue(Utils.isPrivateAddress("not-an-ip"))
        assertTrue(Utils.isPrivateAddress(""))
    }

    @Test
    fun ipv6HostWithPortAndBracketsIsUnderstood() {
        assertTrue(Utils.isPrivateAddress("[fd00::1]:443"))
        assertTrue(Utils.isIpInCidr("[fd00::1]:443", "fc00::/7"))
    }
}

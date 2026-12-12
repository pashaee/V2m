package com.v2ray.ang.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-04: a CIDR prefix is validated per family and a `server`/`host` field is never a CIDR block.
 *
 * `UtilsTest.test_isIpAddress` (the failing baseline test) covers the octet range; this file pins the prefix
 * rules and the host-field helper used by the profile editor.
 */
class CidrPrefixValidationTest {

    @Test
    fun ipv4OctetsAreRangeChecked() {
        assertFalse(Utils.isIpAddress("256.0.0.0"))
        assertFalse(Utils.isIpAddress("114.113.112.266"))
        assertFalse(Utils.isIpAddress("1.2.3"))
        assertFalse(Utils.isIpAddress("1.2.3.4.5"))
        assertTrue(Utils.isIpAddress("255.255.255.255"))
        assertTrue(Utils.isIpAddress("0.0.0.0"))
    }

    @Test
    fun prefixRangeDependsOnTheFamily() {
        assertTrue(Utils.isIpAddress("10.0.0.0/32"))
        assertFalse(Utils.isIpAddress("10.0.0.0/33"))
        assertFalse(Utils.isIpAddress("10.0.0.0/99"))
        assertTrue(Utils.isIpAddress("2001:db8::/128"))
        assertFalse(Utils.isIpAddress("2001:db8::/129"))
        assertFalse(Utils.isIpAddress("10.0.0.0/"))
        assertFalse(Utils.isIpAddress("10.0.0.0/abc"))
    }

    @Test
    fun hostFieldRejectsPrefixesAndJunk() {
        assertTrue(Utils.isHostFieldValid("1.2.3.4"))
        assertTrue(Utils.isHostFieldValid("server.example.com"))
        assertTrue(Utils.isHostFieldValid("2001:db8::1"))
        assertTrue(Utils.isHostFieldValid("[2001:db8::1]:443"))

        assertFalse(Utils.isHostFieldValid("1.2.3.4/24"))
        assertFalse(Utils.isHostFieldValid("2001:db8::/64"))
        assertFalse(Utils.isHostFieldValid(""))
        assertFalse(Utils.isHostFieldValid("   "))
        assertFalse(Utils.isHostFieldValid("not a host"))
    }

    @Test
    fun bracketedAndPortFormsStayValidAddresses() {
        assertTrue(Utils.isIpAddress("[::1]:80"))
        assertTrue(Utils.isIpAddress("127.0.0.1:80"))
        assertTrue(Utils.isIpAddress("::ffff:192.168.173.22"))
        assertFalse(Utils.isIpAddress("::ffff:127.0.0.0.1"))
    }
}

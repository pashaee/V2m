package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * HI-08: the local listeners must never expose an unauthenticated proxy.
 *
 * The HTTP inbound is cloned from SOCKS, so it used to inherit `0.0.0.0` while its auth was cleared; a
 * half-filled credential pair also used to degrade a LAN SOCKS listener to `noauth`.
 */
class InboundAuthSnapshotTest {

    @Test
    fun httpListenerIsAlwaysLoopback() {
        assertEquals("127.0.0.1", InboundPolicy.httpListen())
    }

    @Test
    fun socksWithoutSharingStaysOnLoopback() {
        val plan = InboundPolicy.socks(proxySharing = false, username = null, password = null)
        assertEquals("127.0.0.1", plan.listen)
        assertEquals("noauth", plan.auth)
    }

    @Test
    fun socksSharingWithoutCredentialsIsUnchanged() {
        // Documented behaviour: sharing + no auth is the user's explicit choice and still works on the LAN.
        val plan = InboundPolicy.socks(proxySharing = true, username = null, password = null)
        assertEquals("0.0.0.0", plan.listen)
        assertEquals("noauth", plan.auth)
    }

    @Test
    fun socksSharingWithCompleteCredentialsStaysOnTheLan() {
        val plan = InboundPolicy.socks(proxySharing = true, username = "user", password = "pass")
        assertEquals("0.0.0.0", plan.listen)
        assertEquals("password", plan.auth)
    }

    @Test
    fun partialCredentialsForceLoopback() {
        // A username without a password would otherwise become "noauth" on 0.0.0.0.
        assertEquals("127.0.0.1", InboundPolicy.socks(true, "user", null).listen)
        assertEquals("127.0.0.1", InboundPolicy.socks(true, "user", "").listen)
        assertEquals("127.0.0.1", InboundPolicy.socks(true, null, "pass").listen)
        assertEquals("noauth", InboundPolicy.socks(true, "user", null).auth)
    }
}

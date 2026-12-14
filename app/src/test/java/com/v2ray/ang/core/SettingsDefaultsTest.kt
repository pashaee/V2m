package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ME-002: UI and runtime must resolve the same default, while explicit values (including "0"/false) win. */
class SettingsDefaultsTest {

    @Test
    fun absentKeysUseTheCurrentRuntimeBehaviour() {
        assertEquals("1", SettingsDefaults.outboundDomainResolveMethod(null))
        assertEquals("1", SettingsDefaults.vpnBypassLan(null))
        assertTrue(SettingsDefaults.socksEnableUdp(null))
        assertEquals("skip", SettingsDefaults.muxXudpQuic(null))
    }

    @Test
    fun explicitValuesAreNeverOverwrittenByTheDefault() {
        assertEquals("0", SettingsDefaults.outboundDomainResolveMethod("0"))
        assertEquals("2", SettingsDefaults.outboundDomainResolveMethod("2"))
        assertEquals("0", SettingsDefaults.vpnBypassLan("0"))
        assertEquals("2", SettingsDefaults.vpnBypassLan("2"))
        assertFalse(SettingsDefaults.socksEnableUdp(false))
        assertTrue(SettingsDefaults.socksEnableUdp(true))
        assertEquals("reject", SettingsDefaults.muxXudpQuic("reject"))
        assertEquals("", SettingsDefaults.muxXudpQuic(""))
    }

    @Test
    fun freshInstallSeedsButExplicitValuesAreKept() {
        // Fresh install: the key is absent/empty, so the chosen default may be written.
        assertTrue(SettingsDefaults.shouldSeedString(null))
        assertTrue(SettingsDefaults.shouldSeedString(""))
        assertTrue(SettingsDefaults.shouldSeedBool(null))
        // Explicit opposite values win and are never overwritten by the seed.
        assertFalse(SettingsDefaults.shouldSeedString("0"))
        assertFalse(SettingsDefaults.shouldSeedString("2"))
        assertFalse(SettingsDefaults.shouldSeedBool(false))
        assertFalse(SettingsDefaults.shouldSeedBool(true))
    }

    @Test
    fun theChosenDefaultsMatchTheDocumentedRuntimePolicy() {
        // The selected values are the behaviour the runtime had before this fix, so nothing changes
        // silently for an existing install.
        assertEquals("1", SettingsDefaults.OUTBOUND_DOMAIN_RESOLVE_METHOD)
        assertEquals("1", SettingsDefaults.VPN_BYPASS_LAN)
        assertTrue(SettingsDefaults.SOCKS_ENABLE_UDP)
        assertEquals("skip", SettingsDefaults.MUX_XUDP_QUIC)
    }
}

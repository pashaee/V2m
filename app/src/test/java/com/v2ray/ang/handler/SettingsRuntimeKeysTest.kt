package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LO-005: effective keys restart the tunnel; inactive fragment/TFO keys only refresh the UI. */
class SettingsRuntimeKeysTest {

    @Test
    fun routingAndPerAppKeysWinARestart() {
        assertTrue(SettingsChangeManager.requiresRestart(AppConfig.PREF_ROUTING_RULESET))
        assertTrue(SettingsChangeManager.requiresRestart(AppConfig.PREF_ROUTING_DOMAIN_STRATEGY))
        assertTrue(SettingsChangeManager.requiresRestart(AppConfig.PREF_PER_APP_PROXY))
        assertTrue(SettingsChangeManager.requiresRestart(AppConfig.PREF_BYPASS_APPS))
        assertTrue(SettingsChangeManager.requiresRestart(AppConfig.PREF_VPN_MTU))
    }

    @Test
    fun fragmentAndTcpFastOpenNeverRestartTheTunnel() {
        listOf(
            AppConfig.PREF_FRAGMENT_ENABLED,
            AppConfig.PREF_FRAGMENT_PACKETS,
            AppConfig.PREF_FRAGMENT_LENGTH,
            AppConfig.PREF_FRAGMENT_INTERVAL,
            AppConfig.PREF_FRAGMENT_MAXSPLIT,
            AppConfig.PREF_FRAGMENT_UDP_NOISE,
            AppConfig.PREF_TCP_FAST_OPEN,
        ).forEach { key ->
            assertFalse(key, SettingsChangeManager.requiresRestart(key))
        }
    }

    @Test
    fun anUnknownKeyDoesNotRestart() {
        assertFalse(SettingsChangeManager.requiresRestart("pref_not_a_runtime_key"))
    }
}

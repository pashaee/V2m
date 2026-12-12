package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ME-14: the "apply on next start" flags survive a UI-process death and are consumed exactly once.
 *
 * The flags are also bookkeeping, so they must never travel in a backup.
 */
class SettingsFlagTest {

    @Before
    fun clearFlags() {
        // Drain anything a previous test (or a real app run in the same JVM) left behind.
        SettingsChangeManager.consumeRestartService()
        SettingsChangeManager.consumeSetupGroupTab()
    }

    @Test
    fun theRestartFlagIsConsumedExactlyOnce() {
        SettingsChangeManager.makeRestartService()
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertFalse(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun theTabRefreshFlagIsConsumedExactlyOnce() {
        SettingsChangeManager.makeSetupGroupTab()
        assertTrue(SettingsChangeManager.consumeSetupGroupTab())
        assertFalse(SettingsChangeManager.consumeSetupGroupTab())
    }

    @Test
    fun aRuntimeSettingRequestsARestart() {
        SettingsChangeManager.notifySettingChanged(AppConfig.PREF_VPN_MTU)
        assertTrue(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun anUnrelatedSettingDoesNotRestartTheCore() {
        SettingsChangeManager.notifySettingChanged("pref_not_a_runtime_key")
        assertFalse(SettingsChangeManager.consumeRestartService())
        // The UI refresh still happens.
        assertTrue(SettingsChangeManager.consumeSetupGroupTab())
    }

    @Test
    fun thePendingFlagsAreBookkeepingAndNeverExported() {
        assertFalse(BackupManager.exportsSetting("pending_restart_service"))
        assertFalse(BackupManager.exportsSetting("pending_setup_group_tab"))
    }
}

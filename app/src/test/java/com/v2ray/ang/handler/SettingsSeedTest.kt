package com.v2ray.ang.handler

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-09: install-time work runs once per install (in any process) and an empty ruleset list stays empty.
 */
class SettingsSeedTest {

    @Test
    fun freshInstallNeedsMigration() {
        assertTrue(MigrationState.needsMigration(null))
        assertTrue(MigrationState.needsMigration(0))
        assertFalse(MigrationState.needsMigration(MigrationState.CURRENT_VERSION))
        // A marker from a future build must not trigger a downgrade migration.
        assertFalse(MigrationState.needsMigration(MigrationState.CURRENT_VERSION + 5))
    }

    @Test
    fun rulesetsAreSeededExactlyOnce() {
        assertTrue(MigrationState.needsRulesetSeed(null))
        assertFalse(MigrationState.needsRulesetSeed(true))
    }

    @Test
    fun bookkeepingKeysAreNeverExported() {
        // Restoring must not mark the target device as migrated / seeded, nor import another device's verdicts.
        assertFalse(BackupManager.exportsSetting(MigrationState.KEY_MIGRATION_VERSION))
        assertFalse(BackupManager.exportsSetting(MigrationState.KEY_RULESETS_INITIALISED))
        assertFalse(BackupManager.exportsSetting("core-cap-dns-query-strategy"))
        assertFalse(BackupManager.exportsSetting("core-cap-vless-udp443"))
        assertFalse(BackupManager.exportsSetting("v2m_start_time"))
        assertFalse(BackupManager.exportsSetting("v2m_start_elapsed"))
        assertFalse(BackupManager.exportsSetting("v2m_start_boot_count"))
    }

    @Test
    fun userSettingsAreExported() {
        assertTrue(BackupManager.exportsSetting(com.v2ray.ang.AppConfig.PREF_REMOTE_DNS))
        assertTrue(BackupManager.exportsSetting(com.v2ray.ang.AppConfig.PREF_MUX_ENABLED))
        assertTrue(BackupManager.exportsSetting(com.v2ray.ang.AppConfig.PREF_PER_APP_PROXY_SET))
    }
}

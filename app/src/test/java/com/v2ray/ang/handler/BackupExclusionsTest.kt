package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CapabilityKeyCodec
import com.v2ray.ang.core.ConnectionTimer
import com.v2ray.ang.core.DaemonStatusPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pre-upload audit §3.5 (backup exclusions): a backup must carry user intent only.
 *
 * Runtime bookkeeping (the connection timer, the daemon's "I am running" claim), device-local notices, migration
 * markers and per-core capability verdicts must never travel: a restore that carried them would mark a fresh device
 * as already migrated, show another device's banner, or inherit a verdict learned against a different `libgojni.so`.
 */
class BackupExclusionsTest {

    @Test
    fun runtimeTimerKeysNeverLeaveTheDevice() {
        listOf(
            ConnectionTimer.KEY_START_TIME,
            ConnectionTimer.KEY_START_ELAPSED,
            ConnectionTimer.KEY_START_BOOT_COUNT,
        ).forEach { key -> assertFalse(key, BackupManager.exportsSetting(key)) }
    }

    @Test
    fun theDaemonClaimAndRuntimeNoticesStayLocal() {
        listOf(
            DaemonStatusPolicy.KEY_CLAIMED_RUNNING,
            AppConfig.PREF_DNS_HIJACK_SKIPPED,
        ).forEach { key -> assertFalse(key, BackupManager.exportsSetting(key)) }
    }

    @Test
    fun migrationMarkersAndCapabilityVerdictsStayLocal() {
        assertFalse(BackupManager.exportsSetting(MigrationState.KEY_MIGRATION_VERSION))
        assertFalse(BackupManager.exportsSetting(AppConfig.PREF_APP_LOCALE_MIGRATED))
        CapabilityKeyCodec.ALL.forEach { name ->
            val key = CapabilityKeyCodec.key("26.3.27", name)
            assertFalse(key, BackupManager.exportsSetting(key))
        }
    }

    @Test
    fun theProvisionedTaskerTokenStaysLocal() {
        // The token is provisioned per device by the plugin editor; importing another device's token would let a
        // stale bundle drive this tunnel.
        assertFalse(BackupManager.exportsSetting(AppConfig.PREF_TASKER_TOKEN))
    }

    @Test
    fun userIntentStillTravels() {
        listOf(
            AppConfig.PREF_QUIC_POLICY,
            AppConfig.PREF_TELEGRAM_ROUTING,
            AppConfig.PREF_TUNING_PRESET,
            AppConfig.PREF_VPN_MTU,
        ).forEach { key -> assertTrue(key, BackupManager.exportsSetting(key)) }
    }
}

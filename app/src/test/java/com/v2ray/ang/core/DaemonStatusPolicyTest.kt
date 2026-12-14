package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ME-007: a leftover claim is not trusted after the daemon process died; unknown liveness is "not running". */
class DaemonStatusPolicyTest {

    @Test
    fun aClaimIsOnlyValidWhileTheDaemonProcessIsAlive() {
        assertTrue(DaemonStatusPolicy.isRunning(claimed = true, processAlive = true))
        assertFalse(DaemonStatusPolicy.isRunning(claimed = true, processAlive = false))
        assertFalse(DaemonStatusPolicy.isRunning(claimed = false, processAlive = true))
    }

    @Test
    fun aClaimWithoutAProcessIsCleared() {
        assertTrue(DaemonStatusPolicy.shouldClearStaleClaim(claimed = true, processAlive = false))
        assertFalse(DaemonStatusPolicy.shouldClearStaleClaim(claimed = true, processAlive = true))
        assertFalse(DaemonStatusPolicy.shouldClearStaleClaim(claimed = false, processAlive = false))
    }

    @Test
    fun unknownLivenessNeverEnablesTheDirectFallback() {
        assertFalse(DaemonStatusPolicy.isKnownRunning(null, true))
        assertFalse(DaemonStatusPolicy.isKnownRunning(true, null))
        assertFalse(DaemonStatusPolicy.isKnownRunning(null, null))
        assertTrue(DaemonStatusPolicy.isKnownRunning(true, true))
    }

    @Test
    fun theClaimKeyIsNotPartOfTheBackup() {
        assertFalse(com.v2ray.ang.handler.BackupManager.exportsSetting(DaemonStatusPolicy.KEY_CLAIMED_RUNNING))
    }
}

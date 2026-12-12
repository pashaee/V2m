package com.v2ray.ang.handler

/**
 * Markers that make install-time work idempotent across the three processes.
 *
 * HI-09: `AngApplication.onCreate` runs in the UI process, the daemon and `:bg`, so init/migrations used to be
 * attempted three times per start. A version marker (written under the MMKV lock) makes them run once per
 * install, and a separate "rulesets seeded" marker keeps an empty ruleset list empty instead of resurrecting
 * the defaults on the next start.
 *
 * Both keys are internal bookkeeping: they are never exported (see `BackupManager.exportsSetting`) so a
 * restore cannot pretend the target device has already migrated.
 */
internal object MigrationState {

    const val CURRENT_VERSION = 1

    const val KEY_MIGRATION_VERSION = "migration_version"
    const val KEY_RULESETS_INITIALISED = "routing_rulesets_initialised"

    fun needsMigration(storedVersion: Int?): Boolean = (storedVersion ?: 0) < CURRENT_VERSION

    /** @param initialised stored marker; a missing marker means "never seeded" */
    fun needsRulesetSeed(initialised: Boolean?): Boolean = initialised != true
}

package com.v2ray.ang.core

import com.v2ray.ang.handler.BackupSettings

/**
 * LO-002: "missing" and "explicitly false" are different for `startOnBoot`.
 *
 * An old/legacy envelope that predates the field must not silently disable auto-start on the target
 * device; only a value actually present in the backup may write the setting. The field is nullable
 * for exactly that reason.
 */
internal object BackupSettingsPolicy {

    /** Returns the value to write, or `null` when the backup carries no opinion. */
    fun startOnBootToWrite(startOnBoot: Boolean?): Boolean? = startOnBoot

    /** True when a restore must touch the target's boot setting. */
    fun writesStartOnBoot(settings: BackupSettings): Boolean = settings.startOnBoot != null
}

package com.v2ray.ang.core

/**
 * Battery/radio-aware scheduling of exploration probes (C3, P2).
 *
 * The engine's own rules ([TuningPolicy]) already enforce dwell, cooldown and an hourly budget. This layer adds the
 * environment: a probe is a *deliberate* reload, so it must never run while the device is in doze, on a low battery
 * or with the screen off — that is exactly the situation where a background reload is invisible to the user and only
 * shows up as "the VPN is draining my battery".
 *
 * Pure: the caller supplies the environment, so the whole policy is JVM-testable and the Android bits stay thin.
 */
internal object ProbeScheduler {

    /** What the device looks like right now. */
    data class Environment(
        val batteryOk: Boolean = true,
        val dozing: Boolean = false,
        val screenOn: Boolean = true,
        /** A handover is being handled; reloading now would race it (HI-02). */
        val handoverInProgress: Boolean = false,
        /** The user is stopping the tunnel (HI-10). */
        val stopping: Boolean = false,
        /**
         * Whether the MTU can actually be written in this run mode.
         *
         * `CoreConfigManager` writes it only into the Xray `tun` inbound (`needTun()`); the HEV and root paths read
         * the stored setting in their own YAML and the VpnService interface keeps the value it was established with.
         * A probe on those paths would reload the core, spend budget and record a "success" for a value nothing
         * applied, so it is not offered at all. The Android host decides the flag
         * (`SettingsManager.isVpnMode() && !isUsingHevTun() && !isRootMode()`).
         */
        val mtuWritable: Boolean = true,
    ) {
        /** True when exploration is allowed at all. */
        val permitsProbing: Boolean
            get() = batteryOk && !dozing && screenOn && !handoverInProgress && !stopping
    }

    /** A probe the caller should execute (one parameter, one value). */
    data class Plan(val param: TuningPolicy.Param, val value: String)

    /**
     * Returns the single probe to run, or `null`.
     *
     * @param verdict strict, version-keyed capability verdict (`true` only when proven)
     */
    fun plan(
        record: TuningPolicy.Record,
        mode: TuningPolicy.Mode,
        now: Long,
        environment: Environment,
        verdict: (String) -> Boolean,
        currentValue: (TuningPolicy.Param) -> String? = { null },
    ): Plan? {
        if (!environment.permitsProbing) return null
        val probe = TuningPolicy.nextProbe(
            record,
            mode,
            now,
            verdict,
            currentValue = currentValue,
            writable = { param -> param != TuningPolicy.Param.MTU || environment.mtuWritable },
        ) ?: return null
        return Plan(probe.first, probe.second)
    }

    /** Why no probe is scheduled; used for the diagnostic screen and the log line. */
    fun explain(record: TuningPolicy.Record, mode: TuningPolicy.Mode, now: Long, environment: Environment): String =
        when {
            environment.stopping -> "the user is stopping the tunnel"
            environment.handoverInProgress -> "a network handover is in progress"
            environment.dozing -> "the device is dozing"
            !environment.screenOn -> "the screen is off"
            !environment.batteryOk -> "the battery is low"
            !TuningPolicy.isAdaptive(mode) -> "the preset is $mode"
            TuningPolicy.isProbingHalted(record, now) -> "the record is DEGRADED after a failure (hold window)"
            record.lastChangeAt > 0 && now - record.lastChangeAt < TuningPolicy.dwellMs(mode) -> "dwell window"
            record.probesThisHour >= TuningPolicy.budgetPerHour(mode) -> "hourly probe budget used"
            !environment.mtuWritable -> "MTU tuning is disabled in this run mode (HEV/root/proxy-only)"
            else -> "no parameter left to explore"
        }
}

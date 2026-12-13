package com.v2ray.ang.core

/**
 * The adaptive per-network tuning engine, as a pure state machine.
 *
 * **Why per network:** Iranian mobile conditions differ by operator, city and hour — a single "best" MTU/keepalive
 * tuned in one place is wrong somewhere else. So the app starts from a conservative baseline that is safe
 * everywhere and only ever *improves* it one parameter at a time, remembering what worked **for that network** and
 * rolling back on failure.
 *
 * Invariants this class enforces (asserted by `AdaptiveSafetyTest`):
 * 1. exactly one parameter is explored per probe,
 * 2. a probe never happens before [DWELL_MS] after the previous change, inside the cooldown of a demoted value, or
 *    beyond the hourly budget,
 * 3. a failed value is demoted for [DEMOTE_HOLD_MS] and never retried on that network in the meantime,
 * 4. a parameter whose capability the core has not **proven** (version-keyed) is never explored,
 * 5. the banned knobs (fragment/finalmask/UDP noise) are not part of [Param] at all — there is nothing to explore.
 *
 * Pure and time-injected: every function takes `now`, so the tests drive days of behaviour in microseconds.
 */
internal object TuningPolicy {

    const val DWELL_MS = 60_000L
    const val COOLDOWN_MS = 15 * 60_000L
    const val DEMOTE_HOLD_MS = 6 * 60 * 60_000L
    const val HOUR_MS = 60 * 60_000L

    /** Successes needed before a value is kept with high confidence. */
    const val CONFIDENCE_TARGET = 2

    enum class Mode {
        /** Conservative baseline + scheduled exploration (the default). */
        AUTO,

        /** Baseline only; the engine never probes. */
        CONSERVATIVE,

        /** Same rules, larger budget and shorter dwell. */
        AGGRESSIVE,

        /** The user pins values per network; the engine does not probe. */
        MANUAL,
    }

    enum class State { CONSERVATIVE, PROBING, TUNED, DEGRADED }

    /**
     * Parameters the engine may explore.
     *
     * Deliberately *not* here: fragment, finalmask, UDP noise, TFO, MPTCP, ECH, early data, allowInsecure. Those are
     * either banned outright or global invariants ([TransportInvariantPolicy]).
     */
    enum class Param(val capability: String?) {
        MTU(null),
        KEEPALIVE_IDLE(null),
        KEEPALIVE_INTERVAL(null),
        HANDSHAKE_TIMEOUT(null),
        CONN_IDLE(null),
        MUX_LIGHT("mux-xudp"),
        MUX_BULK("mux-xudp"),
        CONGESTION("congestion-bbr"),
        FAKE_DNS(null),
        // AETHER_MODE is intentionally absent: Aether is user-triggered only (see AetherRoutingPolicy); the engine
        // may never explore h2/h3 or spawn the Aether core.
    }

    /** The safe floor: works on a lossy, MTU-blackholed, DNS-poisoned, ICMP-filtered mobile network. */
    data class Baseline(
        val mtu: Int = 1280,
        val keepaliveIdle: Int = 20,
        val keepaliveInterval: Int = 10,
        val handshakeTimeout: Int = 8,
        val connIdle: Int = 90,
        val muxLight: Int = 4,
        val muxBulk: Int = 0,
        val congestion: String = "cubic",
        val fakeDns: Boolean = false,
    )

    data class Demoted(val value: String, val until: Long)

    data class Record(
        val networkKey: String,
        val state: State = State.CONSERVATIVE,
        val values: Map<Param, String> = emptyMap(),
        val demoted: Map<Param, Demoted> = emptyMap(),
        val confidence: Int = 0,
        val lastVerified: Long = 0,
        val failureCount: Int = 0,
        val probesThisHour: Int = 0,
        val hourBucket: Long = 0,
        val lastChangeAt: Long = 0,
    )

    /** Candidate values per parameter, ordered from the safest improvement outwards. */
    fun candidates(param: Param): List<String> = when (param) {
        Param.MTU -> listOf("1400", "1500")
        Param.KEEPALIVE_IDLE -> listOf("30", "45")
        Param.KEEPALIVE_INTERVAL -> listOf("15", "5")
        Param.HANDSHAKE_TIMEOUT -> listOf("10", "12")
        Param.CONN_IDLE -> listOf("120", "180")
        Param.MUX_LIGHT -> listOf("6", "8")
        Param.MUX_BULK -> listOf("2", "4")
        Param.CONGESTION -> listOf("bbr")
        Param.FAKE_DNS -> listOf("true")
    }

    fun budgetPerHour(mode: Mode): Int = when (mode) {
        Mode.AUTO -> 6
        Mode.AGGRESSIVE -> 12
        Mode.CONSERVATIVE, Mode.MANUAL -> 0
    }

    fun dwellMs(mode: Mode): Long = if (mode == Mode.AGGRESSIVE) DWELL_MS / 2 else DWELL_MS

    /** Baseline values as strings, so they can be merged with learned ones. */
    fun baselineValues(baseline: Baseline = Baseline()): Map<Param, String> = mapOf(
        Param.MTU to baseline.mtu.toString(),
        Param.KEEPALIVE_IDLE to baseline.keepaliveIdle.toString(),
        Param.KEEPALIVE_INTERVAL to baseline.keepaliveInterval.toString(),
        Param.HANDSHAKE_TIMEOUT to baseline.handshakeTimeout.toString(),
        Param.CONN_IDLE to baseline.connIdle.toString(),
        Param.MUX_LIGHT to baseline.muxLight.toString(),
        Param.MUX_BULK to baseline.muxBulk.toString(),
        Param.CONGESTION to baseline.congestion,
        Param.FAKE_DNS to baseline.fakeDns.toString(),
    )

    /**
     * The values to emit right now: baseline overridden by learned ones, with demoted values dropped.
     *
     * In [Mode.CONSERVATIVE] and [Mode.MANUAL] nothing learned is applied — "turn adaptation off" must be a real,
     * immediate return to the floor.
     */
    fun effectiveValues(
        record: Record,
        mode: Mode,
        baseline: Baseline = Baseline(),
    ): Map<Param, String> {
        if (mode == Mode.CONSERVATIVE || mode == Mode.MANUAL) return baselineValues(baseline)
        val base = baselineValues(baseline).toMutableMap()
        record.values.forEach { (param, value) ->
            val held = record.demoted[param]
            if (held != null && held.value == value) return@forEach
            base[param] = value
        }
        return base
    }

    /**
     * Whether a parameter may be explored at all: its capability must be **proven** for the running core version.
     *
     * @param verdict function returning `true` only for a supported verdict (`null` = never tried = not allowed)
     */
    fun isAllowed(param: Param, verdict: (String) -> Boolean): Boolean {
        val capability = param.capability ?: return true
        return verdict(capability)
    }

    /** Whether the engine may probe at all right now (mode, dwell, budget, battery policy). */
    fun canProbe(record: Record, mode: Mode, now: Long, batteryOk: Boolean = true): Boolean {
        if (mode == Mode.CONSERVATIVE || mode == Mode.MANUAL) return false
        if (!batteryOk) return false
        if (isProbingHalted(record)) return false
        if (record.lastChangeAt > 0 && now - record.lastChangeAt < dwellMs(mode)) return false
        return probesInBucket(record, now) < budgetPerHour(mode)
    }

    /**
     * The single parameter to explore next, or `null` when there is nothing left to try.
     *
     * Candidates are skipped when demoted (still inside [DEMOTE_HOLD_MS]) or already applied. The order is stable so
     * a demote does not reshuffle everything and cause a probe storm.
     */
    fun nextProbe(
        record: Record,
        mode: Mode,
        now: Long,
        verdict: (String) -> Boolean,
        baseline: Baseline = Baseline(),
    ): Pair<Param, String>? {
        if (!canProbe(record, mode, now)) return null
        Param.entries.forEach { param ->
            if (!isAllowed(param, verdict)) return@forEach
            // A parameter that already holds an accepted value is *settled*: exploring it again would make the
            // engine ping-pong between its two candidates forever (caught by AdaptiveSafetyTest).
            if (record.values.containsKey(param)) return@forEach
            val held = record.demoted[param]
            if (held != null && now < held.until) return@forEach
            val next = candidates(param).firstOrNull { it != held?.value } ?: return@forEach
            return param to next
        }
        return null
    }

    /** A probe was accepted: keep the value, raise confidence, reset the failure streak. */
    fun onProbeSuccess(record: Record, param: Param, value: String, now: Long): Record = record.copy(
        values = record.values + (param to value),
        demoted = record.demoted - param,
        confidence = (record.confidence + 1).coerceAtMost(100),
        failureCount = 0,
        lastVerified = now,
        lastChangeAt = now,
        probesThisHour = probesInBucket(record, now) + 1,
        hourBucket = hourBucket(now),
        state = if (record.confidence + 1 >= CONFIDENCE_TARGET) State.TUNED else State.PROBING,
    )

    /**
     * A probe failed: demote the value (for [DEMOTE_HOLD_MS]) and fall back to the previous effective value.
     *
     * After [CONFIDENCE_TARGET] consecutive failures the record is DEGRADED, which the UI surfaces and which stops
     * further probing until a success or a manual reset.
     */
    fun onProbeFailure(record: Record, param: Param, value: String, now: Long): Record {
        val failures = record.failureCount + 1
        return record.copy(
            values = record.values - param,
            demoted = record.demoted + (param to Demoted(value, now + DEMOTE_HOLD_MS)),
            confidence = (record.confidence - 1).coerceAtLeast(0),
            failureCount = failures,
            lastChangeAt = now,
            probesThisHour = probesInBucket(record, now) + 1,
            hourBucket = hourBucket(now),
            state = if (failures >= CONFIDENCE_TARGET) State.DEGRADED else State.CONSERVATIVE,
        )
    }

    /** A watchdog signal (stall, CF error spike, TTFB spike) on an unchanged config: degrade, do not probe. */
    fun onWatchdogFailure(record: Record, now: Long): Record = record.copy(
        failureCount = record.failureCount + 1,
        confidence = (record.confidence - 1).coerceAtLeast(0),
        state = State.DEGRADED,
        lastChangeAt = now,
    )

    /** Manual reset of one network (diagnostic screen). */
    fun reset(record: Record): Record = Record(networkKey = record.networkKey)

    // ── Presets (user-facing) ───────────────────────────────────────────────────────────────────────────────────

    const val PRESET_IRAN_AUTO = "iran-mobile-auto"
    const val PRESET_CONSERVATIVE = "conservative"
    const val PRESET_AGGRESSIVE = "aggressive"
    const val PRESET_MANUAL = "manual"

    val PRESETS = listOf(PRESET_IRAN_AUTO, PRESET_CONSERVATIVE, PRESET_AGGRESSIVE, PRESET_MANUAL)

    /**
     * Maps a stored preset string to a mode.
     *
     * Unknown/blank input falls back to the default preset — never to "aggressive": a corrupted setting must not
     * make the app explore more.
     */
    fun modeOf(preset: String?): Mode = when (preset?.trim()?.lowercase()) {
        PRESET_CONSERVATIVE -> Mode.CONSERVATIVE
        PRESET_AGGRESSIVE -> Mode.AGGRESSIVE
        PRESET_MANUAL -> Mode.MANUAL
        else -> Mode.AUTO
    }

    /** True when the engine may move away from the conservative baseline. */
    fun isAdaptive(mode: Mode): Boolean = mode == Mode.AUTO || mode == Mode.AGGRESSIVE


    /** True when the watchdog must stop probing until something succeeds. */
    fun isProbingHalted(record: Record): Boolean = record.state == State.DEGRADED

    fun hourBucket(now: Long): Long = now / HOUR_MS

    private fun probesInBucket(record: Record, now: Long): Int =
        if (record.hourBucket == hourBucket(now)) record.probesThisHour else 0
}

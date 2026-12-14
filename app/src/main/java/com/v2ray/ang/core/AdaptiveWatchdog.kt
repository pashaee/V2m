package com.v2ray.ang.core

/**
 * Turns live metrics into the only two decisions the engine needs (C3/P2.4, F4): keep exploring, or demote.
 *
 * The signals are the ones a mobile link actually produces, and each one has a cheap, non-invasive source — no
 * per-packet work in Kotlin:
 *
 * | signal | source | produced today? |
 * |---|---|---|
 * | connection success rate | core start outcomes + real-ping attempts ([AdaptiveSignals.recordConnect]) | **yes** |
 * | TTFB | the real-ping delay of the selected profile ([AdaptiveSignals.recordProbe]) | **yes** |
 * | stall | an active link that moved no bytes for [Thresholds.stalledMs] ([AdaptiveSignals.stallMs]) | **yes** |
 * | loss proxy | the failure share of those delay probes ([AdaptiveSignals.recordProbe]) | **yes** |
 * | core start failures | the start path (a start that fails twice is not a tuning problem, it is a broken value) | yes |
 * | CF error class | 1015/403/1020/521/522/524 counted from the core log | **no** |
 *
 * A field with no measurement is `null` — "not measured", never `0` or `100`. A missing signal must not be read as
 * success, and a sample that measured nothing must not refresh [TuningPolicy.Record.lastVerified] as if a healthy
 * window had been observed. The CF error class is still the one honest gap (recorded in the phase report).
 *
 * Any measured breach demotes the last changed parameter and degrades the record: a stall or an error spike means
 * the last value is *worse*, not that the next probe should be tried.
 */
internal object AdaptiveWatchdog {

    data class Metrics(
        /** Share of successful attempts in the window; `null` = not measured. */
        val successRatePct: Int? = null,
        /** Time to first byte of the probe target; `null` = not measured. */
        val ttfbMs: Long? = null,
        /** How long an *active* request moved no bytes; `null` = not measured (never inferred from silence). */
        val stalledMs: Long? = null,
        /** Consecutive core start failures. `0` is a real, observable value. */
        val startFailures: Int = 0,
        /** Share of failed delay probes in the window (loss proxy); `null` = not measured. */
        val lossPct: Int? = null,
        /** CF error class count in the window; `null` = not measured. */
        val cfErrors: Int? = null,
    ) {
        /** True when at least one threshold-bearing signal was actually measured. */
        val hasSignal: Boolean
            get() = successRatePct != null || ttfbMs != null || stalledMs != null ||
                    lossPct != null || cfErrors != null

        companion object {
            /** Nothing was measured: not a healthy window and not a failure. */
            val UNKNOWN = Metrics()

            /** A window that was measured and found clean (used by tests and by an explicit quiet sample). */
            val HEALTHY = Metrics(successRatePct = 100, ttfbMs = 0, stalledMs = 0, lossPct = 0, cfErrors = 0)
        }
    }

    data class Thresholds(
        val minSuccessRatePct: Int = 85,
        val maxTtfbMs: Long = 2_500,
        val stalledMs: Long = 15_000,
        val maxStartFailures: Int = 1,
        val maxLossPct: Int = 25,
        val maxCfErrors: Int = 3,
    )

    enum class Signal { OK, DEMOTE }

    /** Evaluates one window. The first breached threshold wins; the reason is returned for the log. */
    fun evaluate(metrics: Metrics, thresholds: Thresholds = Thresholds()): Pair<Signal, String?> = when {
        metrics.startFailures > thresholds.maxStartFailures ->
            Signal.DEMOTE to "core start failed ${metrics.startFailures}x"

        metrics.stalledMs != null && metrics.stalledMs >= thresholds.stalledMs ->
            Signal.DEMOTE to "no bytes for ${metrics.stalledMs}ms"

        metrics.successRatePct != null && metrics.successRatePct < thresholds.minSuccessRatePct ->
            Signal.DEMOTE to "success rate ${metrics.successRatePct}%"

        metrics.ttfbMs != null && metrics.ttfbMs > thresholds.maxTtfbMs ->
            Signal.DEMOTE to "TTFB ${metrics.ttfbMs}ms"

        metrics.lossPct != null && metrics.lossPct > thresholds.maxLossPct ->
            Signal.DEMOTE to "probe loss ${metrics.lossPct}%"

        metrics.cfErrors != null && metrics.cfErrors > thresholds.maxCfErrors ->
            Signal.DEMOTE to "CF errors ${metrics.cfErrors} in the window"

        else -> Signal.OK to null
    }

    /**
     * Folds one window into the record.
     *
     * A demote is applied through [TuningPolicy.onWatchdogFailure] (which sets DEGRADED and stops probing), and a
     * healthy window is only used to *confirm* the current values — it never advances the engine on its own, because
     * "nothing broke" is not evidence that the last probe helped. A window with **no measured signal** changes
     * nothing at all: treating silence as a confirmation is what makes an idle phone look healthy.
     */
    fun apply(
        record: TuningPolicy.Record,
        metrics: Metrics,
        now: Long,
        thresholds: Thresholds = Thresholds(),
    ): Pair<TuningPolicy.Record, Signal> {
        val (signal, _) = evaluate(metrics, thresholds)
        return when {
            signal == Signal.DEMOTE -> TuningPolicy.onWatchdogFailure(record, now) to Signal.DEMOTE
            metrics.hasSignal -> record.copy(lastVerified = now) to Signal.OK
            else -> record to Signal.OK
        }
    }
}

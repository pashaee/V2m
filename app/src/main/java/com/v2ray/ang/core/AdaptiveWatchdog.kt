package com.v2ray.ang.core

/**
 * Turns live metrics into the only two decisions the engine needs (C3/P2.4): keep exploring, or demote.
 *
 * The signals are the ones a mobile link actually produces, and each one has a cheap, non-invasive source — no
 * per-packet work in Kotlin:
 *
 * | signal | source |
 * |---|---|
 * | connection success rate | share of failed `measureOutboundDelay` / connect attempts in the window |
 * | TTFB | the delay measurement itself |
 * | stall | an active connection that moved no bytes for [Thresholds.stalledMs] |
 * | core start failures | the start path (a start that fails twice is not a tuning problem, it is a broken value) |
 * | CF error class | 1015/403/1020/521/522/524 counted from the core log |
 *
 * Any breach demotes the last changed parameter and degrades the record: a stall or an error spike means the last
 * value is *worse*, not that the next probe should be tried.
 */
internal object AdaptiveWatchdog {

    data class Metrics(
        val successRatePct: Int = 100,
        val ttfbMs: Long = 0,
        val stalledMs: Long = 0,
        val startFailures: Int = 0,
        val cfErrors: Int = 0,
    ) {
        companion object {
            /** A window with nothing wrong: what the baseline run looks like. */
            val HEALTHY = Metrics()
        }
    }

    data class Thresholds(
        val minSuccessRatePct: Int = 85,
        val maxTtfbMs: Long = 2_500,
        val stalledMs: Long = 15_000,
        val maxStartFailures: Int = 1,
        val maxCfErrors: Int = 3,
    )

    enum class Signal { OK, DEMOTE }

    /** Evaluates one window. The first breached threshold wins; the reason is returned for the log. */
    fun evaluate(metrics: Metrics, thresholds: Thresholds = Thresholds()): Pair<Signal, String?> = when {
        metrics.startFailures > thresholds.maxStartFailures ->
            Signal.DEMOTE to "core start failed ${metrics.startFailures}x"

        metrics.stalledMs >= thresholds.stalledMs ->
            Signal.DEMOTE to "no bytes for ${metrics.stalledMs}ms"

        metrics.successRatePct < thresholds.minSuccessRatePct ->
            Signal.DEMOTE to "success rate ${metrics.successRatePct}%"

        metrics.ttfbMs > thresholds.maxTtfbMs ->
            Signal.DEMOTE to "TTFB ${metrics.ttfbMs}ms"

        metrics.cfErrors > thresholds.maxCfErrors ->
            Signal.DEMOTE to "CF errors ${metrics.cfErrors} in the window"

        else -> Signal.OK to null
    }

    /**
     * Folds one window into the record.
     *
     * A demote is applied through [TuningPolicy.onWatchdogFailure] (which sets DEGRADED and stops probing), and a
     * healthy window is only used to *confirm* the current values — it never advances the engine on its own, because
     * "nothing broke" is not evidence that the last probe helped.
     */
    fun apply(
        record: TuningPolicy.Record,
        metrics: Metrics,
        now: Long,
        thresholds: Thresholds = Thresholds(),
    ): Pair<TuningPolicy.Record, Signal> {
        val (signal, _) = evaluate(metrics, thresholds)
        return when (signal) {
            Signal.DEMOTE -> TuningPolicy.onWatchdogFailure(record, now) to Signal.DEMOTE
            Signal.OK -> record.copy(lastVerified = now) to Signal.OK
        }
    }
}

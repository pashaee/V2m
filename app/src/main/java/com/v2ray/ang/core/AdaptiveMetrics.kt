package com.v2ray.ang.core

/**
 * C3 wiring / F4: the live-metric seam between the (Android) collector and the pure coordinator.
 *
 * The collector is deliberately the *only* Android part: it samples cheap, already-available counters (outbound
 * traffic deltas, the core's start outcome, the real-ping result) and the pure window arithmetic lives in
 * [AdaptiveSignals]. No per-packet Kotlin is involved. Tests inject a fake source.
 *
 * F4: the collector now produces all four owner-requested signals (TTFB, stall, success rate and a probe-loss
 * proxy); a signal that was not measured stays `null` and is never read as zero. [AdaptiveSample.NONE] therefore
 * carries [AdaptiveWatchdog.Metrics.UNKNOWN], not a "healthy" window — an absent sample must not confirm anything.
 *
 * @param observingProbe `true` only while the engine has a value under observation (a deliberate reload just
 *        happened, so traffic is *expected*). The stall signal is attached only then: a phone that is simply idle
 *        (screen on, user reading) has no outstanding request and must never look like a stall.
 */
internal data class AdaptiveSample(
    val watchdog: AdaptiveWatchdog.Metrics,
    /** Bytes moved since the previous sample; 0 means "no evidence of live traffic". */
    val bytes: Long,
    /** True only when the device is actually carrying traffic (needed before a probe may change anything). */
    val evidence: Boolean,
) {
    companion object {
        val NONE = AdaptiveSample(AdaptiveWatchdog.Metrics.UNKNOWN, bytes = 0, evidence = false)
    }
}

internal interface AdaptiveMetricsSource {
    fun sample(observingProbe: Boolean = false): AdaptiveSample
}

package com.v2ray.ang.core

/**
 * C3 wiring: the live-metric seam between the (Android) collector and the pure coordinator.
 *
 * The collector is deliberately the *only* Android part: it samples cheap, already-available counters (outbound
 * traffic deltas and the core's start outcome). No per-packet Kotlin is involved. Tests inject a fake source.
 *
 * Phase 3: the collector produces **two** signals (the core's start outcome and a UID-level traffic delta); the other
 * watchdog fields stay `null` and are never read as zero. [AdaptiveSample.NONE] therefore carries
 * [AdaptiveWatchdog.Metrics.UNKNOWN], not a "healthy" window — an absent sample must not confirm anything.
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
    fun sample(): AdaptiveSample
}

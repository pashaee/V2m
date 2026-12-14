package com.v2ray.ang.core

import android.net.TrafficStats
import android.os.Process
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil

/**
 * F4: the real collector — the small, cheap bridge between what Android can observe and [AdaptiveWatchdog].
 *
 * It produces the four signals the owner asked for without any per-packet work:
 *
 * - **TTFB** and **loss proxy**: reported by the existing delay measurement of the *selected* profile
 *   ([onProbeResult]); a ping of another profile or a subscription sweep never counts.
 * - **success rate**: reported connection attempts ([onConnectAttempt]) — a core start is one attempt.
 * - **stall**: the UID byte counter is read once per engine tick; a session that *was* moving bytes and then went
 *   quiet for [AdaptiveWatchdog.Thresholds.stalledMs] is a stall ([AdaptiveSignals.stallMs]).
 *
 * The window itself is [AdaptiveSignals] (pure, JVM-tested). Every event writes one compact MMKV record — the
 * events are user-initiated and rare, so this is not a battery concern, and MMKV is opened in multi-process mode,
 * so the app process (real ping) and the daemon process (engine) see the same numbers.
 */
internal object AdaptiveMetricsCollector : AdaptiveMetricsSource {

    private val lock = Any()

    /** UID traffic counter at the previous tick; `-1` = no baseline yet. */
    private var lastByteCounter: Long = -1L

    /** When bytes were last seen moving in this session; `0` = never. */
    private var lastByteAt: Long = 0L

    /** One connection attempt of the tunnel (a core start), with its outcome. */
    fun onConnectAttempt(success: Boolean, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            save(AdaptiveSignals.recordConnect(load(), success, now))
        }
    }

    /**
     * One delay measurement. Only the profile the user selected is measured: a ping of another node (or of the whole
     * subscription) says nothing about the link the tunnel is using.
     */
    fun onProbeResult(guid: String?, delayMs: Long, now: Long = System.currentTimeMillis()) {
        val selected = runCatching { MmkvManager.getSelectServer() }.getOrNull()
        if (guid.isNullOrEmpty() || selected.isNullOrEmpty() || guid != selected) return
        synchronized(lock) {
            save(AdaptiveSignals.recordProbe(load(), delayMs, now))
        }
    }

    /** A new session or network: the byte baseline and the observation window both restart. */
    fun reset() {
        synchronized(lock) {
            lastByteCounter = -1L
            lastByteAt = 0L
            save(AdaptiveSignals.EMPTY)
        }
    }

    override fun sample(observingProbe: Boolean): AdaptiveSample {
        val now = System.currentTimeMillis()
        val current = byteCounter()
        val previous = lastByteCounter
        lastByteCounter = current
        if (previous < 0L || current < previous) {
            // No baseline (first tick after start/reset) or a counter reset: nothing measured, nothing confirmed.
            lastByteAt = 0L
            return AdaptiveSample(AdaptiveWatchdog.Metrics.UNKNOWN, bytes = 0, evidence = false)
        }
        val moved = current - previous
        if (moved > 0L) lastByteAt = now
        val metrics = synchronized(lock) { AdaptiveSignals.metrics(load(), now) }
            // The stall signal only exists while a probe is under observation: the app knows a request is
            // outstanding then. An idle-but-healthy phone has no outstanding request and must never be demoted.
            .copy(stalledMs = if (observingProbe) AdaptiveSignals.stallMs(now, lastByteAt, moved) else null)
        return AdaptiveSample(metrics, bytes = moved, evidence = moved > 0L)
    }

    private fun load(): AdaptiveSignals = runCatching {
        AdaptiveSignals.decode(MmkvManager.decodeSettingsString(AppConfig.PREF_ADAPTIVE_SIGNALS))
    }.getOrDefault(AdaptiveSignals.EMPTY)

    private fun save(signals: AdaptiveSignals) {
        runCatching { MmkvManager.encodeSettings(AppConfig.PREF_ADAPTIVE_SIGNALS, AdaptiveSignals.encode(signals)) }
            .onFailure { LogUtil.w(AppConfig.TAG, "Adaptive collector: could not persist the signal window", it) }
    }

    private fun byteCounter(): Long = runCatching {
        TrafficStats.getUidRxBytes(Process.myUid()).coerceAtLeast(0L) +
                TrafficStats.getUidTxBytes(Process.myUid()).coerceAtLeast(0L)
    }.getOrDefault(0L)
}

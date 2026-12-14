package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * F4: the pure arithmetic behind the real collector — a rolling observation window plus the watchdog metrics it
 * produces.
 *
 * The app cannot see packets (that would be per-packet Kotlin), but it *can* see the few events that matter:
 *
 * | signal | producer |
 * |---|---|
 * | connection success rate | core start outcomes + real-ping attempts ([recordConnect]) |
 * | TTFB | a successful delay measurement ([recordProbe]) |
 * | loss proxy | the failure share of those delay probes ([recordProbe]) |
 * | stall | [stallMs] — a link that *was* moving bytes and then went quiet |
 *
 * Every field is `null` until it has been measured often enough ([MIN_SAMPLES]); a missing signal is never `0` or
 * `100`. Time is injected, so the whole window is testable with a virtual clock.
 */
internal data class AdaptiveSignals(
    /** When the current window opened; `0` = no window yet. */
    val windowStart: Long = 0L,
    val attempts: Int = 0,
    val successes: Int = 0,
    val probeAttempts: Int = 0,
    val probeFailures: Int = 0,
    /** Last measured time-to-first-byte, in ms. */
    val ttfbMs: Long? = null,
    val ttfbAt: Long = 0L,
) {

    companion object {
        /** A rolling window; older failures must not decide the tuning of a link that has since recovered. */
        const val WINDOW_MS = 10 * 60_000L

        /** A TTFB older than this is stale and is reported as "not measured". */
        const val TTFB_TTL_MS = 10 * 60_000L

        /** Below this many samples a rate is noise; it is reported as `null` instead. */
        const val MIN_SAMPLES = 2

        val EMPTY = AdaptiveSignals()

        /** Opens a fresh window when [signals] is empty or has aged out. */
        fun roll(signals: AdaptiveSignals, now: Long): AdaptiveSignals =
            if (signals.windowStart <= 0L || now - signals.windowStart >= WINDOW_MS) {
                signals.copy(windowStart = now, attempts = 0, successes = 0, probeAttempts = 0, probeFailures = 0)
            } else {
                signals
            }

        /** One tunnel/connection attempt (a core start, a real ping) and its outcome. */
        fun recordConnect(signals: AdaptiveSignals, success: Boolean, now: Long): AdaptiveSignals {
            val rolled = roll(signals, now)
            return rolled.copy(
                attempts = rolled.attempts + 1,
                successes = rolled.successes + if (success) 1 else 0,
            )
        }

        /**
         * One delay probe of the *selected* profile. `delayMs <= 0` means the probe failed (the core returns -1),
         * which feeds the loss proxy and leaves the last good TTFB in place (it simply ages out).
         */
        fun recordProbe(signals: AdaptiveSignals, delayMs: Long, now: Long): AdaptiveSignals {
            val rolled = roll(signals, now)
            val success = delayMs > 0
            return rolled.copy(
                probeAttempts = rolled.probeAttempts + 1,
                probeFailures = rolled.probeFailures + if (success) 0 else 1,
                ttfbMs = if (success) delayMs else rolled.ttfbMs,
                ttfbAt = if (success) now else rolled.ttfbAt,
            )
        }

        /** The watchdog view of one window. Unmeasured signals stay `null`. */
        fun metrics(signals: AdaptiveSignals, now: Long): AdaptiveWatchdog.Metrics {
            val rolled = roll(signals, now)
            return AdaptiveWatchdog.Metrics(
                successRatePct = if (rolled.attempts >= MIN_SAMPLES) {
                    rolled.successes * 100 / rolled.attempts
                } else null,
                ttfbMs = rolled.ttfbMs?.takeIf { rolled.ttfbAt > 0L && now - rolled.ttfbAt <= TTFB_TTL_MS },
                lossPct = if (rolled.probeAttempts >= MIN_SAMPLES) {
                    rolled.probeFailures * 100 / rolled.probeAttempts
                } else null,
            )
        }

        /**
         * How long an *active* connection has moved no bytes.
         *
         * `null` when bytes are flowing, or when this session never carried traffic (an idle phone is not a stall).
         * The threshold defaults to the watchdog's own [AdaptiveWatchdog.Thresholds.stalledMs], so the two agree.
         *
         * The caller decides *whether* a request is outstanding: [AdaptiveMetricsCollector] attaches this value only
         * while the engine has a probe under observation (a deliberate reload just happened). Without that scope an
         * idle-but-healthy phone would look stalled, which is the false positive this signal exists to avoid.
         */
        fun stallMs(
            now: Long,
            lastByteAt: Long,
            movedBytes: Long,
            thresholdMs: Long = AdaptiveWatchdog.Thresholds().stalledMs,
        ): Long? {
            if (movedBytes > 0L || lastByteAt <= 0L) return null
            return (now - lastByteAt).takeIf { it >= thresholdMs }
        }

        fun encode(signals: AdaptiveSignals): String {
            val json = JsonObject()
            json.addProperty("w", signals.windowStart)
            json.addProperty("a", signals.attempts)
            json.addProperty("s", signals.successes)
            json.addProperty("pa", signals.probeAttempts)
            json.addProperty("pf", signals.probeFailures)
            signals.ttfbMs?.let { json.addProperty("t", it) }
            json.addProperty("ta", signals.ttfbAt)
            return json.toString()
        }

        /** Defensive decode: a malformed snapshot becomes [EMPTY] instead of throwing in the config path. */
        fun decode(raw: String?): AdaptiveSignals {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return EMPTY
            return try {
                val json = JsonParser.parseString(trimmed)
                if (!json.isJsonObject) return EMPTY
                val obj = json.asJsonObject
                AdaptiveSignals(
                    windowStart = obj.longOf("w"),
                    attempts = obj.intOf("a"),
                    successes = obj.intOf("s"),
                    probeAttempts = obj.intOf("pa"),
                    probeFailures = obj.intOf("pf"),
                    ttfbMs = obj.get("t")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() },
                    ttfbAt = obj.longOf("ta"),
                )
            } catch (e: Exception) {
                EMPTY
            }
        }

        private fun JsonObject.intOf(name: String): Int =
            get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: 0

        private fun JsonObject.longOf(name: String): Long =
            get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() } ?: 0L
    }
}

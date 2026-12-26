package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.v2ray.ang.extension.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * C3 wiring: the Android host of the adaptive engine.
 *
 * It runs in the daemon process next to the core, samples the real collector once per tick ([AdaptiveMetricsCollector]),
 * and executes the [AdaptiveTuningCoordinator]'s single step. **It never selects a node/transport** — the only
 * mutation it can make is a [TuningPolicy.Param] value in [NetworkTuningStore] followed by a config reload through the
 * existing prepare->swap path ([CoreServiceManager.reloadForTuning]).
 *
 * Conservative by construction: nothing is probed without live traffic evidence, and every reload passes the
 * battery/doze/screen/handover gate plus the 30 s rate limit.
 */
internal object AdaptiveTuningEngine {

    private const val TICK_MS = 30_000L

    /** A handover is still settling for this long; never reload into a storm. */
    private const val HANDOVER_SETTLE_MS = 10_000L

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var networkKey: String = NetworkIdentity.UNKNOWN

    @Volatile
    private var handoverAt: Long = 0L

    @Volatile
    private var startFailures: Int = 0

    @Volatile
    private var pending: AdaptiveTuningCoordinator.Pending? = null

    @Volatile
    private var gate: TuningApplyGate.State = TuningApplyGate.State()

    private var job: Job? = null

    /** Consecutive apply attempts that the reload path declined (usually a handover/stop race). */
    @Volatile
    private var applyFailures: Int = 0

    /** Do not retry an apply before this instant (bounded backoff after a declined/failed reload). */
    @Volatile
    private var retryAfter: Long = 0L

    fun start(context: Context) {
        appContext = context.applicationContext
        if (job?.isActive == true) return
        job = CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                delay(TICK_MS)
                runCatching { tick() }
                    .onFailure { LogUtil.w(AppConfig.TAG, "Adaptive engine tick failed", it) }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        pending = null
        NetworkTuningStore.clearPending()
    }

    /** Called after a successful core start: establish the network baseline and begin ticking. */
    fun onCoreStarted(context: Context) {
        appContext = context.applicationContext
        startFailures = 0
        applyFailures = 0
        retryAfter = 0L
        networkKey = NetworkEnvironment.currentKey(context)
        // F4: the collector owns the byte baseline and the signal window; a start is one successful attempt.
        AdaptiveMetricsCollector.reset()
        AdaptiveMetricsCollector.onConnectAttempt(success = true)
        start(context)
    }

    fun onStartFailure() {
        startFailures += 1
        AdaptiveMetricsCollector.onConnectAttempt(success = false)
    }

    /** Called on a real upstream change (NetworkMonitor) — pins die and the record scope follows the network. */
    fun onNetworkChanged(context: Context) {
        appContext = context.applicationContext
        networkKey = NetworkEnvironment.currentKey(context)
        handoverAt = System.currentTimeMillis()
        applyFailures = 0
        retryAfter = 0L
        DnsPinStore.invalidateAll()
        HttpUtil.clearDnsCache()
        pending = null
        NetworkTuningStore.clearPending()
        // F4: a new upstream means a new byte baseline and a fresh signal window.
        AdaptiveMetricsCollector.reset()
    }

    fun tick() {
        val ctx = appContext ?: return
        if (!SettingsManager.isAdaptiveTuningEnabled()) return
        if (!CoreServiceManager.isRunning()) return

        val now = System.currentTimeMillis()
        if (now < retryAfter) return
        val mode = SettingsManager.getTuningMode()
        val stopping = CoreServiceManager.isStoppingNow()
        val environment = NetworkEnvironment.environment(
            context = ctx,
            handoverInProgress = now - handoverAt < HANDOVER_SETTLE_MS,
            stopping = stopping,
            mtuWritable = mtuWritableNow(),
        )
        val step = AdaptiveTuningCoordinator.step(
            now = now,
            record = NetworkTuningStore.load(networkKey),
            mode = mode,
            environment = environment,
            sample = sample(),
            pending = pending,
            gate = gate,
            capabilityOk = NetworkTuningStore::capabilityVerdict,
            stopping = stopping,
            currentValue = { param -> currentEffectiveValue(ctx, mode, param) },
        )
        when (step) {
            AdaptiveTuningCoordinator.Step.Idle -> Unit

            is AdaptiveTuningCoordinator.Step.Demote -> {
                LogUtil.w(AppConfig.TAG, "Adaptive engine: demote (${step.reason})")
                NetworkTuningStore.recordWatchdog(networkKey, now)
                // F4: a broken link on this network also switches automatic fake DNS off here (and only here).
                NetworkTuningStore.demoteFakeDns(networkKey, now)
                pending = null
            }

            is AdaptiveTuningCoordinator.Step.Apply -> applyProbe(ctx, mode, step.request, now)

            is AdaptiveTuningCoordinator.Step.Resolve -> resolveProbe(now, step.success)
        }
    }

    private fun applyProbe(
        ctx: Context,
        mode: TuningPolicy.Mode,
        request: TuningApplyGate.Request,
        now: Long,
    ) {
        val adjusted = clampToLinkMtu(ctx, mode, request)
        if (adjusted == null) {
            LogUtil.i(AppConfig.TAG, "Adaptive engine: MTU ${request.value} is above the link hint; skipped")
            return
        }
        NetworkTuningStore.setPending(networkKey, adjusted.param, adjusted.value)
        val appliedAt = System.currentTimeMillis()
        if (!CoreServiceManager.reloadForTuning()) {
            NetworkTuningStore.clearPending()
            pending = null
            applyFailures += 1
            // A handover/stop can make reloadCore() decline; do not poison the record on a single transient skip.
            // Two consecutive declines are treated as a bad value and demoted.
            if (applyFailures >= 2) {
                NetworkTuningStore.recordFailure(networkKey, adjusted.param, adjusted.value, now)
                applyFailures = 0
            }
            retryAfter = appliedAt + 60_000L
            return
        }
        applyFailures = 0
        gate = TuningApplyGate.onApplied(gate, adjusted, appliedAt)
        pending = AdaptiveTuningCoordinator.Pending(
            param = adjusted.param,
            value = adjusted.value,
            appliedAt = appliedAt,
            generation = adjusted.generation,
            networkKey = networkKey,
        )
        LogUtil.i(
            AppConfig.TAG,
            "Adaptive engine: probing ${adjusted.param}=${adjusted.value} on ${NetworkIdentity.redact(networkKey)}"
        )
    }

    private fun resolveProbe(now: Long, success: Boolean) {
        val current = pending ?: return
        // A result that arrives after the scope moved must not be booked against the new network or a stopped tunnel.
        if (!AdaptiveTuningCoordinator.isResultCurrent(current, networkKey) || !CoreServiceManager.isRunning()) {
            pending = null
            NetworkTuningStore.clearPending()
            LogUtil.i(AppConfig.TAG, "Adaptive engine: stale probe result dropped (${current.param})")
            return
        }
        if (success) {
            NetworkTuningStore.recordSuccess(networkKey, current.param, current.value, now)
            LogUtil.i(AppConfig.TAG, "Adaptive engine: accepted ${current.param}=${current.value}")
        } else {
            NetworkTuningStore.recordFailure(networkKey, current.param, current.value, now)
            LogUtil.w(AppConfig.TAG, "Adaptive engine: demoted ${current.param}=${current.value}")
        }
        NetworkTuningStore.clearPending()
        pending = null
        if (!success) {
            // The demoted value is still live in the running core; revert now instead of waiting for an unrelated
            // reload. Declining here is harmless (the value is already out of the learned set).
            CoreServiceManager.reloadForTuning()
        }
    }

    /** Skip an MTU rung the link already forbids; null means "nothing to apply". */
    private fun clampToLinkMtu(
        ctx: Context,
        mode: TuningPolicy.Mode,
        request: TuningApplyGate.Request,
    ): TuningApplyGate.Request? {
        if (request.param != TuningPolicy.Param.MTU) return request
        val value = request.value.toIntOrNull() ?: return request
        val clamped = MtuProbePolicy.clampToHint(value, NetworkEnvironment.linkMtuHint(ctx))
        if (clamped == value) return request
        val current = NetworkTuningStore.valuesForBuild(networkKey, mode)[TuningPolicy.Param.MTU]?.toIntOrNull()
        if (current == clamped) return null
        return request.copy(value = clamped.toString())
    }

    /**
     * The value the **final config build** would emit for [param] right now.
     *
     * This is deliberately not the stored string: a candidate is a no-op only if it equals the value after the
     * default, the user's override and the clamp have been applied. Keeping this in sync with the builder is what
     * stops a probe like `KEEPALIVE_IDLE=30` from reloading the core when the effective default is already 30.
     * `null` means "not resolvable here"; the policy then falls back to its record-only behaviour.
     */
    private fun currentEffectiveValue(
        ctx: Context,
        mode: TuningPolicy.Mode,
        param: TuningPolicy.Param,
    ): String? {
        val learned = NetworkTuningStore.valuesForBuild(networkKey, mode)[param]

        fun configuredInt(key: String, default: Int, min: Int, max: Int, label: String): Int =
            CoreSettings.source.int(key = key, default = default, min = min, max = max, label = label)

        return when (param) {
            TuningPolicy.Param.KEEPALIVE_IDLE -> KeepAlivePolicy.idle(
                configured = configuredInt(
                    AppConfig.PREF_TCP_KEEPALIVE_IDLE,
                    KeepAlivePolicy.DEFAULT_IDLE_SECONDS,
                    KeepAlivePolicy.IDLE_RANGE.first,
                    KeepAlivePolicy.IDLE_RANGE.last,
                    "TCP keep-alive idle",
                ),
                tuned = learned?.toIntOrNull(),
            ).toString()

            TuningPolicy.Param.KEEPALIVE_INTERVAL -> KeepAlivePolicy.interval(
                configured = configuredInt(
                    AppConfig.PREF_TCP_KEEPALIVE_INTERVAL,
                    KeepAlivePolicy.DEFAULT_INTERVAL_SECONDS,
                    KeepAlivePolicy.INTERVAL_RANGE.first,
                    KeepAlivePolicy.INTERVAL_RANGE.last,
                    "TCP keep-alive interval",
                ),
                tuned = learned?.toIntOrNull(),
            ).toString()

            TuningPolicy.Param.MTU -> {
                val base = SettingsManager.getVpnMtu()
                val tuned = learned?.toIntOrNull()
                (if (tuned == null) base else MtuProbePolicy.clampToHint(tuned, NetworkEnvironment.linkMtuHint(ctx)))
                    .toString()
            }

            TuningPolicy.Param.CONN_IDLE -> (
                    learned?.toIntOrNull()
                        ?: configuredInt(AppConfig.PREF_CONN_IDLE, 300, 30, 3600, "Connection idle")
                    ).toString()

            else -> null
        }
    }

    /**
     * One sample for this tick: the collector's measured window (TTFB, success rate, loss, stall, byte delta) plus
     * the engine-local start-failure streak.
     *
     * Nothing is inferred here. A window without measurements carries [AdaptiveWatchdog.Metrics.UNKNOWN], so silence
     * cannot confirm a value (the old code did exactly that by hard-coding a healthy window).
     */
    private fun sample(): AdaptiveSample {
        val sampled = AdaptiveMetricsCollector.sample(observingProbe = pending != null)
        return sampled.copy(
            watchdog = sampled.watchdog.copy(startFailures = startFailures)
        )
    }

    /**
     * Whether an MTU probe can reach the generated config in this run mode.
     *
     * The Xray `tun` inbound is the only place the tuned MTU is written (`CoreConfigManager.configureInbounds`).
     * HEV and root tunnels build their own YAML from the stored setting, and the VpnService interface keeps the MTU it
     * was established with — a probe there would cost a reload and record a success for a value nothing applied.
     */
    private fun mtuWritableNow(): Boolean {
        if (!SettingsManager.isVpnMode()) return false
        if (SettingsManager.isUsingHevTun()) return false
        return !SettingsManager.isRootMode()
    }
}

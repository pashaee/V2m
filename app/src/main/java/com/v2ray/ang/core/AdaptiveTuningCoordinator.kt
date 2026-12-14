package com.v2ray.ang.core

/**
 * C3 wiring: the decision loop that connects collector → watchdog → scheduler → apply gate.
 *
 * **The engine only tunes technical parameters.** It never receives, returns or selects a profile/transport; the
 * only thing it can emit is a [TuningPolicy.Param] value, and the only action it can ask for is a config reload.
 *
 * This is the pure heart of the controller: given one sample plus the current record/gate state, it returns one
 * step. The Android host (`AdaptiveTuningEngine`) executes that step and feeds the result back, so the whole
 * decision matrix is testable with a virtual clock and a fake collector.
 */
internal object AdaptiveTuningCoordinator {

    /** How long a probe is observed before it is accepted or demoted. */
    const val OBSERVE_MS = 45_000L

    /**
     * Parameters with no faithful runtime emitter yet. They are marked as "settled" at their conservative baseline
     * so the scheduler never proposes a reload that would change nothing (conservative by default).
     */
    val UNWIRABLE: Set<TuningPolicy.Param> = setOf(
        TuningPolicy.Param.MUX_LIGHT,
        TuningPolicy.Param.MUX_BULK,
        TuningPolicy.Param.CONGESTION,
    )

    /**
     * Parameters decided by **policy for the current network**, never by a probe.
     *
     * F4: fake DNS is enabled automatically in adaptive mode (`FakeDnsPolicy.isAutoActive`) and switched off for a
     * network the watchdog demoted. Probing it would spend the hourly budget and cost a reload to change nothing.
     */
    val POLICY_DRIVEN: Set<TuningPolicy.Param> = setOf(TuningPolicy.Param.FAKE_DNS)

    data class Pending(
        val param: TuningPolicy.Param,
        val value: String,
        val appliedAt: Long,
        val generation: Long,
        /**
         * The network the probe was applied on. A result that arrives after the scope moved (handover, new session)
         * must not be booked against the new network; an empty key keeps the historical behaviour for callers that
         * do not have one.
         */
        val networkKey: String = "",
    )

    /** True when [pending] may still be resolved on [networkKey] (same scope). */
    fun isResultCurrent(pending: Pending, networkKey: String): Boolean =
        pending.networkKey.isEmpty() || pending.networkKey == networkKey

    sealed interface Step {
        /** Nothing to do this tick. */
        data object Idle : Step

        /** A watchdog breach on an already-tuned record: degrade, do not probe. */
        data class Demote(val reason: String) : Step

        /** Apply exactly one technical parameter (the caller reloads the core). */
        data class Apply(val request: TuningApplyGate.Request) : Step

        /** The observation window for [Pending] closed. */
        data class Resolve(val success: Boolean) : Step
    }

    /** A planning copy where the un-wirable and policy-driven parameters are already "settled" at the baseline. */
    fun settleUnwirable(record: TuningPolicy.Record): TuningPolicy.Record {
        val baseline = TuningPolicy.baselineValues()
        val settled = (UNWIRABLE + POLICY_DRIVEN)
            .filter { it !in record.values }
            .associateWith { baseline.getValue(it) }
        return if (settled.isEmpty()) record else record.copy(values = record.values + settled)
    }

    /**
     * One tick.
     *
     * @param capabilityOk strict, version-keyed verdict (ME-17); only a proven key is ever applied
     * @param stopping the user stopped the tunnel (HI-10)
     */
    fun step(
        now: Long,
        record: TuningPolicy.Record,
        mode: TuningPolicy.Mode,
        environment: ProbeScheduler.Environment,
        sample: AdaptiveSample,
        pending: Pending?,
        gate: TuningApplyGate.State,
        capabilityOk: (String) -> Boolean,
        stopping: Boolean,
        currentValue: (TuningPolicy.Param) -> String? = { null },
    ): Step {
        // 1. A probe already in flight is observed, not replaced.
        if (pending != null) {
            if (now - pending.appliedAt < OBSERVE_MS) return Step.Idle
            val healthy = AdaptiveWatchdog.evaluate(sample.watchdog).first == AdaptiveWatchdog.Signal.OK
            return Step.Resolve(success = sample.evidence && sample.bytes > 0 && healthy)
        }

        // 2. A breached window on an unchanged config degrades; it never advances the engine.
        val (signal, reason) = AdaptiveWatchdog.evaluate(sample.watchdog)
        if (signal == AdaptiveWatchdog.Signal.DEMOTE) {
            return if (record.values.isNotEmpty()) Step.Demote(reason ?: "unhealthy window") else Step.Idle
        }

        // 3. Only an allowed environment and live evidence may start a probe.
        if (!environment.permitsProbing) return Step.Idle
        if (!sample.evidence) return Step.Idle

        val planned = ProbeScheduler.plan(
            record = settleUnwirable(record),
            mode = mode,
            now = now,
            environment = environment,
            verdict = capabilityOk,
            currentValue = currentValue,
        ) ?: return Step.Idle

        val request = TuningApplyGate.Request(
            param = planned.param,
            value = planned.value,
            generation = gate.generation,
        )
        val capability = planned.param.capability?.let(capabilityOk) ?: true
        return when (
            TuningApplyGate.decide(
                now = now,
                state = gate,
                request = request,
                capabilityOk = capability,
                stopping = stopping,
                handoverInProgress = environment.handoverInProgress,
            )
        ) {
            TuningApplyGate.Decision.APPLY -> Step.Apply(request)
            else -> Step.Idle
        }
    }
}

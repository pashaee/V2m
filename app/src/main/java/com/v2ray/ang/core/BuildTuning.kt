package com.v2ray.ang.core

import com.v2ray.ang.handler.SettingsManager

/**
 * ME-012: immutable tuning snapshot for exactly one config build.
 *
 * The old code stored `buildNetworkKey`/`buildMtuHint` in mutable fields of the shared
 * [CoreConfigManager] object and read them again halfway through the build. Two overlapping builds
 * (e.g. a speed test and the VPN core) could then pick up each other's MTU/network tuning.
 *
 * A snapshot is captured once, then passed down to every consumer. Nothing here is shared, so
 * interleaved builds cannot overwrite each other (a `@Volatile` field would not fix the pairing).
 */
internal data class BuildTuning(
    val networkKey: String,
    val mtuHint: Int?,
    val adaptive: Boolean,
    val values: Map<TuningPolicy.Param, String>,
    /**
     * F4: this network demoted fake DNS (a link where it broke), so the automatic fake-DNS decision is off here.
     * Computed once with the rest of the snapshot, so the whole build sees one consistent verdict.
     */
    val fakeDnsDemoted: Boolean = false,
    /**
     * DECOY-PTR: whether this build may resolve the owner's pointer domain. The runtime config does; the
     * share/latency configs do not, because they strip the decoy anyway and must not pay for a lookup.
     */
    val decoyPointer: Boolean = true,
) {
    /**
     * SNI-007: the pointer is resolved **once** per build, even when the record asks for TTL 0.
     *
     * A zero TTL correctly forbids caching, but a large build converts many outbounds and must not pay a
     * confirmation round per outbound. The snapshot is lazy and belongs to this instance only: [copy] does not
     * carry it (the copy takes its own generation and its own decision), so it cannot leak between builds.
     */
    private val decoyGeneration = if (decoyPointer) NetworkTuningStore.decoyEpoch() else null

    val decoyTarget: Lazy<String?> = lazy {
        val epoch = decoyGeneration
        if (epoch == null || epoch != NetworkTuningStore.decoyEpoch()) null
        else DecoySniResolver.resolve(networkKey).takeIf { NetworkTuningStore.decoyEpoch() == epoch }
    }

    fun value(param: TuningPolicy.Param): String? = values[param]

    fun int(param: TuningPolicy.Param): Int? = values[param]?.toIntOrNull()

    /** MTU for this build: adaptive value (clamped to the link hint) when enabled, else [base]. */
    fun mtu(base: Int): Int {
        if (!adaptive) return base
        val tuned = int(TuningPolicy.Param.MTU) ?: return base
        return MtuProbePolicy.clampToHint(tuned, mtuHint)
    }

    companion object {
        /** Captures the snapshot at the *start* of a build, before any other build can run. */
        fun capture(networkKey: String, mtuHint: Int?, decoyPointer: Boolean = true): BuildTuning {
            val adaptive = SettingsManager.isAdaptiveTuningEnabled()
            val mode = SettingsManager.getTuningMode()
            val values = if (adaptive) {
                NetworkTuningStore.valuesForBuild(networkKey, mode)
            } else {
                emptyMap()
            }
            val fakeDnsDemoted = adaptive && NetworkTuningStore.isDemoted(
                networkKey = networkKey,
                param = TuningPolicy.Param.FAKE_DNS,
                now = System.currentTimeMillis(),
            )
            return BuildTuning(networkKey, mtuHint, adaptive, values, fakeDnsDemoted, decoyPointer)
        }
    }
}

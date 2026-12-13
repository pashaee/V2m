package com.v2ray.ang.core

/**
 * C3.5: the MTU probe ladder (1280 → 1400 → 1500) with a per-network cache hint.
 *
 * A large transfer is the only honest MTU test; `LinkProperties.getMtu()` (API 31+) is used as a *hint* to skip
 * rungs above the link, never as the answer. Every value still passes through the engine's normal observe/demote
 * cycle, so a blackholed MTU is rolled back like any other failed probe.
 */
internal object MtuProbePolicy {

    /** Conservative floor first; each rung is only tried after the previous one was accepted. */
    val LADDER = listOf(1280, 1400, 1500)

    fun isValid(mtu: Int): Boolean = mtu in 576..9000

    /** Never probe above what the link itself advertises. */
    fun clampToHint(mtu: Int, hint: Int?): Int {
        if (!isValid(mtu)) return mtu
        val ceiling = hint?.takeIf { isValid(it) } ?: return mtu
        return mtu.coerceAtMost(ceiling)
    }

    /** The rungs that may still be tried for this link, floor first. */
    fun candidates(hint: Int?): List<Int> = LADDER.filter { clampToHint(it, hint) == it }.ifEmpty { listOf(LADDER.first()) }

    /** The next rung after [current], or null when the ladder is exhausted (or the link forbids it). */
    fun nextStep(current: Int, hint: Int?): Int? =
        candidates(hint).firstOrNull { it > current }
}

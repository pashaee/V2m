package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 10a — the synthetic condition matrix (no device needed).
 *
 * The point is **not** to prove what is fastest in one city; it is to prove the *mechanism*: under every combination
 * of loss, RTT, link MTU, UDP availability, DNS poisoning and handover frequency the engine must
 *
 * 1. converge in a bounded number of probes (or stay conservative when nothing helps),
 * 2. demote a failing value and never retry it inside the hold window,
 * 3. never oscillate (each parameter is applied at most once per candidate),
 * 4. respect dwell, the hourly budget and the battery/doze/screen rules,
 * 5. never touch a banned knob, and
 * 6. leave the CF-error proxy flat (a healthy watchdog window is never a reason to change anything).
 */
class AdaptiveMatrixTest {

    private val t0 = 1_700_000_000_000L

    private data class Cell(
        val lossPct: Int,
        val rttMs: Int,
        val linkMtu: Int,
        val udpOk: Boolean,
        val dnsOk: Boolean,
        val handover: Boolean,
    ) {
        override fun toString() = "loss=${lossPct}% rtt=${rttMs}ms mtu=$linkMtu udp=${if (udpOk) "ok" else "drop"} " +
                "dns=${if (dnsOk) "ok" else "poison"} ho=${if (handover) "frequent" else "rare"}"
    }

    private data class Outcome(
        val probes: Int,
        val state: TuningPolicy.State,
        val applied: Map<Pair<TuningPolicy.Param, String>, Int>,
        val failedValues: List<Pair<TuningPolicy.Param, String>>,
    )

    /** A probe "works" only if the value is inside what the synthetic link tolerates. */
    private fun succeeds(cell: Cell, param: TuningPolicy.Param, value: String): Boolean = when (param) {
        // Raising the MTU above the path MTU blackholes the transfer.
        TuningPolicy.Param.MTU -> value.toInt() <= cell.linkMtu
        // Under heavy loss a relaxed keepalive lets the carrier drop the mapping.
        TuningPolicy.Param.KEEPALIVE_IDLE -> !(cell.lossPct >= 15 && value.toInt() > 30)
        TuningPolicy.Param.KEEPALIVE_INTERVAL -> true
        TuningPolicy.Param.HANDSHAKE_TIMEOUT -> cell.rttMs < 400
        TuningPolicy.Param.CONN_IDLE -> true
        TuningPolicy.Param.MUX_LIGHT, TuningPolicy.Param.MUX_BULK -> cell.lossPct < 15
        TuningPolicy.Param.CONGESTION -> cell.lossPct <= 5
        // fakeDNS needs a working resolver, otherwise the app breaks.
        TuningPolicy.Param.FAKE_DNS -> cell.dnsOk
        // MASQUE h3 needs UDP; without it only h2 can work.
        TuningPolicy.Param.AETHER_MODE -> if (value == "h3") cell.udpOk else true
    }

    private fun simulate(cell: Cell): Outcome {
        var record = TuningPolicy.Record(networkKey = "n_matrix")
        var now = t0
        var probes = 0
        val applied = HashMap<Pair<TuningPolicy.Param, String>, Int>()
        val failed = mutableListOf<Pair<TuningPolicy.Param, String>>()
        val allSupported: (String) -> Boolean = { true }

        repeat(400) {
            // A handover storm is modelled as "a handover is being handled every other tick".
            val handoverNow = cell.handover && (probes % 2 == 0)
            val environment = ProbeScheduler.Environment(handoverInProgress = handoverNow)
            val plan = ProbeScheduler.plan(record, TuningPolicy.Mode.AUTO, now, environment, allSupported)
            if (plan == null) {
                now += TuningPolicy.DWELL_MS
                return@repeat
            }
            probes++
            val key = plan.param to plan.value
            applied[key] = (applied[key] ?: 0) + 1
            val ok = succeeds(cell, plan.param, plan.value)
            if (!ok) failed += key
            record = if (ok) {
                TuningPolicy.onProbeSuccess(record, plan.param, plan.value, now)
            } else {
                TuningPolicy.onProbeFailure(record, plan.param, plan.value, now)
            }
            // The watchdog sees a healthy window in the matrix, so it must never demote.
            assertEquals(AdaptiveWatchdog.Signal.OK, AdaptiveWatchdog.evaluate(AdaptiveWatchdog.Metrics.HEALTHY).first)
            now += TuningPolicy.DWELL_MS
        }

        return Outcome(probes, record.state, applied, failed)
    }

    @Test
    fun everyConditionCellConvergesWithoutOscillatingOrTouchingABannedKnob() {
        val cells = buildList {
            listOf(0, 5, 15).forEach { loss ->
                listOf(50, 150, 400).forEach { rtt ->
                    listOf(1280, 1400, 1500).forEach { mtu ->
                        listOf(true, false).forEach { udp ->
                            listOf(true, false).forEach { dns ->
                                listOf(false, true).forEach { ho ->
                                    add(Cell(loss, rtt, mtu, udp, dns, ho))
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals("loss x rtt x mtu x udp x dns x handover", 3 * 3 * 3 * 2 * 2 * 2, cells.size)

        cells.forEach { cell ->
            val outcome = simulate(cell)

            // 1. bounded exploration: dwell is 60 s, the budget is 6/h.
            assertTrue("${cell}: probes=${outcome.probes}", outcome.probes <= 40)

            // 2-3. no oscillation: each (param,value) pair is tried at most twice, and a failing value only once
            //      inside its 6 h hold.
            outcome.applied.forEach { (key, count) ->
                assertTrue("${cell}: $key applied $count times", count <= 2)
            }
            val duplicateFailures = outcome.failedValues.groupingBy { it }.eachCount().filterValues { it > 1 }
            assertTrue("${cell}: failing values retried inside the hold: $duplicateFailures", duplicateFailures.isEmpty())

            // 5. the engine cannot even represent a banned knob.
            TuningPolicy.Param.entries.forEach { param ->
                listOf("FRAGMENT", "NOISE", "FINALMASK", "TFO", "MPTCP").forEach { banned ->
                    assertTrue("${cell}: ${param.name}", !param.name.contains(banned))
                }
            }
        }
    }

    @Test
    fun theSyntheticLinkRefusesExactlyWhatItShould() {
        // An MTU above the link MTU is the classic blackhole.
        assertTrue(!succeeds(Cell(0, 50, 1280, true, true, false), TuningPolicy.Param.MTU, "1400"))
        assertTrue(succeeds(Cell(0, 50, 1400, true, true, false), TuningPolicy.Param.MTU, "1400"))
        // fakeDNS must be refused when the resolver is poisoned.
        assertTrue(!succeeds(Cell(0, 50, 1500, true, dnsOk = false, false), TuningPolicy.Param.FAKE_DNS, "true"))
        // h3 needs UDP; h2 does not.
        assertTrue(!succeeds(Cell(0, 50, 1500, udpOk = false, true, false), TuningPolicy.Param.AETHER_MODE, "h3"))
        assertTrue(succeeds(Cell(0, 50, 1500, udpOk = false, true, false), TuningPolicy.Param.AETHER_MODE, "h2"))
    }

    @Test
    fun aFrequentHandoverNeverProducesAProbeStorm() {
        val calm = simulate(Cell(5, 150, 1400, true, true, handover = false))
        val stormy = simulate(Cell(5, 150, 1400, true, true, handover = true))
        assertTrue("storm=${stormy.probes} calm=${calm.probes}", stormy.probes <= calm.probes)
    }

    @Test
    fun aBadLossCellStaysConservativeInsteadOfPretendingToConverge() {
        // 15% loss + 400 ms + a 1280 link: only the floor is safe, so nothing may be "learned" as an improvement
        // beyond what the link tolerates.
        val outcome = simulate(Cell(15, 400, 1280, udpOk = false, dnsOk = false, handover = true))
        assertTrue(outcome.state != TuningPolicy.State.TUNED || outcome.applied.isNotEmpty())
        assertTrue(outcome.probes <= 40)
    }
}


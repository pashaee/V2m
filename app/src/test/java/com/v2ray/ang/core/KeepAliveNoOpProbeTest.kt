package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The keep-alive probe must not reload the core when the candidate is already the effective value.
 *
 * Reported regression: `TuningPolicy.candidates(KEEPALIVE_IDLE)` starts with `30`, and the shipped default is also
 * `30`, so the first probe was a reload that changed no emitted byte. A stored-string comparison would not catch
 * that: the effective value comes from [KeepAlivePolicy] after the default, the user override and the core's clamp.
 *
 * The test uses an **explicit fixture value** (`30` in the fake settings), not the current `KeepAlivePolicy` default,
 * so it stays meaningful if the default is later changed back to `25`.
 */
class KeepAliveNoOpProbeTest {

    private class FakeSource(private val values: Map<String, Any>) : CoreSettingsSource {
        override fun bool(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun string(key: String, default: String?): String? = values[key] as? String ?: default
        override fun int(key: String, default: Int, min: Int, max: Int, label: String): Int {
            val parsed = (values[key] as? String)?.trim()?.toIntOrNull() ?: default
            return parsed.coerceIn(min, max)
        }
    }

    private val t0 = 1_700_000_000_000L
    private val settings = mapOf(
        // Explicit fixture, not the shipped default.
        AppConfig.PREF_TCP_KEEPALIVE_IDLE to "30",
        AppConfig.PREF_TCP_KEEPALIVE_INTERVAL to "15",
        AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "1",
        AppConfig.PREF_MUX_ENABLED to false,
    )

    @Before
    fun setUp() {
        CoreSettings.source = FakeSource(settings)
    }

    @After
    fun tearDown() {
        CoreSettings.reset()
    }

    private fun vless() = ProfileItem(
        configType = EConfigType.VLESS,
        remarks = "vless-keepalive-fixture",
        server = "203.0.113.10",
        serverPort = "443",
        password = "11111111-2222-3333-4444-555555555555",
        method = "none",
        network = "tcp",
        security = "tls",
        sni = "edge.example.com",
    )

    private fun effectiveIdleFromBuilderPolicy(): Int = KeepAlivePolicy.idle(
        configured = CoreSettings.source.int(
            key = AppConfig.PREF_TCP_KEEPALIVE_IDLE,
            default = KeepAlivePolicy.DEFAULT_IDLE_SECONDS,
            min = KeepAlivePolicy.IDLE_RANGE.first,
            max = KeepAlivePolicy.IDLE_RANGE.last,
            label = "TCP keep-alive idle",
        ),
        tuned = null,
    )

    @Test
    fun theFinalSockoptAndTheEngineBothSeeTheSameEffectiveValue() {
        val sockopt = CoreOutboundBuilder.convert(vless())?.streamSettings?.sockopt
        assertEquals(30, sockopt?.tcpKeepAliveIdle)
        assertEquals(15, sockopt?.tcpKeepAliveInterval)
        assertEquals(sockopt?.tcpKeepAliveIdle, effectiveIdleFromBuilderPolicy())
        assertTrue(
            "the first static candidate is the fixture's effective value",
            TuningPolicy.candidates(TuningPolicy.Param.KEEPALIVE_IDLE).first() == "30"
        )
    }

    @Test
    fun aCandidateEqualToTheEffectiveValueIsSkippedWithoutSettlingOrBurningBudget() {
        val record = TuningPolicy.Record(
            networkKey = "n_test",
            values = mapOf(TuningPolicy.Param.MTU to "1400"),
        )
        val before = record
        val beforeConfig = JsonUtil.toJson(CoreOutboundBuilder.convert(vless()))

        val probe = TuningPolicy.nextProbe(
            record = record,
            mode = TuningPolicy.Mode.AUTO,
            now = t0,
            verdict = { true },
            currentValue = { param -> if (param == TuningPolicy.Param.KEEPALIVE_IDLE) "30" else null },
        )

        assertEquals(TuningPolicy.Param.KEEPALIVE_IDLE to "45", probe)
        // Skipping is pure: no accepted value, no hourly budget, no change to the dwell anchor, and the emitted
        // outbound (including all its other effective fields) is byte-identical.
        assertEquals(before, record)
        assertEquals(0, record.probesThisHour)
        assertTrue(record.values[TuningPolicy.Param.KEEPALIVE_IDLE] == null)
        assertEquals(beforeConfig, JsonUtil.toJson(CoreOutboundBuilder.convert(vless())))
    }

    @Test
    fun aDifferentEffectiveValueIsStillARealProbe() {
        // If the default ever goes back to 25, or the user stored a different value, the first candidate is a real
        // change again and must not be skipped.
        val probe = TuningPolicy.nextProbe(
            record = TuningPolicy.Record(
                networkKey = "n_test",
                values = mapOf(TuningPolicy.Param.MTU to "1400"),
            ),
            mode = TuningPolicy.Mode.AUTO,
            now = t0,
            verdict = { true },
            currentValue = { param -> if (param == TuningPolicy.Param.KEEPALIVE_IDLE) "25" else null },
        )
        assertEquals(TuningPolicy.Param.KEEPALIVE_IDLE to "30", probe)
    }

    @Test
    fun theSkippedCandidateDoesNotBypassDwellOrTheApplyRateLimit() {
        val record = TuningPolicy.Record(
            networkKey = "n_test",
            values = mapOf(TuningPolicy.Param.MTU to "1400"),
        )
        val environment = ProbeScheduler.Environment()
        val sample = AdaptiveSample(AdaptiveWatchdog.Metrics.HEALTHY, bytes = 4_096, evidence = true)

        fun step(now: Long, gate: TuningApplyGate.State, current: TuningPolicy.Record = record) =
            AdaptiveTuningCoordinator.step(
                now = now,
                record = current,
                mode = TuningPolicy.Mode.AUTO,
                environment = environment,
                sample = sample,
                pending = null,
                gate = gate,
                capabilityOk = { true },
                stopping = false,
                currentValue = { param -> if (param == TuningPolicy.Param.KEEPALIVE_IDLE) "30" else null },
            )

        // Rate limit: 29_999 ms after the previous apply, the real 45 candidate still defers.
        assertEquals(
            AdaptiveTuningCoordinator.Step.Idle,
            step(t0, TuningApplyGate.State(lastApplyAt = t0 - 29_999, generation = 3)),
        )
        // Dwell: the previous change is still inside its 60 s window.
        assertEquals(
            AdaptiveTuningCoordinator.Step.Idle,
            step(
                t0,
                TuningApplyGate.State(lastApplyAt = 0, generation = 3),
                record.copy(lastChangeAt = t0 - TuningPolicy.DWELL_MS + 1),
            ),
        )
        // Both gates open: exactly the real candidate is emitted, not the no-op 30.
        val result = step(t0, TuningApplyGate.State(lastApplyAt = t0 - 30_000, generation = 3))
        assertTrue("expected Apply, got $result", result is AdaptiveTuningCoordinator.Step.Apply)
        val request = (result as AdaptiveTuningCoordinator.Step.Apply).request
        assertEquals(TuningPolicy.Param.KEEPALIVE_IDLE, request.param)
        assertEquals("45", request.value)
        assertEquals(3, request.generation)
    }

    @Test
    fun aNoOpCandidateNeverProducesAResolveStep() {
        val record = TuningPolicy.Record(
            networkKey = "n_test",
            values = mapOf(TuningPolicy.Param.MTU to "1400"),
        )
        val result = AdaptiveTuningCoordinator.step(
            now = t0,
            record = record,
            mode = TuningPolicy.Mode.AUTO,
            environment = ProbeScheduler.Environment(),
            sample = AdaptiveSample(AdaptiveWatchdog.Metrics.HEALTHY, bytes = 4_096, evidence = true),
            pending = null,
            gate = TuningApplyGate.State(generation = 3),
            capabilityOk = { true },
            stopping = false,
            currentValue = { param -> if (param == TuningPolicy.Param.KEEPALIVE_IDLE) "30" else null },
        )
        assertTrue(result is AdaptiveTuningCoordinator.Step.Apply)
        assertNull("a skipped no-op is not an observed probe", (result as? AdaptiveTuningCoordinator.Step.Resolve))
    }
}


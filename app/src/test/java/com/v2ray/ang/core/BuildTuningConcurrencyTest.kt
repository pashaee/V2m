package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * ME-012: two deliberately overlapping builds must each keep their own MTU/tuning snapshot.
 *
 * The old implementation stored the network key/MTU hint in shared `@Volatile` fields, so whichever
 * build wrote last won. This test starts both builds on a barrier and repeats the resolution; each
 * thread may only ever observe its own snapshot.
 */
class BuildTuningConcurrencyTest {

    @Test
    fun overlappingBuildsKeepTheirOwnMtuAndValues() {
        val buildA = BuildTuning(
            networkKey = "net-a",
            mtuHint = 1300,
            adaptive = true,
            values = mapOf(TuningPolicy.Param.MTU to "1400"),
        )
        val buildB = BuildTuning(
            networkKey = "net-b",
            mtuHint = 1450,
            adaptive = true,
            values = mapOf(TuningPolicy.Param.MTU to "1500"),
        )
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val taskA = pool.submit {
                barrier.await(5, TimeUnit.SECONDS)
                repeat(2_000) {
                    assertEquals("net-a", buildA.networkKey)
                    assertEquals(1300, buildA.mtu(1500))
                    assertEquals("1400", buildA.value(TuningPolicy.Param.MTU))
                }
            }
            val taskB = pool.submit {
                barrier.await(5, TimeUnit.SECONDS)
                repeat(2_000) {
                    assertEquals("net-b", buildB.networkKey)
                    assertEquals(1450, buildB.mtu(1500))
                    assertEquals("1500", buildB.value(TuningPolicy.Param.MTU))
                }
            }
            taskA.get(10, TimeUnit.SECONDS)
            taskB.get(10, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun adaptiveDisabledIgnoresLearnedMtu() {
        val manual = BuildTuning("net", 1200, false, mapOf(TuningPolicy.Param.MTU to "1400"))
        assertEquals(1500, manual.mtu(1500))
    }
}

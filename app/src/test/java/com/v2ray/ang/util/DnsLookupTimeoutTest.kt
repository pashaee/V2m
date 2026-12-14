package com.v2ray.ang.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * B-2: the per-lookup timeout that keeps a blocked resolver from stalling the start path.
 *
 * A real blocked DoH host cannot be produced in a unit test, so the task that "hangs" is a sleeping callable
 * and the budget is a few milliseconds. The assertions are the ones that matter for the product: the wait is
 * bounded, the stuck lookup is cancelled, a successful lookup still returns its value, and a failed one is
 * reported as a failure instead of being mistaken for a timeout.
 */
class DnsLookupTimeoutTest {

    @Test
    fun aStalledLookupIsCancelledAtTheBudget() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val task = executor.submit<List<String>?>(Callable {
                Thread.sleep(10_000)
                listOf("203.0.113.9")
            })
            val started = System.nanoTime()
            val outcome = HttpUtil.awaitFuture(80L, task)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("expected Timeout, got $outcome", outcome is HttpUtil.Await.Timeout)
            assertTrue("waited ${elapsedMs}ms", elapsedMs < 5_000)
            assertTrue("the stalled lookup must be cancelled", task.isCancelled)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun aLookupThatFinishesInsideTheBudgetIsReturned() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val task = executor.submit<List<String>?>(Callable { listOf("203.0.113.9") })
            val outcome = HttpUtil.awaitFuture(2_000L, task)
            assertTrue("expected Value, got $outcome", outcome is HttpUtil.Await.Value<*>)
            assertEquals(listOf("203.0.113.9"), (outcome as HttpUtil.Await.Value<*>).value)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun aFailedLookupIsReportedAsAFailureNotAsATimeout() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val task = executor.submit<List<String>?>(Callable { throw IllegalStateException("boom") })
            val outcome = HttpUtil.awaitFuture(2_000L, task)
            assertTrue("expected Failure, got $outcome", outcome is HttpUtil.Await.Failure)
            val message = (outcome as HttpUtil.Await.Failure).error.message.orEmpty()
            assertTrue("unexpected message: $message", message.contains("boom"))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun aNullResultIsAValueAndNotAnError() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val task = executor.submit<List<String>?>(Callable { null })
            val outcome = HttpUtil.awaitFuture(2_000L, task)
            assertTrue(outcome is HttpUtil.Await.Value<*>)
            assertEquals(null, (outcome as HttpUtil.Await.Value<*>).value)
        } finally {
            executor.shutdownNow()
        }
    }
}

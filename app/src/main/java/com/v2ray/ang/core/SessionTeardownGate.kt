package com.v2ray.ang.core

import java.util.concurrent.atomic.AtomicLong

/**
 * C-005: the token a queued root teardown belongs to.
 *
 * The root teardown runs on the process-level scope and can start seconds after a quick reconnect already began
 * the next session. Without a token the stale teardown would then remove the `iptables`/`ip rule` entries of the
 * session that is being set up. Every start bumps the generation; the scheduled teardown captures the value it
 * was queued for and becomes a no-op once the counter moved on — the new session's own setup tears the previous
 * session down first, so nothing leaks.
 */
internal object SessionTeardownGate {

    private val generation = AtomicLong(0L)

    /** Called when a tunnel session starts; returns the new generation. */
    fun beginSession(): Long = generation.incrementAndGet()

    /** The token a teardown scheduled right now belongs to. */
    fun token(): Long = generation.get()

    /** True while the teardown queued for [captured] still belongs to the current session. */
    fun isCurrent(captured: Long): Boolean = generation.get() == captured
}

package com.v2ray.ang.core

import java.util.concurrent.atomic.AtomicReference

/**
 * One-shot channel for "your data could not be read" notices (ME-06 wiring).
 *
 * The recovery decision is made deep inside MMKV's handler, which has no UI to talk to and can run before any
 * Activity exists. The notice is therefore parked here and consumed **once** by the first screen that can show it —
 * a repeated dialog on every resume would be worse than the problem.
 */
internal object RecoveryNotifier {

    private val pending = AtomicReference<String?>(null)

    /** Parks a message unless one is already waiting (the first cause is the interesting one). */
    fun publish(message: String?) {
        val text = message?.takeIf { it.isNotBlank() } ?: return
        pending.compareAndSet(null, text)
    }

    /** Returns and clears the pending message; `null` when there is nothing to show. */
    fun consume(): String? = pending.getAndSet(null)

    /** Test/maintenance hook. */
    fun clear() {
        pending.set(null)
    }

    fun hasPending(): Boolean = pending.get() != null
}

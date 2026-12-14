package com.v2ray.ang.core

/**
 * Defaults and bounds for the TCP keep-alive written to every outbound (`streamSettings.sockopt`).
 *
 * **Why this lives here and not inline in the builder:** the value is part of the generated config, so it must be
 * reviewable and testable without a device, and the UI seed, the builder and the adaptive engine must agree on the
 * same numbers (the ME-002 rule: the value the settings screen shows is the value the core receives).
 *
 * **Why the defaults are 25 s idle / 10 s interval:** that is the pair the app shipped before the short-lived
 * 30/15 experiment. The experiment had a plausible story (a slightly later first probe, a cheaper interval) but
 * no measurement on an Iranian carrier, no NAT/log evidence and no product requirement behind it, so the
 * pre-phase-3 review reverted only the **default**. The helper, the clamp and the tests are kept; a stored user
 * value (including a stored `30`/`15` from an install of the experimental build) is never migrated or rewritten.
 *
 * The bounds are the ones the core accepts for `sockopt.tcpKeepAliveIdle` (5..7200 s) and
 * `sockopt.tcpKeepAliveInterval` (1..75 s); a stored value outside them is clamped, never silently dropped.
 */
internal object KeepAlivePolicy {

    /** First keep-alive probe after this many seconds of silence. */
    const val DEFAULT_IDLE_SECONDS = 25

    /** Gap between subsequent probes. */
    const val DEFAULT_INTERVAL_SECONDS = 10

    val IDLE_RANGE = 5..7200
    val INTERVAL_RANGE = 1..75

    /**
     * Transports that carry an HTTP/1.1 or HTTP/2 stream over the TLS socket.
     *
     * For these the keep-alive *is* the heartbeat: the core has no WS/xhttp-level ping in this build, so the only
     * thing that keeps an idle upgrade alive is the TCP keep-alive. They are listed explicitly so the report and
     * the diagnostics screen can name the transports the default was chosen for.
     */
    val HTTP_CARRIERS = setOf("ws", "httpupgrade", "xhttp", "grpc", "h2", "http")

    /** True for a transport whose idle connection is held open by the TCP keep-alive alone. */
    fun isHttpCarrier(transport: String?): Boolean =
        transport?.trim()?.lowercase() in HTTP_CARRIERS

    /** Learned value wins, then the stored setting, then the default; every branch is clamped to the core's range. */
    fun idle(configured: Int?, tuned: Int?): Int =
        (tuned ?: configured)?.coerceIn(IDLE_RANGE) ?: DEFAULT_IDLE_SECONDS

    /** Learned value wins, then the stored setting, then the default; every branch is clamped to the core's range. */
    fun interval(configured: Int?, tuned: Int?): Int =
        (tuned ?: configured)?.coerceIn(INTERVAL_RANGE) ?: DEFAULT_INTERVAL_SECONDS
}

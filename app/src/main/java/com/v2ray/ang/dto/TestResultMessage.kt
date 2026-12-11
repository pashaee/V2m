package com.v2ray.ang.dto

import java.io.Serializable

/**
 * Result of one latency test, sent from [com.v2ray.ang.service.CoreTestService] to the UI.
 *
 * Carrying the delay together with the GUID lets the server list patch a single row instead of reloading the
 * whole group for every result.
 *
 * @param guid The tested server GUID.
 * @param delayMillis The measured delay in milliseconds, or a negative value on failure.
 */
data class TestResultMessage(
    val guid: String,
    val delayMillis: Long,
) : Serializable

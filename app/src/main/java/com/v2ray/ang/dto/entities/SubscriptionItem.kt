package com.v2ray.ang.dto.entities

data class SubscriptionItem(
    var remarks: String = "",
    var url: String = "",
    var enabled: Boolean = true,
    val addedTime: Long = System.currentTimeMillis(),
    var lastUpdated: Long = -1,
    var autoUpdate: Boolean = false,
    var updateInterval: Long = 1440, // in minutes, default to 24 hours
    var prevProfile: String? = null,
    var nextProfile: String? = null,
    var filter: String? = null,
    var allowInsecureUrl: Boolean = false,
    var userAgent: String? = null,
    var requestHeaders: String? = null,
    /** Last update failure, shown in the subscription list (device-local, never exported). */
    var lastError: String? = null,
    /** Timestamp of [lastError] (device-local, never exported). */
    var lastFailureAt: Long = 0L,
    /** Consecutive failures, used to cap the automatic retry loop (device-local, never exported). */
    var consecutiveFailures: Int = 0,
)


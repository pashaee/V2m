package com.v2ray.ang.contracts

import android.content.Context

interface IDialerService {
    /** @return false when the dialer cannot be scheduled at all. */
    fun start(context: Context, dialerAddr: String): Boolean
    fun stop()
}
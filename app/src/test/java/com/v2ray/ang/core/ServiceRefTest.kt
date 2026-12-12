package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * HI-07: the service handle is a strong reference and only clears the instance that owns it, so a late
 * `onDestroy` from a previous service cannot detach the current one.
 */
class ServiceRefTest {

    private class Shell(val name: String)

    @Test
    fun handleKeepsTheInstanceAliveAcrossGc() {
        val handle = ServiceHandle<Shell>()
        handle.set(Shell("vpn"))

        System.gc()
        System.runFinalization()

        assertEquals("vpn", handle.get()?.name)
    }

    @Test
    fun clearingOnlyAffectsTheCurrentInstance() {
        val handle = ServiceHandle<Shell>()
        val old = Shell("old")
        val newer = Shell("new")

        handle.set(old)
        handle.set(newer)
        handle.clearIfCurrent(old)
        assertEquals("new", handle.get()?.name)

        handle.clearIfCurrent(newer)
        assertNull(handle.get())
    }

    @Test
    fun setNullClearsTheHandle() {
        val handle = ServiceHandle<Shell>()
        handle.set(Shell("vpn"))
        handle.set(null)
        assertNull(handle.get())
    }
}

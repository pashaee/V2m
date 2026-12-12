package com.v2ray.ang.core

/**
 * Listener/auth policy for the local inbounds.
 *
 * HI-08: the HTTP inbound is built by cloning the SOCKS inbound, so it used to inherit `0.0.0.0` and lose its
 * credentials — an unauthenticated proxy reachable from the same Wi-Fi. The HTTP listener now never leaves
 * loopback (it only serves the platform proxy), and a *partial* SOCKS credential pair forces loopback instead
 * of silently degrading to `noauth` on a LAN listener.
 */
internal object InboundPolicy {

    const val LOOPBACK = "127.0.0.1"
    const val ANY_ADDRESS = "0.0.0.0"

    data class SocksPlan(val listen: String, val auth: String)

    fun socks(proxySharing: Boolean, username: String?, password: String?): SocksPlan {
        val hasUser = !username.isNullOrBlank()
        val hasPass = !password.isNullOrBlank()
        val complete = hasUser && hasPass
        val partial = hasUser != hasPass
        // A half-filled credential form would become "noauth" — never expose that on the LAN.
        val listen = if (proxySharing && !partial) ANY_ADDRESS else LOOPBACK
        return SocksPlan(listen = listen, auth = if (complete) "password" else "noauth")
    }

    /** The HTTP inbound only feeds the platform proxy, so it is always loopback. */
    fun httpListen(): String = LOOPBACK
}

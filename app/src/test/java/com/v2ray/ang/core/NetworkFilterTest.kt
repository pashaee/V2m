package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HI-06: the tunnel's upstream must never be the VPN network itself.
 *
 * The real callback cannot run on a plain JVM, so the decision it makes is pinned here; `NetworkMonitor` also
 * now asks for `NET_CAPABILITY_NOT_VPN` in its request and re-checks `TRANSPORT_VPN`.
 */
class NetworkFilterTest {

    @Test
    fun vpnNetworkIsNeverAUsableUpstream() {
        assertFalse(NetworkFilter.isUsableUpstream(isVpn = true, hasInternet = true, notRestricted = true))
    }

    @Test
    fun usableNetworksRequireInternetAndNotRestricted() {
        assertTrue(NetworkFilter.isUsableUpstream(isVpn = false, hasInternet = true, notRestricted = true))
        assertFalse(NetworkFilter.isUsableUpstream(isVpn = false, hasInternet = false, notRestricted = true))
        assertFalse(NetworkFilter.isUsableUpstream(isVpn = false, hasInternet = true, notRestricted = false))
    }

    @Test
    fun vpnIsRejectedEvenWhenEverythingElseMatches() {
        assertFalse(NetworkFilter.isUsableUpstream(isVpn = true, hasInternet = false, notRestricted = true))
        assertFalse(NetworkFilter.isUsableUpstream(isVpn = true, hasInternet = true, notRestricted = false))
    }
}

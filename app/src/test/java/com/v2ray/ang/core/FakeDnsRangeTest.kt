package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.Utils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ME-05: the root-mode TUN subnet must stay disjoint from the fake-DNS pool the core hands out.
 *
 * The audit's first suggestion (198.19.0.1/16) was wrong — it still sits inside 198.18.0.0/15. The constants
 * used here are the corrected ones: pool 198.18.0.0/16 (inside the core's 198.18.0.0/15 default) and root TUN
 * 198.19.0.1/30.
 */
class FakeDnsRangeTest {

    private val fakeDnsPool = AppConfig.FAKEDNS_POOL

    @Test
    fun rootTunIsOutsideTheFakeDnsPool() {
        val tunAddress = AppConfig.ROOT_TUN_ADDR_V4.substringBefore('/')
        assertFalse(
            "root TUN $tunAddress must not be a fake-DNS address",
            Utils.isIpInCidr(tunAddress, fakeDnsPool)
        )
    }

    @Test
    fun theWholeTunSubnetIsDisjointFromThePool() {
        // 198.19.0.1/30 covers .0-.3 of the 198.19.0.x block.
        listOf("198.19.0.0", "198.19.0.1", "198.19.0.2", "198.19.0.3").forEach {
            assertFalse("$it must be outside $fakeDnsPool", Utils.isIpInCidr(it, fakeDnsPool))
        }
    }

    @Test
    fun theCorrectionKeepsTheTunAddressValid() {
        assertTrue(AppConfig.ROOT_TUN_ADDR_V4.endsWith("/30"))
        assertTrue(Utils.isIpAddress(AppConfig.ROOT_TUN_ADDR_V4))
        assertTrue(Utils.isIpAddress(AppConfig.ROOT_TUN_ADDR_V6))
    }
}

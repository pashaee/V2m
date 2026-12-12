package com.v2ray.ang.core

import com.v2ray.ang.enums.EConfigType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CR-05: the hand-written VLESS+TLS builder (which bypasses the capability gate and the user's
 * routing/DNS settings) must not be the default any more; it stays available only as an explicit,
 * one-release kill switch.
 */
class LegacyVlessConfigTest {

    @Test
    fun defaultOffMeansEveryShapeUsesTheUnifiedBuilder() {
        listOf("ws", "xhttp", "httpupgrade").forEach { network ->
            assertFalse(
                LegacyVlessPolicy.shouldUseLegacy(
                    configType = EConfigType.VLESS,
                    security = "tls",
                    network = network,
                    legacyEnabled = false,
                )
            )
        }
    }

    @Test
    fun explicitOptInStillMatchesTheKnownShapes() {
        listOf("ws", "xhttp", "httpupgrade", "WS", " ws ").forEach { network ->
            assertTrue(
                LegacyVlessPolicy.shouldUseLegacy(
                    configType = EConfigType.VLESS,
                    security = "tls",
                    network = network,
                    legacyEnabled = true,
                )
            )
        }
    }

    @Test
    fun otherShapesNeverUseTheLegacyBuilder() {
        // Wrong protocol.
        assertFalse(LegacyVlessPolicy.shouldUseLegacy(EConfigType.VMESS, "tls", "ws", true))
        // Not TLS.
        assertFalse(LegacyVlessPolicy.shouldUseLegacy(EConfigType.VLESS, "reality", "ws", true))
        assertFalse(LegacyVlessPolicy.shouldUseLegacy(EConfigType.VLESS, null, "ws", true))
        // Transport the legacy builder cannot emit.
        assertFalse(LegacyVlessPolicy.shouldUseLegacy(EConfigType.VLESS, "tls", "grpc", true))
        assertFalse(LegacyVlessPolicy.shouldUseLegacy(EConfigType.VLESS, "tls", null, true))
        // Missing config type.
        assertFalse(LegacyVlessPolicy.shouldUseLegacy(null, "tls", "ws", true))
    }

    @Test
    fun legacyNetworkListMatchesTheBuilder() {
        assertTrue(LegacyVlessPolicy.NETWORKS.containsAll(listOf("ws", "xhttp", "httpupgrade")))
        assertFalse(LegacyVlessPolicy.NETWORKS.contains("grpc"))
    }
}

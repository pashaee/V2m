package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.AetherProtocol
import com.v2ray.ang.enums.AetherTor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PERF-11 — the Tor transport binary is gone, so a profile that asks for it must degrade loudly, not crash.
 *
 * Every `AetherTor` value keeps parsing (a stored profile must still load); using a removed mode yields an explicit
 * `problem` the UI can show, and an imported link carrying it is rejected instead of silently losing its Tor chain.
 */
class AetherUnsupportedTransportTest {

    private fun warpProfile(tor: String) = ProfileItem(
        configType = EConfigType.AETHER,
        remarks = "aether-$tor",
        server = "162.159.192.1",
        serverPort = "2408",
        aetherProtocol = AetherProtocol.fromString("wg").type,
        aetherTransport = "h3",
        aetherTor = tor,
    )

    @Test
    fun everyTorValueStillParses() {
        // A stored profile must never crash on load, whatever string it holds.
        assertEquals(AetherTor.OFF, AetherTor.fromString(null))
        assertEquals(AetherTor.OFF, AetherTor.fromString(""))
        assertEquals(AetherTor.CHAIN, AetherTor.fromString("chain"))
        // `--tor` is the CLI flag, not the stored token: the enum matches the token form.
        assertEquals(AetherTor.CHAIN, AetherTor.fromString("tor"))
        assertEquals(AetherTor.REVERSE, AetherTor.fromString("REVERSE"))
        assertEquals(AetherTor.ONLY, AetherTor.fromString("tor-only"))
        assertEquals(AetherTor.OFF, AetherTor.fromString("nonsense"))
    }

    @Test
    fun onlyOffIsSupportedInThisBuild() {
        assertTrue(AetherTor.OFF.supportedInThisBuild)
        assertTrue(!AetherTor.CHAIN.supportedInThisBuild)
        assertTrue(!AetherTor.REVERSE.supportedInThisBuild)
        assertTrue(!AetherTor.ONLY.supportedInThisBuild)
    }

    @Test
    fun aStoredTorProfileLoadsWithAnExplicitProblem() {
        val core = AetherCore.of(warpProfile("chain"))
        val problem = core.problem
        assertNotNull("a stored Tor profile must explain itself", problem)
        assertTrue(problem!!.contains("not supported in this build"))
        assertTrue(problem.contains("chain"))
        // The core still describes a valid WARP endpoint, so the UI can offer "turn Tor off".
        assertNotNull(core.peer)
    }

    @Test
    fun aTofOffProfileHasNoProblem() {
        val core = AetherCore.of(warpProfile("off"))
        assertNull(core.problem)
        // The Tor listener is only wired for chain/reverse modes.
        assertNull(core.torPort)
    }

    @Test
    fun theRemovedBinariesAreNotInTheModuleAnyMore() {
        val libs = File("libs")
        if (!libs.isDirectory) return // running from a different working directory: nothing to assert
        listOf("arm64-v8a", "armeabi-v7a").forEach { abi ->
            assertTrue(
                "libpsiphon-tunnel-core.so must not be shipped ($abi)",
                !File(libs, "$abi/libpsiphon-tunnel-core.so").exists()
            )
            assertTrue(
                "liblyrebird.so must not be shipped ($abi)",
                !File(libs, "$abi/liblyrebird.so").exists()
            )
        }
        // The libraries the app actually needs must still be there. `libgojni.so` is no longer a loose file: F1
        // made `libv2ray.aar` its only source, so it is asserted through the AAR instead (see NativePayloadTest).
        listOf("libaether.so", "libmmkv.so").forEach { required ->
            assertTrue("$required must stay", File(libs, "arm64-v8a/$required").exists())
        }
        listOf("arm64-v8a", "armeabi-v7a").forEach { abi ->
            assertTrue(
                "libgojni.so must not be loose under libs/ ($abi)",
                !File(libs, "$abi/libgojni.so").exists()
            )
        }
        assertTrue("libv2ray.aar must ship the core", File(libs, "libv2ray.aar").isFile)
    }
}

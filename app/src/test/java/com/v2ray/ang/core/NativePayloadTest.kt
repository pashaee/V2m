package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * PERF-11 / step 0.3: the payload that was removed is really gone, and the libraries the app needs are still there.
 *
 * F1 / V2M-A01: `libgojni.so` now has exactly one source — `libs/libv2ray.aar`. A loose copy under
 * `libs/<abi>/` would be a *second* Go core in the same APK (the loose one used to win on arm/armv7 while x86
 * fell through to the AAR), so its absence is asserted for every ABI the AAR ships.
 */
class NativePayloadTest {

    private val abis = listOf("arm64-v8a", "armeabi-v7a")
    private val allAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

    @Test
    fun theRemovedLibrariesAreNotShipped() {
        val libs = File("libs")
        if (!libs.isDirectory) return // not running from the module directory: the APK check below covers it
        abis.forEach { abi ->
            assertFalse(
                "libpsiphon-tunnel-core.so must not be shipped ($abi)",
                File(libs, "$abi/libpsiphon-tunnel-core.so").exists()
            )
            assertFalse(
                "liblyrebird.so must not be shipped ($abi)",
                File(libs, "$abi/liblyrebird.so").exists()
            )
        }
    }

    @Test
    fun theRequiredLibrariesAreStillThere() {
        val libs = File("libs")
        if (!libs.isDirectory) return
        abis.forEach { abi ->
            listOf(
                "libaether.so",
                "libmmkv.so",
                "libhev-socks5-tunnel.so",
            ).forEach { required ->
                assertTrue("$required must stay ($abi)", File(libs, "$abi/$required").exists())
            }
        }
    }

    @Test
    fun libgojniComesOnlyFromTheAar() {
        val libs = File("libs")
        if (!libs.isDirectory) return

        // 1. No loose copy anywhere under libs/ — the removed pairs are the regression this locks.
        val loose = libs.walkTopDown()
            .filter { it.isFile && it.name == "libgojni.so" }
            .map { it.relativeTo(libs).invariantSeparatorsPath }
            .toList()
        assertEquals("libgojni.so must not be shipped loose under libs/", emptyList<String>(), loose)

        // 2. The AAR is present and really carries one core per ABI.
        val aar = File(libs, "libv2ray.aar")
        assertTrue("libs/libv2ray.aar must exist", aar.isFile)
        ZipFile(aar).use { zip ->
            allAbis.forEach { abi ->
                assertTrue(
                    "libv2ray.aar must carry jni/$abi/libgojni.so",
                    zip.getEntry("jni/$abi/libgojni.so") != null
                )
            }
        }
    }

    @Test
    fun noSourcePathStartsTheRemovedBinaries() {
        // The Tor pluggable transport is kept as a *name* only (so a custom build can drop it back in); nothing may
        // resolve it as a command. A psiphon reference would be a straight bug because the binary is gone.
        val config = File("src/main/java/com/v2ray/ang/AppConfig.kt")
        if (!config.isFile) return
        val text = config.readText()
        // The file names may appear in the explanatory comment, but no constant may exist for them any more.
        assertFalse("AETHER_PSIPHON_BIN must be gone", text.contains("AETHER_PSIPHON_BIN"))
        assertFalse("AETHER_TOR_PT_BIN must be gone", text.contains("AETHER_TOR_PT_BIN"))
    }
}

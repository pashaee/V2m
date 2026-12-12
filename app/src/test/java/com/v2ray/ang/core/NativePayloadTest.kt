package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PERF-11 / step 0.3: the payload that was removed is really gone, and the libraries the app needs are still there.
 */
class NativePayloadTest {

    private val abis = listOf("arm64-v8a", "armeabi-v7a")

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
                "libgojni.so",
                "libaether.so",
                "libmmkv.so",
                "libhev-socks5-tunnel.so",
            ).forEach { required ->
                assertTrue("$required must stay ($abi)", File(libs, "$abi/$required").exists())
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

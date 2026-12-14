package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.io.File
import java.io.FileInputStream

/**
 * DECOY phase — capability seam for SNI-spoofing (Decoy222).
 *
 * The app only ever writes one string (`sockopt.dialMode = "Decoy222.auto.<decoy>"`); everything else lives
 * in the bundled core. A core that does not know the dialect **rejects the whole config at load time**
 * (`unsupported dialMode: Decoy222.auto.…`), which takes the tunnel down, so the string is emitted only when
 * the bundled core proved it understands it.
 *
 * Two independent halves keep that promise:
 *
 * 1. [Decoy222CapabilityProbe] decides the *initial* verdict for one core build, before any tunnel is built:
 *    it looks for the `Decoy222` dialect marker inside the installed `libgojni.so`. It never loads the
 *    library and never starts the core, so it cannot break a profile.
 * 2. [CoreServiceManager] keeps the safety net: if a core refuses a config that carries the dialMode, the
 *    verdict flips to unsupported and the config is rebuilt without it.
 *
 * The verdict itself is stored version-keyed in [CoreConfigCapabilities] (ME-17), so swapping the `.aar`
 * re-probes instead of inheriting a stale answer.
 */
internal interface Decoy222CapabilityProvider {
    /** `true` only when the running core is proven to accept the `Decoy222` dialect. */
    fun isSupported(): Boolean
}

/**
 * The single place the outbound builder asks "may I emit the Decoy222 dialMode?".
 *
 * Production reads the version-keyed verdict; JVM tests inject a fake so the builder can be exercised without
 * MMKV, without the native library and without Android. A failing provider reads as unsupported — a
 * capability probe must never break config generation.
 */
internal object Decoy222Capability {

    @Volatile
    var provider: Decoy222CapabilityProvider = BundledCoreDecoy222Capability

    fun isSupported(): Boolean = try {
        provider.isSupported()
    } catch (t: Throwable) {
        LogUtil.d(
            AppConfig.TAG,
            "Decoy222Capability: probe failed (${t.javaClass.simpleName}); treating as unsupported"
        )
        false
    }

    /** Restores the bundled-core provider (used by tests so a fake cannot leak into other cases). */
    fun reset() {
        provider = BundledCoreDecoy222Capability
    }
}

private object BundledCoreDecoy222Capability : Decoy222CapabilityProvider {
    override fun isSupported(): Boolean = CoreConfigCapabilities.isDecoy222Supported() == true
}

/**
 * One-time probe of the bundled core for the `Decoy222` dialect.
 *
 * The marker is read from the installed `libgojni.so` (`jniLibs.useLegacyPackaging = true`, so the file is
 * present in `nativeLibraryDir`), in bounded chunks and without mapping or loading it. The result is cached as
 * the version-keyed `decoy222` capability, so the scan happens once per core build, never per config.
 *
 * If no verdict can be reached (no context, version not cached yet, unreadable library) the probe stays
 * silent: `null` means "not proven", and `applyGlobalDecoy222` then emits nothing.
 */
internal object Decoy222CapabilityProbe {

    /** The dialect name the fork's `dialmode.go` carries; absent in a core without the feature. */
    internal const val MARKER = "Decoy222"

    private const val CORE_LIBRARY_NAME = "libgojni.so"
    private const val CHUNK_SIZE = 1 shl 20

    /**
     * Ensures a verdict exists for the running core and returns it (`null` when it could not be decided).
     *
     * Called from [CoreNativeManager.initCoreEnv] right after the core version is cached.
     */
    fun ensureVerdict(context: Context?): Boolean? {
        try {
            CoreConfigCapabilities.isDecoy222Supported()?.let { return it }
            if (context == null) return null
            // A verdict keyed to "unknown" could never match a real core and would hide a later probe.
            if (CoreConfigCapabilities.currentVersion() == CapabilityKeyCodec.UNKNOWN_VERSION) return null
            val library = context.applicationInfo?.nativeLibraryDir
                ?.let { File(it, CORE_LIBRARY_NAME) }
            val supported = containsMarker(library)
            CoreConfigCapabilities.markDecoy222(supported)
            LogUtil.d(AppConfig.TAG, "Decoy222CapabilityProbe: bundled core probe -> supported=$supported")
            return supported
        } catch (t: Throwable) {
            LogUtil.w(
                AppConfig.TAG,
                "Decoy222CapabilityProbe: probe failed (${t.javaClass.simpleName}); no verdict",
                t
            )
            return null
        }
    }

    /**
     * Byte-level search for [MARKER] in a file, streamed so a 30 MB library is never held in memory.
     *
     * @return `false` for a missing/unreadable file — an unproven core must never be assumed to support
     *         the dialect.
     */
    internal fun containsMarker(file: File?): Boolean {
        if (file == null || !file.isFile || file.length() <= 0L) return false
        val needle = MARKER.toByteArray(Charsets.US_ASCII)
        val overlap = needle.size - 1
        val buffer = ByteArray(CHUNK_SIZE + overlap)
        var carry = 0
        try {
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer, carry, CHUNK_SIZE)
                    if (read <= 0) break
                    val limit = carry + read
                    if (indexOf(buffer, limit, needle) >= 0) return true
                    // Keep the tail so a marker split across two chunks is still found.
                    carry = minOf(overlap, limit)
                    System.arraycopy(buffer, limit - carry, buffer, 0, carry)
                }
            }
        } catch (t: Throwable) {
            return false
        }
        return false
    }

    private fun indexOf(haystack: ByteArray, limit: Int, needle: ByteArray): Int {
        val last = limit - needle.size
        var i = 0
        while (i <= last) {
            if (haystack[i] == needle[0]) {
                var matched = true
                for (j in 1 until needle.size) {
                    if (haystack[i + j] != needle[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) return i
            }
            i++
        }
        return -1
    }
}

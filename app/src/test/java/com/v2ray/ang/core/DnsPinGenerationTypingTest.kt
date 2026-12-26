package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * DNS-002: the handover generation never moved, so pins survived a network switch.
 *
 * `DnsPinStore` writes the generation and reads it back with `decodeSettingsLong`. MMKV keeps the *type* of a
 * key, so storing the value as a String made every read fall back to the default: `invalidateAll()` returned 1
 * forever and the five-minute address cache kept serving the previous network's answer.
 *
 * The MMKV-backed storage is private and needs the native library, so the typing rule and the cache invalidation
 * wiring are pinned on the real source; the pure generation logic stays covered by [DnsPinWiringTest].
 */
class DnsPinGenerationTypingTest {

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    private fun pinStoreSource(): String = source("app/src/main/java/com/v2ray/ang/core/DnsPinStore.kt")

    private fun mmkvStorage(): String = pinStoreSource()
        .substringAfter("private object MmkvStorage : Storage {")
        .substringBefore("\n    }")

    @Test
    fun theGenerationIsWrittenAndReadWithTheSameType() {
        val storage = mmkvStorage()
        assertTrue(
            "the generation must be stored with the Long overload",
            storage.contains("MmkvManager.encodeSettings(GENERATION_KEY, generation)")
        )
        assertFalse(
            "a String-typed value cannot be read back with decodeSettingsLong",
            storage.contains("generation.toString()")
        )
        assertTrue(storage.contains("MmkvManager.decodeSettingsLong(GENERATION_KEY, 0L)"))
    }

    @Test
    fun aHandoverDropsTheResolutionCacheToo() {
        val httpUtil = source("app/src/main/java/com/v2ray/ang/util/HttpUtil.kt")
        assertTrue(httpUtil.contains("fun clearDnsCache() = dnsCache.clear()"))
        assertTrue(
            "the cache must stay a concurrent map so clearing it races safely with a lookup",
            httpUtil.contains("private val dnsCache = ConcurrentHashMap<String, CachedResolution>()")
        )
        val engine = source("app/src/main/java/com/v2ray/ang/core/AdaptiveTuningEngine.kt")
        val onNetworkChanged = engine.substringAfter("fun onNetworkChanged(context: Context)")
            .substringBefore("fun tick()")
        assertTrue(onNetworkChanged.contains("DnsPinStore.invalidateAll()"))
        assertTrue(onNetworkChanged.contains("HttpUtil.clearDnsCache()"))
        assertTrue(
            "the cache is dropped right after the pins are invalidated",
            onNetworkChanged.indexOf("DnsPinStore.invalidateAll()") <
                    onNetworkChanged.indexOf("HttpUtil.clearDnsCache()")
        )
        assertEquals(1, Regex("HttpUtil\\.clearDnsCache\\(\\)").findAll(onNetworkChanged).count())
    }

    @Test
    fun invalidateAllKeepsAdvancingAcrossRepeatedHandovers() {
        // The regression was "the generation stays 1": three handovers in a row must produce three new values.
        val generations = mutableListOf<Long>()
        val previous = DnsPinStore.storage
        val storage = object : DnsPinStore.Storage {
            private val map = linkedMapOf<String, String>()
            private var generation = 0L
            override fun read(key: String): String? = map[key]
            override fun write(key: String, value: String?) {
                if (value.isNullOrBlank()) map.remove(key) else map[key] = value
            }

            override fun readGeneration(): Long = generation
            override fun writeGeneration(generation: Long) {
                this.generation = generation
            }
        }
        DnsPinStore.useStorageForTest(storage)
        try {
            repeat(3) { generations.add(DnsPinStore.invalidateAll()) }
        } finally {
            DnsPinStore.useStorageForTest(previous)
        }
        assertEquals(listOf(1L, 2L, 3L), generations)
    }
}

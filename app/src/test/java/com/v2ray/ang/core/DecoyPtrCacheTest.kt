package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.BackupManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * DECOY-PTR: the per-network cache of the pointer answer.
 *
 * The cache lives in [NetworkTuningStore] under a network-scoped key and honours `min(recordTTL, 300 s)`; a
 * failed decoy start invalidates it and resolves once more. The storage is injected, so the whole rule is
 * exercised without MMKV.
 */
class DecoyPtrCacheTest {

    private val netA = "n_aaaaaaaa1111"
    private val netB = "n_bbbbbbbb2222"
    private val pointer = AppConfig.DECOY_POINTER_DOMAIN
    private val t0 = 1_000_000L

    private lateinit var storage: InMemoryDecoyPtrStorage

    @Before
    fun setUp() {
        storage = InMemoryDecoyPtrStorage()
        NetworkTuningStore.useDecoyPtrStorageForTest(storage)
        DecoySniResolver.reset()
    }

    @After
    fun tearDown() {
        DecoySniResolver.reset()
        NetworkTuningStore.useDecoyPtrStorageForTest(null)
    }

    private fun install(vararg replies: DecoySniResolver.Reply): FixedDecoyTransport {
        // SNI-002: the fake repeats the last reply, so hand every answer over twice — the chain needs two
        // operators and the same-answer second call must count.
        val dns = FixedDecoyTransport(replies.flatMap { listOf(it, it) })
        DecoySniResolver.useTransportForTest(dns)
        return dns
    }

    @Test
    fun aFreshAnswerIsCachedForItsTtl() {
        val dns = install(DecoySniResolver.Reply.Alias("decoy.example.com", 60))
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0))
        assertEquals(2, dns.servers.size)

        // The in-memory entry answers immediately...
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0 + 1_000))
        assertEquals(2, dns.servers.size)

        // ...and the persisted one answers after the memory is dropped, up to the TTL.
        DecoySniResolver.clearMemoryForTest()
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0 + 59_999))
        assertEquals(2, dns.servers.size)

        // At the deadline the entry is gone and the pointer is resolved again.
        DecoySniResolver.clearMemoryForTest()
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0 + 60_000))
        assertEquals(4, dns.servers.size)
    }

    @Test
    fun theRecordTtlIsCappedAtThreeHundredSeconds() {
        install(DecoySniResolver.Reply.Alias("decoy.example.com", 3_600))
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0))

        assertNotNull(NetworkTuningStore.loadDecoyPtr(netA, pointer, t0 + 299_999))
        assertNull(NetworkTuningStore.loadDecoyPtr(netA, pointer, t0 + 300_000))
        assertEquals(
            t0 + AppConfig.DECOY_PTR_TTL_CAP_MS,
            NetworkTuningStore.loadDecoyPtr(netA, pointer, t0)?.expiresAt,
        )
    }

    @Test
    fun aFailedDecoyStartInvalidatesAndResolvesOnceMore() {
        val dns = install(
            DecoySniResolver.Reply.Alias("old.example.com", 300),
            DecoySniResolver.Reply.Alias("new.example.com", 300),
        )
        assertEquals("old.example.com", DecoySniResolver.resolve(netA, t0))
        assertEquals("old.example.com", NetworkTuningStore.loadDecoyPtr(netA, pointer, t0)?.target)

        assertEquals("new.example.com", DecoySniResolver.refresh(netA, t0 + 1))
        assertEquals(4, dns.servers.size)
        assertEquals(
            "the refreshed answer replaced the stale one",
            "new.example.com",
            NetworkTuningStore.loadDecoyPtr(netA, pointer, t0 + 1)?.target,
        )
    }

    @Test
    fun anotherNetworkNeverInheritsTheAnswer() {
        val dns = install(
            DecoySniResolver.Reply.Alias("a.example.com", 300),
            DecoySniResolver.Reply.Alias("b.example.com", 300),
        )
        assertEquals("a.example.com", DecoySniResolver.resolve(netA, t0))
        assertEquals("b.example.com", DecoySniResolver.resolve(netB, t0))
        assertEquals(4, dns.servers.size)

        assertEquals("a.example.com", NetworkTuningStore.loadDecoyPtr(netA, pointer, t0)?.target)
        assertEquals("b.example.com", NetworkTuningStore.loadDecoyPtr(netB, pointer, t0)?.target)
        assertTrue(DecoyPtrScope.storeKey(netA, pointer) != DecoyPtrScope.storeKey(netB, pointer))
    }

    @Test
    fun theCacheKeyIsNamespacedAndTheEntryIsNeverBackedUp() {
        val key = DecoyPtrScope.storeKey(netA, pointer)
        assertTrue(key.startsWith(DecoyPtrScope.PREFIX))
        val decoded = decodeDecoyPointer()
        assertFalse("the raw domain must not be in the key", key.contains(decoded))
        assertFalse("no label of the domain may leak into the key", key.contains(decoded.split('.')[1]))
        assertFalse(BackupManager.exportsSetting(key))
        assertFalse(BackupManager.exportsSetting("net_ptr_abcdef"))
    }

    @Test
    fun theCodecRejectsExpiredAndMalformedEntries() {
        val encoded = DecoyPtrCodec.encode("decoy.example.com", 5_000)
        assertEquals("decoy.example.com", DecoyPtrCodec.decode(encoded, 4_999)?.target)
        assertNull(DecoyPtrCodec.decode(encoded, 5_000))
        assertNull(DecoyPtrCodec.decode("", 0))
        assertNull(DecoyPtrCodec.decode("garbage", 0))
        assertNull(DecoyPtrCodec.decode("decoy.example.com|not-a-number", 0))
        assertNull(DecoyPtrCodec.decode("decoy.example.com|", 0))
    }

    @Test
    fun aZeroTtlIsUsedButNeverStored() {
        install(DecoySniResolver.Reply.Alias("decoy.example.com", 0))
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0))
        assertNull(NetworkTuningStore.loadDecoyPtr(netA, pointer, t0))
        assertFalse(NetworkTuningStore.saveDecoyPtr(netA, pointer, "decoy.example.com", 0, t0))
    }

    // ── SNI-006: the entry is bound to a generation, and the negative TTL really holds ──────────────────────

    @Test
    fun aNegativeAnswerHoldsForItsWholeNegativeTtl() {
        val dns = install(DecoySniResolver.Reply.Failed)
        assertNull(DecoySniResolver.resolve(netA, t0))
        val afterFirstFailure = dns.servers.size

        assertNull(DecoySniResolver.resolve(netA, t0 + 29_999))
        assertEquals("no lookup may be paid inside the negative TTL", afterFirstFailure, dns.servers.size)

        assertNull(DecoySniResolver.resolve(netA, t0 + 30_000))
        assertTrue("the chain is retried once the negative TTL expired", dns.servers.size > afterFirstFailure)
    }

    @Test
    fun theLongTtlIsCappedInTheMemoryEntryToo() {
        val dns = install(DecoySniResolver.Reply.Alias("decoy.example.com", 3_600))
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0))
        assertEquals(2, dns.servers.size)

        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0 + 299_999))
        assertEquals("the memo entry is still valid", 2, dns.servers.size)

        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0 + 300_000))
        assertEquals("the cap ends both the memo and the disk entry", 4, dns.servers.size)
    }

    @Test
    fun aHandoverGenerationInvalidatesTheMemoAndTheDiskEntry() {
        val dns = install(DecoySniResolver.Reply.Alias("decoy.example.com", 300))
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0))
        assertEquals(2, dns.servers.size)

        storage.epoch = 1L
        DecoySniResolver.clearMemoryForTest()
        assertEquals("decoy.example.com", DecoySniResolver.resolve(netA, t0 + 1))
        assertEquals("an entry of the previous generation must not answer", 4, dns.servers.size)
    }

    @Test
    fun anEpochChangeDuringTheLookupDropsTheAnswer() {
        DecoySniResolver.useTransportForTest(object : DecoySniResolver.Transport {
            override fun lookup(server: String, name: String, timeoutMs: Long): DecoySniResolver.Reply {
                // A handover that lands while the lookup is in flight.
                storage.epoch += 1
                return DecoySniResolver.Reply.Alias("decoy.example.com", 300)
            }
        })
        assertNull(DecoySniResolver.resolve(netA, t0))
        assertTrue("a name of a superseded generation must not be cached", storage.values.isEmpty())
    }

    @Test
    fun anEntryWithoutTheGenerationPrefixIsAMiss() {
        val key = DecoyPtrScope.storeKey(netA, pointer)
        storage.values[key] = DecoyPtrCodec.encode("decoy.example.com", t0 + 60_000)
        assertNull("a legacy entry is a miss", NetworkTuningStore.loadDecoyPtr(netA, pointer, t0))
        assertFalse(
            "an uncapped/zero TTL is never stored",
            NetworkTuningStore.saveDecoyPtr(netA, pointer, "decoy.example.com", AppConfig.DECOY_PTR_TTL_CAP_MS + 1, t0),
        )
    }

    // ── SNI-008: a failed cache write is reported, never assumed ────────────────────────────────────────────

    /** A storage that refuses every write, the way a failing MMKV write does. */
    private class FailingDecoyPtrStorage : NetworkTuningStore.DecoyPtrStorage {
        override fun read(key: String): String? = null
        override fun write(key: String, value: String?) = error("pointer cache write failed")
    }

    private fun source(relative: String): String {
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("$relative must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun aFailingStorageNeverBreaksTheCurrentAnswer() {
        NetworkTuningStore.useDecoyPtrStorageForTest(FailingDecoyPtrStorage())
        install(DecoySniResolver.Reply.Alias("decoy.example.com", 300))

        assertEquals(
            "the current build still gets its answer",
            "decoy.example.com",
            DecoySniResolver.resolve(netA, t0),
        )
        assertFalse(NetworkTuningStore.saveDecoyPtr(netA, pointer, "decoy.example.com", 60_000, t0))
        // Dropping a cache that cannot be written must not throw either.
        NetworkTuningStore.invalidateDecoyPtr(netA, pointer)
    }

    @Test
    fun theAdapterReportsAFailedWriteInsteadOfPretendingSuccess() {
        val store = source("app/src/main/java/com/v2ray/ang/core/NetworkTuningStore.kt")
        assertTrue(
            "a false return of encodeSettings must become a failure, not a silent success",
            store.contains("check(MmkvManager.encodeSettings(key, value.orEmpty())) { \"Pointer cache write failed\" }"),
        )
    }
}

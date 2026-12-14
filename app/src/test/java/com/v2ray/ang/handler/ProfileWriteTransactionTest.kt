package com.v2ray.ang.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** ME-003: a failed second write must not publish metadata/index and must keep the previous payloads. */
class ProfileWriteTransactionTest {

    private class Store {
        var profile: String? = "old-profile"
        var raw: String? = "old-raw"
        var indexPublished = false
        var indexRolledBack = false
    }

    private fun transaction(
        store: Store,
        failProfileWrite: Boolean = false,
        failIndex: Boolean = false,
    ) = ProfileWriteTransaction(
        readProfile = { store.profile },
        readRaw = { store.raw },
        writeProfile = { _, value -> if (failProfileWrite) false else { store.profile = value; true } },
        writeRaw = { _, value -> store.raw = value; true },
        removeProfile = { store.profile = null },
        removeRaw = { store.raw = null },
    )

    @Test
    fun aFailureOnTheSecondWriteRestoresTheRawPayloadAndDoesNotPublish() {
        val store = Store()
        try {
            transaction(store, failProfileWrite = true).execute(
                key = "g",
                profileJson = "new-profile",
                raw = "new-raw",
                publishIndex = { store.indexPublished = true; true },
                rollbackIndex = { store.indexRolledBack = true },
            )
            fail("the transaction must fail")
        } catch (_: ProfileStorageException) {
            // expected
        }
        assertEquals("old-profile", store.profile)
        assertEquals("old-raw", store.raw)
        assertFalse(store.indexPublished)
        assertTrue(store.indexRolledBack)
    }

    @Test
    fun aNewProfileThatFailsIsNotLeftBehind() {
        val store = Store().apply { profile = null; raw = null }
        try {
            transaction(store, failProfileWrite = true).execute("g", "new-profile", "new-raw", { true })
            fail("the transaction must fail")
        } catch (_: ProfileStorageException) {
            // expected
        }
        assertNull(store.profile)
        assertNull(store.raw)
    }

    @Test
    fun anIndexFailureRollsBothPayloadsBack() {
        val store = Store()
        try {
            transaction(store, failIndex = true).execute(
                key = "g",
                profileJson = "new-profile",
                raw = "new-raw",
                publishIndex = { false },
                rollbackIndex = { store.indexRolledBack = true },
            )
            fail("the transaction must fail")
        } catch (_: ProfileStorageException) {
            // expected
        }
        assertEquals("old-profile", store.profile)
        assertEquals("old-raw", store.raw)
        assertTrue(store.indexRolledBack)
    }

    @Test
    fun aSuccessfulSavePublishesEverything() {
        val store = Store()
        transaction(store).execute(
            key = "g",
            profileJson = "new-profile",
            raw = "new-raw",
            publishIndex = { store.indexPublished = true; true },
        )
        assertEquals("new-profile", store.profile)
        assertEquals("new-raw", store.raw)
        assertTrue(store.indexPublished)
    }
}

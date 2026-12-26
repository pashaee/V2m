package com.v2ray.ang.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-014: `startLock` was released twice after a stuck start was recovered.
 *
 * `kotlinx.coroutines.sync.Mutex` is owner-based, so a bare `unlock()` only ever worked for the holder. The
 * service now keeps the holder's token, releases a stale lock with that same token and skips the worker's
 * `finally` unlock once the token is no longer held.
 *
 * `CoreVpnService` extends `VpnService`, so this guard pins the rules on the real source.
 */
class VpnStartLockOwnerGuardTest {

    private fun serviceSource(): String {
        val relative = "app/src/main/java/com/v2ray/ang/service/CoreVpnService.kt"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("CoreVpnService.kt must be reachable from the test working directory", found != null)
        return found!!.readText().replace("\r\n", "\n")
    }

    @Test
    fun theLockIsAlwaysReleasedWithItsOwnerToken() {
        val source = serviceSource()
        // No ownerless unlock survives: with an owner-based Mutex it either throws or releases the wrong lock.
        assertEquals(0, Regex("startLock\\.unlock\\(\\)").findAll(source).count())
        assertEquals(2, Regex("startLock\\.unlock\\((staleOwner|lockOwner)\\)").findAll(source).count())
        assertTrue(source.contains("private val startLock = Mutex()"))
        assertTrue(source.contains("if (!startLock.tryLock(lockOwner)) {"))
    }

    @Test
    fun aStaleLockIsClearedWithTheHoldersTokenOnly() {
        val source = serviceSource()
        val stale = source.substringAfter("Clearing stale start lock")
            .substringBefore("val lockOwner = Any()")
        assertTrue(stale.contains("val staleOwner = startLockOwner"))
        assertTrue(stale.contains("if (staleOwner != null && startLock.holdsLock(staleOwner)) startLock.unlock(staleOwner)"))
        // The token the worker will unlock with is published right after the lock is taken.
        assertTrue(source.contains("@Volatile\n    private var startLockOwner: Any? = null"))
        assertTrue(
            "the owner token is published before the worker starts",
            source.indexOf("startLockOwner = lockOwner") < source.indexOf("worker.launch {")
        )
    }

    @Test
    fun theWorkerSkipsTheUnlockWhenCleanupAlreadyReleasedIt() {
        val source = serviceSource()
        val finallyBlock = source.substringAfter("} finally {").substringBefore("return START_STICKY")
        assertTrue(finallyBlock.contains("if (startLock.holdsLock(lockOwner)) {"))
        assertTrue(finallyBlock.contains("startLockOwner = null"))
        assertTrue(finallyBlock.contains("startLock.unlock(lockOwner)"))
        assertTrue(
            "the elapsed stamp still resets regardless of who releases the lock",
            finallyBlock.indexOf("startLockAcquiredElapsed = 0L") < finallyBlock.indexOf("if (startLock.holdsLock(lockOwner))")
        )
    }
}

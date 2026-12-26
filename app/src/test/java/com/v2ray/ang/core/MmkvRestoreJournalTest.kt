package com.v2ray.ang.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-002: an interrupted MMKV restore must never leave the journal marker set, because every read then waits
 * `RESTORE_WAIT_MS` and every write is refused for the rest of the process lifetime.
 *
 * The manager itself needs the native MMKV library, so this guard pins the escape hatches of
 * `recoverInterruptedRestore` on the real source text, next to the pure-policy tests in
 * [MmkvRecoveryPolicyTest] and [MmkvRecoveryDeciderTest].
 */
class MmkvRestoreJournalTest {

    private fun managerSource(): String {
        val relative = "app/src/main/java/com/v2ray/ang/handler/MmkvManager.kt"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertTrue("MmkvManager.kt must be reachable from the test working directory", found != null)
        return found!!.readText()
    }

    private fun recoverBody(source: String): String =
        source.substringAfter("private fun recoverInterruptedRestore()")
            .substringBefore("private fun releaseRestoreJournal()")

    @Test
    fun bothFailurePathsReleaseTheJournal() {
        val recover = recoverBody(managerSource())
        // One release on the "snapshot missing or unreadable" branch, one on the exception branch.
        assertEquals(2, Regex("releaseRestoreJournal\\(\\)").findAll(recover).count())
        val elseBranch = recover.substringAfter("} else {").substringBefore("} catch")
        assertTrue("the unreadable-snapshot branch must release the journal", elseBranch.contains("releaseRestoreJournal()"))
        val catchBranch = recover.substringAfter("} catch (e: Exception) {")
        assertTrue("the exception branch must release the journal", catchBranch.contains("releaseRestoreJournal()"))
    }

    @Test
    fun releasingTheJournalOnlyClearsTheMarkerAndTheSnapshotPointer() {
        val source = managerSource()
        val release = source.substringAfter("private fun releaseRestoreJournal()").substringBefore("}").trimEnd()
        assertTrue(release.contains("mainStorage.encode(KEY_RESTORE_ACTIVE, false)"))
        assertTrue(release.contains("mainStorage.remove(KEY_RESTORE_SNAPSHOT)"))
        // Releasing the journal must never wipe user data.
        assertFalse(release.contains("clearAll"))
        assertFalse(release.contains("removeValuesForKeys"))
    }
}

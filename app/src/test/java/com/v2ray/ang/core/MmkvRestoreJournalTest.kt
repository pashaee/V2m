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
    fun aRepeatedRecoveryIsANoOpOnceTheJournalIsClear() {
        val source = managerSource()
        val recover = recoverBody(source)
        // Clearing the marker first makes every later call return before touching the snapshot again, so two
        // processes racing at startup cannot both roll the snapshot back.
        assertTrue(recover.contains("if (!restoreMarkerSet()) return"))
        assertTrue(recover.indexOf("if (!restoreMarkerSet()) return") < recover.indexOf("MMKV.restoreAllFromDirectory"))
        // The process runs the recovery exactly once, right after MMKV itself is initialized.
        assertEquals(1, Regex("recoverInterruptedRestore\\(\\)").findAll(source).count() - 1)
        val initialize = source.substringAfter("fun initialize(context: Context)").substringBefore("private fun recoverFromStorageError")
        assertTrue(initialize.contains("recoverInterruptedRestore()"))
    }

    @Test
    fun theReleasedMarkerIsTheSameOneThatBlocksReadsAndWrites() {
        val source = managerSource()
        // stableRead and writeAllowed both wait on the marker, so clearing exactly this key is what unblocks them.
        val stableRead = source.substringAfter("private inline fun <T> stableRead(").substringBefore("private fun writeAllowed()")
        assertTrue(stableRead.contains("restoreMarkerSet()"))
        val writeAllowed = source.substringAfter("private fun writeAllowed():").substringBefore("private fun ensureWriteAllowed()")
        assertTrue(writeAllowed.contains("restoreMarkerSet()"))
        val release = source.substringAfter("private fun releaseRestoreJournal()").substringBefore("\n    /**")
        assertTrue(release.contains("KEY_RESTORE_ACTIVE, false"))
    }

    @Test
    fun anotherLiveOwnerKeepsItsJournalFromBeingRolledBack() {
        val source = managerSource()
        val recover = recoverBody(source)
        // BUG-013: the owner check runs before the snapshot is restored, so a process that is still
        // publishing is never rolled back by a sibling that started in the middle of it.
        assertTrue(recover.contains("if (isRestoreOwnerAlive()) return"))
        assertTrue(
            "the owner check must precede the marker check's restore path",
            recover.indexOf("if (isRestoreOwnerAlive()) return") < recover.indexOf("MMKV.restoreAllFromDirectory")
        )
        val owner = source.substringAfter("private fun isRestoreOwnerAlive(): Boolean")
            .substringBefore("private fun recoverInterruptedRestore()")
        assertTrue(owner.contains("mainStorage.decodeInt(KEY_RESTORE_OWNER, 0)"))
        assertTrue("a process must not treat its own pid as a live sibling", owner.contains("pid != android.os.Process.myPid()"))
        assertTrue(owner.contains("File(\"/proc/\$pid\").exists()"))
        // The journal is stamped with the owner before the marker opens it, and the key lives outside the
        // staged namespace so a staged value cannot collide with it.
        val publish = source.substringAfter("override fun publish(): Boolean")
        val ownerWrite = publish.indexOf("mainStorage.encode(KEY_RESTORE_OWNER, android.os.Process.myPid())")
        assertTrue(ownerWrite >= 0)
        assertTrue(ownerWrite < publish.indexOf("mainStorage.encode(KEY_RESTORE_ACTIVE, true)"))
        assertTrue(source.contains("private const val KEY_RESTORE_OWNER = \"RESTORE_OWNER_PID\""))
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

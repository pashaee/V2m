package com.v2ray.ang.core

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-007: MMKV refuses writes while a restore is in progress (`ProfileStorageException`). An unguarded write in
 * `viewModelScope` or on the main thread would crash the app instead of showing a failure toast.
 */
class MainViewModelWriteGuardTest {

    private fun viewModelSource(): String {
        val relative = "app/src/main/java/com/v2ray/ang/ui/main/MainViewModel.kt"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertNotNull("MainViewModel.kt must be reachable from the test working directory", found)
        return found!!.readText()
    }

    @Test
    fun everyMmkvWriteIsGuarded() {
        val source = viewModelSource()

        val reload = source.substringAfter("fun reloadServerList()").substringBefore("fun reloadAllGroups(")
        assertTrue("reloadServerList must catch failures", reload.contains("} catch (error: Exception) {"))
        assertTrue("cancellation must still propagate", reload.contains("throw cancelled"))

        val select = source.substringAfter("fun updateSelectedGuid(guid: String)").substringBefore("fun refreshSelectedGuid()")
        assertTrue("setSelectServer must be guarded", select.contains("try {"))
        assertTrue(select.contains("} catch (e: Exception) {"))
        assertTrue(select.contains("toastError(R.string.toast_failure)"))

        val remove = source.substringAfter("fun removeServerAndRefresh(guid: String)").substringBefore("fun moveServer(")
        assertTrue("removeServer must be guarded", remove.contains("} catch (error: Exception) {"))
        assertTrue("cancellation must still propagate", remove.contains("throw cancelled"))
        assertTrue(remove.contains("toastError(R.string.toast_failure)"))
    }
}

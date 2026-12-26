package com.v2ray.ang.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-009: a single 1 s TCP pre-check marked healthy nodes as failed on Iranian mobile links, which fed
 * `removeInvalidServer` and the adaptive watchdog.
 */
class TcpProbeGuardTest {

    private fun serviceSource(): String {
        val relative = "app/src/main/java/com/v2ray/ang/service/RealPingWorkerService.kt"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertNotNull("RealPingWorkerService.kt must be reachable from the test working directory", found)
        return found!!.readText()
    }

    @Test
    fun theRealPingPreCheckRetriesWithALongerTimeout() {
        val source = serviceSource()
        assertFalse("the 1 s one-shot probe must be gone", source.contains("socketConnectTime(url, port, 1000)"))
        assertTrue(source.contains("const val TCP_PROBE_TIMEOUT_MS = 2000"))
        assertTrue(source.contains("private fun tcpProbe(host: String, port: Int, attempts: Int): Long"))
        val realPing = source.substringAfter("private suspend fun startRealPing(")
            .substringBefore("private fun startTcping(")
        assertTrue("real-ping must allow a second attempt", realPing.contains("tcpProbe(url, port, attempts = 2)"))
        val tcping = source.substringAfter("private fun startTcping(")
        assertTrue("plain tcping keeps one attempt", tcping.contains("tcpProbe(url, port, attempts = 1)"))
    }
}

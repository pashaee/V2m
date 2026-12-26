package com.v2ray.ang.ui

import com.v2ray.ang.util.Utils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-006: a shared `vmess://<base64>` payload contains `+`; `URLDecoder` turned it into a space and a malformed
 * `%` left the activity on screen with nothing behind it.
 */
class UrlSchemePayloadTest {

    @Test
    fun aPlusSignSurvivesTheExternalDecode() {
        val payload = "vmess://eyJ2IjoiMiIsInBzIjoiYSsxIn0="
        assertEquals(payload, Utils.decodeURIComponent(payload))
    }

    @Test
    fun aMalformedPercentDoesNotThrow() {
        val raw = "v2rayng://install-config?url=%zz"
        assertEquals(raw, Utils.decodeURIComponent(raw))
    }

    @Test
    fun theActivityDecodesWithTheProjectHelperAndFinishesOnError() {
        val relative = "app/src/main/java/com/v2ray/ang/ui/UrlSchemeActivity.kt"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertNotNull("UrlSchemeActivity.kt must be reachable from the test working directory", found)
        val source = found!!.readText()
        assertFalse("URLDecoder must not be used for the shared payload", source.contains("URLDecoder"))
        assertTrue(source.contains("Utils.decodeURIComponent(uriString)"))
        val catchBlock = source.substringAfter("LogUtil.e(AppConfig.TAG, \"Error processing URL scheme\", e)")
            .substringBefore("}")
        assertTrue("the error path must finish the activity", catchBlock.contains("finish()"))
    }
}

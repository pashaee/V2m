package com.v2ray.ang.core

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-005: Firebase Analytics must stay off unless the owner turns it on in code, and nothing on the
 * connect/update/health-check path may depend on Google.
 */
class FirebaseAnalyticsOptOutTest {

    private fun manifest(): String {
        val relative = "app/src/main/AndroidManifest.xml"
        val found = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertNotNull("AndroidManifest.xml must be reachable from the test working directory", found)
        return found!!.readText()
    }

    @Test
    fun analyticsCollectionIsDisabledByMetaData() {
        val manifest = manifest()
        listOf(
            "firebase_analytics_collection_enabled",
            "google_analytics_adid_collection_enabled",
            "google_analytics_default_allow_ad_personalization_signals",
        ).forEach { key ->
            val block = manifest.substringAfter("android:name=\"$key\"", "")
            assertTrue("$key must be declared in the manifest", block.isNotEmpty())
            assertTrue("$key must be false", block.substringBefore("/>").contains("android:value=\"false\""))
        }
    }
}

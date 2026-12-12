package com.v2ray.ang.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CR-01: an external `v2rayng://` link or share-sheet payload must be additive.
 *
 * The old external path called `importBatchConfig(url, "", false)`, which replaced the whole default
 * group and deleted its payloads. These tests pin the index arithmetic and the policy that the
 * external entry point now uses.
 */
class UrlSchemeImportTest {

    private val existing = (1..20).map { "guid-$it" }

    @Test
    fun externalImportAppendsToTheExistingGroup() {
        val next = ProfileIndexPolicy.nextIndex(
            current = existing,
            incoming = listOf("imported"),
            append = ExternalImportPolicy.append(),
        )

        assertEquals(21, next.size)
        assertEquals("imported", next.first())
        assertTrue(next.containsAll(existing))
    }

    @Test
    fun replaceSemanticsAreStillAvailableForSubscriptionsOnly() {
        val next = ProfileIndexPolicy.nextIndex(
            current = existing,
            incoming = listOf("node-a", "node-b"),
            append = false,
        )

        // Replacement (subscription refresh) intentionally drops the old index; the external entry
        // point must never pass append=false again.
        assertEquals(2, next.size)
        assertEquals(setOf("node-a", "node-b"), next.toSet())
    }

    @Test
    fun appendingAnAlreadyIndexedGuidDoesNotDuplicateIt() {
        val next = ProfileIndexPolicy.nextIndex(
            current = existing,
            incoming = listOf("guid-7"),
            append = true,
        )

        assertEquals(20, next.size)
        assertEquals(1, next.count { it == "guid-7" })
    }

    @Test
    fun externalPolicyIsAdditiveAndKeepsTheSelectedGroup() {
        assertTrue(ExternalImportPolicy.append())
        assertEquals("group-42", ExternalImportPolicy.targetGroup("group-42"))
        assertEquals("", ExternalImportPolicy.targetGroup(null))
    }
}

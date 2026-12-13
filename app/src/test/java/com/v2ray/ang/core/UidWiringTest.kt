package com.v2ray.ang.core

import com.v2ray.ang.util.PackageUidResolver
import com.v2ray.ang.util.Utils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wiring checks for ME-01 (per-user uid) and ME-03 (the classifier now used by `Utils.isValidSubUrl`).
 *
 * Both are pure enough to pin on a JVM; the actual `getPackageUidAsUser` call and the editor banner are device work.
 */
class UidWiringTest {

    @Test
    fun theUserIdIsDerivedFromTheUidRange() {
        // owner
        assertEquals(0, PackageUidResolver.userIdForUid(10123))
        // work profile (user 10, app 234)
        assertEquals(10, PackageUidResolver.userIdForUid(1_000_234))
        assertEquals(11, PackageUidResolver.userIdForUid(1_100_045))
        // A sentinel/unknown uid must not produce a negative user.
        assertEquals(0, PackageUidResolver.userIdForUid(-1))
    }

    @Test
    fun theUnresolvedAccessorIsSafeWithoutAndroid() {
        // The editor reads this set; with no resolution attempt in this JVM it must simply be empty (no crash).
        assertTrue(PackageUidResolver.unresolved().isEmpty())
    }

    @Test
    fun theSubscriptionUrlRuleIsThePureClassifier() {
        // https anywhere
        assertTrue(Utils.isValidSubUrl("https://sub.example.com/x"))
        // http only for loopback / LAN, including an IPv6 ULA (the ME-03 over-rejection)
        assertTrue(Utils.isValidSubUrl("http://127.0.0.1:8080/sub"))
        assertTrue(Utils.isValidSubUrl("http://192.168.1.10/sub"))
        assertTrue(Utils.isValidSubUrl("http://[fd00::1]/sub"))
        // a public http URL stays rejected (the old rule required https outside the LAN)
        assertFalse(Utils.isValidSubUrl("http://sub.example.com/x"))
        assertFalse(Utils.isValidSubUrl("ftp://sub.example.com/x"))
        assertFalse(Utils.isValidSubUrl(""))
    }
}

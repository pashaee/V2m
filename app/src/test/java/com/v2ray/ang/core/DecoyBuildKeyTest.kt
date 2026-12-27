package com.v2ray.ang.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SNI-004: the decoy verdict belongs to one **core build**, not to a core version.
 *
 * The identity is `version:updateTime:fileLength`, so a reinstall that keeps the version starts cold and a
 * verdict can never leak from one build to the next. Without a bound build nothing may be emitted at all.
 */
class DecoyBuildKeyTest {

    @After
    fun tearDown() {
        CoreConfigCapabilities.bindDecoyBuild(null)
    }

    private fun identity(version: String, update: Long, length: Long): String = "$version:$update:$length"

    @Test
    fun anUnknownLiveVersionLeavesNoVerdictToEmit() {
        assertNull(
            "an unknown live version must not produce a verdict",
            Decoy222CapabilityProbe.ensureVerdict(null, CapabilityKeyCodec.UNKNOWN_VERSION),
        )
        assertNull(
            "a probe that could not decide must not leave a readable verdict",
            CoreConfigCapabilities.isDecoy222Supported(),
        )
        // A version-only key (the old scheme) is not the build key, so it cannot answer for this build either.
        assertNotEquals(
            CapabilityKeyCodec.key("26.3.27", CapabilityKeyCodec.CAP_DECOY222),
            CapabilityKeyCodec.key(identity("26.3.27", 1_000L, 30_000_000L), CapabilityKeyCodec.CAP_DECOY222),
        )
    }

    @Test
    fun theBuildIdentityIsCarriedByTheVerdictKey() {
        val build = identity("26.3.27", 1_700_000_000_000L, 31_457_280L)
        val key = CapabilityKeyCodec.key(build, CapabilityKeyCodec.CAP_DECOY222)
        assertTrue(key.startsWith(CapabilityKeyCodec.PREFIX))
        assertEquals(build to CapabilityKeyCodec.CAP_DECOY222, CapabilityKeyCodec.parse(key))
        assertTrue(CapabilityKeyCodec.isCurrent(key, build))
    }

    @Test
    fun aRejectedBuildStaysRejectedForTheWholeProcess() {
        val build = identity("26.3.28", 1_700_000_000_001L, 31_457_281L)
        CoreConfigCapabilities.bindDecoyBuild(build)
        CoreConfigCapabilities.markDecoy222(false)
        assertEquals(false, CoreConfigCapabilities.isDecoy222Supported())

        // The binding survives a re-bind of the same build (a second probe in the same process).
        CoreConfigCapabilities.bindDecoyBuild(build)
        assertEquals(
            "a negative verdict of this build must not flip back in the same process",
            false,
            CoreConfigCapabilities.isDecoy222Supported(),
        )
        assertNull(
            "the same answer must not be stored as a verdict of another build",
            run {
                CoreConfigCapabilities.bindDecoyBuild(identity("26.3.28", 1_700_000_000_002L, 31_457_281L))
                CoreConfigCapabilities.isDecoy222Supported()
            },
        )
    }

    @Test
    fun aSameVersionReinstallStartsCold() {
        val first = identity("26.3.29", 1_700_000_000_000L, 31_457_280L)
        val laterUpdate = identity("26.3.29", 1_700_000_000_500L, 31_457_280L)
        val otherLength = identity("26.3.29", 1_700_000_000_000L, 31_457_281L)
        assertNotEquals(first, laterUpdate)
        assertNotEquals(first, otherLength)

        CoreConfigCapabilities.bindDecoyBuild(first)
        CoreConfigCapabilities.markDecoy222(false)
        assertEquals(false, CoreConfigCapabilities.isDecoy222Supported())

        CoreConfigCapabilities.bindDecoyBuild(laterUpdate)
        assertNull("a newer install of the same version is a cold start", CoreConfigCapabilities.isDecoy222Supported())

        CoreConfigCapabilities.bindDecoyBuild(otherLength)
        assertNull("a rebuilt library of the same version is a cold start", CoreConfigCapabilities.isDecoy222Supported())
    }
}

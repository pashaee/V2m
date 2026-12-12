package com.v2ray.ang.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CR-02: the exported Tasker receiver must only act on bundles that carry the provisioned token.
 *
 * A signature permission cannot be used (Tasker is a third-party app), so the plugin editor embeds a
 * random token in the bundle and the receiver validates it here.
 */
class TaskerBundleTest {

    private val token = "0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun authenticatedBundleProducesACommand() {
        val command = TaskerCommand.parse(
            switch = true,
            guid = "Default",
            token = token,
            expectedToken = token,
        )

        assertEquals(TaskerCommand.Command(true, "Default"), command)
    }

    @Test
    fun stopCommandIsAccepted() {
        val command = TaskerCommand.parse(false, "guid-1", token, token)
        assertEquals(TaskerCommand.Command(false, "guid-1"), command)
    }

    @Test
    fun missingOrWrongTokenIsRejected() {
        assertNull(TaskerCommand.parse(true, "Default", null, token))
        assertNull(TaskerCommand.parse(true, "Default", "", token))
        assertNull(TaskerCommand.parse(true, "Default", token.dropLast(1), token))
        assertNull(TaskerCommand.parse(true, "Default", token.uppercase(), token))
    }

    @Test
    fun noProvisionedTokenRejectsEverything() {
        assertNull(TaskerCommand.parse(true, "Default", token, null))
        assertNull(TaskerCommand.parse(true, "Default", token, ""))
    }

    @Test
    fun malformedCommandIsRejectedEvenWithAGoodToken() {
        assertNull(TaskerCommand.parse(null, "Default", token, token))
        assertNull(TaskerCommand.parse(true, null, token, token))
        assertNull(TaskerCommand.parse(true, "", token, token))
    }

    @Test
    fun generatedTokensAreWellFormedAndDistinct() {
        val first = TaskerCommand.newToken()
        val second = TaskerCommand.newToken()

        assertTrue(TaskerCommand.isWellFormed(first))
        assertTrue(TaskerCommand.isWellFormed(second))
        assertNotEquals(first, second)
        assertTrue(TaskerCommand.tokensEqual(first, first))
        assertFalse(TaskerCommand.tokensEqual(first, second))
    }

    @Test
    fun tokenShapeCheckRejectsDegenerateValues() {
        assertFalse(TaskerCommand.isWellFormed(null))
        assertFalse(TaskerCommand.isWellFormed("short"))
        assertFalse(TaskerCommand.isWellFormed(token.uppercase()))
        assertFalse(TaskerCommand.tokensEqual(null, null))
        assertFalse(TaskerCommand.tokensEqual("", ""))
    }
}

package com.v2ray.ang.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ME-011: one credential encoder for both hev paths; quotes survive, control characters are rejected. */
class HevConfigEncoderTest {

    @Test
    fun aSingleQuoteIsEscapedWithoutChangingTheValue() {
        assertEquals("'pa''ss'", HevConfig.quote("pa'ss"))
        val sb = StringBuilder()
        HevConfig.appendCredentialLines(sb, "us'er", "pa'ss")
        val text = sb.toString()
        assertTrue(text.contains("username: 'us''er'"))
        assertTrue(text.contains("password: 'pa''ss'"))
    }

    @Test
    fun unicodeIsPreserved() {
        val sb = StringBuilder()
        HevConfig.appendCredentialLines(sb, "کاربر", "رمز🔐")
        assertTrue(sb.toString().contains("username: 'کاربر'"))
        assertTrue(sb.toString().contains("password: 'رمز🔐'"))
    }

    @Test(expected = HevConfig.InvalidCredentialException::class)
    fun aNewlineInTheUsernameIsRejected() {
        HevConfig.appendCredentialLines(StringBuilder(), "user\nHEVCFG", "pass")
    }

    @Test(expected = HevConfig.InvalidCredentialException::class)
    fun aCarriageReturnAndControlCharacterAreRejected() {
        HevConfig.requireValid("pa\rss", "password")
        HevConfig.requireValid("pa\u0000ss", "password")
    }

    @Test
    fun aTabIsRejectedBecauseItIsAControlCharacter() {
        assertFalse(HevConfig.isValidCredential("user\tname"))
        assertTrue(HevConfig.isValidCredential("user name"))
    }

    @Test
    fun aHalfCredentialsPairIsRejected() {
        assertFalse(HevConfig.validatePair("user", null))
        assertFalse(HevConfig.validatePair(null, "pass"))
        assertTrue(HevConfig.validatePair(null, null))
        assertTrue(HevConfig.validatePair("user", "pass"))
    }
}

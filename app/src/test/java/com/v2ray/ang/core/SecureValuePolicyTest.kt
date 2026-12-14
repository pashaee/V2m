package com.v2ray.ang.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ME-006: corrupt ciphertext must never be interpreted as a legacy plaintext credential. */
class SecureValuePolicyTest {

    @Test
    fun plaintextAndCiphertextAreDistinguished() {
        assertTrue(SecureValuePolicy.isLegacyPlaintext("hunter2"))
        assertFalse(SecureValuePolicy.isLegacyPlaintext("enc1:AAAA"))
        assertTrue(SecureValuePolicy.isCiphertext("enc1:AAAA"))
        assertFalse(SecureValuePolicy.isCiphertext("hunter2"))
        assertFalse(SecureValuePolicy.isLegacyPlaintext(""))
        assertFalse(SecureValuePolicy.isLegacyPlaintext(null))
    }

    @Test
    fun corruptedCiphertextIsNotTreatedAsPlaintext() {
        val corrupt = "enc1:not-a-valid-payload"
        assertFalse(SecureValuePolicy.isLegacyPlaintext(corrupt))
        assertTrue(SecureValuePolicy.isCorruptCiphertext(corrupt, decrypted = null))
        assertFalse(SecureValuePolicy.isUsable(corrupt, decrypted = null))
    }

    @Test
    fun aSuccessfullyDecryptedOrLegacyValueIsUsable() {
        assertTrue(SecureValuePolicy.isUsable("enc1:AAAA", decrypted = "hunter2"))
        assertTrue(SecureValuePolicy.isUsable("hunter2", decrypted = "hunter2"))
        assertTrue(SecureValuePolicy.isUsable("", decrypted = null))
        assertTrue(SecureValuePolicy.isUsable(null, decrypted = null))
    }
}

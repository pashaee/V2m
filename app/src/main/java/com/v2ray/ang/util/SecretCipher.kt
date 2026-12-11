package com.v2ray.ang.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.v2ray.ang.AppConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts confidential payloads before they are written to MMKV.
 *
 * Profile payloads contain server passwords, UUIDs, WireGuard private keys and subscription tokens; WebDAV
 * entries contain credentials. They must not be readable straight from `files/mmkv/` (rooted device, adb
 * backup, extracted data). The AES-GCM key lives in the Android Keystore and never leaves it.
 *
 * Values written by older builds are plain strings without [PREFIX]; [decryptOrSelf] returns them unchanged,
 * so the migration happens lazily (the next write of an entry stores it encrypted).
 */
object SecretCipher {

    private const val PREFIX = "enc1:"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "v2m_mmkv_secret_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BITS = 128

    @Volatile
    private var unavailable = false

    /** True when the value was written through [encrypt]. */
    fun isEncrypted(value: String): Boolean = value.startsWith(PREFIX)

    /**
     * Encrypts [plainText] for storage.
     *
     * @return `enc1:base64(iv||ciphertext)`, or [plainText] itself when the Keystore is not available so that
     * the app keeps working instead of losing data.
     */
    fun encrypt(plainText: String): String {
        if (unavailable) {
            return plainText
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val payload = ByteArray(cipher.iv.size + encrypted.size)
            System.arraycopy(cipher.iv, 0, payload, 0, cipher.iv.size)
            System.arraycopy(encrypted, 0, payload, cipher.iv.size, encrypted.size)
            PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "SecretCipher: encryption failed, storing plaintext", e)
            plainText
        }
    }

    /**
     * Decrypts a value produced by [encrypt]; anything else is returned untouched (legacy plaintext).
     */
    fun decryptOrSelf(stored: String): String {
        if (!isEncrypted(stored)) {
            return stored
        }
        return try {
            val payload = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (payload.size <= IV_LENGTH) {
                LogUtil.w(AppConfig.TAG, "SecretCipher: truncated payload, value dropped")
                return ""
            }
            val iv = payload.copyOfRange(0, IV_LENGTH)
            val cipherText = payload.copyOfRange(IV_LENGTH, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "SecretCipher: decryption failed, value dropped", e)
            ""
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

package com.v2ray.ang.core

/**
 * ME-006 (pure part): how a stored secret value is interpreted.
 *
 * `enc1:` values are ciphertext. A value that claims to be ciphertext but cannot be decrypted is
 * **not** treated as legacy plaintext — that would turn a damaged value into a readable credential
 * and could overwrite the healthy previous value. Legacy plaintext is recognised only when the value
 * has no ciphertext prefix at all.
 */
internal object SecureValuePolicy {

    const val PREFIX = "enc1:"

    fun isCiphertext(raw: String?): Boolean = raw?.startsWith(PREFIX) == true

    /** A non-empty value without the prefix is a pre-ME-006 plaintext entry that needs migration. */
    fun isLegacyPlaintext(raw: String?): Boolean =
        !raw.isNullOrEmpty() && !isCiphertext(raw)

    /** The in-memory value is usable only if it decrypted, or if it was legacy plaintext. */
    fun isUsable(raw: String?, decrypted: String?): Boolean = when {
        raw.isNullOrEmpty() -> true
        isCiphertext(raw) -> decrypted != null
        else -> true
    }

    /** True when a read must not silently fall back to the raw bytes. */
    fun isCorruptCiphertext(raw: String?, decrypted: String?): Boolean =
        isCiphertext(raw) && decrypted == null
}

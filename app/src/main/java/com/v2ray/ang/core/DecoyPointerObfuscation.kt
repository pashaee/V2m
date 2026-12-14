package com.v2ray.ang.core

/**
 * DECOY-OBF phase: the owner-controlled pointer name is stored **encoded**, never as a literal.
 *
 * This is **obscurity, not security**. Anyone who runs the app can recover the name (it is also visible in the
 * DNS question the resolver sends and comes back in reverse engineering); the only goal is that no source file,
 * resource or APK string table carries the name in clear text. The real protection stays the owner's CNAME
 * rotation in the DNS panel, which changes the decoy without an app update.
 *
 * The transform is a reversible per-character XOR with a short rolling key. It is deliberately trivial: no
 * crypto, no dependency, no state, fully covered by a JVM unit test. The key lives beside the payload because
 * it only has to defeat `strings`-style scanning, not an analyst.
 */
internal object DecoyPointerObf {

    /** Rolling-key seed. Not a secret: see the class note (obscurity only). */
    private const val KEY = 0x6D

    /** Per-character key increment, so a repeated letter does not repeat its encoded byte. */
    private const val STEP = 0x1F

    /**
     * Substitute key for the one index where the schedule degenerates to zero (0x6D + 13 × 0x1F ≡ 0 mod 256).
     * Without it that character would be stored as itself; the substitute keeps "no position stores its own
     * character" true for any pointer length.
     */
    private const val ZERO_KEY_SUBSTITUTE = 0xA5

    /**
     * The pointer name, one `Int` per character, stored as
     * `charCode XOR ((KEY + index * STEP) and 0xFF)`.
     *
     * Kept as an `IntArray` on purpose: it must never surface as a string literal in the dex string table, and
     * it must not be readable by a plain `strings` scan of the APK.
     */
    private val DECOY_POINTER_ENC = intArrayOf(
        0x1E, 0xE2, 0xC2, 0xE4, 0x9F, 0x3A, 0x4A, 0x27,
        0x16, 0xF0, 0xC6, 0xB0, 0x92, 0x8B, 0x6D, 0x4B,
    )

    /** The rolling key byte for [index]; never zero, so no character is ever stored as itself. */
    private fun keyAt(index: Int): Int =
        ((KEY + index * STEP) and 0xFF).takeIf { it != 0 } ?: ZERO_KEY_SUBSTITUTE

    /**
     * Decodes [encoded] back to the pointer name.
     *
     * Pure: byte-coded input in, `String` out, no I/O and no shared state, so the JVM tests cover it directly.
     * The default argument is the stored constant, which is what production reads.
     */
    fun decode(encoded: IntArray = DECOY_POINTER_ENC): String =
        buildString(encoded.size) {
            encoded.forEachIndexed { index, value ->
                append(((value xor keyAt(index)) and 0xFF).toChar())
            }
        }

    /** Applies the same transform; exists so the tests can prove the round trip in both directions. */
    fun encode(plain: String): IntArray =
        IntArray(plain.length) { index -> plain[index].code xor keyAt(index) }

    /** A copy of the stored constant, so a test can assert it is not the clear text. */
    fun encoded(): IntArray = DECOY_POINTER_ENC.copyOf()
}

/**
 * DECOY-OBF: the single way back from the encoded constant to the pointer name.
 *
 * Used by the constants and by [DecoySniResolver]; the only place that logs the decoded value is the resolver's
 * debug line on a total resolution failure (`LogUtil.d`, never `LogUtil.i`).
 */
internal fun decodeDecoyPointer(): String = DecoyPointerObf.decode()

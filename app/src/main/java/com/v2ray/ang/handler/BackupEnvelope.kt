package com.v2ray.ang.handler

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.dto.entities.AssetUrlItem
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.WebDavConfig
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable, versioned description of everything the user configured.
 *
 * The MMKV stores encrypt secrets with a Keystore key that never leaves the device, so a raw store dump
 * cannot be restored anywhere else. This envelope carries the *decrypted* values instead, so a backup
 * taken on one device can be restored on another. Optionally it is encrypted with a passphrase
 * (PBKDF2 + AES-GCM) that the user supplies.
 */
data class BackupEnvelope(
    val exportedAt: Long,
    val appVersion: String,
    val profiles: List<BackupProfile> = emptyList(),
    val groups: List<BackupGroup> = emptyList(),
    val subscriptions: List<BackupSubscription> = emptyList(),
    val webdav: WebDavConfig? = null,
    val routingRulesets: List<RulesetItem> = emptyList(),
    val assets: List<BackupAsset> = emptyList(),
    val settings: BackupSettings = BackupSettings(),
)

data class BackupProfile(
    val guid: String,
    val item: ProfileItem,
    /** Raw CUSTOM JSON, when the profile is a custom config. */
    val raw: String? = null,
)

data class BackupGroup(
    val id: String,
    val guids: List<String> = emptyList(),
)

data class BackupSubscription(
    val guid: String,
    val item: SubscriptionItem,
)

data class BackupAsset(
    val id: String,
    val item: AssetUrlItem,
)

/**
 * User settings, split by stored type (MMKV keeps typed values).
 *
 * Runtime keys (ports in use, start-time) and device/core-specific capability verdicts are deliberately
 * absent: they must be re-derived on the target device.
 */
data class BackupSettings(
    val selectedServer: String? = null,
    val selectedGroup: String? = null,
    /**
     * LO-002: `null` means "the backup has no opinion" (an old envelope without the field), which must
     * leave the target's auto-start setting untouched. An explicit `false` is applied.
     */
    val startOnBoot: Boolean? = null,
    val strings: Map<String, String> = emptyMap(),
    val booleans: Map<String, Boolean> = emptyMap(),
    val stringSets: Map<String, List<String>> = emptyMap(),
)

/**
 * Encoder/decoder for [BackupEnvelope].
 *
 * Pure JVM code (Gson + javax.crypto) so the round-trip, the passphrase path and the "legacy zip is not
 * an envelope" rejection are all unit-testable without a device.
 */
object BackupEnvelopeCodec {

    const val FORMAT = "v2m-backup"
    const val VERSION = 1

    private const val KDF = "PBKDF2WithHmacSHA256"
    private const val ITERATIONS = 120_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    sealed interface DecodeResult {
        data class Ok(val envelope: BackupEnvelope) : DecodeResult
        data object NeedsPassphrase : DecodeResult
        data object WrongPassphrase : DecodeResult
        data class Invalid(val reason: String) : DecodeResult
    }

    /**
     * Serialises [envelope]. With a non-empty [passphrase] the payload is encrypted; without one the
     * envelope is written as readable JSON (the UI warns about that).
     */
    fun encode(envelope: BackupEnvelope, passphrase: String?): String {
        val payload = gson.toJson(envelope)
        val header = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
        }

        if (passphrase.isNullOrEmpty()) {
            header.addProperty("encrypted", false)
            header.add("payload", JsonParser.parseString(payload))
            return gson.toJson(header)
        }

        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt, ITERATIONS), GCMParameterSpec(TAG_BITS, iv))
        val cipherText = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))

        header.addProperty("encrypted", true)
        header.addProperty("kdf", KDF)
        header.addProperty("iterations", ITERATIONS)
        header.addProperty("salt", Base64.getEncoder().encodeToString(salt))
        header.addProperty("iv", Base64.getEncoder().encodeToString(iv))
        header.addProperty("payload", Base64.getEncoder().encodeToString(cipherText))
        return gson.toJson(header)
    }

    /** True when [text] looks like an envelope produced by [encode]. */
    fun isEnvelope(text: String?): Boolean {
        val header = parseHeader(text) ?: return false
        return header.string("format") == FORMAT
    }

    /** Decodes [text], asking for a passphrase when needed. */
    fun decode(text: String?, passphrase: String?): DecodeResult {
        val header = parseHeader(text) ?: return DecodeResult.Invalid("not a backup envelope")
        if (header.string("format") != FORMAT) return DecodeResult.Invalid("unknown format")
        val version = header.int("version") ?: return DecodeResult.Invalid("missing version")
        if (version > VERSION) return DecodeResult.Invalid("backup from a newer version ($version)")

        val encrypted = header.get("encrypted")?.asBoolean ?: false
        if (!encrypted) {
            val payload = header.get("payload") ?: return DecodeResult.Invalid("missing payload")
            return parseEnvelope(payload.toString())
        }

        if (passphrase.isNullOrEmpty()) return DecodeResult.NeedsPassphrase
        val iterations = header.int("iterations") ?: ITERATIONS
        val salt = header.decodeBase64("salt") ?: return DecodeResult.Invalid("missing salt")
        val iv = header.decodeBase64("iv") ?: return DecodeResult.Invalid("missing iv")
        val cipherText = header.decodeBase64("payload") ?: return DecodeResult.Invalid("missing payload")

        val clear = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
            cipher.doFinal(cipherText)
        } catch (e: Exception) {
            return DecodeResult.WrongPassphrase
        }
        return parseEnvelope(String(clear, Charsets.UTF_8))
    }

    private fun parseEnvelope(json: String): DecodeResult = try {
        val envelope = gson.fromJson(json, BackupEnvelope::class.java)
        if (envelope == null) DecodeResult.Invalid("empty payload") else DecodeResult.Ok(envelope)
    } catch (e: Exception) {
        DecodeResult.Invalid("malformed payload: ${e.message}")
    }

    private fun parseHeader(text: String?): JsonObject? {
        if (text.isNullOrBlank()) return null
        return try {
            JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
        } catch (e: Exception) {
            null
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        val factory = javax.crypto.SecretKeyFactory.getInstance(KDF)
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.int(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt

    private fun JsonObject.decodeBase64(key: String): ByteArray? = try {
        string(key)?.let { Base64.getDecoder().decode(it) }
    } catch (e: Exception) {
        null
    }
}


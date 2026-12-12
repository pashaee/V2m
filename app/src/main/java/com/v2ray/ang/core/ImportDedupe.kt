package com.v2ray.ang.core

import java.security.MessageDigest

/**
 * Content-based de-duplication for imports (ME-02).
 *
 * Importing the same subscription or the same share link twice used to create a second profile with a fresh random
 * GUID. Two copies of one server then compete in the transport ranking, double the latency probes and skew every
 * "best node" decision — so an import that matches an existing profile **updates it in place and keeps its GUID**.
 *
 * The comparison is *content based* on purpose: legacy profiles carry random GUIDs, so a GUID comparison would miss
 * them. The stable key below ignores what is presentation (remarks) and keeps what is identity (protocol, endpoint,
 * transport, security, credentials fingerprint).
 */
internal object ImportDedupe {

    /** The identity-relevant part of a profile. */
    data class Fingerprint(
        val configType: String,
        val server: String,
        val port: String,
        val network: String,
        val security: String,
        val sniHost: String,
        val path: String,
        val credential: String,
    )

    /** An entry that already exists locally. */
    data class Existing(val guid: String, val fingerprint: Fingerprint)

    /** How an incoming profile relates to what is already stored. */
    enum class Decision { UPDATE, INSERT }

    data class Result(val decision: Decision, val existingGuid: String?)

    /** Builds the comparison fingerprint; every field is normalised first. */
    fun fingerprint(
        configType: String?,
        server: String?,
        port: String?,
        network: String?,
        security: String?,
        sniOrHost: String?,
        path: String?,
        credential: String?,
    ): Fingerprint = Fingerprint(
        configType = configType?.trim()?.lowercase().orEmpty(),
        server = server?.trim()?.lowercase()?.trimEnd('.') ?: "",
        port = port?.trim().orEmpty(),
        network = network?.trim()?.lowercase()?.ifEmpty { "tcp" } ?: "tcp",
        security = security?.trim()?.lowercase()?.ifEmpty { "none" } ?: "none",
        sniHost = sniOrHost?.trim()?.lowercase()?.trimEnd('.') ?: "",
        path = path?.trim()?.trimEnd('/').orEmpty(),
        // Never store the credential itself: a short digest is enough to tell "same" from "different".
        credential = if (credential.isNullOrBlank()) "" else digest(credential.trim()),
    )

    /** Decides whether an import updates an existing profile or inserts a new one. */
    fun decide(incoming: Fingerprint, existing: List<Existing>): Result {
        val match = existing.firstOrNull { it.fingerprint == incoming }
        return if (match != null) Result(Decision.UPDATE, match.guid) else Result(Decision.INSERT, null)
    }

    /**
     * Stable id for an import that creates a profile.
     *
     * A content hash means re-importing the same server after a "delete all" yields the same id again, so the
     * transport history (`net_tune_*`, ranking) survives; a legacy random GUID is never rewritten.
     */
    fun stableGuid(fingerprint: Fingerprint): String =
        "v2m-" + digest(fingerprint.toString()).take(24)

    private fun digest(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            bytes.forEach { append("%02x".format(it)) }
        }
    }
}

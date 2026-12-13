package com.v2ray.ang.core

import java.util.UUID

/**
 * ME-02 wiring: assigns a storage key to every parsed profile so a re-import updates the existing row.
 *
 * [ImportDedupe] answers "same server or not"; this planner applies that answer across a whole batch:
 * - an incoming profile that matches an existing one reuses the **existing GUID** (so `SERVER_AFF`, `SERVER_RAW`
 *   and the transport history keyed by that GUID are not orphaned),
 * - a genuinely new server lands on the deterministic `v2m-<24hex>` id,
 * - two identical lines inside one payload collapse onto the same key (one row, not two),
 * - a profile that cannot be fingerprinted safely (custom JSON, no server/port) keeps the legacy random id.
 *
 * Pure, so the import path's decisions are unit-testable without MMKV.
 */
internal object ImportDedupePlanner {

    /**
     * @param incoming one fingerprint per parsed profile, in insertion order; `null` means "always a new row"
     * @param existing the fingerprints currently stored in the target group
     * @param newId legacy id generator for un-fingerprintable profiles (custom/raw)
     * @return one key per incoming profile, aligned by index
     */
    fun plan(
        incoming: List<ImportDedupe.Fingerprint?>,
        existing: List<ImportDedupe.Existing>,
        newId: () -> String = { UUID.randomUUID().toString() },
    ): List<String> {
        if (incoming.isEmpty()) return emptyList()
        val assigned = linkedMapOf<ImportDedupe.Fingerprint, String>()
        return incoming.map { fingerprint ->
            if (fingerprint == null) {
                newId()
            } else {
                assigned[fingerprint] ?: run {
                    val key = ImportDedupe.decide(fingerprint, existing).existingGuid
                        ?: ImportDedupe.stableGuid(fingerprint)
                    assigned[fingerprint] = key
                    key
                }
            }
        }
    }
}

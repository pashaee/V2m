package com.v2ray.ang.dto

data class ConfigResult(
    var status: Boolean,
    var guid: String? = null,
    var content: String = "",
    var errorMessage: String = "",
) {
    /**
     * SNI-005: a one-shot re-render of the same private model with the app-owned global decoy dialMode removed.
     *
     * Deliberately **not** a constructor property: [copy] does not carry it, so a copied result can never strip a
     * config it does not own, and only the builder that produced the model can supply it. The [Lazy] makes it
     * single-use — the strip runs at most once, and only when the bounded start actually needs it.
     */
    @Transient
    internal var withoutGlobalDecoy: Lazy<String>? = null
}


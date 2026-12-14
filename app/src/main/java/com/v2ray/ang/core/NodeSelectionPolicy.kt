package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.enums.EConfigType

/**
 * V2M-A02/A03: **the selected profile is always the outbound.**
 *
 * The build no longer emits a `balancer`, `observatory` or `burstObservatory`, so the core can never pick a
 * different member of a policy group on its own. Two consequences are encoded here:
 *
 * 1. A stored `POLICYGROUP` profile is still *loadable* (it is not deleted from storage), but it is refused with an
 *    explicit message instead of being turned into a silent auto-switch: the user has to pick a single config.
 * 2. A routing rule always resolves to one concrete outbound tag. A tag that no longer exists falls back to the
 *    selected proxy — there is no "balancer tag" branch left to fall into.
 *
 * Pure: no Android dependency, so `NoAutoSwitchTest` can lock both rules on the JVM.
 */
internal object NodeSelectionPolicy {

    /**
     * Message shown (and returned as the config error) when a policy group is selected.
     *
     * Deliberately explicit: an unsupported type must not look like a transient connection failure.
     */
    const val POLICY_GROUP_UNSUPPORTED =
        "This profile is a Policy Group, which this build does not support. " +
                "Select a single server configuration instead."

    /** The abort reason for [type], or `null` when the type is supported. */
    fun abortMessage(type: EConfigType?): String? =
        if (type == EConfigType.POLICYGROUP) POLICY_GROUP_UNSUPPORTED else null

    fun isSupported(type: EConfigType?): Boolean = abortMessage(type) == null

    /**
     * The concrete outbound a routing rule must target: the requested tag when it exists (or is built in), otherwise
     * the selected proxy. The engine never returns a balancer tag, because none is emitted any more.
     */
    fun resolveRuleOutbound(requestedTag: String?, knownOutboundTags: Set<String>): String? = when {
        requestedTag.isNullOrBlank() -> null
        requestedTag in AppConfig.BUILTIN_OUTBOUND_TAGS -> requestedTag
        requestedTag in knownOutboundTags -> requestedTag
        else -> AppConfig.TAG_PROXY
    }
}

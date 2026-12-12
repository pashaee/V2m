package com.v2ray.ang.handler

/**
 * Pure index arithmetic for a subscription-scoped server list.
 *
 * Kept outside [MmkvManager] so the replacement/append semantics can be unit-tested on a plain JVM:
 * an *external* import (share sheet, `v2rayng://` link) must never shrink an existing group, while a
 * subscription refresh legitimately replaces its own group.
 */
internal object ProfileIndexPolicy {

    /**
     * Computes the next server index for [incoming] GUIDs.
     *
     * @param current the list currently stored for the group (ignored when [append] is false)
     * @param incoming GUIDs that were just persisted
     * @param append true to keep [current] and prepend the new GUIDs, false to replace the list
     * @return the list to persist, with the same ordering rules as before (newest first)
     */
    fun nextIndex(
        current: List<String>,
        incoming: Collection<String>,
        append: Boolean,
    ): MutableList<String> {
        val serverList = if (append) current.toMutableList() else mutableListOf()
        val indexedServers = serverList.toHashSet()
        incoming.forEach { guid ->
            if (indexedServers.add(guid)) {
                serverList.add(0, guid)
            }
        }
        return serverList
    }
}

/**
 * How a batch import that did not come from the in-app import menu must behave.
 *
 * The in-app menu imports into the selected group and appends; the share sheet and the `v2rayng://`
 * link used to replace the whole group, which deleted the user's profiles. Both external paths now
 * append, so "replace a group" only happens when a subscription refreshes itself.
 */
internal object ExternalImportPolicy {

    /** External payloads are always additive. */
    fun append(): Boolean = true

    /**
     * Group an external payload is imported into: the group the user is looking at, or the default
     * group when the UI has not recorded one yet.
     */
    fun targetGroup(selectedGroupId: String?): String = selectedGroupId.orEmpty()
}

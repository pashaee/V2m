package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil

/**
 * Works out which Aether core, if any, a run needs.
 *
 * One Aether process serves every profile and routing target that dials it, because they are all the
 * same [AetherCore] — same arguments, same listeners. Two different cores cannot run at once: both
 * would bind the same loopback ports, so the second one would fail to start while Xray silently kept
 * dialling the first. That case is reported as [Resolution.Conflicting] instead of being guessed at.
 */
object AetherDependency {

    private const val TAG = "AetherDependency"

    /** What a run needs from the Aether core. */
    sealed interface Resolution {

        /** Nothing in this run uses Aether: no core is started, and any running one is stopped. */
        data object None : Resolution

        /** Exactly one core serves the run. */
        data class Single(val core: AetherCore) : Resolution

        /** A profile asks for a core that cannot run as described. */
        data class Unusable(val message: String) : Resolution

        /** Several profiles need different cores, which cannot share the loopback ports. */
        data class Conflicting(val message: String) : Resolution
    }

    /** The core a single profile describes, or [Resolution.None] when it is not an Aether profile. */
    fun resolve(profileItem: ProfileItem?): Resolution {
        if (profileItem == null || profileItem.configType != EConfigType.AETHER) return Resolution.None
        return resolve(listOf(profileItem))
    }

    /**
     * The core a whole run needs: the selected profile plus every profile a routing rule names.
     *
     * A routing target can be the only Aether node in a run, so it counts even when the selected
     * profile is an ordinary Xray one.
     */
    fun resolveFor(guid: String?): Resolution {
        if (guid.isNullOrBlank()) return Resolution.None
        val selected = MmkvManager.decodeServerConfig(guid) ?: return Resolution.None

        // A Custom config carries its own routing and its own outbounds, so the app's routing rules
        // never add nodes to it: the only thing that can need a core is the file itself.
        if (selected.configType == EConfigType.CUSTOM) return resolveCustom(guid)

        val profiles = mutableListOf(selected)
        try {
            MmkvManager.decodeRoutingRulesets()
                ?.asSequence()
                ?.filter { it.enabled }
                ?.mapNotNull { it.outboundTag.takeIf { tag -> tag.isNotBlank() } }
                ?.filter { it !in AppConfig.BUILTIN_OUTBOUND_TAGS }
                ?.distinct()
                ?.forEach { tag -> SettingsManager.getServerViaRemarks(tag)?.let(profiles::add) }
        } catch (e: Exception) {
            LogUtil.w(TAG, "Failed to collect routing targets for Aether resolution", e)
        }

        return resolve(profiles)
    }

    /**
     * The core a Custom JSON profile needs, when the file carries a MASQUE outbound.
     *
     * The file is only read, never rewritten: the config builder does the rewriting when it builds
     * the runtime config, and both must derive the same arguments for the same file.
     */
    private fun resolveCustom(guid: String): Resolution {
        val raw = try {
            MmkvManager.decodeServerRaw(guid)
        } catch (e: Exception) {
            LogUtil.w(TAG, "Failed to read the Custom config of '$guid'", e)
            null
        } ?: return Resolution.None

        val root = JsonUtil.parseString(raw)?.takeIf { it.isJsonObject }?.asJsonObject ?: return Resolution.None
        val aetherCore = AetherMasqueJson.coreOf(root, SettingsManager.getAetherListenPort())
            ?: return Resolution.None

        return if (aetherCore.problem != null) {
            Resolution.Unusable("Custom MASQUE profile: ${aetherCore.problem}")
        } else {
            Resolution.Single(aetherCore)
        }
    }

    /** The core a set of profiles needs, or why they cannot share one. */
    fun resolve(profileItems: List<ProfileItem>): Resolution {
        val cores = profileItems
            .filter { it.configType == EConfigType.AETHER }
            .map { profile -> profile.remarks to core(profile) }

        if (cores.isEmpty()) return Resolution.None

        cores.firstOrNull { it.second.problem != null }?.let { (remarks, core) ->
            return Resolution.Unusable("'$remarks': ${core.problem}")
        }

        val first = cores.first()
        val differing = cores.firstOrNull { it.second.identity() != first.second.identity() }
        if (differing != null) {
            return Resolution.Conflicting(
                "'${first.first}' and '${differing.first}' need different Aether cores, " +
                        "but only one can run at a time"
            )
        }

        return Resolution.Single(first.second)
    }

    /** The core a single profile describes, with the app's listener ports applied. */
    fun core(profileItem: ProfileItem): AetherCore = AetherCore.of(
        profileItem = profileItem,
        socksPort = SettingsManager.getAetherListenPort(),
        torPort = SettingsManager.getAetherTorPort(),
    )

    /**
     * The loopback port Xray dials for [profileItem].
     *
     * Used by the outbound builder, so the port a config points at and the port the core binds come
     * from the same place.
     */
    fun dialPort(profileItem: ProfileItem): Int = core(profileItem).dialPort
}

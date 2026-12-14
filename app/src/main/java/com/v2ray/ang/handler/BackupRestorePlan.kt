package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.WebDavConfig

/**
 * Pure validation and orchestration for a destructive-safe restore.
 *
 * The real MMKV writer stages every value under a restore-specific key prefix and publishes them only
 * after all writes succeeded. Keeping the plan pure makes the "reject an empty/invalid backup before
 * touching live data" rule testable without Android or MMKV.
 */
internal sealed interface RestoreOutcome {
    data class Ok(
        val restored: Int,
        val subscriptions: Int,
    ) : RestoreOutcome

    data class Failed(val reason: String) : RestoreOutcome
}

internal interface BackupRestoreWriter {
    /**
     * Writes the complete restored state under a private namespace.
     *
     * @return false on the first failed write; the caller will discard and leave live data untouched.
     */
    fun stageProfiles(profiles: List<BackupProfile>): Boolean

    fun stageGroups(groups: List<BackupGroup>): Boolean
    fun stageSubscriptions(subscriptions: List<BackupSubscription>): Boolean
    fun stageAssets(assets: List<BackupAsset>): Boolean
    fun stageRoutingRulesets(rulesets: List<RulesetItem>): Boolean
    fun stageWebDav(config: WebDavConfig?): Boolean
    fun stageSettings(settings: BackupSettings, selectedServer: String?): Boolean

    /** Publishes the previously staged namespace. Must roll back on failure and return false. */
    fun publish(): Boolean

    /** Removes every staged key; safe to call repeatedly. */
    fun discard()
}

internal object BackupRestorePlan {

    data class Plan(
        val profiles: List<BackupProfile>,
        val groups: List<BackupGroup>,
        val subscriptions: List<BackupSubscription>,
        val webdav: WebDavConfig?,
        val routingRulesets: List<RulesetItem>,
        val assets: List<BackupAsset>,
        val settings: BackupSettings,
        val selectedServer: String?,
    )

    fun normalize(envelope: BackupEnvelope): Result<Plan> {
        if (envelope.profiles.isEmpty()) {
            return Result.failure(IllegalArgumentException("backup contains no profiles"))
        }

        val byGuid = linkedMapOf<String, BackupProfile>()
        envelope.profiles.forEach { profile ->
            if (profile.guid.isBlank()) {
                return Result.failure(IllegalArgumentException("backup contains a profile without a guid"))
            }
            if (byGuid.put(profile.guid, profile) != null) {
                return Result.failure(IllegalArgumentException("backup contains duplicate profile '${profile.guid}'"))
            }
        }

        val groupOrder = linkedSetOf<String>()
        val groups = linkedMapOf<String, MutableList<String>>()
        envelope.groups.forEach { group ->
            val id = group.id.ifBlank { DEFAULT_SUBSCRIPTION_ID }
            groupOrder.add(id)
            val target = groups.getOrPut(id) { mutableListOf() }
            group.guids.forEach { guid ->
                if (guid in byGuid && guid !in target) target.add(guid)
            }
        }

        // A profile must be reachable through exactly one of the restored group indexes.
        byGuid.values.forEach { profile ->
            if (groups.values.none { it.contains(profile.guid) }) {
                val groupId = profile.item.subscriptionId.ifBlank { DEFAULT_SUBSCRIPTION_ID }
                groupOrder.add(groupId)
                groups.getOrPut(groupId) { mutableListOf() }.add(0, profile.guid)
            }
        }

        val normalizedGroups = groupOrder.map { id ->
            BackupGroup(id = id, guids = groups[id].orEmpty().toList())
        }

        val subscriptions = envelope.subscriptions
            .filter { it.guid.isNotBlank() }
            .distinctBy { it.guid }

        val assets = envelope.assets
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }

        val selectedServer = envelope.settings.selectedServer
            ?.takeIf { it in byGuid }
            ?: byGuid.keys.first()

        val selectedGroup = envelope.settings.selectedGroup
            ?.takeIf { id -> normalizedGroups.any { it.id == id } }
            ?: normalizedGroups.firstOrNull()?.id

        return Result.success(
            Plan(
                profiles = byGuid.values.toList(),
                groups = normalizedGroups,
                subscriptions = subscriptions,
                webdav = envelope.webdav,
                routingRulesets = envelope.routingRulesets,
                assets = assets,
                settings = envelope.settings.copy(selectedGroup = selectedGroup),
                selectedServer = selectedServer,
            )
        )
    }
    /**
     * Runs every stage step and only publishes when all of them returned true.
     *
     * A writer must keep staged values invisible to normal readers until [BackupRestoreWriter.publish].
     * On any failure the writer is asked to discard its staged namespace; live data is not touched.
     */
    fun apply(envelope: BackupEnvelope, writer: BackupRestoreWriter): RestoreOutcome {
        val plan = normalize(envelope).getOrElse { error ->
            writer.discard()
            return RestoreOutcome.Failed(error.message ?: "invalid backup")
        }

        return try {
            val staged = writer.stageProfiles(plan.profiles) &&
                    writer.stageGroups(plan.groups) &&
                    writer.stageSubscriptions(plan.subscriptions) &&
                    writer.stageAssets(plan.assets) &&
                    writer.stageRoutingRulesets(plan.routingRulesets) &&
                    writer.stageWebDav(plan.webdav) &&
                    writer.stageSettings(plan.settings, plan.selectedServer)

            if (!staged) {
                writer.discard()
                RestoreOutcome.Failed("the backup could not be staged")
            } else if (!writer.publish()) {
                writer.discard()
                RestoreOutcome.Failed("the staged backup could not be published")
            } else {
                RestoreOutcome.Ok(
                    restored = plan.profiles.size,
                    subscriptions = plan.subscriptions.size,
                )
            }
        } catch (e: Exception) {
            runCatching { writer.discard() }
            RestoreOutcome.Failed(e.message ?: e.javaClass.simpleName)
        }
    }
}


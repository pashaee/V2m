package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.enums.EConfigType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CR-001: a restore must never touch the previous live state until every staged write succeeded.
 * The fake writer models the MMKV publication boundary; the plan owns validation/order rules.
 */
class BackupRestorePlanTest {

    private data class State(
        val profiles: MutableMap<String, BackupProfile> = linkedMapOf(),
        val groups: MutableMap<String, List<String>> = linkedMapOf(),
        val subscriptions: MutableMap<String, SubscriptionItem> = linkedMapOf(),
        val assets: MutableMap<String, BackupAsset> = linkedMapOf(),
        val routingRulesets: List<RulesetItem> = emptyList(),
        val webdav: WebDavConfig? = null,
        val settings: BackupSettings = BackupSettings(),
        val selectedServer: String? = null,
    )

    private class FakeWriter(
        private val initial: State,
        private val failOnProfileIndex: Int? = null,
    ) : BackupRestoreWriter {
        var stageCalls = 0
        private var stagedProfiles = linkedMapOf<String, BackupProfile>()
        private var stagedGroups: MutableMap<String, List<String>> = linkedMapOf()
        private var stagedSubscriptions: MutableMap<String, SubscriptionItem> = linkedMapOf()
        private var stagedAssets: MutableMap<String, BackupAsset> = linkedMapOf()
        private var stagedRouting = emptyList<RulesetItem>()
        private var stagedWebDav: WebDavConfig? = null
        private var stagedSettings: BackupSettings? = null
        private var stagedSelected: String? = null
        var discarded = false
        private var published = false
        var state: State = initial

        override fun stageProfiles(profiles: List<BackupProfile>): Boolean {
            stageCalls++
            profiles.forEachIndexed { index, profile ->
                if (index == failOnProfileIndex) return false
                stagedProfiles[profile.guid] = profile
            }
            return true
        }

        override fun stageGroups(groups: List<BackupGroup>): Boolean {
            stagedGroups = groups.associate { it.id to it.guids }.toMutableMap()
            return true
        }

        override fun stageSubscriptions(subscriptions: List<BackupSubscription>): Boolean {
            stagedSubscriptions = subscriptions.associate { it.guid to it.item }.toMutableMap()
            return true
        }

        override fun stageAssets(assets: List<BackupAsset>): Boolean {
            stagedAssets = assets.associate { it.id to it }.toMutableMap()
            return true
        }

        override fun stageRoutingRulesets(rulesets: List<RulesetItem>): Boolean {
            stagedRouting = rulesets
            return true
        }

        override fun stageWebDav(config: WebDavConfig?): Boolean {
            stagedWebDav = config
            return true
        }

        override fun stageSettings(settings: BackupSettings, selectedServer: String?): Boolean {
            stagedSettings = settings
            stagedSelected = selectedServer
            return true
        }

        override fun publish(): Boolean {
            if (stageCalls == 0) return false
            state = State(
                profiles = stagedProfiles,
                groups = stagedGroups,
                subscriptions = stagedSubscriptions,
                assets = stagedAssets,
                routingRulesets = stagedRouting,
                webdav = stagedWebDav,
                settings = stagedSettings ?: BackupSettings(),
                selectedServer = stagedSelected,
            )
            published = true
            return true
        }

        override fun discard() {
            discarded = true
            stagedProfiles.clear()
            stagedGroups.clear()
            stagedSubscriptions.clear()
            stagedAssets.clear()
        }
    }

    private fun profile(guid: String, remarks: String, raw: String? = null) = BackupProfile(
        guid = guid,
        item = ProfileItem(
            configType = if (raw == null) EConfigType.VLESS else EConfigType.CUSTOM,
            remarks = remarks,
            server = "server-$guid.example.com",
            serverPort = "443",
            password = "secret-$guid",
        ),
        raw = raw,
    )

    private fun envelope() = BackupEnvelope(
        exportedAt = 1L,
        appVersion = "test",
        profiles = listOf(
            profile("a", "A"),
            profile("b", "B"),
            profile("c", "C", raw = "{\"inbounds\":[]}"),
        ),
        groups = listOf(BackupGroup("g1", listOf("a", "b")), BackupGroup("g2", listOf("c"))),
        subscriptions = listOf(
            BackupSubscription("s1", SubscriptionItem(remarks = "sub", url = "https://example.test/sub")),
        ),
        webdav = WebDavConfig(baseUrl = "https://dav.test", username = "u", password = "p"),
        routingRulesets = listOf(RulesetItem(remarks = "r", ip = listOf("geoip:ir"), outboundTag = "direct")),
        assets = emptyList(),
        settings = BackupSettings(selectedServer = "b", selectedGroup = "g1", startOnBoot = false),
    )

    private fun oldState() = State(
        profiles = linkedMapOf("old" to profile("old", "old")),
        groups = linkedMapOf("old-group" to listOf("old")),
        subscriptions = linkedMapOf("old-sub" to SubscriptionItem(remarks = "old")),
        settings = BackupSettings(selectedServer = "old", selectedGroup = "old-group"),
        selectedServer = "old",
    )



    @Test
    fun anEmptyEnvelopeIsRejectedBeforeAnyWrite() {
        val writer = FakeWriter(oldState())
        val outcome = BackupRestorePlan.apply(
            BackupEnvelope(exportedAt = 1L, appVersion = "test"),
            writer,
        )

        assertTrue(outcome is RestoreOutcome.Failed)
        // No staging call at all: live data was never reached by a write.
        assertEquals(0, writer.stageCalls)
        assertEquals(setOf("old"), writer.state.profiles.keys)
        assertEquals(setOf("old-group"), writer.state.groups.keys)
        assertEquals("old", writer.state.selectedServer)
    }

    @Test
    fun aFailureOnTheSecondProfileLeavesTheOldStateUntouched() {
        val writer = FakeWriter(oldState(), failOnProfileIndex = 1)
        val outcome = BackupRestorePlan.apply(envelope(), writer)

        assertTrue(outcome is RestoreOutcome.Failed)
        assertTrue(writer.discarded)
        assertEquals(setOf("old"), writer.state.profiles.keys)
        assertEquals(setOf("old-group"), writer.state.groups.keys)
        assertEquals("old", writer.state.selectedServer)
    }

    @Test
    fun aSuccessfulRestorePublishesProfilesGroupsSelectionAndRawConfig() {
        val writer = FakeWriter(oldState())
        val outcome = BackupRestorePlan.apply(envelope(), writer)

        assertTrue(outcome is RestoreOutcome.Ok)
        assertEquals(3, (outcome as RestoreOutcome.Ok).restored)
        assertEquals(setOf("a", "b", "c"), writer.state.profiles.keys)
        assertEquals(listOf("a", "b"), writer.state.groups["g1"])
        assertEquals(listOf("c"), writer.state.groups["g2"])
        assertEquals("b", writer.state.selectedServer)
        assertEquals("{\"inbounds\":[]}", writer.state.profiles["c"]?.raw)
        assertEquals("p", writer.state.webdav?.password)
        assertEquals(false, writer.state.settings.startOnBoot)
    }

    @Test
    fun anInvalidSelectedServerFallsBackToTheFirstRestoredProfile() {
        val writer = FakeWriter(oldState())
        val input = envelope().copy(settings = BackupSettings(selectedServer = "missing", selectedGroup = "missing"))
        BackupRestorePlan.apply(input, writer)

        assertEquals("a", writer.state.selectedServer)
        assertEquals("g1", writer.state.settings.selectedGroup)
    }

    @Test
    fun profilesOutsideEveryGroupAreAttachedToTheDefaultGroup() {
        val writer = FakeWriter(oldState())
        val input = envelope().copy(groups = listOf(BackupGroup("g1", listOf("a"))))
        BackupRestorePlan.apply(input, writer)

        assertTrue(writer.state.groups.values.any { "b" in it })
        assertTrue(writer.state.groups.values.any { "c" in it })
    }
}

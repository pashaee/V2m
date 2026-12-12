package com.v2ray.ang.handler

import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.ZipUtil
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Export/import of the portable [BackupEnvelope].
 *
 * Export reads through the [MmkvManager] API (which decrypts on this device) and writes one
 * `backup.json` inside the zip. Import writes back through the same API, so a backup taken on one
 * device restores on another. A zip without `backup.json` is a legacy, device-bound MMKV dump: it is
 * only restored after the caller explicitly confirms that it cannot be portable.
 */
object BackupManager {

    const val ENVELOPE_ENTRY = "backup.json"

    sealed interface ExportResult {
        data class Ok(val zipFile: File) : ExportResult
        data class Failed(val reason: String) : ExportResult
    }

    sealed interface ImportResult {
        data class Ok(val restored: Int, val unreadable: Int, val subscriptions: Int) : ImportResult
        data object NeedsPassphrase : ImportResult
        data object WrongPassphrase : ImportResult
        data object LegacyRequiresConfirmation : ImportResult
        data class LegacyRestored(val readableProfiles: Int) : ImportResult
        data class Failed(val reason: String) : ImportResult
    }

    // Strings that hold user intent and are safe to carry between devices. Runtime values
    // (start time, active ports) and core capability verdicts are deliberately excluded.
    private val STRING_KEYS = listOf(
        AppConfig.PREF_MODE,
        // PERF P2: the user-chosen tuning preset travels; learned per-network records (net_tune_*) do not.
        AppConfig.PREF_TUNING_PRESET,
        AppConfig.PREF_VPN_DNS,
        AppConfig.PREF_REMOTE_DNS,
        AppConfig.PREF_DOMESTIC_DNS,
        AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD,
        AppConfig.PREF_ROUTING_DOMAIN_STRATEGY,
        AppConfig.PREF_SOCKS_PORT,
        AppConfig.PREF_SOCKS_USERNAME,
        AppConfig.PREF_SOCKS_PASSWORD,
        AppConfig.PREF_VPN_MTU,
        AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX,
        AppConfig.PREF_DELAY_TEST_URL,
        AppConfig.PREF_IP_API_URL,
        AppConfig.PREF_LOGLEVEL,
        AppConfig.PREF_QUIC_POLICY,
        AppConfig.PREF_MUX_CONCURRENCY,
        AppConfig.PREF_MUX_XUDP_CONCURRENCY,
        AppConfig.PREF_MUX_XUDP_QUIC,
        AppConfig.PREF_FRAGMENT_PACKETS,
        AppConfig.PREF_FRAGMENT_LENGTH,
        AppConfig.PREF_FRAGMENT_INTERVAL,
        AppConfig.PREF_FRAGMENT_MAXSPLIT,
        AppConfig.PREF_FRAGMENT_PROFILE,
        AppConfig.PREF_CONN_IDLE,
        AppConfig.PREF_TCP_KEEPALIVE_IDLE,
        AppConfig.PREF_TCP_KEEPALIVE_INTERVAL,
        AppConfig.PREF_GRPC_IDLE_TIMEOUT,
        AppConfig.PREF_GRPC_HEALTH_TIMEOUT,
        AppConfig.PREF_HEV_TUNNEL_LOGLEVEL,
        AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT,
        AppConfig.PREF_DNS_HOSTS,
        AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING,
        AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT,
        AppConfig.PREF_REAL_PING_CONCURRENCY,
        AppConfig.PREF_LOCAL_DNS_PORT,
        AppConfig.PREF_LANGUAGE,
    )

    private val BOOLEAN_KEYS = listOf(
        AppConfig.PREF_PER_APP_PROXY,
        AppConfig.PREF_BYPASS_APPS,
        AppConfig.PREF_IPV6_ENABLED,
        AppConfig.PREF_PREFER_IPV6,
        AppConfig.PREF_SNIFFING_ENABLED,
        AppConfig.PREF_ROUTE_ONLY_ENABLED,
        AppConfig.PREF_ENABLE_LOCAL_PROXY,
        AppConfig.PREF_PROXY_SHARING,
        AppConfig.PREF_APPEND_HTTP_PROXY,
        AppConfig.PREF_VPN_BYPASS_LAN,
        AppConfig.PREF_MUX_ENABLED,
        // ME-16: the explicit direct-fetch opt-in is a user choice, so it travels with the backup.
        AppConfig.PREF_ALLOW_DIRECT_SUBSCRIPTION,
        AppConfig.PREF_FRAGMENT_ENABLED,
        AppConfig.PREF_FRAGMENT_UDP_NOISE,
        AppConfig.PREF_LOCAL_DNS_ENABLED,
        AppConfig.PREF_FAKE_DNS_ENABLED,
        AppConfig.PREF_TELEGRAM_ROUTING,
        AppConfig.PREF_SPEED_ENABLED,
        AppConfig.PREF_CONFIRM_REMOVE,
        AppConfig.PREF_DOUBLE_COLUMN_DISPLAY,
        AppConfig.PREF_GROUP_ALL_DISPLAY,
        AppConfig.PREF_DYNAMIC_COLOR,
        AppConfig.PREF_ROOT_MODE_ENABLE,
        AppConfig.PREF_ROOT_LAN_SHARING,
        AppConfig.PREF_UPDATE_SUBSCRIPTION,
        AppConfig.PREF_AUTO_TEST_AFTER_UPDATE_SUBSCRIPTION,
        AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST,
        AppConfig.PREF_AUTO_SORT_AFTER_TEST,
    )

    private val SET_KEYS = listOf(AppConfig.PREF_PER_APP_PROXY_SET)

    /**
     * True when [key] is part of the portable envelope.
     *
     * Everything else — device-local update status, the HI-09 migration markers, capability verdicts and the
     * runtime timer keys — stays on the device, so a restore can never mark the target as already migrated or
     * import another device's bookkeeping.
     */
    internal fun exportsSetting(key: String): Boolean =
        key in STRING_KEYS || key in BOOLEAN_KEYS || key in SET_KEYS

    /** Builds the envelope and returns the zip to share/upload. */
    fun export(cacheDir: File, appName: String, passphrase: String?): ExportResult {
        val staging = File(cacheDir, "backup_${System.currentTimeMillis()}")
        return try {
            if (!staging.mkdirs() && !staging.isDirectory) {
                return ExportResult.Failed("cannot create the staging directory")
            }
            val envelope = collect()
            File(staging, ENVELOPE_ENTRY).writeText(BackupEnvelopeCodec.encode(envelope, passphrase))

            val stamp = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).format(Date())
            val zipFile = File(cacheDir, "${appName}_$stamp.zip")
            if (!ZipUtil.zipFromFolder(staging.absolutePath, zipFile.absolutePath)) {
                return ExportResult.Failed("failed to zip the backup")
            }
            LogUtil.i(
                AppConfig.TAG,
                "BackupManager: exported ${envelope.profiles.size} profiles, ${envelope.subscriptions.size} subscriptions"
            )
            ExportResult.Ok(zipFile)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "BackupManager: export failed", e)
            ExportResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Reads every store into one envelope. */
    private fun collect(): BackupEnvelope {
        val guids = MmkvManager.decodeAllServerList()
        val profiles = guids.mapNotNull { guid ->
            MmkvManager.decodeServerConfig(guid)?.let { item ->
                BackupProfile(guid = guid, item = item, raw = MmkvManager.decodeServerRaw(guid))
            }
        }

        val groupIds = (listOf(AppConfig.DEFAULT_SUBSCRIPTION_ID) + MmkvManager.decodeSubsList()).distinct()
        val groups = groupIds.map { id ->
            BackupGroup(id = id, guids = MmkvManager.decodeServerList(id).toList())
        }

        val subscriptions = MmkvManager.decodeSubscriptions().map {
            // Update status is device-local: it must not overwrite the target device's view after a restore.
            BackupSubscription(
                guid = it.guid,
                item = it.subscription.copy(lastError = null, lastFailureAt = 0L, consecutiveFailures = 0),
            )
        }

        val assets = MmkvManager.decodeAssetUrls().map {
            BackupAsset(id = it.guid, item = it.assetUrl)
        }

        val settings = BackupSettings(
            selectedServer = MmkvManager.getSelectServer(),
            selectedGroup = MmkvManager.decodeSettingsString(AppConfig.CACHE_SUBSCRIPTION_ID, ""),
            startOnBoot = MmkvManager.decodeStartOnBoot(),
            strings = STRING_KEYS.mapNotNull { key ->
                MmkvManager.decodeSettingsString(key)?.let { key to it }
            }.toMap(),
            booleans = BOOLEAN_KEYS.mapNotNull { key ->
                MmkvManager.decodeSettingsBool(key)?.let { key to it }
            }.toMap(),
            stringSets = SET_KEYS.mapNotNull { key ->
                MmkvManager.decodeSettingsStringSet(key)?.let { key to it.toList() }
            }.toMap(),
        )

        return BackupEnvelope(
            exportedAt = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            profiles = profiles,
            groups = groups,
            subscriptions = subscriptions,
            webdav = MmkvManager.decodeWebDavConfig(),
            routingRulesets = MmkvManager.decodeRoutingRulesets().orEmpty(),
            assets = assets,
            settings = settings,
        )
    }

    /**
     * Restores a backup zip.
     *
     * @param allowLegacy true only after the user confirmed a device-bound MMKV dump should be restored
     */
    fun import(zipFile: File, cacheDir: File, passphrase: String?, allowLegacy: Boolean): ImportResult {
        val staging = File(cacheDir, "restore_${System.currentTimeMillis()}")
        return try {
            if (!ZipUtil.unzipToFolder(zipFile, staging.absolutePath)) {
                return ImportResult.Failed("failed to unzip the backup")
            }

            val entry = File(staging, ENVELOPE_ENTRY)
            if (!entry.isFile) {
                if (!allowLegacy) return ImportResult.LegacyRequiresConfirmation
                return ImportResult.LegacyRestored(readableProfilesAfterLegacyRestore(staging))
            }

            return when (val decoded = BackupEnvelopeCodec.decode(entry.readText(), passphrase)) {
                BackupEnvelopeCodec.DecodeResult.NeedsPassphrase -> ImportResult.NeedsPassphrase
                BackupEnvelopeCodec.DecodeResult.WrongPassphrase -> ImportResult.WrongPassphrase
                is BackupEnvelopeCodec.DecodeResult.Invalid -> ImportResult.Failed(decoded.reason)
                is BackupEnvelopeCodec.DecodeResult.Ok -> apply(decoded.envelope)
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "BackupManager: import failed", e)
            ImportResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Writes the envelope back through the storage API. */
    private fun apply(envelope: BackupEnvelope): ImportResult {
        var restored = 0
        var unreadable = 0

        MmkvManager.removeAllServer()
        MmkvManager.encodeSubsList(mutableListOf())

        envelope.profiles.forEach { backupProfile ->
            try {
                MmkvManager.encodeServerConfig(backupProfile.guid, backupProfile.item)
                backupProfile.raw?.let { MmkvManager.encodeServerRaw(backupProfile.guid, it) }
                restored++
            } catch (e: Exception) {
                unreadable++
                LogUtil.w(
                    AppConfig.TAG,
                    "BackupManager: profile '${backupProfile.item.remarks}' could not be restored: ${e.message}"
                )
            }
        }

        envelope.subscriptions.forEach {
            try {
                MmkvManager.encodeSubscription(it.guid, it.item)
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "BackupManager: subscription '${it.item.remarks}' skipped: ${e.message}")
            }
        }
        MmkvManager.encodeSubsList(envelope.subscriptions.map { it.guid }.toMutableList())

        envelope.groups.forEach { MmkvManager.encodeServerList(it.guids.toMutableList(), it.id) }

        envelope.webdav?.let { MmkvManager.encodeWebDavConfig(it) }
        MmkvManager.encodeRoutingRulesets(envelope.routingRulesets.toMutableList())
        envelope.assets.forEach { MmkvManager.encodeAsset(it.id, it.item) }

        applySettings(envelope.settings, restoredGuids = envelope.profiles.map { it.guid }.toSet())

        if (restored == 0 && envelope.profiles.isNotEmpty()) {
            return ImportResult.Failed("no profile could be read from the backup")
        }
        return ImportResult.Ok(
            restored = restored,
            unreadable = unreadable,
            subscriptions = envelope.subscriptions.size,
        )
    }

    private fun applySettings(settings: BackupSettings, restoredGuids: Set<String>) {
        settings.strings.forEach { (key, value) -> MmkvManager.encodeSettings(key, value) }
        settings.booleans.forEach { (key, value) -> MmkvManager.encodeSettings(key, value) }
        settings.stringSets.forEach { (key, value) -> MmkvManager.encodeSettings(key, value.toMutableSet()) }

        settings.selectedGroup?.takeIf { it.isNotEmpty() }?.let {
            MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, it)
        }
        settings.selectedServer?.takeIf { it in restoredGuids }?.let { MmkvManager.setSelectServer(it) }
        if (settings.startOnBoot) MmkvManager.encodeStartOnBoot(true)
    }

    /**
     * Legacy path: an old backup was a raw MMKV dump whose secrets only the original device can decrypt.
     * It is restored as-is, then readability is measured so the caller can warn truthfully.
     */
    private fun readableProfilesAfterLegacyRestore(staging: File): Int {
        val count = MMKV.restoreAllFromDirectory(staging.absolutePath)
        LogUtil.w(
            AppConfig.TAG,
            "BackupManager: restored $count legacy MMKV store(s); secrets from another device cannot be decrypted"
        )
        return MmkvManager.decodeAllServerList().count { MmkvManager.decodeServerConfig(it) != null }
    }
}

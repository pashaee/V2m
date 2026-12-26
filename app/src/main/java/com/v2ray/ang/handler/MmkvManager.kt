package com.v2ray.ang.handler

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.tencent.mmkv.MMKV
import com.tencent.mmkv.MMKVHandler
import com.tencent.mmkv.MMKVLogLevel
import com.tencent.mmkv.MMKVRecoverStrategic
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.AppConfig.PREF_IS_BOOTED
import com.v2ray.ang.AppConfig.PREF_ROUTING_RULESET
import com.v2ray.ang.AppConfig.TAG
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.MmkvRecoveryDecider
import com.v2ray.ang.core.MmkvRecoveryPolicy
import com.v2ray.ang.core.RecoveryNotifier
import com.v2ray.ang.core.SecureValuePolicy
import com.v2ray.ang.dto.entities.AssetUrlCache
import com.v2ray.ang.dto.entities.AssetUrlItem
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.SecretCipher
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import java.io.File
import java.util.UUID

internal class ProfileStorageException(message: String) : IllegalStateException(message)

object MmkvManager {

    //region private

    private const val ID_MAIN = "MAIN"
    private const val ID_PROFILE_FULL_CONFIG = "PROFILE_FULL_CONFIG"
    private const val ID_SERVER_RAW = "SERVER_RAW"
    private const val ID_SERVER_AFF = "SERVER_AFF"
    private const val ID_SUB = "SUB"
    private const val ID_ASSET = "ASSET"
    private const val ID_SETTING = "SETTING"
    private const val KEY_SELECTED_SERVER = "SELECTED_SERVER"
    private const val KEY_ANG_CONFIGS = "ANG_CONFIGS"
    private const val KEY_SUB_SERVER_PREFIX = "SUB_SERVERS_"
    private const val KEY_SUB_IDS = "SUB_IDS"
    private const val KEY_WEBDAV_CONFIG = "WEBDAV_CONFIG"

    /** Restore journal keys. They live in MAIN, outside the staged namespace. */
    private const val KEY_RESTORE_ACTIVE = "RESTORE_ACTIVE"
    private const val KEY_RESTORE_SNAPSHOT = "RESTORE_SNAPSHOT"
    private const val KEY_RESTORE_OWNER = "RESTORE_OWNER_PID"
    private const val RESTORE_STAGE_PREFIX = "__restore_stage__"
    private const val RESTORE_SNAPSHOT_DIR = "mmkv_restore_snapshot"
    private const val RESTORE_WAIT_MS = 15_000L

    /**
     * ME-006: setting keys that hold credentials and must be encrypted at rest.
     *
     * Only the SOCKS password is a credential; the username stays readable because it is not secret and
     * the routing/backup code compares it as text. The key name itself is unchanged, so no migration of
     * the key space is needed.
     */
    private val SECURE_SETTING_KEYS = setOf(AppConfig.PREF_SOCKS_PASSWORD)

    /** Verified encrypted copy kept while the live value is being replaced (crash-safe migration). */
    private const val SECURE_TEMP_SUFFIX = "__enc_tmp__"

    @Volatile
    private var restoreInProgress = false

    private val restoreThread = ThreadLocal<Boolean>()
    private var appContext: Context? = null

    /** The application context, for lightweight status helpers that must not touch the native core. */
    internal fun appContextOrNull(): Context? = appContext

    private val recoveryHandler = object : MMKVHandler {
        override fun onMMKVCRCCheckFail(mmapID: String) =
            recoverFromStorageError(mmapID, "CRC check")

        override fun onMMKVFileLengthError(mmapID: String) =
            recoverFromStorageError(mmapID, "file length check")

        override fun wantLogRedirecting(): Boolean = false

        override fun mmkvLog(
            level: MMKVLogLevel,
            file: String,
            line: Int,
            function: String,
            message: String
        ) = Unit
    }

    private val mainStorage by lazy { MMKV.mmkvWithID(ID_MAIN, MMKV.MULTI_PROCESS_MODE) }
    private val profileFullStorage by lazy { MMKV.mmkvWithID(ID_PROFILE_FULL_CONFIG, MMKV.MULTI_PROCESS_MODE) }
    private val serverRawStorage by lazy { MMKV.mmkvWithID(ID_SERVER_RAW, MMKV.MULTI_PROCESS_MODE) }
    private val serverAffStorage by lazy { MMKV.mmkvWithID(ID_SERVER_AFF, MMKV.MULTI_PROCESS_MODE) }
    private val subStorage by lazy { MMKV.mmkvWithID(ID_SUB, MMKV.MULTI_PROCESS_MODE) }
    private val assetStorage by lazy { MMKV.mmkvWithID(ID_ASSET, MMKV.MULTI_PROCESS_MODE) }
    private val settingsStorage by lazy { MMKV.mmkvWithID(ID_SETTING, MMKV.MULTI_PROCESS_MODE) }

    private inline fun <T> withProfileIndexLock(block: () -> T): T {
        return synchronized(mainStorage) {
            mainStorage.lock()
            try {
                block()
            } finally {
                mainStorage.unlock()
            }
        }
    }

    /**
     * Runs [block] under the cross-process storage lock.
     *
     * Used by the install-time migrations: they can be attempted by the UI process, the daemon and `:bg` at
     * the same time, so the check-then-write must be serialised (HI-09).
     */
    internal fun <T> runExclusive(block: () -> T): T = withProfileIndexLock(block)

    private fun removeProfilePayloads(guids: Collection<String>) {
        if (guids.isEmpty()) return
        val keys = guids.toTypedArray()
        profileFullStorage.removeValuesForKeys(keys)
        serverAffStorage.removeValuesForKeys(keys)
        serverRawStorage.removeValuesForKeys(keys)
    }

    private fun requireStorageWrite(success: Boolean, message: String) {
        if (!success) throw ProfileStorageException(message)
    }

    /**
     * A restore publishes many MMKV keys. Other processes must not observe a half-published state.
     *
     * The restore thread itself is exempt; every other reader waits for the journal marker to clear.
     * If a previous process died mid-publish, [recoverInterruptedRestore] restores the snapshot during
     * [initialize], so this wait normally ends quickly.
     */
    private fun restoreMarkerSet(): Boolean = try {
        mainStorage.decodeBool(KEY_RESTORE_ACTIVE, false)
    } catch (_: Exception) {
        false
    }

    private inline fun <T> stableRead(block: () -> T): T {
        if (restoreThread.get() == true) return block()
        if (!restoreInProgress && !restoreMarkerSet()) return block()

        val deadline = System.currentTimeMillis() + RESTORE_WAIT_MS
        while ((restoreInProgress || restoreMarkerSet()) && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(10)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return block()
    }

    private fun writeAllowed(): Boolean =
        restoreThread.get() == true || !(restoreInProgress || restoreMarkerSet())

    private fun ensureWriteAllowed() {
        if (!writeAllowed()) {
            throw ProfileStorageException("Storage restore is in progress")
        }
    }

    private fun snapshotDir(): File? =
        appContext?.filesDir?.resolve(RESTORE_SNAPSHOT_DIR)

    /**
     * BUG-013: true when the process that opened the restore journal is still alive, so its in-progress
     * publish must not be rolled back by this process.
     *
     * `/proc/<pid>` is restricted on modern Android (hidepid): a same-UID sibling process is normally
     * visible, and where it is not this check fails open, so recovery behaves exactly as it did before.
     */
    private fun isRestoreOwnerAlive(): Boolean = runCatching {
        val pid = mainStorage.decodeInt(KEY_RESTORE_OWNER, 0)
        pid > 0 && pid != android.os.Process.myPid() && File("/proc/$pid").exists()
    }.getOrDefault(false)

    /**
     * Recovers a restore that was interrupted after the snapshot but before the journal was cleared.
     * This runs once per process after MMKV itself is initialized.
     */
    private fun recoverInterruptedRestore() {
        try {
            if (!restoreMarkerSet()) return
            // BUG-013: the owner of the journal may still be in the middle of its publish; rolling the
            // snapshot back now would overwrite the half-written state with the old data.
            if (isRestoreOwnerAlive()) return
            val path = mainStorage.decodeString(KEY_RESTORE_SNAPSHOT)
            val dir = path?.let(::File)
            val restored = if (dir != null && dir.isDirectory) {
                MMKV.restoreAllFromDirectory(dir.absolutePath) > 0
            } else {
                false
            }
            if (restored) {
                mainStorage.encode(KEY_RESTORE_ACTIVE, false)
                mainStorage.remove(KEY_RESTORE_SNAPSHOT)
                dir?.deleteRecursively()
                Log.w(TAG, "MMKV restore journal recovered from the previous process")
            } else {
                // Without releasing the journal every read waits RESTORE_WAIT_MS and every write is refused forever.
                Log.e(TAG, "MMKV restore journal exists but its snapshot is missing or unreadable; releasing the journal")
                releaseRestoreJournal()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to recover an interrupted MMKV restore", e)
            releaseRestoreJournal()
        }
    }

    private fun releaseRestoreJournal() {
        runCatching {
            mainStorage.encode(KEY_RESTORE_ACTIVE, false)
            mainStorage.remove(KEY_RESTORE_SNAPSHOT)
        }.onFailure { Log.e(TAG, "Failed to release the MMKV restore journal", it) }
    }

    /**
     * Writes a confidential payload (profile, raw config, subscription, WebDAV credentials) encrypted with
     * the Keystore-backed [SecretCipher] key.
     */
    private fun encodeSecure(storage: MMKV, key: String, value: String): Boolean {
        val encrypted = try {
            SecretCipher.encrypt(value)
        } catch (e: SecretCipher.SecretCipherException) {
            // ME-006: a Keystore failure must abort the write, never persist the plaintext.
            throw ProfileStorageException("Failed to encrypt a confidential payload")
        }
        return storage.encode(key, encrypted)
    }

    /**
     * Reads a payload written by [encodeSecure].
     *
     * Values stored by older builds are plaintext and are returned unchanged, so the migration is lazy and
     * never destroys existing data. Ciphertext that cannot be decrypted returns `null` (never the raw
     * bytes), so damaged ciphertext is never mistaken for a plaintext credential.
     */
    private fun decodeSecure(storage: MMKV, key: String): String? = stableRead {
        storage.decodeString(key)?.let { SecretCipher.decryptOrNull(it) }
    }

    /**
     * Reads a secure setting key (ME-006).
     *
     * - legacy plaintext is returned as-is and migrated in the background,
     * - ciphertext is decrypted or dropped (`null`); corrupt ciphertext is never returned as text,
     * - if the live ciphertext is unreadable but the verified migration copy is intact, the copy is promoted.
     */
    private fun readSecureSetting(key: String): String? {
        val raw = settingsStorage.decodeString(key) ?: return null
        if (raw.isEmpty() || !SecureValuePolicy.isCiphertext(raw)) {
            if (SecureValuePolicy.isLegacyPlaintext(raw) && writeAllowed()) {
                migrateSecureSetting(key, raw)
            }
            return raw
        }
        val decrypted = SecretCipher.decryptOrNull(raw)
        if (decrypted != null) return decrypted

        val tempKey = key + SECURE_TEMP_SUFFIX
        val tempValue = settingsStorage.decodeString(tempKey)?.let { SecretCipher.decryptOrNull(it) }
        if (tempValue != null) {
            if (settingsStorage.encode(key, settingsStorage.decodeString(tempKey))) {
                settingsStorage.remove(tempKey)
                Log.w(TAG, "Recovered a secure setting from its verified migration copy")
            }
            return tempValue
        }
        Log.e(TAG, "Secure setting is unreadable; the value was dropped instead of being treated as plaintext")
        return null
    }

    /**
     * Repeatable plaintext → ciphertext migration.
     *
     * The encrypted value is first written to a temporary key and read back. Only after that copy is
     * verified is the live key overwritten, so a failing Keystore can never delete the only usable value.
     */
    private fun migrateSecureSetting(key: String, plaintext: String) {
        val tempKey = key + SECURE_TEMP_SUFFIX
        try {
            val encrypted = SecretCipher.encrypt(plaintext)
            if (!settingsStorage.encode(tempKey, encrypted)) return
            if (settingsStorage.decodeString(tempKey)?.let { SecretCipher.decryptOrNull(it) } != plaintext) {
                settingsStorage.remove(tempKey)
                Log.w(TAG, "Secure setting migration could not verify its temporary copy")
                return
            }
            if (!settingsStorage.encode(key, encrypted)) return
            if (settingsStorage.decodeString(key)?.let { SecretCipher.decryptOrNull(it) } != plaintext) {
                Log.e(TAG, "Secure setting migration could not verify the live value; keeping the copy")
                return
            }
            settingsStorage.remove(tempKey)
            Log.i(TAG, "Migrated a secure setting to ciphertext")
        } catch (e: Exception) {
            Log.w(TAG, "Secure setting migration failed; the existing value was left untouched", e)
            runCatching { settingsStorage.remove(tempKey) }
        }
    }

    /** Runs at startup: completes an interrupted migration and repairs a live value from its copy. */
    private fun repairSecureSettings() {
        SECURE_SETTING_KEYS.forEach { key ->
            val raw = settingsStorage.decodeString(key) ?: return@forEach
            if (raw.isEmpty()) return@forEach
            if (!SecureValuePolicy.isCiphertext(raw)) {
                migrateSecureSetting(key, raw)
                return@forEach
            }
            if (SecretCipher.decryptOrNull(raw) != null) return@forEach
            val tempKey = key + SECURE_TEMP_SUFFIX
            val tempRaw = settingsStorage.decodeString(tempKey) ?: return@forEach
            if (SecretCipher.decryptOrNull(tempRaw) == null) return@forEach
            if (settingsStorage.encode(key, tempRaw)) {
                settingsStorage.remove(tempKey)
                Log.w(TAG, "Repaired a secure setting from its verified migration copy")
            }
        }
    }

    /** Encodes one staged settings value, encrypting credential keys (ME-006 backup portability). */
    private fun encodeSettingForStage(stageKey: String, key: String, value: String): Boolean {
        if (key !in SECURE_SETTING_KEYS || value.isEmpty()) {
            return settingsStorage.encode(stageKey, value)
        }
        return try {
            settingsStorage.encode(stageKey, SecretCipher.encrypt(value))
        } catch (e: SecretCipher.SecretCipherException) {
            false
        }
    }

    private fun persistServerList(serverList: List<String>, subscriptionId: String): Boolean {
        return mainStorage.encode(serverListKey(subscriptionId), JsonUtil.toJson(serverList))
    }

    private fun serverListKey(subscriptionId: String): String {
        return "$KEY_SUB_SERVER_PREFIX${getSubscriptionId(subscriptionId)}"
    }

    /**
     * Returns every server referenced outside the target group, or null if the raw indexes
     * cannot provide a complete view.
     */
    private fun decodeServersReferencedByOtherGroups(subscriptionId: String): Set<String>? {
        val targetKey = serverListKey(subscriptionId)
        val keys = mainStorage.allKeys() ?: return null
        if (targetKey !in keys) return null

        val referencedServers = mutableSetOf<String>()
        for (key in keys) {
            if (!key.startsWith(KEY_SUB_SERVER_PREFIX) || key == targetKey) continue

            val json = mainStorage.decodeString(key)
            if (json.isNullOrBlank()) return null
            val serverIds = JsonUtil.fromJsonSafe(json, Array<String>::class.java) ?: return null
            referencedServers.addAll(serverIds)
        }
        return referencedServers
    }

    //endregion

    /**
     * Initializes MMKV with best-effort recovery so a damaged store is not silently discarded.
     */
    fun initialize(context: Context) {
        appContext = context.applicationContext
        val logLevel = if (BuildConfig.DEBUG) {
            MMKVLogLevel.LevelDebug
        } else {
            MMKVLogLevel.LevelInfo
        }
        MMKV.initialize(
            context,
            context.filesDir.resolve("mmkv").absolutePath,
            null,
            logLevel,
            recoveryHandler
        )
        recoverInterruptedRestore()
        runCatching { repairSecureSettings() }
            .onFailure { Log.w(TAG, "Secure setting repair was skipped", it) }
    }

    /**
     * Turns an MMKV corruption callback into a recovery strategy (ME-06).
     *
     * `PROFILE`/`SUB` data is user-authored and irreplaceable: discarding keeps the file untouched (MMKV drops its
     * in-memory view) and the user is told once. `ASSET`/`SETTINGS` can be rebuilt, so they recover. The tuning cache
     * lives in the settings store and is simply lost, which is safe by design (the engine starts again from the
     * conservative baseline).
     */
    private fun recoverFromStorageError(mmapID: String, error: String): MMKVRecoverStrategic {
        val action = try {
            MmkvRecoveryDecider.decide(mmapID, MmkvRecoveryDecider.failureFor(error))
        } catch (e: Exception) {
            Log.e(TAG, "MMKV $error failed for $mmapID; falling back to discard", e)
            return MMKVRecoverStrategic.OnErrorDiscard
        }

        if (action.notifyUser) {
            RecoveryNotifier.publish(MmkvRecoveryPolicy.userMessage(MmkvRecoveryDecider.storeFor(mmapID)))
        }
        if (action.resetTuning) {
            Log.w(TAG, "MMKV: learned tuning values are gone; the engine restarts conservative")
        }
        Log.e(
            TAG,
            "MMKV $error failed for $mmapID; strategy=${
                if (MmkvRecoveryDecider.mustDiscard(mmapID, MmkvRecoveryDecider.failureFor(error))) "discard" else "recover"
            } (store=${MmkvRecoveryDecider.storeFor(mmapID)})"
        )
        // neverWriteTruncatedView: a failed read is never handed to the caller as if it were data.
        return if (MmkvRecoveryDecider.mustDiscard(mmapID, MmkvRecoveryDecider.failureFor(error))) {
            MMKVRecoverStrategic.OnErrorDiscard
        } else {
            MMKVRecoverStrategic.OnErrorRecover
        }
    }

    /**
     * Creates a restore writer whose stages are invisible until [BackupRestoreWriter.publish].
     *
     * Staging keys are namespaced with a random token, so they can never collide with a profile GUID or
     * a live storage key. The live snapshot is taken only at publish time, after every stage write has
     * succeeded.
     */
    internal fun beginRestoreWriter(): BackupRestoreWriter {
        check(appContext != null) { "MmkvManager is not initialized" }
        return object : BackupRestoreWriter {
        private val token = UUID.randomUUID().toString().replace("-", "")
        private val stagePrefix = "$RESTORE_STAGE_PREFIX${token}__"
        private var finished = false

        override fun stageProfiles(profiles: List<BackupProfile>): Boolean {
            for (profile in profiles) {
                if (!encodeSecure(profileFullStorage, stagePrefix + profile.guid, JsonUtil.toJson(profile.item))) {
                    return false
                }
                profile.raw?.let { raw ->
                    if (!encodeSecure(serverRawStorage, stagePrefix + profile.guid, raw)) return false
                }
            }
            return true
        }

        override fun stageGroups(groups: List<BackupGroup>): Boolean {
            for (group in groups) {
                if (!mainStorage.encode(
                        stagePrefix + serverListKey(group.id),
                        JsonUtil.toJson(group.guids)
                    )
                ) return false
            }
            return true
        }

        override fun stageSubscriptions(subscriptions: List<BackupSubscription>): Boolean {
            for (subscription in subscriptions) {
                if (!encodeSecure(
                        subStorage,
                        stagePrefix + subscription.guid,
                        JsonUtil.toJson(subscription.item)
                    )
                ) return false
            }
            return mainStorage.encode(
                stagePrefix + KEY_SUB_IDS,
                JsonUtil.toJson(subscriptions.map { it.guid })
            )
        }

        override fun stageAssets(assets: List<BackupAsset>): Boolean {
            if (!stageAllValues(assetStorage, stagePrefix)) return false
            for (asset in assets) {
                if (!assetStorage.encode(stagePrefix + asset.id, JsonUtil.toJson(asset.item))) return false
            }
            return true
        }

        override fun stageRoutingRulesets(rulesets: List<RulesetItem>): Boolean =
            settingsStorage.encode(
                stagePrefix + PREF_ROUTING_RULESET,
                if (rulesets.isEmpty()) "" else JsonUtil.toJson(rulesets)
            )

        override fun stageWebDav(config: WebDavConfig?): Boolean {
            if (config != null) {
                return encodeSecure(
                    mainStorage,
                    stagePrefix + KEY_WEBDAV_CONFIG,
                    JsonUtil.toJson(config)
                )
            }
            val existing = mainStorage.decodeString(KEY_WEBDAV_CONFIG)
            return existing == null || mainStorage.encode(stagePrefix + KEY_WEBDAV_CONFIG, existing)
        }

        override fun stageSettings(settings: BackupSettings, selectedServer: String?): Boolean {
            // Preserve every device-local setting that the envelope does not carry.
            if (!stageAllValues(settingsStorage, stagePrefix)) return false

            settings.strings.forEach { (key, value) ->
                if (!encodeSettingForStage(stagePrefix + key, key, value)) return false
            }
            settings.booleans.forEach { (key, value) ->
                if (!settingsStorage.encode(stagePrefix + key, value)) return false
            }
            settings.stringSets.forEach { (key, value) ->
                if (!settingsStorage.encode(stagePrefix + key, value.toMutableSet())) return false
            }
            settings.selectedGroup?.takeIf { it.isNotEmpty() }?.let { group ->
                if (!settingsStorage.encode(stagePrefix + AppConfig.CACHE_SUBSCRIPTION_ID, group)) return false
            }
            // LO-002: only write the boot setting when the backup actually carries a value; an absent
            // field in a legacy envelope must not silently disable auto-start on the target.
            com.v2ray.ang.core.BackupSettingsPolicy.startOnBootToWrite(settings.startOnBoot)?.let { startOnBoot ->
                if (!settingsStorage.encode(stagePrefix + PREF_IS_BOOTED, startOnBoot)) return false
            }
            selectedServer?.takeIf { it.isNotEmpty() }?.let { guid ->
                if (!mainStorage.encode(stagePrefix + KEY_SELECTED_SERVER, guid)) return false
            }
            return true
        }

        override fun publish(): Boolean {
            if (finished) return false
            val snapshot = snapshotDir() ?: return false
            restoreThread.set(true)
            restoreInProgress = true
            try {
                snapshot.deleteRecursively()
                if (!snapshot.mkdirs() && !snapshot.isDirectory) return false
                if (MMKV.backupAllToDirectory(snapshot.absolutePath) < 0 ||
                    snapshot.listFiles().isNullOrEmpty()
                ) {
                    return false
                }
                // BUG-013: remember who owns the journal *before* the marker opens it, so another process
                // starting up in the middle of this publish does not roll the snapshot back over a
                // half-written state.
                mainStorage.encode(KEY_RESTORE_OWNER, android.os.Process.myPid())
                if (!mainStorage.encode(KEY_RESTORE_SNAPSHOT, snapshot.absolutePath) ||
                    !mainStorage.encode(KEY_RESTORE_ACTIVE, true)
                ) {
                    return false
                }

                clearLiveValues()
                val copied = copyPrefixed(profileFullStorage) &&
                        copyPrefixed(serverRawStorage) &&
                        copyPrefixed(subStorage) &&
                        copyPrefixed(assetStorage) &&
                        copyPrefixed(settingsStorage) &&
                        copyPrefixed(mainStorage)
                if (!copied) {
                    restoreSnapshot(snapshot)
                    return false
                }

                mainStorage.encode(KEY_RESTORE_ACTIVE, false)
                mainStorage.remove(KEY_RESTORE_SNAPSHOT)
                clearStaged()
                snapshot.deleteRecursively()
                finished = true
                return true
            } catch (e: Exception) {
                Log.e(TAG, "MMKV restore publish failed", e)
                restoreSnapshot(snapshot)
                return false
            } finally {
                restoreInProgress = false
                restoreThread.remove()
            }
        }

        override fun discard() {
            if (finished) return
            finished = true
            clearStaged()
        }

        private fun stageAllValues(storage: MMKV, prefix: String): Boolean {
            val values = storage.getAll() ?: return false
            for ((key, value) in values) {
                if (!encodeTyped(storage, prefix + key, value)) return false
            }
            return true
        }

        private fun copyPrefixed(storage: MMKV): Boolean {
            val values = storage.getAll() ?: return false
            for ((key, value) in values) {
                if (!key.startsWith(stagePrefix)) continue
                if (!encodeTyped(storage, key.removePrefix(stagePrefix), value)) return false
            }
            return true
        }

        private fun encodeTyped(storage: MMKV, key: String, value: Any?): Boolean = when (value) {
            is String -> storage.encode(key, value)
            is Boolean -> storage.encode(key, value)
            is Int -> storage.encode(key, value)
            is Long -> storage.encode(key, value)
            is Float -> storage.encode(key, value)
            is Double -> storage.encode(key, value)
            is Set<*> -> storage.encode(key, value.filterIsInstance<String>().toMutableSet())
            else -> false
        }

        private fun clearLiveValues() {
            clearLiveKeys(profileFullStorage)
            clearLiveKeys(serverRawStorage)
            clearLiveKeys(subStorage)
            clearLiveKeys(assetStorage)
            clearLiveKeys(settingsStorage)

            mainStorage.allKeys().orEmpty()
                .filter { key ->
                    !key.startsWith(stagePrefix) &&
                            (key.startsWith(KEY_SUB_SERVER_PREFIX) ||
                                    key == KEY_SELECTED_SERVER ||
                                    key == KEY_SUB_IDS ||
                                    key == KEY_WEBDAV_CONFIG)
                }
                .forEach { mainStorage.remove(it) }
        }

        private fun clearLiveKeys(storage: MMKV) {
            storage.allKeys().orEmpty()
                .filter { !it.startsWith(stagePrefix) }
                .forEach { storage.remove(it) }
        }

        private fun clearStaged() {
            clearStagedKeys(profileFullStorage)
            clearStagedKeys(serverRawStorage)
            clearStagedKeys(subStorage)
            clearStagedKeys(assetStorage)
            clearStagedKeys(settingsStorage)
            clearStagedKeys(mainStorage)
        }

        private fun clearStagedKeys(storage: MMKV) {
            storage.allKeys().orEmpty()
                .filter { it.startsWith(stagePrefix) }
                .forEach { storage.remove(it) }
        }

        private fun restoreSnapshot(snapshot: File) {
            try {
                val restored = MMKV.restoreAllFromDirectory(snapshot.absolutePath)
                if (restored > 0) {
                    mainStorage.encode(KEY_RESTORE_ACTIVE, false)
                    mainStorage.remove(KEY_RESTORE_SNAPSHOT)
                }
            } catch (e: Exception) {
                Log.e(TAG, "MMKV restore rollback failed", e)
            }
        }
        }
    }


    /**
     * Reads the legacy server list from KEY_ANG_CONFIGS for migration.
     * This method is for migration purposes only.
     *
     * @return The JSON string of legacy server list, or null if not exists.
     */
    fun readLegacyServerList(): String? {
        return mainStorage.decodeString(KEY_ANG_CONFIGS)
    }


    /**
     * Gets the selected server GUID.
     *
     * @return The selected server GUID.
     */
    fun getSelectServer(): String? = stableRead {
        mainStorage.decodeString(KEY_SELECTED_SERVER)
    }

    /**
     * Sets the selected server GUID.
     *
     * @param guid The server GUID.
     */
    fun setSelectServer(guid: String) {
        ensureWriteAllowed()
        withProfileIndexLock {
            mainStorage.encode(KEY_SELECTED_SERVER, guid)
        }
    }

    /**
     * Encodes the server list for a given subscription.
     * Saves to the subscription's serverList (including default subscription for ungrouped servers).
     *
     * @param serverList The list of server GUIDs.
     * @param subscriptionId The subscription ID.
     */
    fun encodeServerList(serverList: MutableList<String>, subscriptionId: String) {
        ensureWriteAllowed()
        withProfileIndexLock {
            persistServerList(serverList, subscriptionId)
        }
    }


    /**
     * Decodes the server list for a given subscription.
     * If subscriptionId is empty, returns ungrouped servers.
     * Otherwise, returns servers from the specified subscription's serverList.
     *
     * @param subscriptionId The subscription ID.
     * @return The list of server GUIDs.
     */
    fun decodeServerList(subscriptionId: String): MutableList<String> = stableRead {
        val json = mainStorage.decodeString(serverListKey(subscriptionId))
        if (json.isNullOrBlank()) {
            mutableListOf()
        } else {
            JsonUtil.fromJsonSafe(json, Array<String>::class.java)?.toMutableList() ?: mutableListOf()
        }
    }

    /**
     * Decodes all server list (merged from all subscriptions including default subscription).
     * Use this when you need the complete server list.
     *
     * @return The list of all server GUIDs.
     */
    fun decodeAllServerList(): MutableList<String> {
        val allServers = mutableListOf<String>()
        val subsList = decodeSubsList()

        // If DEFAULT_SUBSCRIPTION_ID is not in the subscriptions list, add its servers
        if (!subsList.contains(DEFAULT_SUBSCRIPTION_ID)) {
            allServers.addAll(decodeServerList(DEFAULT_SUBSCRIPTION_ID))
        }

        // Add servers from all subscriptions
        subsList.forEach { guid ->
            allServers.addAll(decodeServerList(guid))
        }

        return allServers
    }


    /**
     * Decodes the server configuration.
     *
     * @param guid The server GUID.
     * @return The server configuration.
     */
    fun decodeServerConfig(guid: String): ProfileItem? {
        if (guid.isBlank()) {
            return null
        }
        val json = decodeSecure(profileFullStorage, guid)
        if (json.isNullOrBlank()) {
            return null
        }
        return JsonUtil.fromJsonSafe(json, ProfileItem::class.java)
    }


    /**
     * Encodes the server configuration.
     *
     * @param guid The server GUID.
     * @param config The server configuration.
     * @return The server GUID.
     */
    fun encodeServerConfig(guid: String, config: ProfileItem): String {
        ensureWriteAllowed()
        val key = guid.ifBlank { Utils.getUuid() }
        withProfileIndexLock {
            requireStorageWrite(
                encodeSecure(profileFullStorage, key, JsonUtil.toJson(config)),
                "Failed to save profile payload",
            )

            // Use default subscription for servers without subscription
            val subId = getSubscriptionId(config.subscriptionId)
            val serverList = decodeServerList(subId)

            if (!serverList.contains(key)) {
                serverList.add(0, key)
                requireStorageWrite(
                    persistServerList(serverList, subId),
                    "Failed to publish profile index",
                )
                if (getSelectServer().isNullOrBlank()) {
                    requireStorageWrite(
                        mainStorage.encode(KEY_SELECTED_SERVER, key),
                        "Failed to update selected profile",
                    )
                }
            }
        }

        return key
    }

    /**
     * ME-003: saves a CUSTOM profile's metadata and raw JSON as one logical operation.
     *
     * Raw is written first, then metadata, then the group index. Any failure (including a Keystore
     * encryption failure) rolls the payloads and index back to their previous values, so a partial
     * record is never published and the UI can report an honest failure.
     *
     * @throws ProfileStorageException when the save could not be completed.
     */
    fun saveCustomServerConfig(guid: String, config: ProfileItem, raw: String): String {
        ensureWriteAllowed()
        val key = guid.ifBlank { Utils.getUuid() }
        withProfileIndexLock {
            val subId = getSubscriptionId(config.subscriptionId)
            val oldList = decodeServerList(subId).toList()
            val oldSelected = getSelectServer()
            val json = JsonUtil.toJson(config)
            val transaction = ProfileWriteTransaction(
                readProfile = { decodeSecure(profileFullStorage, it) },
                readRaw = { decodeSecure(serverRawStorage, it) },
                writeProfile = { k, v -> encodeSecure(profileFullStorage, k, v) },
                writeRaw = { k, v -> encodeSecure(serverRawStorage, k, v) },
                removeProfile = { k -> profileFullStorage.remove(k) },
                removeRaw = { k -> serverRawStorage.remove(k) },
            )
            transaction.execute(
                key = key,
                profileJson = json,
                raw = raw,
                publishIndex = {
                    val serverList = decodeServerList(subId)
                    if (serverList.contains(key)) {
                        true
                    } else {
                        serverList.add(0, key)
                        if (!persistServerList(serverList, subId)) {
                            false
                        } else {
                            getSelectServer().isNullOrBlank().let { needsSelection ->
                                !needsSelection || mainStorage.encode(KEY_SELECTED_SERVER, key)
                            }
                        }
                    }
                },
                rollbackIndex = {
                    runCatching { persistServerList(oldList, subId) }
                    runCatching {
                        if (oldSelected != null) {
                            mainStorage.encode(KEY_SELECTED_SERVER, oldSelected)
                        } else {
                            mainStorage.remove(KEY_SELECTED_SERVER)
                        }
                    }
                },
            )
        }
        return key
    }

    /**
     * Saves a profile batch before publishing its group index and removing replaced payloads.
     *
     * @param profiles Generated GUIDs and parsed profiles, in insertion order.
     * @param rawConfigs Optional raw configuration payloads keyed by profile GUID.
     * @param subscriptionId The destination subscription ID.
     * @param append Whether to append to the existing group index.
     */
    internal fun saveServerProfiles(
        profiles: Map<String, ProfileItem>,
        rawConfigs: Map<String, String>,
        subscriptionId: String,
        append: Boolean,
    ) {
        if (profiles.isEmpty()) return
        ensureWriteAllowed()

        withProfileIndexLock {
            val replacedServers = if (append) {
                emptyList()
            } else {
                decodeServerList(subscriptionId).toList()
            }
            val previousSelection = getSelectServer()
            val selectedProfile = if (!append &&
                previousSelection != null &&
                previousSelection in replacedServers
            ) {
                decodeServerConfig(previousSelection)
            } else {
                null
            }
            val replacementSelection = ProfileReplacement.findSelectedReplacement(
                profiles = profiles,
                currentSelection = previousSelection,
                selectedProfile = selectedProfile,
            )

            profiles.forEach { (guid, profile) ->
                requireStorageWrite(
                    encodeSecure(profileFullStorage, guid, JsonUtil.toJson(profile)),
                    "Failed to save profile payload",
                )
                rawConfigs[guid]?.let { raw ->
                    requireStorageWrite(
                        encodeSecure(serverRawStorage, guid, raw),
                        "Failed to save raw profile payload",
                    )
                }
            }

            val serverList = ProfileIndexPolicy.nextIndex(
                current = if (append) decodeServerList(subscriptionId) else emptyList(),
                incoming = profiles.keys,
                append = append,
            )
            requireStorageWrite(
                persistServerList(serverList, subscriptionId),
                "Failed to publish profile index",
            )
            replacementSelection?.let { guid ->
                requireStorageWrite(
                    mainStorage.encode(KEY_SELECTED_SERVER, guid),
                    "Failed to update selected profile",
                )
            }
            if (replacedServers.isEmpty()) return@withProfileIndexLock

            val protectedServer = replacementSelection ?: previousSelection
            val referencedByOtherGroups = decodeServersReferencedByOtherGroups(subscriptionId)
            val removablePayloads = ProfileReplacement.findRemovablePayloads(
                replacedServers = replacedServers,
                replacementServers = profiles.keys,
                protectedServer = protectedServer,
                serversReferencedByOtherGroups = referencedByOtherGroups,
            )
            removeProfilePayloads(removablePayloads)
        }
    }

    /**
     * Removes the server configuration.
     *
     * @param guid The server GUID.
     */
    /**
     * Removes the server configuration.
     *
     * Runs under the profile index lock so a concurrent save cannot resurrect the GUID, and drops all three
     * payload stores (profile, affiliation and raw config) so nothing is leaked.
     *
     * @param guid The server GUID.
     */
    fun removeServer(guid: String) {
        if (guid.isBlank()) {
            return
        }
        ensureWriteAllowed()

        withProfileIndexLock {
            // Get config to determine which subscription to update
            val config = decodeServerConfig(guid)
            val subId = getSubscriptionId(config?.subscriptionId)

            val serverList = decodeServerList(subId)
            if (serverList.remove(guid)) {
                persistServerList(serverList, subId)
            }

            if (getSelectServer() == guid) {
                mainStorage.remove(KEY_SELECTED_SERVER)
            }
            removeProfilePayloads(listOf(guid))
        }
    }

    /**
     * Removes the server configurations via subscription ID.
     *
     * @param subscriptionId The subscription ID.
     */
    fun removeServerViaSubid(subscriptionId: String?) {
        ensureWriteAllowed()
        withProfileIndexLock {
            val subId = getSubscriptionId(subscriptionId)
            val serverList = decodeServerList(subId).toList()

            val selectedServer = getSelectServer()
            if (selectedServer != null && selectedServer in serverList) {
                mainStorage.remove(KEY_SELECTED_SERVER)
            }
            removeProfilePayloads(serverList)

            persistServerList(mutableListOf(), subId)
        }
    }

    /**
     * Removes multiple server configurations from a subscription.
     *
     * @param guids The list of server GUIDs.
     * @param subscriptionId The subscription ID.
     */
    fun removeServers(guids: List<String>, subscriptionId: String) {
        if (guids.isEmpty()) return
        ensureWriteAllowed()
        withProfileIndexLock {
            val subId = getSubscriptionId(subscriptionId)
            val serverList = decodeServerList(subId)
            if (serverList.removeAll(guids.toSet())) {
                persistServerList(serverList, subId)
            }

            val selectedServer = getSelectServer()
            if (selectedServer != null && selectedServer in guids) {
                mainStorage.remove(KEY_SELECTED_SERVER)
            }
            removeProfilePayloads(guids)
        }
    }

    /**
     * Decodes the server affiliation information.
     *
     * @param guid The server GUID.
     * @return The server affiliation information.
     */
    fun decodeServerAffiliationInfo(guid: String): ServerAffiliationInfo? = stableRead {
        if (guid.isBlank()) {
            null
        } else {
            val json = serverAffStorage.decodeString(guid)
            if (json.isNullOrBlank()) null
            else JsonUtil.fromJsonSafe(json, ServerAffiliationInfo::class.java)
        }
    }

    /**
     * Encodes the server test delay in milliseconds.
     *
     * @param guid The server GUID.
     * @param testResult The test delay in milliseconds.
     */
    fun encodeServerTestDelayMillis(guid: String, testResult: Long) {
        if (guid.isBlank()) {
            return
        }
        val aff = decodeServerAffiliationInfo(guid) ?: ServerAffiliationInfo()
        aff.testDelayMillis = testResult
        serverAffStorage.encode(guid, JsonUtil.toJson(aff))
    }

    /**
     * Clears all test delay results.
     *
     * @param keys The list of server GUIDs.
     */
    fun clearAllTestDelayResults(keys: List<String>?) {
        keys?.forEach { key ->
            decodeServerAffiliationInfo(key)?.let { aff ->
                aff.testDelayMillis = 0
                serverAffStorage.encode(key, JsonUtil.toJson(aff))
            }
        }
    }

    /**
     * Removes all server configurations.
     *
     * @return The number of server configurations removed.
     */
    fun removeAllServer(): Int {
        return withProfileIndexLock {
            val count = profileFullStorage.allKeys()?.count() ?: 0
            profileFullStorage.clearAll()
            serverAffStorage.clearAll()
            serverRawStorage.clearAll()
            mainStorage.remove(KEY_SELECTED_SERVER)

            // Clear every group index that exists, plus the known subscriptions and the default group, so a
            // stale index cannot point at a payload that no longer exists.
            mainStorage.allKeys().orEmpty()
                .filter { it.startsWith(KEY_SUB_SERVER_PREFIX) }
                .forEach { key -> mainStorage.encode(key, JsonUtil.toJson(mutableListOf<String>())) }
            persistServerList(mutableListOf(), DEFAULT_SUBSCRIPTION_ID)
            decodeSubsList().forEach { subId -> persistServerList(mutableListOf(), subId) }

            count
        }
    }

    /**
     * Removes invalid server configurations.
     *
     * @param guid The server GUID.
     * @return The number of server configurations removed.
     */
    fun removeInvalidServer(guid: String): Int {
        var count = 0
        if (guid.isNotEmpty()) {
            decodeServerAffiliationInfo(guid)?.let { aff ->
                if (aff.testDelayMillis < 0L) {
                    removeServer(guid)
                    count++
                }
            }
        } else {
            serverAffStorage.allKeys()?.forEach { key ->
                decodeServerAffiliationInfo(key)?.let { aff ->
                    if (aff.testDelayMillis < 0L) {
                        removeServer(key)
                        count++
                    }
                }
            }
        }
        return count
    }

    /**
     * Encodes the raw server configuration.
     *
     * @param guid The server GUID.
     * @param config The raw server configuration.
     */
    fun encodeServerRaw(guid: String, config: String) {
        ensureWriteAllowed()
        encodeSecure(serverRawStorage, guid, config)
    }

    /**
     * Decodes the raw server configuration.
     *
     * @param guid The server GUID.
     * @return The raw server configuration.
     */
    fun decodeServerRaw(guid: String): String? {
        return decodeSecure(serverRawStorage, guid)
    }

    /**
     * Removes profile payloads that are provably absent from their raw SUB_SERVERS_* index.
     *
     * SUB_IDS and SUB are intentionally ignored: either store can be missing after MMKV
     * recovery while the group indexes still identify live profiles. If any group index or
     * profile payload needed for a decision is unreadable, that data is preserved.
     *
     * @return The number of profile payloads removed, or null if cleanup could not run safely.
     */
    internal fun removeOrphanedServerProfiles(): Int? = synchronized(mainStorage) {
        mainStorage.lock()
        try {
            val indexedServersBySubscription = mainStorage.allKeys().orEmpty()
                .asSequence()
                .filter { key -> key.startsWith(KEY_SUB_SERVER_PREFIX) }
                .associate { key ->
                    val subscriptionId = key.removePrefix(KEY_SUB_SERVER_PREFIX)
                    val json = mainStorage.decodeString(key)
                    val serverIds = if (json.isNullOrBlank()) {
                        null
                    } else {
                        JsonUtil.fromJsonSafe(json, Array<String>::class.java)?.toSet()
                    }
                    subscriptionId to serverIds
                }

            val profiles = profileFullStorage.allKeys().orEmpty().map { guid ->
                StoredProfileReference(
                    guid = guid,
                    subscriptionId = decodeServerConfig(guid)?.subscriptionId,
                )
            }
            val orphans = OrphanProfileCleaner.findOrphans(
                profiles = profiles,
                indexedServersBySubscription = indexedServersBySubscription,
                selectedServer = getSelectServer(),
            ) ?: return@synchronized null

            if (orphans.isNotEmpty()) {
                val keys = orphans.toTypedArray()
                profileFullStorage.removeValuesForKeys(keys)
                serverAffStorage.removeValuesForKeys(keys)
                serverRawStorage.removeValuesForKeys(keys)
            }
            orphans.size
        } finally {
            mainStorage.unlock()
        }
    }

    //endregion

    //region Subscriptions

    private fun getSubscriptionId(subscriptionId: String?): String {
        return subscriptionId?.ifEmpty { DEFAULT_SUBSCRIPTION_ID } ?: DEFAULT_SUBSCRIPTION_ID
    }

    /**
     * Initializes the subscription list.
     */
    private fun initSubsList() {
        val subsList = decodeSubsList()
        if (subsList.isNotEmpty()) {
            return
        }
        subStorage.allKeys()?.forEach { key ->
            subsList.add(key)
        }
        encodeSubsList(subsList)
    }

    /**
     * Decodes the subscriptions.
     *
     * @return The list of subscriptions.
     */
    fun decodeSubscriptions(): List<SubscriptionCache> {
        initSubsList()

        val subscriptions = mutableListOf<SubscriptionCache>()
        decodeSubsList().forEach { key ->
            val json = decodeSecure(subStorage, key)
            if (!json.isNullOrBlank()) {
                val item = JsonUtil.fromJsonSafe(json, SubscriptionItem::class.java) ?: SubscriptionItem()
                subscriptions.add(SubscriptionCache(key, item))
            }
        }
        return subscriptions
    }

    /**
     * Removes the subscription.
     *
     * @param subid The subscription ID.
     */
    fun removeSubscription(subid: String) {
        subStorage.remove(subid)
        val subsList = decodeSubsList()
        subsList.remove(subid)
        encodeSubsList(subsList)

        removeServerViaSubid(subid)
    }

    /**
     * Encodes the subscription.
     *
     * @param guid The subscription GUID.
     * @param subItem The subscription item.
     */
    fun encodeSubscription(guid: String, subItem: SubscriptionItem) {
        ensureWriteAllowed()
        val key = guid.ifBlank { Utils.getUuid() }
        encodeSecure(subStorage, key, JsonUtil.toJson(subItem))

        val subsList = decodeSubsList()
        if (!subsList.contains(key)) {
            subsList.add(key)
            encodeSubsList(subsList)
        }
    }

    /**
     * Decodes the subscription.
     *
     * @param subscriptionId The subscription ID.
     * @return The subscription item.
     */
    fun decodeSubscription(subscriptionId: String): SubscriptionItem? {
        val json = decodeSecure(subStorage, subscriptionId) ?: return null
        return JsonUtil.fromJsonSafe(json, SubscriptionItem::class.java)
    }

    /**
     * Encodes the subscription list.
     *
     * @param subsList The list of subscription IDs.
     */
    fun encodeSubsList(subsList: MutableList<String>) {
        mainStorage.encode(KEY_SUB_IDS, JsonUtil.toJson(subsList))
    }

    /**
     * Decodes the subscription list.
     *
     * @return The list of subscription IDs.
     */
    fun decodeSubsList(): MutableList<String> = stableRead {
        val json = mainStorage.decodeString(KEY_SUB_IDS)
        if (json.isNullOrBlank()) {
            mutableListOf()
        } else {
            JsonUtil.fromJsonSafe(json, Array<String>::class.java)?.toMutableList() ?: mutableListOf()
        }
    }

    //endregion

    //region Asset

    /**
     * Decodes the asset URLs.
     *
     * @return The list of asset URLs.
     */
    fun decodeAssetUrls(): List<AssetUrlCache> {
        val assetUrlItems = mutableListOf<AssetUrlCache>()
        assetStorage.allKeys()?.forEach { key ->
            val json = assetStorage.decodeString(key)
            if (!json.isNullOrBlank()) {
                val item = JsonUtil.fromJsonSafe(json, AssetUrlItem::class.java) ?: AssetUrlItem()
                assetUrlItems.add(AssetUrlCache(key, item))
            }
        }
        return assetUrlItems.sortedBy { it.assetUrl.addedTime }
    }

    /**
     * Removes the asset URL.
     *
     * @param assetid The asset ID.
     */
    fun removeAssetUrl(assetid: String) {
        assetStorage.remove(assetid)
    }

    /**
     * Encodes the asset.
     *
     * @param assetid The asset ID.
     * @param assetItem The asset item.
     */
    fun encodeAsset(assetid: String, assetItem: AssetUrlItem) {
        ensureWriteAllowed()
        val key = assetid.ifBlank { Utils.getUuid() }
        assetStorage.encode(key, JsonUtil.toJson(assetItem))
    }

    /**
     * Decodes the asset.
     *
     * @param assetid The asset ID.
     * @return The asset item.
     */
    fun decodeAsset(assetid: String): AssetUrlItem? = stableRead {
        val json = assetStorage.decodeString(assetid)
        if (json.isNullOrBlank()) null else JsonUtil.fromJsonSafe(json, AssetUrlItem::class.java)
    }

    //endregion

    //region Routing

    /**
     * Decodes the routing rulesets.
     *
     * @return The list of routing rulesets.
     */
    fun decodeRoutingRulesets(): MutableList<RulesetItem>? = stableRead {
        val ruleset = settingsStorage.decodeString(PREF_ROUTING_RULESET)
        if (ruleset.isNullOrEmpty()) null
        else JsonUtil.fromJsonSafe(ruleset, Array<RulesetItem>::class.java)?.toMutableList() ?: mutableListOf()
    }

    /**
     * Encodes the routing rulesets.
     *
     * @param rulesetList The list of routing rulesets.
     */
    fun encodeRoutingRulesets(rulesetList: MutableList<RulesetItem>?): Boolean {
        return if (rulesetList.isNullOrEmpty()) {
            encodeSettings(PREF_ROUTING_RULESET, "")
        } else {
            encodeSettings(PREF_ROUTING_RULESET, JsonUtil.toJson(rulesetList))
        }
    }

    //endregion

    //region settings
    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: String?): Boolean {
        if (!writeAllowed()) return false
        if (key !in SECURE_SETTING_KEYS) {
            return settingsStorage.encode(key, value)
        }
        if (value.isNullOrEmpty()) {
            return settingsStorage.encode(key, value)
        }
        val previous = settingsStorage.decodeString(key)
        val encrypted = try {
            SecretCipher.encrypt(value)
        } catch (e: SecretCipher.SecretCipherException) {
            Log.e(TAG, "Refusing to store a credential setting in plaintext")
            return false
        }
        if (!settingsStorage.encode(key, encrypted)) return false
        if (settingsStorage.decodeString(key)?.let { SecretCipher.decryptOrNull(it) } == value) return true
        // Keep the previous healthy value if the read-back could not be verified.
        runCatching {
            if (previous.isNullOrEmpty()) settingsStorage.remove(key) else settingsStorage.encode(key, previous)
        }
        Log.e(TAG, "The secure setting could not be verified; the previous value was kept")
        return false
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Int): Boolean {
        if (!writeAllowed()) return false
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Long): Boolean {
        if (!writeAllowed()) return false
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Float): Boolean {
        if (!writeAllowed()) return false
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Boolean): Boolean {
        if (!writeAllowed()) return false
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: MutableSet<String>): Boolean {
        if (!writeAllowed()) return false
        return settingsStorage.encode(key, value)
    }

    /**
     * Decodes the settings string.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsString(key: String): String? = stableRead {
        if (key in SECURE_SETTING_KEYS) readSecureSetting(key) else settingsStorage.decodeString(key)
    }

    /**
     * Decodes the settings string.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsString(key: String, defaultValue: String?): String? = stableRead {
        if (key in SECURE_SETTING_KEYS) {
            readSecureSetting(key) ?: defaultValue
        } else {
            settingsStorage.decodeString(key, defaultValue)
        }
    }

    /**
     * Decodes the settings integer.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsInt(key: String, defaultValue: Int): Int = stableRead {
        settingsStorage.decodeInt(key, defaultValue)
    }

    /**
     * Decodes the settings long.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsLong(key: String, defaultValue: Long): Long = stableRead {
        settingsStorage.decodeLong(key, defaultValue)
    }

    /**
     * Decodes the settings float.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsFloat(key: String, defaultValue: Float): Float = stableRead {
        settingsStorage.decodeFloat(key, defaultValue)
    }

    /**
     * Decodes the settings boolean.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsBool(key: String): Boolean = stableRead {
        settingsStorage.decodeBool(key, false)
    }

    /**
     * ME-002: distinguishes "key absent" from an explicit `false`.
     *
     * [decodeSettingsBool] cannot do that (its default is `false`), which is exactly why the UI and the
     * runtime disagreed on `PREF_SOCKS_ENABLE_UDP` for a fresh install.
     */
    fun decodeSettingsBoolOrNull(key: String): Boolean? = stableRead {
        if (!settingsStorage.containsKey(key)) null else settingsStorage.decodeBool(key, false)
    }

    /**
     * Decodes the settings boolean.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsBool(key: String, defaultValue: Boolean): Boolean = stableRead {
        settingsStorage.decodeBool(key, defaultValue)
    }

    /**
     * Decodes the settings string set.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsStringSet(key: String): MutableSet<String>? = stableRead {
        settingsStorage.decodeStringSet(key)
    }


    /**
     * Encodes the start on boot setting.
     *
     * @param startOnBoot Whether to start on boot.
     */
    fun encodeStartOnBoot(startOnBoot: Boolean) {
        encodeSettings(PREF_IS_BOOTED, startOnBoot)
    }

    /**
     * Decodes the start on boot setting.
     *
     * @return Whether to start on boot.
     */
    fun decodeStartOnBoot(): Boolean {
        return decodeSettingsBool(PREF_IS_BOOTED, false)
    }

    //endregion

    //region WebDAV

    /**
     * Encodes the WebDAV config as JSON into storage.
     */
    fun encodeWebDavConfig(config: WebDavConfig): Boolean {
        if (!writeAllowed()) return false
        return encodeSecure(mainStorage, KEY_WEBDAV_CONFIG, JsonUtil.toJson(config))
    }

    /**
     * Decodes the WebDAV config from storage.
     */
    fun decodeWebDavConfig(): WebDavConfig? {
        val json = decodeSecure(mainStorage, KEY_WEBDAV_CONFIG) ?: return null
        return JsonUtil.fromJsonSafe(json, WebDavConfig::class.java)
    }

    //endregion

    //region Compose helpers for Settings

    /**
     * MMKV-backed String state, auto-persists and notifies on change.
     */
    @Composable
    fun rememberMmkvString(
        key: String,
        default: String = ""
    ): MutableState<String> {
        val context = LocalContext.current
        val state = remember(key) {
            mutableStateOf(decodeSettingsString(key, default) ?: default)
        }

        LaunchedEffect(key) {
            snapshotFlow { state.value }
                .drop(1)
                .distinctUntilChanged()
                .collectLatest { value ->
                    // ME-006: a secure value that could not be encrypted is not "saved". Revert the
                    // row and tell the user instead of showing the new value as persisted.
                    if (encodeSettings(key, value)) {
                        SettingsChangeManager.notifySettingChanged(key)
                    } else {
                        state.value = decodeSettingsString(key, default) ?: default
                        context.toastError(R.string.toast_failure)
                    }
                }
        }
        return state
    }

    /**
     * MMKV-backed Boolean state, auto-persists and notifies on change.
     */
    @Composable
    fun rememberMmkvBool(
        key: String,
        default: Boolean = false
    ): MutableState<Boolean> {
        val state = remember(key) {
            mutableStateOf(decodeSettingsBool(key, default))
        }

        LaunchedEffect(key) {
            snapshotFlow { state.value }
                .drop(1)
                .distinctUntilChanged()
                .collectLatest { value ->
                    encodeSettings(key, value)
                    SettingsChangeManager.notifySettingChanged(key)
                }
        }
        return state
    }

    //endregion
}

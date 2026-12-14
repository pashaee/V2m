package com.v2ray.ang.ui.backup

import android.app.Application
import android.net.Uri
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.handler.BackupManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.WebDavManager
import com.v2ray.ang.ui.base.BaseViewModel
import com.v2ray.ang.ui.base.ViewModelEvent
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

class BackupViewModel(application: Application) : BaseViewModel(application) {

    private val _webDavConfig = MutableStateFlow(MmkvManager.decodeWebDavConfig())
    val webDavConfig: StateFlow<WebDavConfig?> = _webDavConfig.asStateFlow()

    /** Backup waiting for a passphrase or a legacy confirmation. */
    private var pendingRestore: File? = null
    private var pendingPassphrase: String? = null

    sealed interface BackupViewModelEvent : ViewModelEvent {
        data class ShareFile(val filePath: String) : BackupViewModelEvent
        data class ExportLocal(val cachePath: String, val targetUri: Uri) : BackupViewModelEvent
        data object RestoreSuccess : BackupViewModelEvent

        /** Encrypted zip: ask for the passphrase, then call [retryRestoreWithPassphrase]. */
        data object NeedsPassphrase : BackupViewModelEvent

        /** The passphrase did not decrypt the zip. */
        data object WrongPassphrase : BackupViewModelEvent

        /** Device-bound legacy dump: call [confirmLegacyRestore] only after the user agrees. */
        data object LegacyConfirm : BackupViewModelEvent
    }

    fun saveWebDavConfig(config: WebDavConfig) {
        MmkvManager.encodeWebDavConfig(config)
        _webDavConfig.value = config
        toastSuccess(R.string.toast_success)
    }

    fun cleanupProfileStorage() {
        launchLoading {
            try {
                val removed = withContext(Dispatchers.IO) {
                    MmkvManager.removeOrphanedServerProfiles()
                }
                if (removed == null) {
                    toastError(R.string.toast_profile_storage_cleanup_skipped)
                } else {
                    toastSuccess(getString(R.string.toast_profile_storage_cleanup, removed))
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to clean up profile storage", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    fun shareBackup(cacheDir: File, appName: String, passphrase: String? = null) {
        launchLoading {
            when (val result = withContext(Dispatchers.IO) {
                BackupManager.export(cacheDir, appName, passphrase)
            }) {
                is BackupManager.ExportResult.Ok ->
                    _viewModelEvent.send(BackupViewModelEvent.ShareFile(result.zipFile.absolutePath))

                is BackupManager.ExportResult.Failed -> {
                    LogUtil.e(AppConfig.TAG, "Backup failed: ${result.reason}")
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    fun prepareBackupForUri(cacheDir: File, appName: String, targetUri: Uri, passphrase: String? = null) {
        launchLoading {
            when (val result = withContext(Dispatchers.IO) {
                BackupManager.export(cacheDir, appName, passphrase)
            }) {
                is BackupManager.ExportResult.Ok ->
                    _viewModelEvent.send(BackupViewModelEvent.ExportLocal(result.zipFile.absolutePath, targetUri))

                is BackupManager.ExportResult.Failed -> {
                    LogUtil.e(AppConfig.TAG, "Backup failed: ${result.reason}")
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    fun restoreConfiguration(
        cacheDir: File,
        zipFile: File,
        passphrase: String? = null,
        allowLegacy: Boolean = false,
    ) {
        launchLoading {
            pendingRestore = zipFile
            pendingPassphrase = passphrase
            handleImport(cacheDir, zipFile, passphrase, allowLegacy)
        }
    }

    /** Re-attempts the pending restore with a passphrase the user just entered. */
    fun retryRestoreWithPassphrase(cacheDir: File, passphrase: String) {
        val zip = pendingRestore
        if (zip == null) {
            toastError(R.string.toast_failure)
            return
        }
        restoreConfiguration(cacheDir, zip, passphrase, allowLegacy = false)
    }

    /**
     * ME-004: drops the temporary restore state (selected file + in-memory passphrase).
     *
     * Called when the user cancels the passphrase dialog or the operation finishes; the passphrase is
     * never written to SavedStateHandle, a bundle or a log.
     */
    fun cancelPendingRestore() {
        pendingRestore = null
        pendingPassphrase = null
    }

    /** Restores the pending legacy (device-bound) dump after the user confirmed it. */
    fun confirmLegacyRestore(cacheDir: File) {
        val zip = pendingRestore
        if (zip == null) {
            toastError(R.string.toast_failure)
            return
        }
        restoreConfiguration(cacheDir, zip, pendingPassphrase, allowLegacy = true)
    }

    private suspend fun handleImport(
        cacheDir: File,
        zipFile: File,
        passphrase: String?,
        allowLegacy: Boolean,
    ) {
        when (val result = withContext(Dispatchers.IO) {
            BackupManager.import(zipFile, cacheDir, passphrase, allowLegacy)
        }) {
            BackupManager.ImportResult.NeedsPassphrase ->
                _viewModelEvent.send(BackupViewModelEvent.NeedsPassphrase)

            BackupManager.ImportResult.WrongPassphrase ->
                _viewModelEvent.send(BackupViewModelEvent.WrongPassphrase)

            BackupManager.ImportResult.LegacyRequiresConfirmation ->
                _viewModelEvent.send(BackupViewModelEvent.LegacyConfirm)

            is BackupManager.ImportResult.LegacyRestored -> {
                pendingRestore = null
                pendingPassphrase = null
                toastSuccess(getString(R.string.backup_restore_legacy_readable, result.readableProfiles))
                if (result.readableProfiles > 0) {
                    _viewModelEvent.send(BackupViewModelEvent.RestoreSuccess)
                }
            }

            is BackupManager.ImportResult.Ok -> {
                pendingRestore = null
                pendingPassphrase = null
                toastSuccess(
                    getString(R.string.backup_restore_summary, result.restored, result.subscriptions)
                )
                if (result.unreadable > 0) {
                    toastError(getString(R.string.backup_restore_unreadable, result.unreadable))
                }
                _viewModelEvent.send(BackupViewModelEvent.RestoreSuccess)
            }

            is BackupManager.ImportResult.Failed -> {
                LogUtil.e(AppConfig.TAG, "Restore failed: ${result.reason}")
                toastError(R.string.toast_failure)
            }
        }
    }

    fun backupViaWebDav(cacheDir: File, appName: String, passphrase: String? = null) {
        val config = _webDavConfig.value
        if (config == null || (config.baseUrl.isEmpty())) {
            toastError(R.string.title_webdav_config_setting_unknown)
            return
        }

        launchLoading {
            var tempFile: File? = null
            try {
                val exported = withContext(Dispatchers.IO) {
                    BackupManager.export(cacheDir, appName, passphrase)
                }
                if (exported !is BackupManager.ExportResult.Ok) {
                    toastError(R.string.toast_failure)
                    return@launchLoading
                }

                tempFile = exported.zipFile
                WebDavManager.init(config)

                val ok = try {
                    WebDavManager.uploadFile(tempFile, AppConfig.WEBDAV_BACKUP_FILE_NAME)
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "WebDAV upload error", e)
                    false
                }

                if (ok) {
                    toastSuccess(R.string.toast_success)
                } else {
                    toastError(R.string.toast_failure)
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "WebDAV backup error", e)
                toastError(R.string.toast_failure)
            } finally {
                tempFile?.delete()
            }
        }
    }

    fun restoreViaWebDav(cacheDir: File, passphrase: String? = null, allowLegacy: Boolean = false) {
        val config = _webDavConfig.value
        if (config == null || (config.baseUrl.isEmpty())) {
            toastError(R.string.title_webdav_config_setting_unknown)
            return
        }

        launchLoading {
            var target: File? = null
            try {
                target = File(cacheDir, "download_${System.currentTimeMillis()}.zip")
                WebDavManager.init(config)
                val ok = WebDavManager.downloadFile(AppConfig.WEBDAV_BACKUP_FILE_NAME, target)
                if (!ok) {
                    toastError(R.string.toast_failure)
                    return@launchLoading
                }

                pendingRestore = target
                pendingPassphrase = passphrase
                handleImport(cacheDir, target, passphrase, allowLegacy)
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "WebDAV download error", e)
                toastError(R.string.toast_failure)
            }
        }
    }
}

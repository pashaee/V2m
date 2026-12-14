package com.v2ray.ang.ui.backup

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.compose.InputDialog
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.InputField
import com.v2ray.ang.ui.compose.SelectListDialog
import com.v2ray.ang.ui.compose.SettingsMenuItem
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.StreamFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

enum class BackupLocation(@StringRes val labelRes: Int) {
    Local(R.string.backup_location_local),
    WebDav(R.string.backup_location_webdav)
}

/** What the passphrase dialog is currently collecting a passphrase for. */
private enum class BackupAction { Backup, Share, Restore }

class BackupActivity : HelperBaseComponentActivity() {

    private val viewModel: BackupViewModel by viewModels()

    /** Set when the zip turned out to be a device-bound legacy dump. */
    private val legacyConfirmVisible = mutableStateOf(false)

    /** ME-004: the encrypted backup needs (or got a wrong) passphrase; retry against the same file. */
    private val retryPassphraseVisible = mutableStateOf(false)
    private val retryPassphraseWrong = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observeViewModel()
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.viewModelEvent.collect { event ->
                    when (event) {
                        is BackupViewModel.BackupViewModelEvent.ShareFile -> {
                            handleShareFile(event.filePath)
                        }

                        is BackupViewModel.BackupViewModelEvent.ExportLocal -> {
                            handleExportLocal(event.cachePath, event.targetUri)
                        }

                        is BackupViewModel.BackupViewModelEvent.RestoreSuccess -> {
                            retryPassphraseVisible.value = false
                            retryPassphraseWrong.value = false
                            SettingsManager.initApp(this@BackupActivity)
                        }

                        BackupViewModel.BackupViewModelEvent.NeedsPassphrase -> {
                            retryPassphraseWrong.value = false
                            retryPassphraseVisible.value = true
                        }

                        BackupViewModel.BackupViewModelEvent.WrongPassphrase -> {
                            retryPassphraseWrong.value = true
                            retryPassphraseVisible.value = true
                        }

                        BackupViewModel.BackupViewModelEvent.LegacyConfirm ->
                            legacyConfirmVisible.value = true
                    }
                }
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        BackupScreen(
            isLoadingState = viewModel.isLoading,
            webDavConfigState = viewModel.webDavConfig,
            legacyConfirmVisible = legacyConfirmVisible.value,
            onBackupOptionSelected = { location, passphrase ->
                when (location) {
                    BackupLocation.Local -> backupViaLocal(passphrase)
                    BackupLocation.WebDav -> viewModel.backupViaWebDav(
                        cacheDir,
                        getString(R.string.app_name),
                        passphrase
                    )
                }
            },
            onShareSelected = { passphrase ->
                viewModel.shareBackup(cacheDir, getString(R.string.app_name), passphrase)
            },
            onRestoreOptionSelected = { location, passphrase ->
                retryPassphraseVisible.value = false
                retryPassphraseWrong.value = false
                when (location) {
                    BackupLocation.Local -> restoreViaLocal(passphrase)
                    BackupLocation.WebDav -> viewModel.restoreViaWebDav(cacheDir, passphrase)
                }
            },
            retryPassphraseVisible = retryPassphraseVisible.value,
            retryPassphraseWrong = retryPassphraseWrong.value,
            onRetryPassphrase = { passphrase ->
                retryPassphraseVisible.value = false
                retryPassphraseWrong.value = false
                viewModel.retryRestoreWithPassphrase(cacheDir, passphrase)
            },
            onRetryDismiss = {
                retryPassphraseVisible.value = false
                retryPassphraseWrong.value = false
                viewModel.cancelPendingRestore()
            },
            onLegacyConfirm = {
                legacyConfirmVisible.value = false
                viewModel.confirmLegacyRestore(cacheDir)
            },
            onLegacyDismiss = { legacyConfirmVisible.value = false },
            onCleanupProfiles = viewModel::cleanupProfileStorage,
            onWebDavSave = { config -> viewModel.saveWebDavConfig(config) },
            onBackClick = { finish() }
        )
    }

    private fun handleShareFile(filePath: String) {
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("application/zip")
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(
                        Intent.EXTRA_STREAM,
                        FileProvider.getUriForFile(
                            this,
                            BuildConfig.APPLICATION_ID + ".cache",
                            File(filePath)
                        )
                    ),
                getString(R.string.title_configuration_share)
            )
        )
    }

    private fun handleExportLocal(cachePath: String, targetUri: Uri) {
        // ME-009: the ZIP copy is I/O; success is only reported after the stream completed.
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(targetUri)?.use { output ->
                        File(cachePath).inputStream().use { input -> input.copyTo(output) }
                    } ?: throw IllegalStateException("cannot open the destination")
                }
                File(cachePath).delete()
                toastSuccess(R.string.toast_success)
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to copy backup to Uri", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun backupViaLocal(passphrase: String?) {
        val dateFormatted = SimpleDateFormat(
            "yyyy-MM-dd-HH-mm-ss",
            Locale.getDefault()
        ).format(System.currentTimeMillis())
        val defaultFileName = "${getString(R.string.app_name)}_${dateFormatted}.zip"

        launchCreateDocument(defaultFileName) { uri ->
            if (uri != null) {
                viewModel.prepareBackupForUri(cacheDir, getString(R.string.app_name), uri, passphrase)
            }
        }
    }

    private fun restoreViaLocal(passphrase: String?) {
        launchFileChooser { uri ->
            if (uri == null) {
                return@launchFileChooser
            }
            // ME-009: copy the selected ZIP on IO into a temp file and publish it atomically; the
            // restore starts only after the whole file was written.
            lifecycleScope.launch {
                try {
                    val targetFile =
                        File(cacheDir.absolutePath, "${System.currentTimeMillis()}.zip")
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.use { input ->
                            StreamFiles.copyToAtomically(input, targetFile, isActive = { isActive })
                        } ?: throw IllegalStateException("cannot open the selected backup")
                    }
                    viewModel.restoreConfiguration(cacheDir, targetFile, passphrase)
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Error during file restore", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }
}

@Composable
fun BackupScreen(
    isLoadingState: StateFlow<Boolean>,
    webDavConfigState: StateFlow<WebDavConfig?>,
    legacyConfirmVisible: Boolean,
    onBackupOptionSelected: (BackupLocation, String?) -> Unit,
    onShareSelected: (String) -> Unit,
    onRestoreOptionSelected: (BackupLocation, String?) -> Unit,
    retryPassphraseVisible: Boolean,
    retryPassphraseWrong: Boolean,
    onRetryPassphrase: (String) -> Unit,
    onRetryDismiss: () -> Unit,
    onLegacyConfirm: () -> Unit,
    onLegacyDismiss: () -> Unit,
    onCleanupProfiles: () -> Unit,
    onWebDavSave: (WebDavConfig) -> Unit,
    onBackClick: () -> Unit
) {
    val isLoading by isLoadingState.collectAsState()
    val currentWebDavConfig by webDavConfigState.collectAsState()
    var showBackupDialog by remember { mutableStateOf(false) }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var showCleanupDialog by remember { mutableStateOf(false) }
    var showWebDavDialog by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<Pair<BackupAction, BackupLocation>?>(null) }

    val webDavSummary = currentWebDavConfig?.baseUrl

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.title_configuration_backup_restore),
                onBackClick = onBackClick,
                isLoading = isLoading
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
        ) {
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_backup_24dp),
                title = stringResource(R.string.title_configuration_backup),
                onClick = { showBackupDialog = true }
            )
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_share_24dp),
                title = stringResource(R.string.title_configuration_share),
                onClick = { pendingAction = BackupAction.Share to BackupLocation.Local }
            )
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_restore_24dp),
                title = stringResource(R.string.title_configuration_restore),
                onClick = { showRestoreDialog = true }
            )
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_delete_24dp),
                title = stringResource(R.string.title_profile_storage_cleanup),
                subtitle = stringResource(R.string.summary_profile_storage_cleanup),
                onClick = { showCleanupDialog = true }
            )
            Spacer(modifier = Modifier.height(16.dp))
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_settings_24dp),
                title = stringResource(R.string.title_webdav_config_setting),
                subtitle = webDavSummary,
                onClick = { showWebDavDialog = true }
            )
            NavigationBarsSpacer()
        }
    }

    if (showBackupDialog) {
        SelectListDialog(
            title = stringResource(R.string.title_configuration_backup),
            options = BackupLocation.entries,
            optionText = { stringResource(it.labelRes) },
            onSelected = { location ->
                showBackupDialog = false
                pendingAction = BackupAction.Backup to location
            },
            onDismiss = { showBackupDialog = false }
        )
    }
    if (showRestoreDialog) {
        SelectListDialog(
            title = stringResource(R.string.title_configuration_restore),
            options = BackupLocation.entries,
            optionText = { stringResource(it.labelRes) },
            onSelected = { location ->
                showRestoreDialog = false
                pendingAction = BackupAction.Restore to location
            },
            onDismiss = { showRestoreDialog = false }
        )
    }
    pendingAction?.let { (action, location) ->
        BackupPassphraseDialog(
            action = action,
            onConfirm = { passphrase ->
                pendingAction = null
                when (action) {
                    BackupAction.Backup -> onBackupOptionSelected(location, passphrase)
                    BackupAction.Share -> onShareSelected(passphrase)
                    BackupAction.Restore -> onRestoreOptionSelected(location, passphrase)
                }
            },
            onDismiss = { pendingAction = null }
        )
    }
    if (retryPassphraseVisible) {
        BackupPassphraseDialog(
            action = BackupAction.Restore,
            initialError = if (retryPassphraseWrong) {
                stringResource(R.string.backup_passphrase_wrong)
            } else null,
            onConfirm = onRetryPassphrase,
            onDismiss = onRetryDismiss
        )
    }
    if (legacyConfirmVisible) {
        DeleteConfirmDialog(
            message = stringResource(R.string.backup_legacy_message),
            onConfirm = onLegacyConfirm,
            onDismiss = onLegacyDismiss
        )
    }
    if (showCleanupDialog) {
        DeleteConfirmDialog(
            message = stringResource(R.string.message_profile_storage_cleanup),
            onConfirm = onCleanupProfiles,
            onDismiss = { showCleanupDialog = false }
        )
    }
    if (showWebDavDialog) {
        WebDavInputDialog(
            initialConfig = currentWebDavConfig,
            onSave = {
                showWebDavDialog = false
                onWebDavSave(it)
            },
            onDismiss = { showWebDavDialog = false }
        )
    }
}

@Composable
private fun BackupPassphraseDialog(
    action: BackupAction,
    initialError: String? = null,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var passphrase by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf(initialError) }
    val requiredMessage = stringResource(R.string.backup_passphrase_required)
    val title = when (action) {
        BackupAction.Backup, BackupAction.Share -> stringResource(R.string.backup_passphrase_title)
        BackupAction.Restore -> requiredMessage
    }

    InputDialog(
        title = title,
        fields = listOf(
            InputField(
                label = stringResource(R.string.backup_passphrase_message),
                value = passphrase,
                visualTransformation = PasswordVisualTransformation()
            )
        ),
        onFieldChange = { _, value ->
            passphrase = value
            errorText = null
        },
        confirmText = stringResource(R.string.action_ok),
        dismissText = stringResource(R.string.action_cancel),
        errorText = errorText,
        onConfirm = {
            val clean = passphrase.trim()
            if (action != BackupAction.Restore && clean.isEmpty()) {
                errorText = requiredMessage
            } else {
                onConfirm(clean)
            }
        },
        onDismiss = onDismiss
    )
}

@Composable
private fun WebDavInputDialog(
    initialConfig: WebDavConfig?,
    onSave: (WebDavConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var url by remember { mutableStateOf(initialConfig?.baseUrl ?: "") }
    var username by remember { mutableStateOf(initialConfig?.username ?: "") }
    var password by remember { mutableStateOf(initialConfig?.password ?: "") }
    var remotePath by remember { mutableStateOf(initialConfig?.remoteBasePath ?: "/") }

    val fields = listOf(
        InputField(
            label = stringResource(R.string.title_webdav_url),
            value = url
        ),
        InputField(
            label = stringResource(R.string.title_webdav_user),
            value = username
        ),
        InputField(
            label = stringResource(R.string.title_webdav_pass),
            value = password,
            visualTransformation = VisualTransformation.None
        ),
        InputField(
            label = stringResource(R.string.title_webdav_remote_path),
            value = remotePath
        )
    )

    InputDialog(
        title = stringResource(R.string.title_webdav_config_setting),
        fields = fields,
        onFieldChange = { index, value ->
            when (index) {
                0 -> url = value
                1 -> username = value
                2 -> password = value
                3 -> remotePath = value
            }
        },
        confirmText = stringResource(R.string.menu_item_save_config),
        dismissText = stringResource(R.string.action_cancel),
        onConfirm = {
            onSave(
                WebDavConfig(
                    baseUrl = url.trim(),
                    username = username.trim().ifEmpty { null },
                    password = password,
                    remoteBasePath = remotePath.trim().ifEmpty { AppConfig.WEBDAV_BACKUP_DIR }
                )
            )
        },
        onDismiss = onDismiss
    )
}

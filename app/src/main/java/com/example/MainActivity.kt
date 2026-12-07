package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ActiveJobTargetTab
import com.example.data.TransferReceiptExporter
import com.example.model.ActiveTransferSession
import com.example.model.DiscoveredDevice
import com.example.model.SessionStatus
import com.example.service.TransferForegroundService
import com.example.ui.components.AmoledTransferSaverOverlay
import com.example.ui.components.DiagnosticLogDialog
import com.example.ui.components.ExternalDriveCopyDialog
import com.example.ui.components.FloatingMiniTransferBar
import com.example.ui.components.IncomingTransferDialog
import com.example.ui.components.LinkBenchmarkDialog
import com.example.ui.components.LocalFolderBrowserDialog
import com.example.ui.components.ManualConnectDialog
import com.example.ui.components.PhoneSwitchWizardDialog
import com.example.ui.components.QrCodePairDialog
import com.example.ui.components.QrScannerDialog
import com.example.ui.components.RemoteFileBrowserDialog
import com.example.ui.components.StorageXRayDialog
import com.example.ui.components.SwitchPhoneRole
import com.example.ui.components.SyncProfilesDialog
import com.example.ui.components.TextNoteDialog
import com.example.ui.components.TransferReceiptDialog
import com.example.ui.components.UsbTransferWizardDialog
import com.example.ui.components.WifiDirectDialog
import com.example.ui.screens.ReceiveScreen
import com.example.ui.screens.RootTurboScreen
import com.example.ui.screens.SendScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TransfersScreen
import com.example.ui.theme.LocalPulseTheme
import com.example.viewmodel.TransferViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest

private enum class PulseTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    RECEIVE("Receive", Icons.Rounded.Download, Icons.Outlined.Download, "nav_receive"),
    SEND("Send", Icons.AutoMirrored.Rounded.Send, Icons.AutoMirrored.Outlined.Send, "nav_send"),
    TRANSFERS("Transfers", Icons.Rounded.SwapVert, Icons.Outlined.SwapVert, "nav_transfers"),
    ROOT("Root", Icons.Rounded.AdminPanelSettings, Icons.Outlined.AdminPanelSettings, "nav_root"),
    SETTINGS("Settings", Icons.Rounded.Settings, Icons.Outlined.Settings, "nav_settings")
}

class MainActivity : ComponentActivity() {

    private val transferViewModel: TransferViewModel by viewModels()
    private val _requestedNotificationTab = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            dispatchIncomingShareIntent(intent)
        }
        setContent {
            val settings by transferViewModel.settings.collectAsStateWithLifecycle()
            LocalPulseTheme(
                themeMode = settings.themeMode,
                colorPalette = settings.colorPalette
            ) {
                LocalPulseApp(
                    viewModel = transferViewModel,
                    requestedNotificationTab = _requestedNotificationTab.asStateFlow(),
                    onConsumeRequestedTab = { _requestedNotificationTab.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchIncomingShareIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun dispatchIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        val targetTabExtra = intent.getStringExtra(TransferForegroundService.EXTRA_TARGET_TAB)
        if (!targetTabExtra.isNullOrBlank()) {
            _requestedNotificationTab.value = targetTabExtra
        }
        if (intent.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED) {
            transferViewModel.connectDirectUsbAoa()
            return
        }
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return

        val collectedUris = LinkedHashSet<Uri>()

        val singleStream: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (singleStream != null) {
            collectedUris.add(singleStream)
        }

        val multiStreams: List<Uri> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
        collectedUris.addAll(multiStreams)

        val clipData = intent.clipData
        var clipText: String? = null
        if (clipData != null) {
            for (i in 0 until clipData.itemCount) {
                val item = clipData.getItemAt(i)
                item.uri?.let { collectedUris.add(it) }
                if (clipText == null && !item.text.isNullOrBlank()) {
                    clipText = item.text.toString()
                }
            }
        }

        intent.data?.let { collectedUris.add(it) }

        if ((intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
            collectedUris.forEach { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
        }

        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: clipText

        if (collectedUris.isNotEmpty() || !text.isNullOrBlank()) {
            transferViewModel.handleSharedContent(collectedUris.toList(), text)
        }
    }
}

@Composable
private fun LocalPulseApp(
    viewModel: TransferViewModel,
    requestedNotificationTab: StateFlow<String?>,
    onConsumeRequestedTab: () -> Unit
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val localIps by viewModel.localIps.collectAsStateWithLifecycle()
    val isServerRunning by viewModel.isServerRunning.collectAsStateWithLifecycle()
    val boundPort by viewModel.serverBoundPort.collectAsStateWithLifecycle()
    val isHttpsActive by viewModel.isHttpsActive.collectAsStateWithLifecycle()
    val serverError by viewModel.serverError.collectAsStateWithLifecycle()
    val pendingRequest by viewModel.pendingIncomingRequest.collectAsStateWithLifecycle()
    val selectedItems by viewModel.selectedItems.collectAsStateWithLifecycle()
    val isResolvingSelection by viewModel.isResolvingSelection.collectAsStateWithLifecycle()
    val discoveredDevices by viewModel.discoveredDevices.collectAsStateWithLifecycle()
    val activeSendSession by viewModel.activeSendSession.collectAsStateWithLifecycle()
    val activeReceiveSession by viewModel.activeReceiveSession.collectAsStateWithLifecycle()
    val resumableSessions by viewModel.resumableSessions.collectAsStateWithLifecycle()
    val stagedPartials by viewModel.stagedPartials.collectAsStateWithLifecycle()
    val stagedBytesTotal by viewModel.stagedBytesTotal.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val rootStatus by viewModel.rootStatus.collectAsStateWithLifecycle()
    val isCheckingRoot by viewModel.isCheckingRoot.collectAsStateWithLifecycle()
    val usbCablePlugged by viewModel.usbCablePlugged.collectAsStateWithLifecycle()
    val cloneSizeBreakdown by viewModel.cloneSizeBreakdown.collectAsStateWithLifecycle()
    val isCalculatingCloneSize by viewModel.isCalculatingCloneSize.collectAsStateWithLifecycle()
    val deltaDryRunReport by viewModel.deltaDryRunReport.collectAsStateWithLifecycle()
    val isRunningDeltaDryRun by viewModel.isRunningDeltaDryRun.collectAsStateWithLifecycle()
    val deltaDryRunError by viewModel.deltaDryRunError.collectAsStateWithLifecycle()
    val appRestoreHealthItems by viewModel.appRestoreHealthItems.collectAsStateWithLifecycle()
    val isRunningAppHealthCheck by viewModel.isRunningAppHealthCheck.collectAsStateWithLifecycle()
    val localPulseRestoreStatus by viewModel.localPulseRestoreStatus.collectAsStateWithLifecycle()
    val isRestoringLocalPulse by viewModel.isRestoringLocalPulse.collectAsStateWithLifecycle()
    val isRepairingStoragePermissions by viewModel.isRepairingStoragePermissions.collectAsStateWithLifecycle()
    val cloneVerificationReport by viewModel.cloneVerificationReport.collectAsStateWithLifecycle()
    val isVerifyingClone by viewModel.isVerifyingClone.collectAsStateWithLifecycle()
    val storageCleanupResult by viewModel.storageCleanupScanResult.collectAsStateWithLifecycle()
    val isScanningCleanup by viewModel.isScanningStorageCleanup.collectAsStateWithLifecycle()
    val isCleaningStorage by viewModel.isCleaningStorage.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val isLoadingInstalledApps by viewModel.isLoadingInstalledApps.collectAsStateWithLifecycle()
    val sendableApkApps by viewModel.sendableApkApps.collectAsStateWithLifecycle()
    val isLoadingSendableApks by viewModel.isLoadingSendableApks.collectAsStateWithLifecycle()
    val ssaidInstalledApps by viewModel.ssaidInstalledApps.collectAsStateWithLifecycle()
    val ssaidBackups by viewModel.ssaidBackups.collectAsStateWithLifecycle()
    val isLoadingSsaidApps by viewModel.isLoadingSsaidApps.collectAsStateWithLifecycle()
    val isLoadingSsaidBackups by viewModel.isLoadingSsaidBackups.collectAsStateWithLifecycle()
    val appSsaidJobState by viewModel.appSsaidJobState.collectAsStateWithLifecycle()
    val directAppStreamState by viewModel.directAppStreamState.collectAsStateWithLifecycle()
    val usbBackupDrives by viewModel.usbBackupDrives.collectAsStateWithLifecycle()
    val selectedUsbBackupDrive by viewModel.selectedUsbBackupDrive.collectAsStateWithLifecycle()
    val isScanningUsbDrives by viewModel.isScanningUsbDrives.collectAsStateWithLifecycle()
    val usbBackupSnapshots by viewModel.usbBackupSnapshots.collectAsStateWithLifecycle()
    val isScanningUsbSnapshots by viewModel.isScanningUsbSnapshots.collectAsStateWithLifecycle()
    val usbBackupTransferState by viewModel.usbBackupTransferState.collectAsStateWithLifecycle()
    val remotePeerBackups by viewModel.remotePeerBackups.collectAsStateWithLifecycle()
    val isLoadingRemotePeerBackups by viewModel.isLoadingRemotePeerBackups.collectAsStateWithLifecycle()
    val remotePeerBackupsSourceIp by viewModel.remotePeerBackupsSourceIp.collectAsStateWithLifecycle()
    val rootTurboState by viewModel.rootTurboTransferState.collectAsStateWithLifecycle()
    val pendingRootCheckpoint by viewModel.pendingRootCloneCheckpoint.collectAsStateWithLifecycle()
    val rootAutoConnectState by viewModel.rootAutoConnectState.collectAsStateWithLifecycle()
    val wifiDirectState by viewModel.wifiDirectState.collectAsStateWithLifecycle()
    val benchmarkProgress by viewModel.benchmarkProgress.collectAsStateWithLifecycle()
    val benchmarkResult by viewModel.benchmarkResult.collectAsStateWithLifecycle()
    val syncProfiles by viewModel.syncProfiles.collectAsStateWithLifecycle()
    val syncDiffPreviews by viewModel.syncDiffPreviews.collectAsStateWithLifecycle()
    val externalVolumes by viewModel.externalVolumes.collectAsStateWithLifecycle()
    val externalCopyState by viewModel.externalCopyState.collectAsStateWithLifecycle()
    val storageXRayState by viewModel.storageXRayState.collectAsStateWithLifecycle()
    val usbAoaState by viewModel.usbAoaState.collectAsStateWithLifecycle()
    val deviceHealth by viewModel.deviceHealth.collectAsStateWithLifecycle()
    val thermalPausedBanner by viewModel.thermalPausedBanner.collectAsStateWithLifecycle()
    val activeJobBanner by viewModel.activeJobBanner.collectAsStateWithLifecycle()
    val sharedFromExternalCount by viewModel.sharedFromExternalCount.collectAsStateWithLifecycle()
    val diagnosticLogs by viewModel.diagnosticLogs.collectAsStateWithLifecycle()
    val personalDeviceCounts by viewModel.personalDeviceCounts.collectAsStateWithLifecycle()
    val personalBundleStatus by viewModel.personalBundleStatus.collectAsStateWithLifecycle()
    val systemStateSummary by viewModel.systemStateSummary.collectAsStateWithLifecycle()
    val privilegedBridgeState by viewModel.privilegedBridgeState.collectAsStateWithLifecycle()
    val localHotspotState by viewModel.localHotspotState.collectAsStateWithLifecycle()
    val switchWizardState by viewModel.switchWizardState.collectAsStateWithLifecycle()
    val requestedNotifTab by requestedNotificationTab.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(PulseTab.RECEIVE) }
    var showPhoneSwitchWizard by rememberSaveable { mutableStateOf(false) }
    var switchWizardInitialRole by rememberSaveable { mutableStateOf(SwitchPhoneRole.OLD_PHONE_SEND) }
    var showManualConnectDialog by rememberSaveable { mutableStateOf(false) }
    var showTextNoteDialog by rememberSaveable { mutableStateOf(false) }
    var showQrPairDialog by rememberSaveable { mutableStateOf(false) }
    var showQrScannerDialog by rememberSaveable { mutableStateOf(false) }
    var showUsbWizardDialog by rememberSaveable { mutableStateOf(false) }
    var showWifiDirectDialog by rememberSaveable { mutableStateOf(false) }
    var showSyncProfilesDialog by rememberSaveable { mutableStateOf(false) }
    var showExternalDriveCopyDialog by rememberSaveable { mutableStateOf(false) }
    var externalCopyInitialPath by rememberSaveable { mutableStateOf<String?>(null) }
    var showStorageXRayDialog by rememberSaveable { mutableStateOf(false) }
    var showFolderBrowserDialog by rememberSaveable { mutableStateOf(false) }
    var showDiagnosticLogDialog by rememberSaveable { mutableStateOf(false) }
    var showHistoryReceiptDialog by rememberSaveable { mutableStateOf(false) }
    var showAmoledSaver by rememberSaveable { mutableStateOf(false) }
    var receiptSessionTarget by remember { mutableStateOf<ActiveTransferSession?>(null) }
    var benchmarkTargetDevice by remember { mutableStateOf<DiscoveredDevice?>(null) }
    var remoteBrowseTargetDevice by remember { mutableStateOf<DiscoveredDevice?>(null) }

    val usbTetherIp = remember(rootStatus.usbTetherIp, localIps) {
        rootStatus.usbTetherIp ?: localIps.firstOrNull {
            it.startsWith("192.168.77.") || it.startsWith("192.168.42.") || it.startsWith("192.168.47.") ||
                it.startsWith("192.168.48.") || it.startsWith("192.168.50.")
        }
    }
    val discoveredUsbPeers = remember(discoveredDevices, usbTetherIp) {
        val prefix = usbTetherIp?.substringBeforeLast('.')
        discoveredDevices.filter { dev ->
            (prefix != null && dev.ip.startsWith("$prefix.")) ||
                dev.ip == "127.0.0.1" ||
                dev.ip.startsWith("192.168.77.") ||
                dev.ip.startsWith("192.168.42.") ||
                dev.ip.startsWith("192.168.47.") ||
                dev.ip.startsWith("192.168.48.") ||
                dev.ip.startsWith("192.168.50.")
        }
    }

    val downloadsDir = remember { viewModel.getDownloadsDirectory() }
    val storageRootDir = remember { viewModel.getStorageRootDirectory() }
    val requestAllFilesAccess: () -> Unit = remember(context) {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val appSpecificIntent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                val launched = runCatching {
                    context.startActivity(appSpecificIntent)
                }.isSuccess
                if (!launched) {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        )
                    }.onFailure {
                        viewModel.showMessage("Open Android Settings → Apps → LocalPulse to grant All Files Access")
                    }
                }
            }
        }
    }

    // Keep the device screen on while any transfer (standard, Root Turbo, Zero-Temp App Stream, or USB SSD) is active
    val isTransferInProgress = remember(
        activeSendSession?.status,
        activeReceiveSession?.status,
        rootTurboState.isRunning,
        directAppStreamState.isRunning,
        appSsaidJobState.isRunning,
        usbBackupTransferState.isRunning,
        activeJobBanner
    ) {
        val inProgressStates = setOf(
            SessionStatus.ACTIVE,
            SessionStatus.PREPARING,
            SessionStatus.WAITING_APPROVAL,
            SessionStatus.RETRYING
        )
        (activeSendSession?.status in inProgressStates) ||
            (activeReceiveSession?.status in inProgressStates) ||
            rootTurboState.isRunning ||
            directAppStreamState.isRunning ||
            appSsaidJobState.isRunning ||
            usbBackupTransferState.isRunning ||
            activeJobBanner != null
    }

    DisposableEffect(context, isTransferInProgress) {
        val activity = context as? Activity
        if (isTransferInProgress) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Transfer continues even if notification permission is declined */ }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessage.collectLatest { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Automatically jump to Send tab when files/text arrive from Android Share Sheet
    val shouldNavigateToSend by viewModel.navigateToSendTab.collectAsStateWithLifecycle()
    LaunchedEffect(shouldNavigateToSend) {
        if (shouldNavigateToSend) {
            currentTab = PulseTab.SEND
            viewModel.consumeNavigateToSendTab()
        }
    }

    // Deep-link directly to the active transfer tab when the user taps the live Foreground Service notification
    LaunchedEffect(requestedNotifTab) {
        val raw = requestedNotifTab ?: return@LaunchedEffect
        when (raw.uppercase()) {
            ActiveJobTargetTab.RECEIVE.name -> currentTab = PulseTab.RECEIVE
            ActiveJobTargetTab.SEND.name -> currentTab = PulseTab.SEND
            ActiveJobTargetTab.TRANSFERS.name -> {
                currentTab = PulseTab.TRANSFERS
                if (activeJobBanner?.targetTab == ActiveJobTargetTab.TRANSFERS) {
                    showExternalDriveCopyDialog = true
                }
            }
            ActiveJobTargetTab.ROOT.name -> currentTab = PulseTab.ROOT
        }
        onConsumeRequestedTab()
    }

    BackHandler(enabled = currentTab != PulseTab.RECEIVE) {
        currentTab = PulseTab.RECEIVE
    }

    // Android Photo Picker (zero storage permissions required)
    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        viewModel.addPickedUris(uris)
    }

    // SAF Multi-Document Picker
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.addPickedUris(uris)
    }

    // SAF Folder Tree Picker (Folder Resume with relative paths)
    val sendFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        viewModel.addPickedFolderTree(uri)
    }

    // SAF Save Destination Tree Picker pre-seeded to Downloads so users can easily pick/create a subfolder
    val saveFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.updateSaveTreeUri(uri)
        }
    }

    val downloadsInitialUri = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Download"
            )
        } else {
            null
        }
    }

    val resumableBadgeCount = resumableSessions.size + stagedPartials.size

    val visibleMiniBanner = remember(activeJobBanner, currentTab, showExternalDriveCopyDialog) {
        val banner = activeJobBanner ?: return@remember null
        val onTargetScreen = when (banner.targetTab) {
            ActiveJobTargetTab.RECEIVE -> currentTab == PulseTab.RECEIVE
            ActiveJobTargetTab.SEND -> currentTab == PulseTab.SEND
            ActiveJobTargetTab.TRANSFERS -> currentTab == PulseTab.TRANSFERS && showExternalDriveCopyDialog
            ActiveJobTargetTab.ROOT -> currentTab == PulseTab.ROOT
        }
        if (onTargetScreen) null else banner
    }

    val openMiniBannerTarget: () -> Unit = {
        when (activeJobBanner?.targetTab) {
            ActiveJobTargetTab.RECEIVE -> currentTab = PulseTab.RECEIVE
            ActiveJobTargetTab.SEND -> currentTab = PulseTab.SEND
            ActiveJobTargetTab.TRANSFERS -> {
                currentTab = PulseTab.TRANSFERS
                showExternalDriveCopyDialog = true
            }
            ActiveJobTargetTab.ROOT -> currentTab = PulseTab.ROOT
            null -> Unit
        }
    }

    val onMiniBarAction: () -> Unit = {
        if (activeJobBanner?.canPause == true) {
            viewModel.pauseActiveForegroundJob()
        } else {
            viewModel.cancelActiveForegroundJob()
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavRail) {
                    Column {
                        FloatingMiniTransferBar(
                            banner = visibleMiniBanner,
                            health = deviceHealth,
                            onTapOpen = openMiniBannerTarget,
                            onPauseOrCancel = onMiniBarAction,
                            onEnterAmoledSaver = { showAmoledSaver = true }
                        )
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            PulseTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        TabIconWithBadge(
                                            tab = tab,
                                            selected = selected,
                                            badgeCount = if (tab == PulseTab.TRANSFERS) resumableBadgeCount else 0
                                        )
                                    },
                                    label = { Text(tab.label, maxLines = 1) },
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        PulseTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        badgeCount = if (tab == PulseTab.TRANSFERS) resumableBadgeCount else 0
                                    )
                                },
                                label = { Text(tab.label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (currentTab) {
                        PulseTab.RECEIVE -> ReceiveScreen(
                            settings = settings,
                            localIps = localIps,
                            isServerRunning = isServerRunning,
                            boundPort = boundPort,
                            isHttpsActive = isHttpsActive,
                            serverError = serverError,
                            activeReceiveSession = activeReceiveSession,
                            stagedPartialsCount = stagedPartials.size,
                            stagedBytesTotal = stagedBytesTotal,
                            usbCablePlugged = usbCablePlugged,
                            usbTetherEnabled = rootStatus.usbTetherEnabled || !usbTetherIp.isNullOrBlank(),
                            usbTetherIp = usbTetherIp,
                            isUsbActionBusy = isCheckingRoot,
                            isWifiDirectConnected = wifiDirectState.isConnected,
                            onOpenWifiDirect = { showWifiDirectDialog = true },
                            onOpenUsbWizard = { showUsbWizardDialog = true },
                            onToggleServer = viewModel::toggleServer,
                            onToggleQuickSave = viewModel::updateQuickSave,
                            onToggleHttps = viewModel::updateHttpsEnabled,
                            onUpdatePin = viewModel::updatePin,
                            onRandomizeAlias = viewModel::randomizeAlias,
                            onRefreshNetwork = viewModel::refreshNetworkInterfaces,
                            onShowQrPair = { showQrPairDialog = true },
                            onCopiedMessage = viewModel::showMessage,
                            onCancelReceive = viewModel::cancelActiveReceive,
                            onCancelReceiveFile = viewModel::cancelSingleReceiveFile,
                            onDismissReceive = viewModel::dismissReceiveSessionCard,
                            onExportReceipt = { session -> receiptSessionTarget = session },
                            onOpenTransfersTab = { currentTab = PulseTab.TRANSFERS },
                            deviceHealth = deviceHealth,
                            thermalPausedBanner = thermalPausedBanner,
                            onToggleThermalGuard = viewModel::updateThermalGuardEnabled,
                            onDismissThermalBanner = viewModel::dismissThermalBanner,
                            discoveredPeersCount = discoveredDevices.size,
                            onRunQuickBenchmark = {
                                val firstPeer = discoveredDevices.firstOrNull()
                                if (firstPeer != null) {
                                    benchmarkTargetDevice = firstPeer
                                    viewModel.runLinkBenchmark(firstPeer)
                                } else {
                                    viewModel.showMessage("No peer online yet — open LocalPulse on your 2nd phone or connect USB/Wi-Fi")
                                }
                            },
                            onOpenPhoneSwitchWizard = {
                                switchWizardInitialRole = SwitchPhoneRole.NEW_PHONE_RECEIVE
                                showPhoneSwitchWizard = true
                            }
                        )

                        PulseTab.SEND -> SendScreen(
                            selectedItems = selectedItems,
                            isResolvingSelection = isResolvingSelection,
                            discoveredDevices = discoveredDevices,
                            activeSendSession = activeSendSession,
                            sendableApkApps = sendableApkApps,
                            isLoadingSendableApks = isLoadingSendableApks,
                            onLoadSendableApks = viewModel::loadSendableInstalledApks,
                            onAddSelectedApks = viewModel::addSelectedApkApps,
                            usbCablePlugged = usbCablePlugged,
                            usbTetherEnabled = rootStatus.usbTetherEnabled || !usbTetherIp.isNullOrBlank(),
                            usbTetherIp = usbTetherIp,
                            isUsbActionBusy = isCheckingRoot,
                            conflictPolicy = settings.conflictPolicy,
                            onUpdateConflictPolicy = viewModel::updateConflictPolicy,
                            isWifiDirectConnected = wifiDirectState.isConnected,
                            onOpenWifiDirect = { showWifiDirectDialog = true },
                            onOpenSyncProfiles = { showSyncProfilesDialog = true },
                            onBrowseDevice = { device -> remoteBrowseTargetDevice = device },
                            onBenchmarkDevice = { device -> benchmarkTargetDevice = device },
                            onOpenUsbWizard = { showUsbWizardDialog = true },
                            onOpenQrScanner = { showQrScannerDialog = true },
                            onPickMedia = {
                                mediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            },
                            onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                            onPickFolder = { showFolderBrowserDialog = true },
                            onOpenTextNoteDialog = { showTextNoteDialog = true },
                            onRemoveSelectedItem = viewModel::removeSelectedItem,
                            onClearSelection = viewModel::clearSelection,
                            onScanDevices = viewModel::scanForDevices,
                            onOpenManualConnect = { showManualConnectDialog = true },
                            onSendToDevice = viewModel::sendSelectedToDevice,
                            onPauseSend = viewModel::pauseActiveSend,
                            onResumeSend = viewModel::resumeActiveSend,
                            onCancelSend = viewModel::cancelActiveSend,
                            onCancelSendFile = viewModel::cancelSingleSendFile,
                            onDismissSend = viewModel::dismissSendSessionCard,
                            onExportReceipt = { session -> receiptSessionTarget = session },
                            trustedFingerprints = settings.trustedFingerprints,
                            sharedFromExternalCount = sharedFromExternalCount,
                            onDismissSharedBanner = viewModel::dismissSharedQueueBanner,
                            onToggleTrustedPeer = viewModel::toggleTrustedPeer,
                            onOpenPhoneSwitchWizard = {
                                switchWizardInitialRole = SwitchPhoneRole.OLD_PHONE_SEND
                                showPhoneSwitchWizard = true
                            }
                        )

                        PulseTab.TRANSFERS -> TransfersScreen(
                            resumableSessions = resumableSessions,
                            stagedPartials = stagedPartials,
                            history = history,
                            syncProfilesCount = syncProfiles.size,
                            externalVolumesCount = externalVolumes.size,
                            duplicateReclaimableBytes = storageXRayState.totalReclaimableDuplicateBytes,
                            diagnosticLogCount = diagnosticLogs.size,
                            onOpenSyncProfiles = { showSyncProfilesDialog = true },
                            onOpenExternalDriveCopy = {
                                externalCopyInitialPath = null
                                showExternalDriveCopyDialog = true
                            },
                            onOpenStorageXRay = { showStorageXRayDialog = true },
                            onOpenDiagnosticLogs = { showDiagnosticLogDialog = true },
                            onExportHistoryReceipt = { showHistoryReceiptDialog = true },
                            onResumeSession = { record ->
                                viewModel.resumePersistedSession(record)
                                currentTab = PulseTab.SEND
                            },
                            onDiscardSession = viewModel::discardResumableSession,
                            onDiscardPartial = viewModel::discardStagedPartial,
                            onOpenCompletedFile = viewModel::openSavedFile,
                            onRetryFailedRecord = viewModel::retryFailedHistoryRecord,
                            onRetryAllFailed = viewModel::retryAllFailedHistoryRecords,
                            onClearHistory = viewModel::clearHistory
                        )

                        PulseTab.ROOT -> RootTurboScreen(
                            embeddedInTab = true,
                            rootStatus = rootStatus,
                            isCheckingRoot = isCheckingRoot,
                            transferState = rootTurboState,
                            discoveredDevices = discoveredDevices,
                            installedApps = installedApps,
                            isLoadingApps = isLoadingInstalledApps,
                            pendingCheckpoint = pendingRootCheckpoint,
                            cloneSizeBreakdown = cloneSizeBreakdown,
                            isCalculatingCloneSize = isCalculatingCloneSize,
                            deltaDryRunReport = deltaDryRunReport,
                            isRunningDeltaDryRun = isRunningDeltaDryRun,
                            deltaDryRunError = deltaDryRunError,
                            appRestoreHealthItems = appRestoreHealthItems,
                            isRunningAppHealthCheck = isRunningAppHealthCheck,
                            localPulseRestoreStatus = localPulseRestoreStatus,
                            isRestoringLocalPulse = isRestoringLocalPulse,
                            cloneVerificationReport = cloneVerificationReport,
                            isVerifyingClone = isVerifyingClone,
                            storageCleanupResult = storageCleanupResult,
                            isScanningCleanup = isScanningCleanup,
                            isCleaningStorage = isCleaningStorage,
                            onScanStorageCleanup = viewModel::scanStorageCleanupBeforeClone,
                            onDeleteCleanupItems = viewModel::deleteSelectedCleanupItems,
                            onEstimateCloneSize = viewModel::estimatePreCloneSizeAndSpace,
                            onRunDeltaDryRun = viewModel::runDeltaDryRunPreview,
                            onClearDeltaDryRun = viewModel::clearDeltaDryRunReport,
                            onRunAppHealthCheck = viewModel::runPostRestoreAppHealthCheck,
                            onOpenHardwareProfiler = {
                                val firstPeer = discoveredDevices.firstOrNull { dev ->
                                    rootAutoConnectState.primaryIp.isNotBlank() && dev.ip == rootAutoConnectState.primaryIp
                                } ?: discoveredDevices.firstOrNull()
                                if (firstPeer != null) {
                                    benchmarkTargetDevice = firstPeer
                                    viewModel.runLinkBenchmark(firstPeer)
                                } else {
                                    viewModel.showMessage("No peer online yet — open LocalPulse on both phones first")
                                }
                            },
                            onRestoreFromLocalPulse = viewModel::restoreFromLocalPulseFolder,
                            onRefreshLocalPulseRestoreStatus = viewModel::refreshLocalPulseRestoreStatus,
                            isRepairingStoragePermissions = isRepairingStoragePermissions,
                            onRepairStoragePermissions = viewModel::repairRestoredStoragePermissions,
                            onVerifyCloneIntegrity = viewModel::verifyCloneIntegrityReport,
                            downloadsDir = downloadsDir,
                            storageRootDir = storageRootDir,
                            hasAllFilesAccess = viewModel.hasAllFilesAccess(),
                            onRefreshAccessCheck = { viewModel.hasAllFilesAccess() },
                            onRequestAllFilesAccess = requestAllFilesAccess,
                            onListRootDirectory = viewModel::listRootDirectory,
                            onListRemoteRootDirectory = viewModel::listRemoteRootDirectory,
                            onStartSelectivePullFromPeer = viewModel::startSelectivePullFromPeer,
                            onResumeCheckpoint = viewModel::resumeRootCloneCheckpoint,
                            onDiscardCheckpoint = viewModel::discardRootCloneCheckpoint,
                            onRefreshDiagnostics = viewModel::refreshRootDiagnostics,
                            autoConnectState = rootAutoConnectState,
                            onAutoConnect = { viewModel.autoConnectRootEnvironment(userTriggered = true) },
                            onSelectAutoPeer = viewModel::selectAutoConnectPeer,
                            onApplyKernelTurbo = viewModel::applyKernelTurbo,
                            onToggleUsbTethering = viewModel::toggleUsbTethering,
                            onToggleDirectUsbNcm = viewModel::toggleDirectUsbNcm,
                            onToggleReceiver = viewModel::toggleRootReceiver,
                            onLoadInstalledApps = viewModel::loadInstalledApps,
                            onStartCloneSend = viewModel::startRootCloneSend,
                            onPauseTransfer = viewModel::pauseRootTurboTransfer,
                            onResumeTransfer = viewModel::resumeRootTurboTransfer,
                            onCancelTransfer = viewModel::cancelRootTurboTransfer,
                            onOpenPhoneSwitchWizard = {
                                switchWizardInitialRole = SwitchPhoneRole.OLD_PHONE_SEND
                                showPhoneSwitchWizard = true
                            },
                            ssaidInstalledApps = ssaidInstalledApps,
                            ssaidBackups = ssaidBackups,
                            isLoadingSsaidApps = isLoadingSsaidApps,
                            isLoadingSsaidBackups = isLoadingSsaidBackups,
                            appSsaidJobState = appSsaidJobState,
                            directAppStreamState = directAppStreamState,
                            remotePeerBackups = remotePeerBackups,
                            isLoadingRemotePeerBackups = isLoadingRemotePeerBackups,
                            remotePeerBackupsSourceIp = remotePeerBackupsSourceIp,
                            onRefreshSsaidApps = viewModel::loadSsaidInstalledApps,
                            onRefreshSsaidBackups = viewModel::loadSsaidBackups,
                            onStartAppSsaidBackup = viewModel::startAppSsaidBackup,
                            onStartAppSsaidBackupAndSend = viewModel::startAppSsaidBackupAndSend,
                            onStartZeroTempDirectAppStream = viewModel::startZeroTempDirectAppStream,
                            onFetchRemotePeerBackups = viewModel::fetchRemoteAppBackupsFromPeer,
                            onPullAndRestoreRemoteBackups = viewModel::pullAndRestoreRemoteAppBackups,
                            onPushSavedBackupsAndRestoreOnPeer = viewModel::pushSavedBackupsAndRestoreOnPeer,
                            onCancelDirectAppStream = viewModel::cancelDirectAppStream,
                            onToggleDirectAppStreamReceiver = viewModel::toggleDirectAppStreamReceiver,
                            onSendSsaidBackupsToDevice = viewModel::sendSelectedSsaidBackupsToDevice,
                            onStartAppSsaidRestore = { list, opts -> viewModel.startAppSsaidRestore(list, opts) },
                            onCancelAppSsaidJob = viewModel::cancelAppSsaidJob,
                            onDeleteAppSsaidBackup = viewModel::deleteAppSsaidBackup,
                            onQueueSsaidBackupsToSend = {
                                viewModel.queueSsaidBackupsToSend()
                                currentTab = PulseTab.SEND
                            },
                            onRebootDeviceForSsaid = viewModel::rebootDeviceForSsaid,
                            usbBackupDrives = usbBackupDrives,
                            selectedUsbBackupDrive = selectedUsbBackupDrive,
                            isScanningUsbDrives = isScanningUsbDrives,
                            usbBackupSnapshots = usbBackupSnapshots,
                            isScanningUsbSnapshots = isScanningUsbSnapshots,
                            usbBackupTransferState = usbBackupTransferState,
                            onRefreshUsbDrives = viewModel::refreshUsbBackupDrives,
                            onSelectUsbDrive = viewModel::selectUsbBackupDrive,
                            onEjectUsbDrive = viewModel::ejectUsbBackupDrive,
                            onRefreshUsbSnapshots = viewModel::scanSnapshotsOnSelectedUsbDrive,
                            onStartExternalUsbBackup = viewModel::startExternalUsbBackup,
                            onStartExternalUsbRestore = viewModel::startExternalUsbSelectiveRestore,
                            onCancelExternalUsbTransfer = viewModel::cancelExternalUsbTransfer,
                            onBackupAppsToUsbDrive = viewModel::startAppSsaidBackupToUsbDrive,
                            rootTurboBuffersEnabled = settings.rootTurboEnabled,
                            useRootInNormalMode = settings.useRootInNormalMode,
                            onUpdateRootTurboEnabled = viewModel::updateRootTurboEnabled,
                            onUpdateUseRootInNormalMode = viewModel::updateUseRootInNormalMode,
                            snackbarHostState = snackbarHostState
                        )

                        PulseTab.SETTINGS -> SettingsScreen(
                            settings = settings,
                            stagedPartialsCount = stagedPartials.size,
                            stagedBytesTotal = stagedBytesTotal,
                            onUpdateAlias = viewModel::updateAlias,
                            onUpdatePort = viewModel::updatePort,
                            onUpdatePin = viewModel::updatePin,
                            onUpdateQuickSave = viewModel::updateQuickSave,
                            onSelectSaveLocationMode = viewModel::updateSaveLocationMode,
                            onPickSaveFolder = { saveFolderPickerLauncher.launch(downloadsInitialUri) },
                            onUpdateVerifySha256 = viewModel::updateVerifySha256,
                            onUpdateAutoRetry = viewModel::updateAutoRetry,
                            onUpdateHttpsEnabled = viewModel::updateHttpsEnabled,
                            onUpdateMaxParallelStreams = viewModel::updateMaxParallelStreams,
                            onUpdateConflictPolicy = viewModel::updateConflictPolicy,
                            onUpdateChunkedLargeFiles = viewModel::updateChunkedLargeFiles,
                            onUpdateSmallFileBatch = viewModel::updateSmallFileBatch,
                            onUpdateDualPathMultipath = viewModel::updateDualPathMultipath,
                            onUpdateAllowRemoteBrowse = viewModel::updateAllowRemoteBrowse,
                            onUpdateThermalGuardEnabled = viewModel::updateThermalGuardEnabled,
                            onUpdateThermalPauseTempC = viewModel::updateThermalPauseTempC,
                            onUpdateExcludeRulesEnabled = viewModel::updateExcludeRulesEnabled,
                            onUpdateExcludePatterns = viewModel::updateExcludePatterns,
                            onClearTrustedPeers = viewModel::clearTrustedPeers,
                            onUpdateThemeMode = viewModel::updateThemeMode,
                            onUpdateColorPalette = viewModel::updateColorPalette,
                            onClearAllPartials = viewModel::clearAllStagedPartials
                        )
                    }

                    if (useNavRail) {
                        FloatingMiniTransferBar(
                            banner = visibleMiniBanner,
                            health = deviceHealth,
                            onTapOpen = openMiniBannerTarget,
                            onPauseOrCancel = onMiniBarAction,
                            onEnterAmoledSaver = { showAmoledSaver = true },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .widthIn(max = 520.dp)
                                .padding(bottom = 12.dp)
                        )
                    }

                    // Quick AMOLED Black Screen Saver FAB whenever any transfer/backup is running
                    if (activeJobBanner != null && !showAmoledSaver) {
                        SmallFloatingActionButton(
                            onClick = { showAmoledSaver = true },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = if (visibleMiniBanner != null) 88.dp else 16.dp)
                                .testTag("enter_amoled_saver_fab")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DarkMode,
                                contentDescription = "AMOLED Black Screen Transfer Mode"
                            )
                        }
                    }
                }
            }
        }

        if (showAmoledSaver) {
            AmoledTransferSaverOverlay(
                banner = activeJobBanner,
                health = deviceHealth,
                onPauseOrCancel = onMiniBarAction,
                onResume = { viewModel.resumeActiveForegroundJob() },
                onExitSaver = { showAmoledSaver = false }
            )
        }
    }

    val pending = pendingRequest
    if (pending != null) {
        IncomingTransferDialog(
            request = pending,
            onAccept = { viewModel.acceptIncomingRequest(pending.sessionId) },
            onDecline = { viewModel.declineIncomingRequest(pending.sessionId) }
        )
    }

    if (showManualConnectDialog) {
        ManualConnectDialog(
            defaultPort = settings.port,
            onDismiss = { showManualConnectDialog = false },
            onConnect = { ipOrUri, port, cb -> viewModel.connectManualPeer(ipOrUri, port, cb) }
        )
    }

    if (showTextNoteDialog) {
        TextNoteDialog(
            onDismiss = { showTextNoteDialog = false },
            onAdd = { text -> viewModel.addTextNote(text) }
        )
    }

    if (showQrPairDialog) {
        QrCodePairDialog(
            alias = settings.alias,
            ip = localIps.firstOrNull() ?: "127.0.0.1",
            port = boundPort,
            httpsEnabled = isHttpsActive,
            pin = settings.pin,
            hotspotState = localHotspotState,
            hotspotQrUri = if (localHotspotState.isActive) viewModel.getHotspotQrUri() else "",
            onStartHotspot = viewModel::startLocalHotspot,
            onStopHotspot = viewModel::stopLocalHotspot,
            onCopied = { msg -> viewModel.showMessage(msg) },
            onDismiss = { showQrPairDialog = false }
        )
    }

    if (showPhoneSwitchWizard) {
        PhoneSwitchWizardDialog(
            initialRole = switchWizardInitialRole,
            discoveredDevices = discoveredDevices,
            localIps = localIps,
            personalCounts = personalDeviceCounts,
            personalBundle = personalBundleStatus,
            systemSummary = systemStateSummary,
            bridgeState = privilegedBridgeState,
            hotspotState = localHotspotState,
            hotspotQrUri = if (localHotspotState.isActive) viewModel.getHotspotQrUri() else "",
            wizardState = switchWizardState,
            activeSendSession = activeSendSession,
            activeReceiveSession = activeReceiveSession,
            rootTurboState = rootTurboState,
            sendableApksCount = sendableApkApps.size,
            sendableApkApps = sendableApkApps,
            onLoadSendableApks = { viewModel.loadSendableInstalledApks(false) },
            onRefreshReadiness = viewModel::refreshSwitchReadiness,
            onRequestShizukuPermission = viewModel::requestShizukuPermission,
            onStartHotspot = viewModel::startLocalHotspot,
            onStopHotspot = viewModel::stopLocalHotspot,
            onOpenQrScanner = { showQrScannerDialog = true },
            onOpenUsbWizard = { showUsbWizardDialog = true },
            onScanDevices = viewModel::scanForDevices,
            onCreateBatteryOptIntent = viewModel::createBatteryOptimizationIntent,
            onCreateDefaultSmsIntent = viewModel::createDefaultSmsRoleIntent,
            onStartSwitchSend = viewModel::exportAndStartPhoneSwitchSend,
            onRestoreReceived = viewModel::restoreReceivedPersonalAndSystem,
            onPauseActive = viewModel::pauseActiveForegroundJob,
            onResumeActive = viewModel::resumeActiveForegroundJob,
            onCancelActive = viewModel::cancelActiveForegroundJob,
            onEnterAmoledSaver = { showAmoledSaver = true },
            onOpenRootHealthCheck = {
                currentTab = PulseTab.ROOT
                viewModel.runPostRestoreAppHealthCheck(emptyList(), false)
            },
            onGrantPermissionsViaRoot = viewModel::grantPersonalPermissionsViaRoot,
            onDismiss = { showPhoneSwitchWizard = false }
        )
    }

    if (showQrScannerDialog) {
        QrScannerDialog(
            onQrCodeScanned = { scanned ->
                showQrScannerDialog = false
                viewModel.connectManualPeer(scanned, settings.port) { _, msg ->
                    viewModel.showMessage(msg)
                }
            },
            onFallbackManualConnect = {
                showQrScannerDialog = false
                showManualConnectDialog = true
            },
            onDismiss = { showQrScannerDialog = false }
        )
    }

    if (showUsbWizardDialog) {
        UsbTransferWizardDialog(
            usbCablePlugged = usbCablePlugged,
            usbTetherIp = usbTetherIp,
            discoveredUsbPeers = discoveredUsbPeers,
            isRootGranted = rootStatus.isRootGranted,
            isBusy = isCheckingRoot,
            usbAoaState = usbAoaState,
            onConnectDirectUsbAoa = viewModel::connectDirectUsbAoa,
            onDisconnectDirectUsbAoa = viewModel::disconnectDirectUsbAoa,
            onEnableDirectUsbNcmViaRoot = { viewModel.toggleDirectUsbNcm(true, true) },
            onOpenWifiDirect = {
                showUsbWizardDialog = false
                showWifiDirectDialog = true
            },
            onRefreshAndScanUsb = {
                viewModel.refreshDirectUsbAoaProbe()
                viewModel.refreshNetworkInterfaces()
                viewModel.scanForDevices()
            },
            onEnableUsbViaRoot = { viewModel.toggleUsbTethering(true) },
            onDismiss = { showUsbWizardDialog = false }
        )
    }

    if (showFolderBrowserDialog) {
        LocalFolderBrowserDialog(
            downloadsDir = downloadsDir,
            storageRootDir = storageRootDir,
            initialHasAllFilesAccess = viewModel.hasAllFilesAccess(),
            onRefreshAccessCheck = { viewModel.hasAllFilesAccess() },
            onRequestAllFilesAccess = requestAllFilesAccess,
            onSelectLocalEntries = { entries ->
                showFolderBrowserDialog = false
                viewModel.addLocalEntries(entries)
            },
            onUseSystemSafPicker = {
                showFolderBrowserDialog = false
                sendFolderPickerLauncher.launch(downloadsInitialUri)
            },
            onDismiss = { showFolderBrowserDialog = false },
            isRootAvailable = rootStatus.isRootGranted || settings.useRootInNormalMode,
            initialRootMode = settings.useRootInNormalMode,
            onListRootDirectory = viewModel::listRootDirectory
        )
    }

    if (showWifiDirectDialog) {
        WifiDirectDialog(
            state = wifiDirectState,
            onDiscoverPeers = viewModel::discoverWifiDirectPeers,
            onCreateGroup = viewModel::createWifiDirectGroup,
            onConnectPeer = viewModel::connectWifiDirectPeer,
            onDisconnect = viewModel::disconnectWifiDirect,
            onDismiss = { showWifiDirectDialog = false }
        )
    }

    benchmarkTargetDevice?.let { target ->
        LinkBenchmarkDialog(
            target = target,
            progress = benchmarkProgress,
            result = benchmarkResult,
            onRunBenchmark = { viewModel.runLinkBenchmark(target) },
            onApplyRecommended = { res ->
                viewModel.applyBenchmarkRecommendation(res)
                benchmarkTargetDevice = null
            },
            onDismiss = { benchmarkTargetDevice = null }
        )
    }

    remoteBrowseTargetDevice?.let { target ->
        RemoteFileBrowserDialog(
            target = target,
            onListDirectory = viewModel::listRemoteDirectory,
            onPullEntries = { dev, entries, pin ->
                remoteBrowseTargetDevice = null
                currentTab = PulseTab.RECEIVE
                viewModel.pullRemoteEntries(dev, entries, pin)
            },
            onStreamEntry = viewModel::streamRemoteEntry,
            onDismiss = { remoteBrowseTargetDevice = null }
        )
    }

    if (showSyncProfilesDialog) {
        SyncProfilesDialog(
            profiles = syncProfiles,
            diffPreviews = syncDiffPreviews,
            discoveredDevices = discoveredDevices,
            defaultPort = settings.port,
            onRefreshPreviews = viewModel::refreshSyncDiffPreviews,
            onRunProfileSync = { profile ->
                showSyncProfilesDialog = false
                currentTab = PulseTab.SEND
                viewModel.runSyncProfile(profile)
            },
            onSaveProfile = viewModel::saveSyncProfile,
            onToggleAutoSync = viewModel::toggleSyncProfileAutoSync,
            onDeleteProfile = viewModel::deleteSyncProfile,
            onTakeTreePermission = viewModel::takePersistableTreePermissionAndLabel,
            onDismiss = { showSyncProfilesDialog = false }
        )
    }

    if (showExternalDriveCopyDialog) {
        ExternalDriveCopyDialog(
            volumes = externalVolumes,
            copyState = externalCopyState,
            initialSourcePath = externalCopyInitialPath,
            onRefreshVolumes = viewModel::refreshExternalVolumes,
            onStartCopy = viewModel::startExternalDriveCopy,
            onPauseCopy = viewModel::pauseExternalDriveCopy,
            onCancelCopy = viewModel::cancelExternalDriveCopy,
            onResetCopy = viewModel::resetExternalDriveCopy,
            onTakeTreePermission = viewModel::takePersistableTreePermissionAndLabel,
            onDismiss = { showExternalDriveCopyDialog = false }
        )
    }

    if (showStorageXRayDialog) {
        StorageXRayDialog(
            state = storageXRayState,
            hasAllFilesAccess = viewModel.hasAllFilesAccess(),
            onRequestAllFilesAccess = requestAllFilesAccess,
            onRunScan = viewModel::runStorageXRayScan,
            onDeleteDuplicates = viewModel::deleteStorageXRayDuplicates,
            onQueuePathToSend = { path ->
                showStorageXRayDialog = false
                viewModel.queuePathToSend(path)
                currentTab = PulseTab.SEND
            },
            onQueuePathToUsbCopy = { path ->
                showStorageXRayDialog = false
                externalCopyInitialPath = path
                showExternalDriveCopyDialog = true
            },
            onDismiss = { showStorageXRayDialog = false }
        )
    }

    if (showDiagnosticLogDialog) {
        DiagnosticLogDialog(
            entries = diagnosticLogs,
            onExportToDownloads = viewModel::exportDiagnosticLogToDownloads,
            onShareLog = {
                val logText = viewModel.buildDiagnosticLogShareText()
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "LocalPulse Diagnostic Transfer Log")
                    putExtra(Intent.EXTRA_TEXT, logText)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(shareIntent, "Share Diagnostic Log"))
                }.onFailure {
                    viewModel.showMessage("No app available to share diagnostic log")
                }
            },
            onClearLogs = viewModel::clearDiagnosticLogs,
            onDismiss = { showDiagnosticLogDialog = false }
        )
    }

    receiptSessionTarget?.let { session ->
        TransferReceiptDialog(
            title = "Transfer Receipt",
            subtitle = "${session.peerAlias} • ${session.files.size} file(s)",
            baseFileName = "LocalPulse_Receipt_${session.sessionId.take(8)}",
            generateContent = { fmt -> TransferReceiptExporter.buildSessionReceipt(session, fmt) },
            onFeedback = viewModel::showMessage,
            onDismiss = { receiptSessionTarget = null }
        )
    }

    if (showHistoryReceiptDialog) {
        TransferReceiptDialog(
            title = "History Manifest Export",
            subtitle = "${history.size} recorded transfer(s)",
            baseFileName = "LocalPulse_History_Manifest",
            generateContent = { fmt -> TransferReceiptExporter.buildHistoryReceipt(history, fmt) },
            onFeedback = viewModel::showMessage,
            onDismiss = { showHistoryReceiptDialog = false }
        )
    }
}

@Composable
private fun TabIconWithBadge(
    tab: PulseTab,
    selected: Boolean,
    badgeCount: Int
) {
    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
    if (badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge { Text(if (badgeCount > 99) "99+" else badgeCount.toString()) }
            }
        ) {
            Icon(imageVector = icon, contentDescription = tab.label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = tab.label)
    }
}

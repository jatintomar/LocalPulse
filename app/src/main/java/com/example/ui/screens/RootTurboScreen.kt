package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.rounded.Fingerprint
import com.example.model.DiscoveredDevice
import com.example.network.NetworkUtils
import com.example.root.AppSsaidBackupOptions
import com.example.root.AppSsaidBackupRecord
import com.example.root.AppSsaidJobState
import com.example.root.AppSsaidRestoreOptions
import com.example.root.CleanableStorageItem
import com.example.root.CleanupCategory
import com.example.root.CloneSizeBreakdown
import com.example.root.CloneVerificationReport
import com.example.root.InstalledAppItem
import com.example.root.InstalledAppSsaidInfo
import com.example.root.LocalPulseFolderStatus
import com.example.root.RootCloneCheckpoint
import com.example.root.RootCloneOptions
import com.example.root.RootClonePhase
import com.example.root.RootDirEntry
import com.example.root.RootEnvironmentStatus
import com.example.root.RootTurboStreamEngine
import com.example.root.RootTurboTransferState
import com.example.root.StorageCleanupScanResult
import com.example.ui.components.LocalFolderBrowserDialog
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RootTurboScreen(
    initialTab: Int = 0,
    rootStatus: RootEnvironmentStatus,
    isCheckingRoot: Boolean,
    transferState: RootTurboTransferState,
    discoveredDevices: List<DiscoveredDevice>,
    installedApps: List<InstalledAppItem>,
    isLoadingApps: Boolean,
    pendingCheckpoint: RootCloneCheckpoint? = null,
    cloneSizeBreakdown: CloneSizeBreakdown? = null,
    isCalculatingCloneSize: Boolean = false,
    localPulseRestoreStatus: LocalPulseFolderStatus = LocalPulseFolderStatus(),
    isRestoringLocalPulse: Boolean = false,
    cloneVerificationReport: CloneVerificationReport? = null,
    isVerifyingClone: Boolean = false,
    storageCleanupResult: StorageCleanupScanResult? = null,
    isScanningCleanup: Boolean = false,
    isCleaningStorage: Boolean = false,
    onScanStorageCleanup: () -> Unit = {},
    onDeleteCleanupItems: (List<String>) -> Unit = {},
    onEstimateCloneSize: (String, RootCloneOptions) -> Unit = { _, _ -> },
    onRestoreFromLocalPulse: (Boolean, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _ -> },
    onRefreshLocalPulseRestoreStatus: () -> Unit = {},
    onVerifyCloneIntegrity: () -> Unit = {},
    downloadsDir: File? = null,
    storageRootDir: File? = null,
    hasAllFilesAccess: Boolean = false,
    onRefreshAccessCheck: () -> Boolean = { hasAllFilesAccess },
    onRequestAllFilesAccess: () -> Unit = {},
    onListRootDirectory: (suspend (String) -> List<RootDirEntry>)? = null,
    onResumeCheckpoint: (RootCloneCheckpoint) -> Unit = {},
    onDiscardCheckpoint: () -> Unit = {},
    onRefreshDiagnostics: () -> Unit,
    onApplyKernelTurbo: () -> Unit,
    onToggleUsbTethering: (Boolean) -> Unit = {},
    onToggleReceiver: () -> Unit,
    onLoadInstalledApps: () -> Unit,
    onStartCloneSend: (String, RootCloneOptions) -> Unit,
    onCancelTransfer: () -> Unit,
    ssaidInstalledApps: List<InstalledAppSsaidInfo> = emptyList(),
    ssaidBackups: List<AppSsaidBackupRecord> = emptyList(),
    isLoadingSsaidApps: Boolean = false,
    isLoadingSsaidBackups: Boolean = false,
    appSsaidJobState: AppSsaidJobState = AppSsaidJobState(),
    onRefreshSsaidApps: () -> Unit = {},
    onRefreshSsaidBackups: () -> Unit = {},
    onStartAppSsaidBackup: (List<InstalledAppSsaidInfo>, AppSsaidBackupOptions) -> Unit = { _, _ -> },
    onStartAppSsaidRestore: (List<AppSsaidBackupRecord>, AppSsaidRestoreOptions) -> Unit = { _, _ -> },
    onCancelAppSsaidJob: () -> Unit = {},
    onDeleteAppSsaidBackup: (String) -> Unit = {},
    onQueueSsaidBackupsToSend: () -> Unit = {},
    onRebootDeviceForSsaid: () -> Unit = {},
    embeddedInTab: Boolean = true,
    rootTurboBuffersEnabled: Boolean = false,
    useRootInNormalMode: Boolean = false,
    onUpdateRootTurboEnabled: (Boolean) -> Unit = {},
    onUpdateUseRootInNormalMode: (Boolean) -> Unit = {},
    onBack: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    BackHandler(enabled = !embeddedInTab) { onBack() }

    var activeTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    var targetIp by rememberSaveable { mutableStateOf("") }
    var secondaryTargetIp by rememberSaveable { mutableStateOf("") }
    var includeInternalStorage by rememberSaveable { mutableStateOf(true) }
    var includeAndroidData by rememberSaveable { mutableStateOf(true) }
    var includeWhatsApp by rememberSaveable { mutableStateOf(true) }
    var includeUserApps by rememberSaveable { mutableStateOf(false) }
    var skipExistingFiles by rememberSaveable { mutableStateOf(true) }
    var compressAppData by rememberSaveable { mutableStateOf(true) }
    var parallelStreams by rememberSaveable { mutableIntStateOf(2) }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedClonePaths by rememberSaveable { mutableStateOf(listOf<String>()) }
    var showAppPickerDialog by remember { mutableStateOf(false) }
    var showClonePathBrowser by remember { mutableStateOf(false) }
    var showStorageCleanupDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!rootStatus.checked) {
            onRefreshDiagnostics()
        }
    }

    // Auto-prefer USB 3.2 peer IP as primary and Wi-Fi LAN IP as secondary (Dual-Path Multipath) when both are active
    LaunchedEffect(discoveredDevices, rootStatus.usbTetherIp, rootStatus.wifiIp) {
        if (discoveredDevices.isNotEmpty()) {
            val usbPrefix = rootStatus.usbTetherIp?.substringBeforeLast('.')
            val wifiPrefix = rootStatus.wifiIp?.substringBeforeLast('.')
            val usbPeer = if (usbPrefix != null) {
                discoveredDevices.firstOrNull { it.ip.startsWith("$usbPrefix.") }
            } else null
            val wifiPeer = if (wifiPrefix != null) {
                discoveredDevices.firstOrNull { it.ip.startsWith("$wifiPrefix.") && it.ip != usbPeer?.ip }
            } else null

            if (targetIp.isBlank()) {
                targetIp = (usbPeer ?: discoveredDevices.first()).ip
            }
            if (usbPeer != null && wifiPeer != null && secondaryTargetIp.isBlank() && targetIp == usbPeer.ip) {
                secondaryTargetIp = wifiPeer.ip
                if (parallelStreams < 4) parallelStreams = 6 // 4 streams over USB + 2 streams over Wi-Fi
            }
        }
    }

    val contentBody: @Composable (Modifier) -> Unit = { containerModifier ->
        Box(
            modifier = containerModifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (embeddedInTab) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Root Hub",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Optional • Clone, SSAID Backup & Kernel Tuning",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = onRefreshDiagnostics,
                                modifier = Modifier.testTag("root_turbo_refresh_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Refresh root and network status"
                                )
                            }
                        }
                    }
                }

                item {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = activeTab == 0,
                            onClick = { activeTab = 0 },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                            icon = {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_engine")
                        ) {
                            Text("Clone", maxLines = 1)
                        }
                        SegmentedButton(
                            selected = activeTab == 1,
                            onClick = { activeTab = 1 },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                            icon = {
                                Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_app_ssaid_backup")
                        ) {
                            Text("App Backup", maxLines = 1)
                        }
                        SegmentedButton(
                            selected = activeTab == 2,
                            onClick = { activeTab = 2 },
                            shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                            icon = {
                                Icon(Icons.Rounded.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_guide")
                        ) {
                            Text("Guide", maxLines = 1)
                        }
                    }
                }

                if (activeTab == 2) {
                    item {
                        RootTurboGuideSections()
                    }
                } else if (activeTab == 1) {
                    item {
                        AppSsaidBackupTabSection(
                            rootGranted = rootStatus.isRootGranted,
                            installedApps = ssaidInstalledApps,
                            backups = ssaidBackups,
                            isLoadingApps = isLoadingSsaidApps,
                            isLoadingBackups = isLoadingSsaidBackups,
                            jobState = appSsaidJobState,
                            onRefreshApps = onRefreshSsaidApps,
                            onRefreshBackups = onRefreshSsaidBackups,
                            onStartBackup = onStartAppSsaidBackup,
                            onStartRestore = onStartAppSsaidRestore,
                            onCancelJob = onCancelAppSsaidJob,
                            onDeleteBackup = onDeleteAppSsaidBackup,
                            onQueueBackupsToSend = onQueueSsaidBackupsToSend,
                            onRebootDevice = onRebootDeviceForSsaid
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                } else {
                    // 0) Interrupted Clone Resume Card (if phone restarted mid-transfer)
                    if (pendingCheckpoint != null && !transferState.isRunning) {
                        item {
                            ResumeCheckpointCard(
                                checkpoint = pendingCheckpoint,
                                rootGranted = rootStatus.isRootGranted,
                                onResume = { onResumeCheckpoint(pendingCheckpoint) },
                                onDiscard = onDiscardCheckpoint
                            )
                        }
                    }

                    // 1) Diagnostics & Kernel Tuning Card
                    item {
                        RootDiagnosticsCard(
                            status = rootStatus,
                            isChecking = isCheckingRoot,
                            onRefresh = onRefreshDiagnostics,
                            onApplyKernelTurbo = onApplyKernelTurbo,
                            onToggleUsbTethering = onToggleUsbTethering,
                            onOpenGuide = { activeTab = 2 }
                        )
                    }

                    // 1b) Root Transfer Options (moved out of everyday Settings)
                    item {
                        RootTransferOptionsCard(
                            rootTurboBuffersEnabled = rootTurboBuffersEnabled,
                            useRootInNormalMode = useRootInNormalMode,
                            onUpdateRootTurboEnabled = onUpdateRootTurboEnabled,
                            onUpdateUseRootInNormalMode = onUpdateUseRootInNormalMode
                        )
                    }

                    // 2) Live Pipeline Status Card (when running, armed, completed, or failed)
                    if (transferState.phase != RootClonePhase.IDLE || transferState.recentLogs.isNotEmpty()) {
                        item {
                            RootTurboLiveProgressCard(
                                state = transferState,
                                verificationReport = cloneVerificationReport,
                                isVerifying = isVerifyingClone,
                                onVerifyIntegrity = onVerifyCloneIntegrity,
                                onCancel = onCancelTransfer
                            )
                        }
                    }

                    // 3) Receiver Mode Card (Run on Tablet)
                    item {
                        RootReceiverCard(
                            status = rootStatus,
                            transferState = transferState,
                            onToggleReceiver = onToggleReceiver
                        )
                    }

                    // 3b) One-Tap Restore / Import From LocalPulse/ on the Receiver
                    item {
                        LocalPulseRestoreCard(
                            rootGranted = rootStatus.isRootGranted,
                            folderStatus = localPulseRestoreStatus,
                            isRestoring = isRestoringLocalPulse,
                            onRefreshStatus = onRefreshLocalPulseRestoreStatus,
                            onRestore = onRestoreFromLocalPulse
                        )
                    }

                    // 4) Full Phone -> Tablet Clone Sender Card
                    item {
                        val effectiveSelectedPackages = if (includeUserApps) selectedPackages.toList() else emptyList()
                        val currentOptions = RootCloneOptions(
                            includeInternalStorage = includeInternalStorage,
                            includeAndroidDataAndObb = includeAndroidData,
                            includeWhatsAppFull = includeWhatsApp,
                            selectedAppPackages = effectiveSelectedPackages,
                            selectedPaths = selectedClonePaths,
                            skipExistingFiles = skipExistingFiles,
                            compressAppData = compressAppData,
                            parallelStreams = parallelStreams,
                            secondaryTargetIp = secondaryTargetIp
                        )
                        RootCloneSenderCard(
                            rootGranted = rootStatus.isRootGranted,
                            isBusy = transferState.isRunning,
                            targetIp = targetIp,
                            onTargetIpChange = { targetIp = it },
                            secondaryTargetIp = secondaryTargetIp,
                            onSecondaryTargetIpChange = { secondaryTargetIp = it },
                            usbTetherIp = rootStatus.usbTetherIp,
                            wifiIp = rootStatus.wifiIp,
                            discoveredDevices = discoveredDevices,
                            includeInternalStorage = includeInternalStorage,
                            onIncludeInternalStorageChange = { includeInternalStorage = it },
                            includeAndroidData = includeAndroidData,
                            onIncludeAndroidDataChange = { includeAndroidData = it },
                            includeWhatsApp = includeWhatsApp,
                            onIncludeWhatsAppChange = { includeWhatsApp = it },
                            includeUserApps = includeUserApps,
                            onIncludeUserAppsChange = { enabled ->
                                includeUserApps = enabled
                                if (enabled && installedApps.isEmpty() && !isLoadingApps) {
                                    onLoadInstalledApps()
                                }
                            },
                            installedApps = installedApps,
                            isLoadingApps = isLoadingApps,
                            selectedPackages = selectedPackages,
                            onTogglePackage = { pkg ->
                                includeUserApps = true
                                selectedPackages = if (selectedPackages.contains(pkg)) {
                                    selectedPackages - pkg
                                } else {
                                    selectedPackages + pkg
                                }
                            },
                            onSelectAllApps = {
                                includeUserApps = true
                                selectedPackages = installedApps.map { it.packageName }.toSet()
                            },
                            onExcludeHeavyApps = {
                                includeUserApps = true
                                selectedPackages = installedApps
                                    .filter { it.totalBytes < 350L * 1024L * 1024L }
                                    .map { it.packageName }
                                    .toSet()
                            },
                            onClearSelectedApps = { selectedPackages = emptySet() },
                            onLoadInstalledApps = onLoadInstalledApps,
                            skipExistingFiles = skipExistingFiles,
                            onSkipExistingFilesChange = { skipExistingFiles = it },
                            compressAppData = compressAppData,
                            onCompressAppDataChange = { compressAppData = it },
                            parallelStreams = parallelStreams,
                            onParallelStreamsChange = { parallelStreams = it },
                            selectedAppCount = effectiveSelectedPackages.size,
                            onOpenAppPicker = {
                                includeUserApps = true
                                onLoadInstalledApps()
                                showAppPickerDialog = true
                            },
                            selectedClonePaths = selectedClonePaths,
                            onOpenPathPicker = { showClonePathBrowser = true },
                            onClearSelectedPaths = { selectedClonePaths = emptyList() },
                            sizeBreakdown = cloneSizeBreakdown,
                            isCalculatingSize = isCalculatingCloneSize,
                            onCalculateSizeAndSpace = {
                                onEstimateCloneSize(targetIp, currentOptions)
                            },
                            storageCleanupResult = storageCleanupResult,
                            isScanningCleanup = isScanningCleanup,
                            onOpenStorageCleaner = {
                                showStorageCleanupDialog = true
                                if (storageCleanupResult == null && !isScanningCleanup) {
                                    onScanStorageCleanup()
                                }
                            },
                            onStartClone = {
                                onStartCloneSend(targetIp, currentOptions)
                            }
                        )
                    }

                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    if (embeddedInTab) {
        contentBody(Modifier)
    } else {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Root Hub",
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Optional • Clone, SSAID Backup & Kernel Tuning",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("root_turbo_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Navigate back"
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = onRefreshDiagnostics,
                            modifier = Modifier.testTag("root_turbo_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh root and network status"
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            contentBody(Modifier.padding(innerPadding))
        }
    }

    if (showAppPickerDialog) {
        InstalledAppsPickerDialog(
            apps = installedApps,
            isLoading = isLoadingApps,
            selectedPackages = selectedPackages,
            onTogglePackage = { pkg ->
                includeUserApps = true
                selectedPackages = if (selectedPackages.contains(pkg)) {
                    selectedPackages - pkg
                } else {
                    selectedPackages + pkg
                }
            },
            onSelectAll = {
                includeUserApps = true
                selectedPackages = installedApps.map { it.packageName }.toSet()
            },
            onExcludeHeavy = {
                includeUserApps = true
                selectedPackages = installedApps
                    .filter { it.totalBytes < 350L * 1024L * 1024L }
                    .map { it.packageName }
                    .toSet()
            },
            onClearAll = { selectedPackages = emptySet() },
            onDismiss = { showAppPickerDialog = false }
        )
    }

    if (showStorageCleanupDialog) {
        StorageCleanupBeforeCloneDialog(
            scanResult = storageCleanupResult,
            isScanning = isScanningCleanup,
            isCleaning = isCleaningStorage,
            onRescan = onScanStorageCleanup,
            onDeleteSelected = onDeleteCleanupItems,
            onDismiss = { showStorageCleanupDialog = false }
        )
    }

    if (showClonePathBrowser && downloadsDir != null && storageRootDir != null) {
        LocalFolderBrowserDialog(
            downloadsDir = downloadsDir,
            storageRootDir = storageRootDir,
            initialHasAllFilesAccess = hasAllFilesAccess,
            onRefreshAccessCheck = onRefreshAccessCheck,
            onRequestAllFilesAccess = onRequestAllFilesAccess,
            onSelectLocalEntries = { entries ->
                val merged = (selectedClonePaths + entries.map { it.absolutePath }).distinct()
                selectedClonePaths = merged
                showClonePathBrowser = false
            },
            onUseSystemSafPicker = {},
            onDismiss = { showClonePathBrowser = false },
            isRootAvailable = rootStatus.isRootGranted,
            initialRootMode = rootStatus.isRootGranted,
            onListRootDirectory = onListRootDirectory,
            showDownloadShortcut = false,
            showSystemPicker = false,
            dialogTitle = "Select Files & Folders to Clone",
            confirmActionPrefix = "Queue"
        )
    }
}

@Composable
private fun RootTransferOptionsCard(
    rootTurboBuffersEnabled: Boolean,
    useRootInNormalMode: Boolean,
    onUpdateRootTurboEnabled: (Boolean) -> Unit,
    onUpdateUseRootInNormalMode: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Speed,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Root Transfer Options",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "4 MB Root Turbo Socket Buffers",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Expands TCP buffers for high-speed USB 3.2 and Wi-Fi 6 transfers",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = rootTurboBuffersEnabled,
                    onCheckedChange = onUpdateRootTurboEnabled,
                    modifier = Modifier.testTag("root_hub_buffers_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Use Root Method in Normal Mode",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Allows reading restricted folders and direct zero-FUSE I/O in Send",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = useRootInNormalMode,
                    onCheckedChange = onUpdateUseRootInNormalMode,
                    modifier = Modifier.testTag("root_hub_normal_mode_switch")
                )
            }
        }
    }
}

@Composable
private fun ResumeCheckpointCard(
    checkpoint: RootCloneCheckpoint,
    rootGranted: Boolean,
    onResume: () -> Unit,
    onDiscard: () -> Unit
) {
    val scopeSummary = buildList {
        if (checkpoint.includeInternalStorage) add("Internal Storage")
        if (checkpoint.includeAndroidDataAndObb) add("Android/data")
        if (checkpoint.selectedPaths.isNotEmpty()) add("${checkpoint.selectedPaths.size} custom path(s)")
        if (checkpoint.includeWhatsAppFull) add("WhatsApp")
        if (checkpoint.selectedAppPackages.isNotEmpty()) add("${checkpoint.selectedAppPackages.size} app(s)")
    }.joinToString(" • ").ifBlank { "Custom clone" }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Interrupted Clone Checkpoint Found",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Target: ${checkpoint.targetIp} • $scopeSummary",
                style = MonoMetricStyle,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = "Tap Resume to skip files already dumped into LocalPulse on the receiver and finish safely.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onResume,
                    enabled = rootGranted,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("resume_clone_checkpoint_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Resume (Skip Existing)")
                }
                OutlinedButton(
                    onClick = onDiscard,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("discard_clone_checkpoint_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Discard")
                }
            }
        }
    }
}

@Composable
private fun RootDiagnosticsCard(
    status: RootEnvironmentStatus,
    isChecking: Boolean,
    onRefresh: () -> Unit,
    onApplyKernelTurbo: () -> Unit,
    onToggleUsbTethering: (Boolean) -> Unit,
    onOpenGuide: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = if (status.isRootGranted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Root & High-Speed Link Status",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (isChecking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }

            // Root status row
            val rootSummary = when {
                !status.checked -> "Checking root environment..."
                status.isRootGranted -> buildString {
                    append("Root Granted • ${status.suVersion}")
                    if (status.usesMountMaster) append(" (Global Mount)")
                }
                else -> "Root not granted (standard non-root mode still works)"
            }
            Text(
                text = rootSummary,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = if (status.isRootGranted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
            )

            // Detected High-Speed Links (USB 3.2 + Negotiated Cable Speed + Dynamic Wi-Fi 6)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cable,
                            contentDescription = null,
                            tint = if (status.usbTetherIp != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (status.usbTetherIp != null) {
                                "USB Link: ${status.usbTetherIp} (${status.usbTetherInterface})"
                            } else {
                                "USB Tethering: Not connected (use button below)"
                            },
                            style = MonoMetricStyle,
                            color = if (status.usbTetherIp != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (!status.usbNegotiatedSpeedLabel.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = null,
                                tint = if (status.usbIsSuperSpeed == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Cable Speed: ${status.usbNegotiatedSpeedLabel}",
                                style = MonoMetricStyle,
                                color = if (status.usbIsSuperSpeed == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            tint = if (status.wifiIp != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (status.wifiIp != null) {
                                "Wi-Fi 6 / LAN: ${status.wifiIp} (${status.wifiInterface})"
                            } else {
                                "Wi-Fi 6 / Hotspot: Not connected"
                            },
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (!status.wifiLinkSummary.isNullOrBlank()) {
                        Text(
                            text = "Link: ${status.wifiLinkSummary}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (status.isRootGranted) {
                        val rmemMb = status.rmemMaxBytes / (1024 * 1024)
                        Text(
                            text = "Kernel TCP: ${rmemMb} MB window • ${status.tcpCongestionControl.uppercase(Locale.US)}" +
                                if (status.kernelTurboApplied) " • TURBO ACTIVE" else " • Stock defaults",
                            style = MonoMetricStyle,
                            color = if (status.kernelTurboApplied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!status.diagnosticNote.isNullOrBlank()) {
                Text(
                    text = status.diagnosticNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onApplyKernelTurbo,
                    enabled = status.isRootGranted && !isChecking,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("apply_kernel_turbo_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (status.kernelTurboApplied) "Re-Apply Turbo" else "Apply Kernel Turbo")
                }

                OutlinedButton(
                    onClick = if (status.isRootGranted) onOpenGuide else onRefresh,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("check_root_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(if (status.isRootGranted) "Guide" else "Request Root")
                }
            }

            if (status.isRootGranted) {
                OutlinedButton(
                    onClick = { onToggleUsbTethering(!status.usbTetherEnabled) },
                    enabled = !isChecking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("toggle_usb_tether_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Cable, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (status.usbTetherEnabled) "Disable USB Tethering (Restore MTP)"
                        else "One-Tap Enable USB 3.2 Tethering (NCM/RNDIS)"
                    )
                }
            }
        }
    }
}

@Composable
private fun RootReceiverCard(
    status: RootEnvironmentStatus,
    transferState: RootTurboTransferState,
    onToggleReceiver: () -> Unit
) {
    val bestIp = status.usbTetherIp ?: status.wifiIp ?: "Connect USB 3.2 or Wi-Fi 6"
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (transferState.isReceiverArmed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Tablet Receiver (Port ${RootTurboStreamEngine.ROOT_TURBO_PORT})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Arm on the target device to dump all cloned files & folders into Internal Storage/LocalPulse (plus APK/app restore).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Target: $bestIp:${RootTurboStreamEngine.ROOT_TURBO_PORT} → /LocalPulse",
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }

            Button(
                onClick = onToggleReceiver,
                enabled = status.isRootGranted && !transferState.isSending,
                colors = if (transferState.isReceiverArmed) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("toggle_root_receiver_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(
                    imageVector = if (transferState.isReceiverArmed) Icons.Rounded.Stop else Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (transferState.isReceiverArmed) "Stop Root Turbo Receiver"
                    else "Arm Root Turbo Receiver"
                )
            }
        }
    }
}

@Composable
private fun LocalPulseRestoreCard(
    rootGranted: Boolean,
    folderStatus: LocalPulseFolderStatus,
    isRestoring: Boolean,
    onRefreshStatus: () -> Unit,
    onRestore: (Boolean, Boolean, Boolean, Boolean) -> Unit
) {
    var restoreAndroidData by rememberSaveable { mutableStateOf(true) }
    var restoreWhatsApp by rememberSaveable { mutableStateOf(true) }
    var restoreUserFolders by rememberSaveable { mutableStateOf(true) }
    var installBackedUpApks by rememberSaveable { mutableStateOf(true) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("localpulse_restore_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Restore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "One-Tap Restore From LocalPulse/",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Moves cloned Android/data, Android/obb, WhatsApp & folders from /LocalPulse into live system paths and fixes UID + SELinux contexts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onRefreshStatus,
                    enabled = rootGranted && !isRestoring,
                    modifier = Modifier.testTag("refresh_localpulse_restore_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Scan LocalPulse folder")
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (folderStatus.exists) {
                        Text(
                            text = "Found in /Internal Storage/LocalPulse: ${folderStatus.totalFiles} file(s) • ${NetworkUtils.formatBytes(folderStatus.totalBytes)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val detectedParts = buildList {
                            if (folderStatus.hasAndroidData) add("Android/data")
                            if (folderStatus.hasAndroidObb) add("Android/obb")
                            if (folderStatus.hasWhatsApp) add("WhatsApp")
                            if (folderStatus.hasAppsApks) add("App APKs")
                            add("User Folders")
                        }.joinToString(" • ")
                        Text(
                            text = "Ready to restore: $detectedParts",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Text(
                            text = "Status: /Internal Storage/LocalPulse not yet populated (or tap Refresh after receiving a clone)",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!folderStatus.lastRestoreSummary.isNullOrBlank()) {
                        Text(
                            text = folderStatus.lastRestoreSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            CloneOptionCheckboxRow(
                checked = restoreAndroidData,
                onCheckedChange = { restoreAndroidData = it },
                title = "Restore Android/data & Android/obb",
                subtitle = "Fixes per-app UID:ext_data_rw ownership & SELinux contexts automatically",
                testTag = "checkbox_restore_android_data"
            )
            CloneOptionCheckboxRow(
                checked = restoreWhatsApp,
                onCheckedChange = { restoreWhatsApp = it },
                title = "Restore WhatsApp Media & Databases",
                subtitle = "Merges into /Android/media/com.whatsapp & /WhatsApp with media_rw permissions",
                testTag = "checkbox_restore_whatsapp"
            )
            CloneOptionCheckboxRow(
                checked = restoreUserFolders,
                onCheckedChange = { restoreUserFolders = it },
                title = "Move User Folders (DCIM, Download, Documents, etc.) to Storage Root",
                subtitle = "Restores top-level folders from /LocalPulse into /Internal Storage",
                testTag = "checkbox_restore_user_folders"
            )

            FilledTonalButton(
                onClick = {
                    onRestore(
                        restoreAndroidData,
                        restoreWhatsApp,
                        restoreUserFolders,
                        installBackedUpApks
                    )
                },
                enabled = rootGranted && !isRestoring && (restoreAndroidData || restoreWhatsApp || restoreUserFolders),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("restore_from_localpulse_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (isRestoring) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Restoring & Fixing UID / SELinux...")
                } else {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Restore From LocalPulse Folder Now")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RootCloneSenderCard(
    rootGranted: Boolean,
    isBusy: Boolean,
    targetIp: String,
    onTargetIpChange: (String) -> Unit,
    secondaryTargetIp: String,
    onSecondaryTargetIpChange: (String) -> Unit,
    usbTetherIp: String?,
    wifiIp: String? = null,
    discoveredDevices: List<DiscoveredDevice>,
    includeInternalStorage: Boolean,
    onIncludeInternalStorageChange: (Boolean) -> Unit,
    includeAndroidData: Boolean,
    onIncludeAndroidDataChange: (Boolean) -> Unit,
    includeWhatsApp: Boolean,
    onIncludeWhatsAppChange: (Boolean) -> Unit,
    includeUserApps: Boolean = false,
    onIncludeUserAppsChange: (Boolean) -> Unit = {},
    installedApps: List<InstalledAppItem> = emptyList(),
    isLoadingApps: Boolean = false,
    selectedPackages: Set<String> = emptySet(),
    onTogglePackage: (String) -> Unit = {},
    onSelectAllApps: () -> Unit = {},
    onExcludeHeavyApps: () -> Unit = {},
    onClearSelectedApps: () -> Unit = {},
    onLoadInstalledApps: () -> Unit = {},
    skipExistingFiles: Boolean,
    onSkipExistingFilesChange: (Boolean) -> Unit,
    compressAppData: Boolean,
    onCompressAppDataChange: (Boolean) -> Unit,
    parallelStreams: Int,
    onParallelStreamsChange: (Int) -> Unit,
    selectedAppCount: Int,
    onOpenAppPicker: () -> Unit,
    selectedClonePaths: List<String>,
    onOpenPathPicker: () -> Unit,
    onClearSelectedPaths: () -> Unit,
    sizeBreakdown: CloneSizeBreakdown? = null,
    isCalculatingSize: Boolean = false,
    onCalculateSizeAndSpace: () -> Unit = {},
    storageCleanupResult: StorageCleanupScanResult? = null,
    isScanningCleanup: Boolean = false,
    onOpenStorageCleaner: () -> Unit = {},
    onStartClone: () -> Unit
) {
    val canStart = rootGranted && !isBusy && targetIp.isNotBlank() &&
        (includeInternalStorage || includeAndroidData || includeWhatsApp || selectedAppCount > 0 || selectedClonePaths.isNotEmpty())

    var expandInlineAppPicker by rememberSaveable { mutableStateOf(false) }
    var inlineAppSearch by rememberSaveable { mutableStateOf("") }

    val usbPrefix = usbTetherIp?.substringBeforeLast('.')
    val wifiPrefix = wifiIp?.substringBeforeLast('.')
    val orderedDevices = remember(discoveredDevices, usbPrefix) {
        if (usbPrefix == null) {
            discoveredDevices
        } else {
            discoveredDevices.sortedByDescending { it.ip.startsWith("$usbPrefix.") }
        }
    }

    val isDualPathReady = targetIp.isNotBlank() &&
        secondaryTargetIp.isNotBlank() &&
        targetIp.trim() != secondaryTargetIp.trim()

    val selectedAppsTotalBytes = remember(installedApps, selectedPackages, includeUserApps) {
        if (!includeUserApps) 0L
        else installedApps.filter { selectedPackages.contains(it.packageName) }.sumOf { it.totalBytes }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Full Phone → Tablet Clone Sender",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )

            OutlinedTextField(
                value = targetIp,
                onValueChange = onTargetIpChange,
                label = { Text("Primary Target IP (USB 3.2 NCM/RNDIS preferred)") },
                placeholder = { Text("e.g., 192.168.42.129") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("root_target_ip_input")
            )

            OutlinedTextField(
                value = secondaryTargetIp,
                onValueChange = onSecondaryTargetIpChange,
                label = { Text("Simultaneous 2nd Link IP (Dual-Path Wi-Fi 6 + USB)") },
                placeholder = { Text("e.g., 192.168.1.45 — splits streams across USB + Wi-Fi") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("root_secondary_ip_input")
            )

            // Dual-Path Multipath Streaming Status Banner
            if (isDualPathReady || (usbTetherIp != null && wifiIp != null)) {
                val primaryCount = if (parallelStreams >= 2) {
                    (0 until parallelStreams).count { i ->
                        val useSec = if (parallelStreams == 2) (i == 1) else (i % 3 == 2)
                        !useSec
                    }
                } else 1
                val secondaryCount = (parallelStreams - primaryCount).coerceAtLeast(1)

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dual_path_multipath_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isDualPathReady) {
                                    "Dual-Path Multipath Active: ${primaryCount}x USB ($targetIp) + ${secondaryCount}x Wi-Fi ($secondaryTargetIp)"
                                } else {
                                    "USB ($usbTetherIp) + Wi-Fi ($wifiIp) Detected — Enter receiver's Wi-Fi IP above for Dual-Path Multipath"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (isDualPathReady && parallelStreams < 6) {
                            TextButton(
                                onClick = { onParallelStreamsChange(6) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.testTag("enable_6x_multipath_button")
                            ) {
                                Text("Use Recommended 6x Multipath (4 USB + 2 Wi-Fi Streams)")
                            }
                        }
                    }
                }
            }

            if (orderedDevices.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(orderedDevices, key = { it.fingerprint + it.ip }) { peer ->
                        val isUsbPeer = usbPrefix != null && peer.ip.startsWith("$usbPrefix.")
                        val isWifiPeer = wifiPrefix != null && peer.ip.startsWith("$wifiPrefix.") && !isUsbPeer
                        AssistChip(
                            onClick = {
                                if (targetIp.isBlank() || targetIp == peer.ip || isUsbPeer) {
                                    onTargetIpChange(peer.ip)
                                } else {
                                    onSecondaryTargetIpChange(peer.ip)
                                    if (parallelStreams < 4) onParallelStreamsChange(6)
                                }
                            },
                            label = {
                                Text(
                                    when {
                                        isUsbPeer -> "${peer.alias} (${peer.ip} • USB)"
                                        isWifiPeer -> "${peer.alias} (${peer.ip} • Wi-Fi)"
                                        else -> "${peer.alias} (${peer.ip})"
                                    }
                                )
                            }
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            CloneOptionCheckboxRow(
                checked = includeInternalStorage,
                onCheckedChange = onIncludeInternalStorageChange,
                title = "Whole Internal Storage (/data/media/0)",
                subtitle = "Photos, Download, Documents, Movies & all user folders (zero FUSE)",
                testTag = "checkbox_clone_storage"
            )
            CloneOptionCheckboxRow(
                checked = includeAndroidData,
                onCheckedChange = onIncludeAndroidDataChange,
                title = "Include Android/data & Android/obb",
                subtitle = "Streams protected app external folders & game OBBs directly via root",
                testTag = "checkbox_clone_android_data"
            )
            CloneOptionCheckboxRow(
                checked = includeWhatsApp,
                onCheckedChange = onIncludeWhatsAppChange,
                title = "WhatsApp Full Clone + Local Backups",
                subtitle = "Clones com.whatsapp APK, /data/data, msgstore Databases & Media",
                testTag = "checkbox_clone_whatsapp"
            )

            // 1. Selective App Picker for Root Clone (Instead of All-or-Nothing Apps)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                border = BorderStroke(
                    1.dp,
                    if (includeUserApps && selectedAppCount > 0) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                    else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("selective_app_picker_section")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    val next = !includeUserApps
                                    onIncludeUserAppsChange(next)
                                    if (next) expandInlineAppPicker = true
                                }
                        ) {
                            Checkbox(
                                checked = includeUserApps,
                                onCheckedChange = { next ->
                                    onIncludeUserAppsChange(next)
                                    if (next) expandInlineAppPicker = true
                                },
                                modifier = Modifier.testTag("checkbox_clone_user_apps")
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "User Apps (APK + Private /data/data)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (includeUserApps && selectedAppCount > 0) {
                                        "$selectedAppCount app(s) selected • ${NetworkUtils.formatBytes(selectedAppsTotalBytes)} (APK + logins/data)"
                                    } else {
                                        "Pick specific apps + logins/data or exclude heavy games"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (includeUserApps && selectedAppCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        TextButton(
                            onClick = {
                                val next = !expandInlineAppPicker
                                expandInlineAppPicker = next
                                if (next) {
                                    onIncludeUserAppsChange(true)
                                    if (installedApps.isEmpty() && !isLoadingApps) {
                                        onLoadInstalledApps()
                                    }
                                }
                            },
                            modifier = Modifier.testTag("toggle_inline_app_picker_button")
                        ) {
                            Text(if (expandInlineAppPicker) "Hide" else "Select Apps")
                            Icon(
                                imageVector = if (expandInlineAppPicker) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    if (expandInlineAppPicker) {
                        OutlinedTextField(
                            value = inlineAppSearch,
                            onValueChange = { inlineAppSearch = it },
                            label = { Text("Search apps by name or package") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("inline_app_picker_search_input")
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            AssistChip(
                                onClick = onSelectAllApps,
                                label = { Text("All (${installedApps.size})") },
                                modifier = Modifier.testTag("inline_select_all_apps_chip")
                            )
                            AssistChip(
                                onClick = onExcludeHeavyApps,
                                label = { Text("Exclude Heavy (>350 MB)") },
                                modifier = Modifier.testTag("inline_exclude_heavy_apps_chip")
                            )
                            AssistChip(
                                onClick = onClearSelectedApps,
                                label = { Text("Clear") },
                                modifier = Modifier.testTag("inline_clear_apps_chip")
                            )
                            AssistChip(
                                onClick = onOpenAppPicker,
                                label = { Text("Full Screen") },
                                modifier = Modifier.testTag("pick_clone_apps_button")
                            )
                        }

                        val filteredInline = remember(installedApps, inlineAppSearch) {
                            val q = inlineAppSearch.trim().lowercase(Locale.US)
                            if (q.isEmpty()) installedApps else installedApps.filter {
                                it.label.lowercase(Locale.US).contains(q) || it.packageName.lowercase(Locale.US).contains(q)
                            }
                        }

                        when {
                            isLoadingApps -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Scanning installed apps & calculating APK + /data/data sizes...",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                            filteredInline.isEmpty() -> {
                                Text(
                                    text = if (rootGranted) "No matching user apps found." else "Grant root access to list user apps + /data/data sizes.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            else -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    filteredInline.take(12).forEach { app ->
                                        val isChecked = selectedPackages.contains(app.packageName)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { onTogglePackage(app.packageName) }
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Checkbox(
                                                checked = isChecked,
                                                onCheckedChange = { onTogglePackage(app.packageName) }
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = app.label,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${app.packageName} • APK ${NetworkUtils.formatBytes(app.apkBytes)} + Data ${NetworkUtils.formatBytes(app.dataBytes)}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                text = NetworkUtils.formatBytes(app.totalBytes),
                                                style = MonoMetricStyle,
                                                color = if (app.totalBytes >= 350L * 1024L * 1024L) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.primary
                                                }
                                            )
                                        }
                                    }
                                    if (filteredInline.size > 12) {
                                        TextButton(
                                            onClick = onOpenAppPicker,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("View All ${filteredInline.size} Apps in Full-Screen Picker")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // 2. Incremental / "Sync Only New or Changed Files" Mode for Phone Clone (Delta Sync)
            CloneOptionCheckboxRow(
                checked = skipExistingFiles,
                onCheckedChange = onSkipExistingFilesChange,
                title = "Skip Existing Identical Files (Delta Sync Mode)",
                subtitle = "Compares file path + size + timestamp against receiver's LocalPulse/ folder and sends only new or modified files",
                testTag = "checkbox_skip_existing"
            )
            CloneOptionCheckboxRow(
                checked = compressAppData,
                onCheckedChange = onCompressAppDataChange,
                title = "Fast Compression (App Data & DBs)",
                subtitle = "Adaptive native Deflate on SQLite/XML chunks (media stays raw)",
                testTag = "checkbox_compress_data"
            )

            // 3. Dual-Path Multipath Stream Count Picker (up to 6x streams across USB + Wi-Fi)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isDualPathReady) {
                        "Dual-Path Multipath Streams ($parallelStreams total across USB + Wi-Fi)"
                    } else {
                        "Parallel TCP Streams ($parallelStreams active)"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(1, 2, 3, 4, 6).forEach { count ->
                        val label = when {
                            count == 6 && isDualPathReady -> "6x (4 USB + 2 Wi-Fi)"
                            count == 4 && isDualPathReady -> "4x (3 USB + 1 Wi-Fi)"
                            else -> "${count}x Stream${if (count > 1) "s" else ""}"
                        }
                        FilterChip(
                            selected = parallelStreams == count,
                            onClick = { onParallelStreamsChange(count) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("root_streams_${count}_chip")
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onOpenPathPicker,
                enabled = rootGranted && !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("pick_clone_files_folders_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (selectedClonePaths.isNotEmpty()) "Selected Files & Folders (${selectedClonePaths.size} queued)"
                    else "Select Specific Files & Folders to Clone"
                )
            }

            if (selectedClonePaths.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            selectedClonePaths.take(3).forEach { p ->
                                Text(
                                    text = "• ${p.removePrefix("/data/media/0/")}",
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (selectedClonePaths.size > 3) {
                                Text(
                                    text = "+${selectedClonePaths.size - 3} more path(s) → LocalPulse/",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        TextButton(
                            onClick = onClearSelectedPaths,
                            modifier = Modifier.testTag("clear_clone_selected_paths_button")
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }

            // 4. Built-In Storage Analyzer & Duplicate Cleaner Before Cloning
            FilledTonalButton(
                onClick = onOpenStorageCleaner,
                enabled = rootGranted && !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("open_storage_cleaner_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                val cleanerBadge = if (storageCleanupResult != null && storageCleanupResult.items.isNotEmpty()) {
                    "Clean Up Before Clone (${storageCleanupResult.items.size} items • ${NetworkUtils.formatBytes(storageCleanupResult.totalReclaimableBytes)})"
                } else if (isScanningCleanup) {
                    "Scanning Storage for Junk & Duplicates..."
                } else {
                    "Clean Up Before Clone (>500 MB, .apk, Caches, Duplicates)"
                }
                Text(cleanerBadge)
            }

            // Pre-Clone Size Breakdown & Receiver Free-Space Check
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pre_clone_size_breakdown_box")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Pre-Clone Size Breakdown & Free-Space Check",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (isCalculatingSize) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                    }

                    if (sizeBreakdown != null) {
                        if (includeInternalStorage) {
                            Text(
                                text = "• Internal Storage: ${NetworkUtils.formatBytes(sizeBreakdown.internalStorageBytes)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (includeAndroidData) {
                            Text(
                                text = "• Android/data & OBB: ${NetworkUtils.formatBytes(sizeBreakdown.androidDataObbBytes)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (includeWhatsApp) {
                            Text(
                                text = "• WhatsApp & Backups: ${NetworkUtils.formatBytes(sizeBreakdown.whatsAppBytes)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (selectedClonePaths.isNotEmpty()) {
                            Text(
                                text = "• Selected Files/Folders (${selectedClonePaths.size}): ${NetworkUtils.formatBytes(sizeBreakdown.selectedPathsBytes)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (selectedAppCount > 0 || includeWhatsApp) {
                            Text(
                                text = "• Apps APKs + /data/data: ${NetworkUtils.formatBytes(sizeBreakdown.selectedAppsBytes)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Text(
                            text = "Estimated Total to Clone: ${NetworkUtils.formatBytes(sizeBreakdown.totalSelectedBytes)}",
                            style = MonoHeaderStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        val rxFree = sizeBreakdown.receiverFreeSpaceBytes
                        if (rxFree != null && rxFree > 0L) {
                            val enough = sizeBreakdown.hasEnoughReceiverSpace
                            Text(
                                text = if (enough) {
                                    "✓ Receiver (${sizeBreakdown.receiverIpChecked ?: "Peer"}) Free Space: ${NetworkUtils.formatBytes(rxFree)} — Sufficient space"
                                } else {
                                    "⚠ Receiver (${sizeBreakdown.receiverIpChecked ?: "Peer"}) Free Space: ${NetworkUtils.formatBytes(rxFree)} — Low storage for ${NetworkUtils.formatBytes(sizeBreakdown.totalSelectedBytes)}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (enough) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        } else {
                            Text(
                                text = "Local Free Space: ${NetworkUtils.formatBytes(sizeBreakdown.localFreeSpaceBytes)} (Arm receiver & tap Check below to verify receiver free space)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            text = "Calculate estimated size per category (Internal Storage, Android/data, Apps, WhatsApp) and check receiver free space before cloning.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    FilledTonalButton(
                        onClick = onCalculateSizeAndSpace,
                        enabled = rootGranted && !isBusy && !isCalculatingSize,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .testTag("calculate_pre_clone_size_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (isCalculatingSize) "Calculating Category Sizes & Probing Receiver..."
                            else "Check Category Sizes & Receiver Free Space"
                        )
                    }
                }
            }

            Button(
                onClick = onStartClone,
                enabled = canStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("start_root_clone_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.RocketLaunch, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isDualPathReady) "Start Dual-Path Root Turbo Clone"
                    else if (skipExistingFiles) "Start Root Turbo Clone (Delta Sync)"
                    else "Start Root Turbo Clone"
                )
            }
        }
    }
}

@Composable
private fun CloneOptionCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    title: String,
    subtitle: String,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RootTurboLiveProgressCard(
    state: RootTurboTransferState,
    verificationReport: CloneVerificationReport? = null,
    isVerifying: Boolean = false,
    onVerifyIntegrity: () -> Unit = {},
    onCancel: () -> Unit
) {
    val mbps = (state.bytesPerSecond * 8.0) / 1_000_000.0
    val rateBadge = if (mbps >= 1000.0) {
        String.format(Locale.US, "%.2f Gbps", mbps / 1000.0)
    } else {
        String.format(Locale.US, "%.0f Mbps", mbps)
    }
    val hasTotalPlan = state.totalBytesToTransfer > 0L
    val percentInt = (state.progressFraction * 100f).toInt().coerceIn(0, 100)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("root_turbo_live_progress_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = state.phase.name.replace('_', ' '),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (state.isRunning) {
                    Text(
                        text = "${NetworkUtils.formatSpeed(state.bytesPerSecond)}  ($rateBadge)",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                } else if (state.phase == RootClonePhase.COMPLETED) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Completed",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Complete Data & Current Transferred Progress Box
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clone_overall_data_progress_box")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val headerText = if (state.totalFilesToTransfer > 0) {
                            if (state.completedFilesCount > 0) {
                                "Clone Progress (${state.completedFilesCount}/${state.totalFilesToTransfer} items)"
                            } else {
                                "Clone Progress (${state.totalFilesToTransfer} items)"
                            }
                        } else {
                            "Clone Data Progress"
                        }
                        Text(
                            text = headerText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (hasTotalPlan) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "$percentInt%",
                                style = MonoHeaderStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    if (state.isRunning || state.phase == RootClonePhase.COMPLETED) {
                        if (hasTotalPlan) {
                            LinearProgressIndicator(
                                progress = {
                                    if (state.phase == RootClonePhase.COMPLETED) 1f else state.progressFraction
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .testTag("clone_determinate_progress_bar")
                            )
                        } else if (state.isRunning) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val transferredText = NetworkUtils.formatBytes(state.bytesTransferred)
                        val totalText = when {
                            hasTotalPlan -> NetworkUtils.formatBytes(state.totalBytesToTransfer)
                            state.phase == RootClonePhase.COMPLETED -> transferredText
                            else -> "Calculating..."
                        }
                        Text(
                            text = "Transferred: $transferredText / $totalText",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val remainingLabel = if (hasTotalPlan && state.phase != RootClonePhase.COMPLETED) {
                            "Remaining: ${NetworkUtils.formatBytes(state.remainingBytes)}"
                        } else if (state.phase == RootClonePhase.COMPLETED) {
                            "Remaining: 0 B"
                        } else {
                            "Scanning total size..."
                        }
                        Text(
                            text = remainingLabel,
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (hasTotalPlan && state.bytesPerSecond > 0L && state.isRunning) {
                            Text(
                                text = "ETA ${NetworkUtils.formatEta(state.remainingBytes, state.bytesPerSecond)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else if (state.totalAppsCount > 0) {
                            Text(
                                text = "Apps: ${state.completedAppsCount} / ${state.totalAppsCount}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Text(
                text = state.currentSectionLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (state.totalAppsCount > 0 && state.bytesPerSecond > 0L) {
                Text(
                    text = "Apps Cloned: ${state.completedAppsCount} / ${state.totalAppsCount}",
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (state.activeStreamsCount > 1 || state.isMultipathActive || state.skippedFilesCount > 0 || state.compressionSavedBytes > 0L || state.boostActive) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (state.isMultipathActive && state.multipathSummary.isNotBlank()) {
                        AssistChip(
                            onClick = {},
                            label = { Text("Multipath: ${state.multipathSummary}") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    } else if (state.activeStreamsCount > 1) {
                        AssistChip(
                            onClick = {},
                            label = { Text("${state.activeStreamsCount}x Streams") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    if (state.boostActive) {
                        AssistChip(
                            onClick = {},
                            label = { Text("CPU/I-O Boost") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    if (state.skippedFilesCount > 0) {
                        AssistChip(
                            onClick = {},
                            label = {
                                Text("Delta Sync Skipped ${state.skippedFilesCount} (${NetworkUtils.formatBytes(state.skippedBytesSaved)})")
                            },
                            leadingIcon = {
                                Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    if (state.compressionSavedBytes > 0L) {
                        AssistChip(
                            onClick = {},
                            label = { Text("Deflate saved ${NetworkUtils.formatBytes(state.compressionSavedBytes)}") }
                        )
                    }
                }
            }

            if (state.recentLogs.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        state.recentLogs.takeLast(5).forEach { line ->
                            Text(
                                text = "• $line",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (state.phase == RootClonePhase.COMPLETED) {
                var expandVerify by rememberSaveable { mutableStateOf(true) }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("clone_post_transfer_verification_box")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Post-Clone Checksum & Diff Report",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            TextButton(
                                onClick = { expandVerify = !expandVerify },
                                modifier = Modifier.testTag("toggle_clone_diff_report_button")
                            ) {
                                Text(if (expandVerify) "Hide" else "Expand")
                                Icon(
                                    imageVector = if (expandVerify) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        val plannedBytes = if (state.totalBytesToTransfer > 0L) state.totalBytesToTransfer else state.bytesTransferred
                        Text(
                            text = "Source Plan: ${state.totalFilesToTransfer} item(s) • ${NetworkUtils.formatBytes(plannedBytes)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Transferred: ${state.completedFilesCount.coerceAtLeast(state.totalFilesToTransfer)} item(s) • ${NetworkUtils.formatBytes(state.bytesTransferred)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )

                        if (expandVerify) {
                            if (verificationReport != null) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                Text(
                                    text = "Receiver /LocalPulse Disk Check: ${verificationReport.receiverLocalPulseFiles} file(s) • ${NetworkUtils.formatBytes(verificationReport.receiverLocalPulseBytes)}",
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = verificationReport.statusSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (verificationReport.isVerifiedHealthy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                            FilledTonalButton(
                                onClick = onVerifyIntegrity,
                                enabled = !isVerifying,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .testTag("verify_clone_integrity_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                if (isVerifying) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Verifying /LocalPulse Files & Byte Diff...")
                                } else {
                                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (verificationReport != null) "Re-Verify Clone Integrity" else "Verify Integrity & Disk Diff")
                                }
                            }
                        }
                    }
                }
            }

            if (state.isRunning) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("cancel_root_transfer_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Cancel Active Stream")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledAppsPickerDialog(
    apps: List<InstalledAppItem>,
    isLoading: Boolean,
    selectedPackages: Set<String>,
    onTogglePackage: (String) -> Unit,
    onSelectAll: () -> Unit,
    onExcludeHeavy: () -> Unit = {},
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val filtered = remember(apps, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) apps else apps.filter {
            it.label.lowercase(Locale.US).contains(q) || it.packageName.lowercase(Locale.US).contains(q)
        }
    }
    val selectedTotalBytes = remember(apps, selectedPackages) {
        apps.filter { selectedPackages.contains(it.packageName) }.sumOf { it.totalBytes }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .widthIn(max = 560.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Select Specific Apps to Clone (${selectedPackages.size})",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "Selected size: ${NetworkUtils.formatBytes(selectedTotalBytes)} (APK + /data/data logins)",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Search installed apps or package names") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TextButton(onClick = onSelectAll) { Text("Select All (${apps.size})") }
                    TextButton(onClick = onExcludeHeavy) { Text("Exclude Heavy (>350 MB)") }
                    TextButton(onClick = onClearAll) { Text("Clear") }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 360.dp)
                ) {
                    when {
                        isLoading -> {
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                        }
                        filtered.isEmpty() -> {
                            Text(
                                text = "No third-party apps found",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                        else -> {
                            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                                items(filtered, key = { it.packageName }) { app ->
                                    val checked = selectedPackages.contains(app.packageName)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onTogglePackage(app.packageName) }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { onTogglePackage(app.packageName) }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = app.label,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${app.packageName} • APK ${NetworkUtils.formatBytes(app.apkBytes)} • Data ${NetworkUtils.formatBytes(app.dataBytes)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = NetworkUtils.formatBytes(app.totalBytes),
                                            style = MonoMetricStyle,
                                            color = if (app.totalBytes >= 350L * 1024L * 1024L) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            }
                                        )
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Done (${selectedPackages.size} Selected • ${NetworkUtils.formatBytes(selectedTotalBytes)})")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageCleanupBeforeCloneDialog(
    scanResult: StorageCleanupScanResult?,
    isScanning: Boolean,
    isCleaning: Boolean,
    onRescan: () -> Unit,
    onDeleteSelected: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val items = scanResult?.items.orEmpty()
    var selectedPaths by remember(scanResult?.scannedAtMs) {
        // Pre-select safe junk categories (Caches, Thumbnails, Duplicate Files, Old APKs) by default; leave >500 MB files unchecked for user safety
        mutableStateOf(
            items.filter { it.category != CleanupCategory.LARGE_FILE }
                .map { it.path }
                .toSet()
        )
    }

    val selectedBytes = remember(items, selectedPaths) {
        items.filter { selectedPaths.contains(it.path) }.sumOf { it.sizeBytes }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .widthIn(max = 580.dp)
                .testTag("storage_cleanup_dialog"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Clean Up Before Clone",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "Highlights >500 MB files, old .apk installers, Telegram/WhatsApp caches, .thumbnails & duplicates",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }

                if (scanResult != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Selected to Clean: ${NetworkUtils.formatBytes(selectedBytes)}",
                                style = MonoHeaderStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Free: ${NetworkUtils.formatBytes(scanResult.freeSpaceBytes)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AssistChip(
                        onClick = {
                            selectedPaths = items
                                .filter { it.category != CleanupCategory.LARGE_FILE }
                                .map { it.path }
                                .toSet()
                        },
                        label = { Text("Select Safe Junk & Duplicates") }
                    )
                    AssistChip(
                        onClick = { selectedPaths = items.map { it.path }.toSet() },
                        label = { Text("Select All (${items.size})") }
                    )
                    AssistChip(
                        onClick = { selectedPaths = emptySet() },
                        label = { Text("Clear") }
                    )
                    AssistChip(
                        onClick = onRescan,
                        enabled = !isScanning && !isCleaning,
                        label = { Text("Rescan") }
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 360.dp)
                ) {
                    when {
                        isScanning -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = "Scanning storage for >500 MB files, APKs, caches & duplicates...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        items.isEmpty() -> {
                            Text(
                                text = "No large files (>500 MB), leftover .apk installers, messaging caches, or duplicates found!",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                        else -> {
                            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                                items(items, key = { it.id }) { item ->
                                    val checked = selectedPaths.contains(item.path)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectedPaths = if (checked) selectedPaths - item.path else selectedPaths + item.path
                                            }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = {
                                                selectedPaths = if (checked) selectedPaths - item.path else selectedPaths + item.path
                                            }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${item.category.label} • ${item.detail}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = NetworkUtils.formatBytes(item.sizeBytes),
                                            style = MonoMetricStyle,
                                            color = if (item.category == CleanupCategory.LARGE_FILE) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            }
                                        )
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Close")
                    }
                    Button(
                        onClick = { onDeleteSelected(selectedPaths.toList()) },
                        enabled = !isScanning && !isCleaning && selectedPaths.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .weight(1.4f)
                            .heightIn(min = 48.dp)
                            .testTag("confirm_delete_cleanup_items_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (isCleaning) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Cleaning...")
                        } else {
                            Text("Delete Selected (${NetworkUtils.formatBytes(selectedBytes)})")
                        }
                    }
                }
            }
        }
    }
}


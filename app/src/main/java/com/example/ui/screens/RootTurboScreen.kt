package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Usb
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
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.Brush
import com.example.model.DiscoveredDevice
import com.example.network.NetworkUtils
import com.example.root.AppRestoreHealthItem
import com.example.root.AppSsaidBackupOptions
import com.example.root.AppSsaidBackupRecord
import com.example.root.AppSsaidJobState
import com.example.root.AppSsaidRestoreOptions
import com.example.root.AutoLinkMode
import com.example.root.CleanableStorageItem
import com.example.root.CleanupCategory
import com.example.root.CloneSizeBreakdown
import com.example.root.CloneVerificationReport
import com.example.root.DeltaDryRunReport
import com.example.root.DirectAppStreamState
import com.example.root.ExternalBackupSnapshot
import com.example.root.ExternalUsbCloneOptions
import com.example.root.ExternalUsbDrive
import com.example.root.ExternalUsbRestoreSelection
import com.example.root.ExternalUsbTransferState
import com.example.root.InstalledAppItem
import com.example.root.InstalledAppSsaidInfo
import com.example.root.LocalPulseFolderStatus
import com.example.root.RemoteAppBackupEntry
import com.example.root.RemoteRootDirListing
import com.example.root.RootAutoConnectState
import com.example.root.RootCloneCheckpoint
import com.example.root.RootCloneOptions
import com.example.root.RootClonePhase
import com.example.root.RootDirEntry
import com.example.root.RootEnvironmentStatus
import com.example.root.RootTurboStreamEngine
import com.example.root.RootTurboTransferState
import com.example.root.StorageCleanupScanResult
import com.example.ui.components.DeltaDryRunDialog
import com.example.ui.components.LocalFolderBrowserDialog
import com.example.ui.components.RemoteRootRestoreDialog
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
    deltaDryRunReport: DeltaDryRunReport? = null,
    isRunningDeltaDryRun: Boolean = false,
    deltaDryRunError: String? = null,
    appRestoreHealthItems: List<AppRestoreHealthItem> = emptyList(),
    isRunningAppHealthCheck: Boolean = false,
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
    onRunDeltaDryRun: (String, RootCloneOptions) -> Unit = { _, _ -> },
    onClearDeltaDryRun: () -> Unit = {},
    onRunAppHealthCheck: (List<Pair<String, String>>, Boolean) -> Unit = { _, _ -> },
    onOpenHardwareProfiler: () -> Unit = {},
    onRestoreFromLocalPulse: (Boolean, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _ -> },
    onRefreshLocalPulseRestoreStatus: () -> Unit = {},
    isRepairingStoragePermissions: Boolean = false,
    onRepairStoragePermissions: () -> Unit = {},
    onVerifyCloneIntegrity: () -> Unit = {},
    downloadsDir: File? = null,
    storageRootDir: File? = null,
    hasAllFilesAccess: Boolean = false,
    onRefreshAccessCheck: () -> Boolean = { hasAllFilesAccess },
    onRequestAllFilesAccess: () -> Unit = {},
    onListRootDirectory: (suspend (String) -> List<RootDirEntry>)? = null,
    onListRemoteRootDirectory: (suspend (String, String) -> Result<RemoteRootDirListing>)? = null,
    onStartSelectivePullFromPeer: (String, String, List<String>, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _, _, _ -> },
    onResumeCheckpoint: (RootCloneCheckpoint) -> Unit = {},
    onDiscardCheckpoint: () -> Unit = {},
    onRefreshDiagnostics: () -> Unit,
    autoConnectState: RootAutoConnectState = RootAutoConnectState(),
    onAutoConnect: () -> Unit = onRefreshDiagnostics,
    onSelectAutoPeer: (DiscoveredDevice) -> Unit = {},
    onApplyKernelTurbo: () -> Unit,
    onToggleUsbTethering: (Boolean) -> Unit = {},
    onToggleDirectUsbNcm: (Boolean, Boolean) -> Unit = { _, _ -> },
    onToggleReceiver: () -> Unit,
    onLoadInstalledApps: () -> Unit,
    onStartCloneSend: (String, RootCloneOptions) -> Unit,
    onPauseTransfer: () -> Unit = {},
    onResumeTransfer: () -> Unit = {},
    onCancelTransfer: () -> Unit,
    onOpenPhoneSwitchWizard: () -> Unit = {},
    ssaidInstalledApps: List<InstalledAppSsaidInfo> = emptyList(),
    ssaidBackups: List<AppSsaidBackupRecord> = emptyList(),
    isLoadingSsaidApps: Boolean = false,
    isLoadingSsaidBackups: Boolean = false,
    appSsaidJobState: AppSsaidJobState = AppSsaidJobState(),
    directAppStreamState: DirectAppStreamState = DirectAppStreamState(),
    remotePeerBackups: List<RemoteAppBackupEntry> = emptyList(),
    isLoadingRemotePeerBackups: Boolean = false,
    remotePeerBackupsSourceIp: String? = null,
    onRefreshSsaidApps: () -> Unit = {},
    onRefreshSsaidBackups: () -> Unit = {},
    onStartAppSsaidBackup: (List<InstalledAppSsaidInfo>, AppSsaidBackupOptions) -> Unit = { _, _ -> },
    onStartAppSsaidBackupAndSend: (List<InstalledAppSsaidInfo>, AppSsaidBackupOptions, DiscoveredDevice?) -> Unit = { _, _, _ -> },
    onStartZeroTempDirectAppStream: (String, String, List<InstalledAppSsaidInfo>, AppSsaidBackupOptions, Boolean) -> Unit = { _, _, _, _, _ -> },
    onFetchRemotePeerBackups: (String) -> Unit = {},
    onPullAndRestoreRemoteBackups: (String, String, List<RemoteAppBackupEntry>, AppSsaidRestoreOptions, Boolean) -> Unit = { _, _, _, _, _ -> },
    onPushSavedBackupsAndRestoreOnPeer: (String, String, List<AppSsaidBackupRecord>, Boolean, Boolean) -> Unit = { _, _, _, _, _ -> },
    onCancelDirectAppStream: () -> Unit = {},
    onToggleDirectAppStreamReceiver: () -> Unit = {},
    onSendSsaidBackupsToDevice: (List<AppSsaidBackupRecord>, DiscoveredDevice?) -> Unit = { _, _ -> },
    onStartAppSsaidRestore: (List<AppSsaidBackupRecord>, AppSsaidRestoreOptions) -> Unit = { _, _ -> },
    onCancelAppSsaidJob: () -> Unit = {},
    onDeleteAppSsaidBackup: (String) -> Unit = {},
    onQueueSsaidBackupsToSend: () -> Unit = {},
    onRebootDeviceForSsaid: () -> Unit = {},
    usbBackupDrives: List<ExternalUsbDrive> = emptyList(),
    selectedUsbBackupDrive: ExternalUsbDrive? = null,
    isScanningUsbDrives: Boolean = false,
    usbBackupSnapshots: List<ExternalBackupSnapshot> = emptyList(),
    isScanningUsbSnapshots: Boolean = false,
    usbBackupTransferState: ExternalUsbTransferState = ExternalUsbTransferState(),
    onRefreshUsbDrives: () -> Unit = {},
    onSelectUsbDrive: (ExternalUsbDrive) -> Unit = {},
    onEjectUsbDrive: (ExternalUsbDrive) -> Unit = {},
    onRefreshUsbSnapshots: () -> Unit = {},
    onStartExternalUsbBackup: (ExternalUsbDrive, ExternalUsbCloneOptions) -> Unit = { _, _ -> },
    onStartExternalUsbRestore: (ExternalUsbDrive, ExternalUsbRestoreSelection) -> Unit = { _, _ -> },
    onCancelExternalUsbTransfer: () -> Unit = {},
    onBackupAppsToUsbDrive: (ExternalUsbDrive, List<InstalledAppSsaidInfo>, AppSsaidBackupOptions) -> Unit = { _, _, _ -> },
    embeddedInTab: Boolean = true,
    rootTurboBuffersEnabled: Boolean = false,
    useRootInNormalMode: Boolean = false,
    onUpdateRootTurboEnabled: (Boolean) -> Unit = {},
    onUpdateUseRootInNormalMode: (Boolean) -> Unit = {},
    onBack: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    BackHandler(enabled = !embeddedInTab) { onBack() }

    var activeTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    var targetIp by rememberSaveable { mutableStateOf("") }
    var secondaryTargetIp by rememberSaveable { mutableStateOf("") }
    var manualConnectionOverride by rememberSaveable { mutableStateOf(false) }
    var showAdvancedSettings by rememberSaveable { mutableStateOf(false) }
    var includeInternalStorage by rememberSaveable { mutableStateOf(true) }
    var includeAndroidData by rememberSaveable { mutableStateOf(false) }
    var includeWhatsApp by rememberSaveable { mutableStateOf(true) }
    var skipExistingFiles by rememberSaveable { mutableStateOf(true) }
    var compressAppData by rememberSaveable { mutableStateOf(true) }
    var parallelStreams by rememberSaveable { mutableIntStateOf(4) }
    var selectedClonePaths by rememberSaveable { mutableStateOf(listOf<String>()) }
    var showClonePathBrowser by remember { mutableStateOf(false) }
    var showRemoteRestoreDialog by remember { mutableStateOf(false) }
    var showStorageCleanupDialog by remember { mutableStateOf(false) }
    var showDeltaDryRunDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!rootStatus.checked) {
            onRefreshDiagnostics()
        }
    }

    // Automatically keep connection targets and stream count synced to the fastest auto-detected link
    // (USB + Wi-Fi Dual-Path > Direct USB > Wi-Fi) unless the user manually edited IPs in Advanced Settings
    LaunchedEffect(
        autoConnectState.primaryIp,
        autoConnectState.secondaryIp,
        autoConnectState.recommendedStreams,
        manualConnectionOverride
    ) {
        if (!manualConnectionOverride) {
            targetIp = autoConnectState.primaryIp
            secondaryTargetIp = autoConnectState.secondaryIp
            parallelStreams = autoConnectState.recommendedStreams
        }
    }

    val effectiveTargetIp = if (manualConnectionOverride) targetIp else autoConnectState.primaryIp
    val effectiveSecondaryIp = if (manualConnectionOverride) secondaryTargetIp else autoConnectState.secondaryIp
    val effectiveStreams = if (manualConnectionOverride) parallelStreams else autoConnectState.recommendedStreams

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
                                    text = "Auto-Connect Phone Clone & App Backup",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = onAutoConnect,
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
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 4),
                            icon = {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_engine")
                        ) {
                            Text("Clone", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SegmentedButton(
                            selected = activeTab == 1,
                            onClick = { activeTab = 1 },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 4),
                            icon = {
                                Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_app_ssaid_backup")
                        ) {
                            Text("Apps", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SegmentedButton(
                            selected = activeTab == 2,
                            onClick = { activeTab = 2 },
                            shape = SegmentedButtonDefaults.itemShape(index = 2, count = 4),
                            icon = {
                                Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_usb_ssd")
                        ) {
                            Text("USB SSD", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SegmentedButton(
                            selected = activeTab == 3,
                            onClick = { activeTab = 3 },
                            shape = SegmentedButtonDefaults.itemShape(index = 3, count = 4),
                            icon = {
                                Icon(Icons.AutoMirrored.Rounded.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_guide")
                        ) {
                            Text("Guide", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                if (activeTab == 3) {
                    item {
                        RootTurboGuideSections()
                    }
                } else if (activeTab == 2) {
                    item {
                        ExternalUsbBackupSection(
                            rootGranted = rootStatus.isRootGranted,
                            usbDrives = usbBackupDrives,
                            selectedDrive = selectedUsbBackupDrive,
                            isScanningDrives = isScanningUsbDrives,
                            snapshots = usbBackupSnapshots,
                            isScanningSnapshots = isScanningUsbSnapshots,
                            transferState = usbBackupTransferState,
                            installedApps = ssaidInstalledApps,
                            isLoadingApps = isLoadingSsaidApps,
                            downloadsDir = downloadsDir,
                            storageRootDir = storageRootDir,
                            hasAllFilesAccess = hasAllFilesAccess,
                            onRefreshAccessCheck = onRefreshAccessCheck,
                            onRequestAllFilesAccess = onRequestAllFilesAccess,
                            onListRootDirectory = onListRootDirectory,
                            onRefreshDrives = onRefreshUsbDrives,
                            onSelectDrive = onSelectUsbDrive,
                            onEjectDrive = onEjectUsbDrive,
                            onRefreshSnapshots = onRefreshUsbSnapshots,
                            onRefreshApps = onRefreshSsaidApps,
                            onStartUsbBackup = onStartExternalUsbBackup,
                            onStartUsbRestore = onStartExternalUsbRestore,
                            onCancelTransfer = onCancelExternalUsbTransfer,
                            onRebootDevice = onRebootDeviceForSsaid
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                } else if (activeTab == 1) {
                    item {
                        AppSsaidBackupTabSection(
                            rootGranted = rootStatus.isRootGranted,
                            installedApps = ssaidInstalledApps,
                            backups = ssaidBackups,
                            isLoadingApps = isLoadingSsaidApps,
                            isLoadingBackups = isLoadingSsaidBackups,
                            jobState = appSsaidJobState,
                            directStreamState = directAppStreamState,
                            remotePeerBackups = remotePeerBackups,
                            isLoadingRemotePeerBackups = isLoadingRemotePeerBackups,
                            remotePeerBackupsSourceIp = remotePeerBackupsSourceIp,
                            localUsbIp = rootStatus.usbTetherIp,
                            autoConnectState = autoConnectState,
                            discoveredDevices = discoveredDevices,
                            onRefreshApps = onRefreshSsaidApps,
                            onRefreshBackups = onRefreshSsaidBackups,
                            onStartBackup = onStartAppSsaidBackup,
                            onStartBackupAndSend = onStartAppSsaidBackupAndSend,
                            onStartZeroTempDirectStream = onStartZeroTempDirectAppStream,
                            onFetchRemotePeerBackups = onFetchRemotePeerBackups,
                            onPullAndRestoreRemoteBackups = onPullAndRestoreRemoteBackups,
                            onPushSavedBackupsAndRestoreOnPeer = onPushSavedBackupsAndRestoreOnPeer,
                            onCancelDirectStream = onCancelDirectAppStream,
                            onToggleDirectStreamReceiver = onToggleDirectAppStreamReceiver,
                            onSendBackupsToDevice = onSendSsaidBackupsToDevice,
                            onStartRestore = onStartAppSsaidRestore,
                            onCancelJob = onCancelAppSsaidJob,
                            onDeleteBackup = onDeleteAppSsaidBackup,
                            onQueueBackupsToSend = onQueueSsaidBackupsToSend,
                            onRebootDevice = onRebootDeviceForSsaid,
                            usbDrives = usbBackupDrives,
                            onBackupToUsbDrive = onBackupAppsToUsbDrive,
                            healthItems = appRestoreHealthItems,
                            isRunningHealthCheck = isRunningAppHealthCheck,
                            onRunHealthCheck = onRunAppHealthCheck
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                } else {
                    // 0) Interrupted Clone Resume Card (shows automatically after cancel or reboot)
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

                    // 1) Zero-Touch Auto-Connect Status Banner (replaces manual Turbo, USB .1/.2 & Receiver steps)
                    item {
                        RootAutoConnectBannerCard(
                            autoState = autoConnectState,
                            rootStatus = rootStatus,
                            discoveredDevices = discoveredDevices,
                            isBusy = transferState.isRunning,
                            manualOverride = manualConnectionOverride,
                            onReconnect = onAutoConnect,
                            onOpenHardwareProfiler = onOpenHardwareProfiler,
                            onSelectPeer = { peer ->
                                manualConnectionOverride = false
                                onSelectAutoPeer(peer)
                            },
                            onRestoreUsbMtp = { onToggleDirectUsbNcm(false, true) }
                        )
                    }

                    // 1b) Compact Phone Switch Wizard Card (Contacts, SMS, Wi-Fi passwords & Wallpaper)
                    item {
                        Card(
                            onClick = onOpenPhoneSwitchWizard,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("root_phone_switch_card"),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                            ),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PhoneAndroid,
                                    contentDescription = "Open Phone Switch Wizard",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Phone Switch (Contacts, SMS, Wi-Fi & Wallpaper)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Migrate personal history, saved Wi-Fi passwords & banking alerts",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // 2) Live Progress Card (only shown when actively transferring, completed, failed, or cancelled)
                    val showLiveCard = transferState.isRunning ||
                        transferState.phase == RootClonePhase.COMPLETED ||
                        transferState.phase == RootClonePhase.FAILED ||
                        transferState.phase == RootClonePhase.CANCELLED
                    if (showLiveCard) {
                        item {
                            RootTurboLiveProgressCard(
                                state = transferState,
                                verificationReport = cloneVerificationReport,
                                isVerifying = isVerifyingClone,
                                onVerifyIntegrity = onVerifyCloneIntegrity,
                                onPause = onPauseTransfer,
                                onResume = onResumeTransfer,
                                onCancel = onCancelTransfer
                            )
                        }
                    }

                    // 3) Simple "Select What to Clone" Card (folders, media, WhatsApp, and one-tap Start Cloning)
                    val currentOptions = RootCloneOptions(
                        includeInternalStorage = includeInternalStorage,
                        includeAndroidDataAndObb = includeAndroidData,
                        includeWhatsAppFull = includeWhatsApp,
                        selectedAppPackages = emptyList(),
                        selectedPaths = selectedClonePaths,
                        skipExistingFiles = skipExistingFiles,
                        compressAppData = compressAppData,
                        parallelStreams = effectiveStreams,
                        secondaryTargetIp = effectiveSecondaryIp
                    )
                    item {
                        SimpleCloneSelectorCard(
                            rootGranted = rootStatus.isRootGranted,
                            isBusy = transferState.isRunning,
                            autoState = autoConnectState,
                            effectiveTargetIp = effectiveTargetIp,
                            effectiveSecondaryIp = effectiveSecondaryIp,
                            skipExistingFiles = skipExistingFiles,
                            includeInternalStorage = includeInternalStorage,
                            onIncludeInternalStorageChange = { includeInternalStorage = it },
                            includeAndroidData = includeAndroidData,
                            onIncludeAndroidDataChange = { includeAndroidData = it },
                            includeWhatsApp = includeWhatsApp,
                            onIncludeWhatsAppChange = { includeWhatsApp = it },
                            onOpenAppBackupTab = { activeTab = 1 },
                            selectedClonePaths = selectedClonePaths,
                            onOpenPathPicker = { showClonePathBrowser = true },
                            onClearSelectedPaths = { selectedClonePaths = emptyList() },
                            sizeBreakdown = cloneSizeBreakdown,
                            isCalculatingSize = isCalculatingCloneSize,
                            onCalculateSizeAndSpace = {
                                onEstimateCloneSize(effectiveTargetIp, currentOptions)
                            },
                            storageCleanupResult = storageCleanupResult,
                            isScanningCleanup = isScanningCleanup,
                            onOpenStorageCleaner = {
                                showStorageCleanupDialog = true
                                if (storageCleanupResult == null && !isScanningCleanup) {
                                    onScanStorageCleanup()
                                }
                            },
                            isRunningDeltaPreview = isRunningDeltaDryRun,
                            onOpenDeltaPreview = {
                                showDeltaDryRunDialog = true
                                onRunDeltaDryRun(effectiveTargetIp, currentOptions)
                            },
                            onStartClone = {
                                onStartCloneSend(effectiveTargetIp, currentOptions)
                            }
                        )
                    }

                    // 3b) Restore Selective Folders & Files from 2nd Phone (Remote Pull & Restore)
                    if (onListRemoteRootDirectory != null) {
                        item {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("root_remote_selective_restore_card"),
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surface
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Restore,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Restore Selective Folders & Files from 2nd Phone",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "Browse your 2nd phone's /LocalPulse clone or Internal Storage (Photos, WhatsApp, Android/data) and restore only selected items.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = { showRemoteRestoreDialog = true },
                                        enabled = rootStatus.isRootGranted && !transferState.isRunning,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("open_remote_root_restore_button"),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Browse & Restore from 2nd Phone")
                                    }
                                    OutlinedButton(
                                        onClick = onRepairStoragePermissions,
                                        enabled = rootStatus.isRootGranted && !transferState.isRunning && !isRepairingStoragePermissions,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("repair_restored_permissions_button"),
                                        shape = RoundedCornerShape(14.dp)
                                    ) {
                                        if (isRepairingStoragePermissions) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text("Repairing Folder Permissions...")
                                        } else {
                                            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Fix Restored Folder Permissions")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 4) Received Files Restore Card (shown directly only when cloned data already exists on this phone)
                    val hasReceivedCloneData = localPulseRestoreStatus.exists && localPulseRestoreStatus.totalFiles > 0
                    if (hasReceivedCloneData) {
                        item {
                            LocalPulseRestoreCard(
                                rootGranted = rootStatus.isRootGranted,
                                folderStatus = localPulseRestoreStatus,
                                isRestoring = isRestoringLocalPulse,
                                onRefreshStatus = onRefreshLocalPulseRestoreStatus,
                                onRestore = onRestoreFromLocalPulse
                            )
                        }
                    }

                    // 5) Collapsed "Advanced Settings & Diagnostics" Accordion for Power Users
                    item {
                        AdvancedRootSettingsDrawer(
                            expanded = showAdvancedSettings,
                            onToggleExpanded = { showAdvancedSettings = !showAdvancedSettings },
                            rootStatus = rootStatus,
                            isCheckingRoot = isCheckingRoot,
                            transferState = transferState,
                            targetIp = effectiveTargetIp,
                            secondaryTargetIp = effectiveSecondaryIp,
                            manualOverride = manualConnectionOverride,
                            onTargetIpChange = {
                                manualConnectionOverride = true
                                targetIp = it
                            },
                            onSecondaryTargetIpChange = {
                                manualConnectionOverride = true
                                secondaryTargetIp = it
                            },
                            onResetToAuto = {
                                manualConnectionOverride = false
                                targetIp = autoConnectState.primaryIp
                                secondaryTargetIp = autoConnectState.secondaryIp
                                parallelStreams = autoConnectState.recommendedStreams
                                onAutoConnect()
                            },
                            skipExistingFiles = skipExistingFiles,
                            onSkipExistingFilesChange = { skipExistingFiles = it },
                            compressAppData = compressAppData,
                            onCompressAppDataChange = { compressAppData = it },
                            parallelStreams = effectiveStreams,
                            onParallelStreamsChange = {
                                manualConnectionOverride = true
                                parallelStreams = it
                            },
                            rootTurboBuffersEnabled = rootTurboBuffersEnabled,
                            useRootInNormalMode = useRootInNormalMode,
                            onUpdateRootTurboEnabled = onUpdateRootTurboEnabled,
                            onUpdateUseRootInNormalMode = onUpdateUseRootInNormalMode,
                            onRefreshDiagnostics = onAutoConnect,
                            onApplyKernelTurbo = onApplyKernelTurbo,
                            onToggleUsbTethering = onToggleUsbTethering,
                            onToggleDirectUsbNcm = onToggleDirectUsbNcm,
                            onToggleReceiver = onToggleReceiver,
                            onOpenGuide = { activeTab = 3 },
                            showRestoreCardInside = !hasReceivedCloneData,
                            localPulseRestoreStatus = localPulseRestoreStatus,
                            isRestoringLocalPulse = isRestoringLocalPulse,
                            onRefreshLocalPulseRestoreStatus = onRefreshLocalPulseRestoreStatus,
                            onRestoreFromLocalPulse = onRestoreFromLocalPulse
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

    if (showDeltaDryRunDialog) {
        val dryRunOpts = RootCloneOptions(
            includeInternalStorage = includeInternalStorage,
            includeAndroidDataAndObb = includeAndroidData,
            includeWhatsAppFull = includeWhatsApp,
            selectedAppPackages = emptyList(),
            selectedPaths = selectedClonePaths,
            skipExistingFiles = skipExistingFiles,
            compressAppData = compressAppData,
            parallelStreams = effectiveStreams,
            secondaryTargetIp = effectiveSecondaryIp
        )
        DeltaDryRunDialog(
            report = deltaDryRunReport,
            isScanning = isRunningDeltaDryRun,
            errorMessage = deltaDryRunError,
            onRescan = { onRunDeltaDryRun(effectiveTargetIp, dryRunOpts) },
            onStartCloneNow = {
                showDeltaDryRunDialog = false
                onStartCloneSend(effectiveTargetIp, dryRunOpts)
            },
            onDismiss = {
                showDeltaDryRunDialog = false
                onClearDeltaDryRun()
            }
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

    if (showRemoteRestoreDialog && onListRemoteRootDirectory != null) {
        RemoteRootRestoreDialog(
            initialPeerIp = effectiveTargetIp,
            discoveredDevices = discoveredDevices,
            onListRemoteRootDirectory = onListRemoteRootDirectory,
            onStartSelectiveRestore = { sourceIp, sourceAlias, paths, restoreLive, skipExisting ->
                onStartSelectivePullFromPeer(
                    sourceIp,
                    sourceAlias,
                    paths,
                    restoreLive,
                    skipExisting,
                    compressAppData
                )
            },
            onDismiss = { showRemoteRestoreDialog = false }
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
                        text = "8 MB Root Turbo Socket Buffers",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Expands TCP buffers to 8 MB (16 MB kernel window) for USB 3.2 and Wi-Fi 6",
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
    onToggleDirectUsbNcm: (Boolean, Boolean) -> Unit,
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
                                val mtuSuffix = if (status.usbLinkMtu > 1500) " • MTU ${status.usbLinkMtu}" else ""
                                val modeTag = if (status.usbDirectNcmActive) "Direct NCM" else "USB Link"
                                "$modeTag: ${status.usbTetherIp} (${status.usbTetherInterface})$mtuSuffix"
                            } else {
                                "USB Link: Not connected (use Direct NCM below)"
                            },
                            style = MonoMetricStyle,
                            color = if (status.usbTetherIp != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (!status.usbLinkModeLabel.isNullOrBlank()) {
                        Text(
                            text = "USB Mode: ${status.usbLinkModeLabel}",
                            style = MonoMetricStyle,
                            color = if (status.usbDirectNcmActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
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
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Direct USB NCM / RNDIS Link (No Tethering)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        val roleHint = when (status.usbDataRole) {
                            "device" -> "USB Role: Device (Gadget) — tap USB .1 here first, then USB .2 on the other device."
                            "host" -> "USB Role: Host (OTG) — tap USB .1 on the other device first, then USB .2 here."
                            else -> "Private 192.168.77.x P2P link + Jumbo MTU (zero TetheringManager/NAT). Tap USB .1 on Device, then USB .2 on Host."
                        }
                        Text(
                            text = roleHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (status.usbDirectNcmActive) {
                            FilledTonalButton(
                                onClick = { onToggleDirectUsbNcm(false, true) },
                                enabled = !isChecking,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("disable_direct_usb_ncm_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Rounded.Cable, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Disable Direct USB Link (Restore MTP)")
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { onToggleDirectUsbNcm(true, true) },
                                    enabled = !isChecking,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("enable_direct_usb_ncm_primary_button"),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text("USB .1 (Phone)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = { onToggleDirectUsbNcm(true, false) },
                                    enabled = !isChecking,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("enable_direct_usb_ncm_secondary_button"),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text("USB .2 (Peer)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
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
    var expanded by rememberSaveable { mutableStateOf(false) }
    val showBody = expanded || isRestoring
    var restoreAndroidData by rememberSaveable { mutableStateOf(true) }
    var restoreWhatsApp by rememberSaveable { mutableStateOf(true) }
    var restoreUserFolders by rememberSaveable { mutableStateOf(true) }
    var installBackedUpApks by rememberSaveable { mutableStateOf(true) }

    val collapsedSummary = if (folderStatus.exists) {
        "${folderStatus.totalFiles} file(s) • ${NetworkUtils.formatBytes(folderStatus.totalBytes)} ready in /LocalPulse"
    } else {
        "Move received /LocalPulse folders into live paths & fix UID/SELinux"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("localpulse_restore_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (folderStatus.exists) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("localpulse_restore_card_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Restore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "One-Tap Restore From LocalPulse/",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = collapsedSummary,
                            style = if (folderStatus.exists) MonoMetricStyle else MaterialTheme.typography.bodySmall,
                            color = if (folderStatus.exists) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Icon(
                    imageVector = if (showBody) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (showBody) "Collapse One-Tap Restore" else "Expand One-Tap Restore",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = showBody,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Restores Android/data, OBB, WhatsApp & folders from /LocalPulse and repairs UID + SELinux contexts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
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
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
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
                                    text = "Status: /Internal Storage/LocalPulse not yet populated (tap Refresh after receiving a clone)",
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
                    CloneOptionCheckboxRow(
                        checked = installBackedUpApks,
                        onCheckedChange = { installBackedUpApks = it },
                        title = "Install Backed-Up App APKs (/LocalPulse/AppBackups & /Apps)",
                        subtitle = "Silently installs base & split APKs via pm install-create before restoring data",
                        testTag = "checkbox_restore_install_apks"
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
                        enabled = rootGranted && !isRestoring && (restoreAndroidData || restoreWhatsApp || restoreUserFolders || installBackedUpApks),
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
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RootAutoConnectBannerCard(
    autoState: RootAutoConnectState,
    rootStatus: RootEnvironmentStatus,
    discoveredDevices: List<DiscoveredDevice>,
    isBusy: Boolean,
    manualOverride: Boolean,
    onReconnect: () -> Unit,
    onOpenHardwareProfiler: () -> Unit = {},
    onSelectPeer: (DiscoveredDevice) -> Unit,
    onRestoreUsbMtp: () -> Unit
) {
    val isConnected = autoState.mode == AutoLinkMode.DUAL_PATH ||
        autoState.mode == AutoLinkMode.USB_DIRECT ||
        autoState.mode == AutoLinkMode.WIFI_ONLY
    val isError = autoState.mode == AutoLinkMode.NO_ROOT

    val accentColor = when {
        isError -> MaterialTheme.colorScheme.error
        autoState.mode == AutoLinkMode.DUAL_PATH -> MaterialTheme.colorScheme.primary
        isConnected -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.secondary
    }
    val gradientStart = accentColor.copy(alpha = 0.14f)
    val gradientEnd = MaterialTheme.colorScheme.surface

    val uniqueWifiPeers = remember(discoveredDevices) {
        discoveredDevices
            .filter { !it.ip.startsWith("192.168.77.") }
            .distinctBy { it.fingerprint }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("root_auto_connect_card"),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.2.dp, accentColor.copy(alpha = if (isConnected) 0.5f else 0.3f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(gradientStart, gradientEnd)))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accentColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (autoState.isConfiguring && !isConnected) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor
                        )
                    } else {
                        val statusIcon = when (autoState.mode) {
                            AutoLinkMode.DUAL_PATH -> Icons.Rounded.Bolt
                            AutoLinkMode.USB_DIRECT -> Icons.Rounded.Cable
                            AutoLinkMode.WIFI_ONLY -> Icons.Rounded.Wifi
                            AutoLinkMode.NO_ROOT -> Icons.Rounded.Warning
                            AutoLinkMode.SEARCHING -> Icons.Rounded.RocketLaunch
                        }
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (manualOverride) "Manual Connection Override" else autoState.statusHeadline,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = autoState.statusDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                FilledTonalButton(
                    onClick = onReconnect,
                    enabled = !isBusy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("root_auto_reconnect_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (autoState.isConfiguring) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Reconnect", modifier = Modifier.size(18.dp))
                    }
                }
            }

            if (rootStatus.isRootGranted) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (autoState.usbReady) {
                        AutoStatusPill(
                            icon = Icons.Rounded.Cable,
                            label = autoState.usbSpeedBadge ?: "Direct USB",
                            active = true
                        )
                    }
                    if (autoState.wifiReady) {
                        AutoStatusPill(
                            icon = Icons.Rounded.Wifi,
                            label = "Wi-Fi Ready",
                            active = true
                        )
                    }
                    if (autoState.kernelTurboReady) {
                        AutoStatusPill(
                            icon = Icons.Rounded.Speed,
                            label = "Turbo Auto-Tuned",
                            active = true
                        )
                    }
                    if (autoState.receiversArmed) {
                        AutoStatusPill(
                            icon = Icons.Rounded.CheckCircle,
                            label = "Auto-Receive Ready",
                            active = true
                        )
                    }
                    if (isConnected || discoveredDevices.isNotEmpty()) {
                        AssistChip(
                            onClick = onOpenHardwareProfiler,
                            label = { Text("Speed Profiler") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(15.dp))
                            },
                            modifier = Modifier.testTag("root_hub_hardware_profiler_chip")
                        )
                    }
                    if (rootStatus.usbDirectNcmActive && !isBusy) {
                        AssistChip(
                            onClick = onRestoreUsbMtp,
                            label = { Text("Restore USB MTP") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Cable, contentDescription = null, modifier = Modifier.size(15.dp))
                            },
                            modifier = Modifier.testTag("auto_restore_usb_mtp_chip")
                        )
                    }
                }
            }

            // If 2+ devices are found on Wi-Fi, let user tap a clean device name (no raw IPs)
            if (uniqueWifiPeers.size > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Switch 2nd Phone",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(uniqueWifiPeers, key = { it.fingerprint }) { peer ->
                            val isSelected = autoState.peerName == peer.alias ||
                                autoState.primaryIp == peer.ip ||
                                autoState.secondaryIp == peer.ip
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectPeer(peer) },
                                label = { Text(peer.alias) },
                                leadingIcon = if (isSelected) {
                                    { Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoStatusPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SimpleCloneSelectorCard(
    rootGranted: Boolean,
    isBusy: Boolean,
    autoState: RootAutoConnectState,
    effectiveTargetIp: String,
    effectiveSecondaryIp: String,
    skipExistingFiles: Boolean,
    includeInternalStorage: Boolean,
    onIncludeInternalStorageChange: (Boolean) -> Unit,
    includeAndroidData: Boolean,
    onIncludeAndroidDataChange: (Boolean) -> Unit,
    includeWhatsApp: Boolean,
    onIncludeWhatsAppChange: (Boolean) -> Unit,
    onOpenAppBackupTab: () -> Unit = {},
    selectedClonePaths: List<String>,
    onOpenPathPicker: () -> Unit,
    onClearSelectedPaths: () -> Unit,
    sizeBreakdown: CloneSizeBreakdown? = null,
    isCalculatingSize: Boolean = false,
    onCalculateSizeAndSpace: () -> Unit = {},
    storageCleanupResult: StorageCleanupScanResult? = null,
    isScanningCleanup: Boolean = false,
    onOpenStorageCleaner: () -> Unit = {},
    isRunningDeltaPreview: Boolean = false,
    onOpenDeltaPreview: () -> Unit = {},
    onStartClone: () -> Unit
) {
    val hasSelection = includeInternalStorage || includeAndroidData || includeWhatsApp || selectedClonePaths.isNotEmpty()
    val canStart = rootGranted && !isBusy && effectiveTargetIp.isNotBlank() && hasSelection
    val isDualPathReady = effectiveTargetIp.isNotBlank() &&
        effectiveSecondaryIp.isNotBlank() &&
        effectiveTargetIp.trim() != effectiveSecondaryIp.trim()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("root_simple_clone_card"),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Select What to Clone",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            CloneOptionCheckboxRow(
                checked = includeInternalStorage,
                onCheckedChange = onIncludeInternalStorageChange,
                title = "Internal Storage (Photos, Downloads & Files)",
                subtitle = "All user folders — skips system caches & thumbnails automatically",
                testTag = "checkbox_clone_storage"
            )
            CloneOptionCheckboxRow(
                checked = includeWhatsApp,
                onCheckedChange = onIncludeWhatsAppChange,
                title = "WhatsApp Media & Local Backups",
                subtitle = "Clones WhatsApp chats, databases & media cleanly into LocalPulse/",
                testTag = "checkbox_clone_whatsapp"
            )
            CloneOptionCheckboxRow(
                checked = includeAndroidData,
                onCheckedChange = onIncludeAndroidDataChange,
                title = "Full Android/data & OBB (Optional)",
                subtitle = "Only check if you need the entire Android folder; for single apps use App Backup",
                testTag = "checkbox_clone_android_data"
            )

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
                    if (selectedClonePaths.isNotEmpty()) "Picked Folders & Files (${selectedClonePaths.size})"
                    else "Pick Specific Folders or Files"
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
                                    text = "+${selectedClonePaths.size - 3} more item(s)",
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

            // Selective App Backups (with Android folder + SSAID) live in the dedicated App Backup tab
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "Need Specific Apps + SSAID?",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Stream or restore individual apps with their data, permissions & SSAID.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = onOpenAppBackupTab,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .testTag("clone_jump_to_app_backup_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("App Backup", maxLines = 1)
                    }
                }
            }

            // Compact Utility Actions Row (Cleaner + Size Check + Delta Diff Preview)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenStorageCleaner,
                    enabled = rootGranted && !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("open_storage_cleaner_button"),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    val cleanerLabel = when {
                        isScanningCleanup -> "Scan..."
                        storageCleanupResult != null && storageCleanupResult.items.isNotEmpty() ->
                            "Clean (${NetworkUtils.formatBytes(storageCleanupResult.totalReclaimableBytes)})"
                        else -> "Junk"
                    }
                    Text(cleanerLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                FilledTonalButton(
                    onClick = onCalculateSizeAndSpace,
                    enabled = rootGranted && !isBusy && !isCalculatingSize,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("calculate_pre_clone_size_button"),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    if (isCalculatingSize) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(15.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (isCalculatingSize) "Check..." else "Size",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FilledTonalButton(
                    onClick = onOpenDeltaPreview,
                    enabled = canStart && !isRunningDeltaPreview,
                    modifier = Modifier
                        .weight(1.15f)
                        .heightIn(min = 48.dp)
                        .testTag("open_delta_dry_run_preview_button"),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    if (isRunningDeltaPreview) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Difference, contentDescription = null, modifier = Modifier.size(15.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (isRunningDeltaPreview) "Diff..." else "Delta Diff",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Compact Pre-Clone Size Breakdown (only shown once calculated)
            if (sizeBreakdown != null) {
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
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Estimated Total: ${NetworkUtils.formatBytes(sizeBreakdown.totalSelectedBytes)}",
                            style = MonoHeaderStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (includeInternalStorage) {
                            Text("• Internal Storage: ${NetworkUtils.formatBytes(sizeBreakdown.internalStorageBytes)}", style = MonoMetricStyle)
                        }
                        if (includeWhatsApp) {
                            Text("• WhatsApp: ${NetworkUtils.formatBytes(sizeBreakdown.whatsAppBytes + sizeBreakdown.selectedAppsBytes)}", style = MonoMetricStyle)
                        }
                        if (includeAndroidData) {
                            Text("• Android/data & OBB: ${NetworkUtils.formatBytes(sizeBreakdown.androidDataObbBytes)}", style = MonoMetricStyle)
                        }
                        if (selectedClonePaths.isNotEmpty()) {
                            Text("• Picked Paths (${selectedClonePaths.size}): ${NetworkUtils.formatBytes(sizeBreakdown.selectedPathsBytes)}", style = MonoMetricStyle)
                        }
                        val rxFree = sizeBreakdown.receiverFreeSpaceBytes
                        if (rxFree != null && rxFree > 0L) {
                            val enough = sizeBreakdown.hasEnoughReceiverSpace
                            Text(
                                text = if (enough) {
                                    "✓ 2nd Phone Free Space: ${NetworkUtils.formatBytes(rxFree)} — Plenty of room"
                                } else {
                                    "⚠ 2nd Phone Free Space: ${NetworkUtils.formatBytes(rxFree)} — Not enough space"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (enough) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            if (skipExistingFiles) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FastForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Delta Sync ON — skips already-copied files if resumed or repeated",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = onStartClone,
                enabled = canStart,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                border = if (!canStart) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .testTag("start_root_clone_button"),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Rounded.RocketLaunch, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                val ctaLabel = when {
                    !rootGranted -> "Grant Root Access to Clone"
                    !hasSelection -> "Select Folders or Files Above"
                    effectiveTargetIp.isBlank() -> "Waiting for 2nd Phone..."
                    isDualPathReady -> "Start Cloning (USB + Wi-Fi Dual-Path)"
                    autoState.mode == AutoLinkMode.USB_DIRECT -> "Start Cloning (Direct USB)"
                    autoState.mode == AutoLinkMode.WIFI_ONLY -> "Start Cloning (Wi-Fi)"
                    else -> "Start Cloning"
                }
                Text(ctaLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedRootSettingsDrawer(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    rootStatus: RootEnvironmentStatus,
    isCheckingRoot: Boolean,
    transferState: RootTurboTransferState,
    targetIp: String,
    secondaryTargetIp: String,
    manualOverride: Boolean,
    onTargetIpChange: (String) -> Unit,
    onSecondaryTargetIpChange: (String) -> Unit,
    onResetToAuto: () -> Unit,
    skipExistingFiles: Boolean,
    onSkipExistingFilesChange: (Boolean) -> Unit,
    compressAppData: Boolean,
    onCompressAppDataChange: (Boolean) -> Unit,
    parallelStreams: Int,
    onParallelStreamsChange: (Int) -> Unit,
    rootTurboBuffersEnabled: Boolean,
    useRootInNormalMode: Boolean,
    onUpdateRootTurboEnabled: (Boolean) -> Unit,
    onUpdateUseRootInNormalMode: (Boolean) -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onApplyKernelTurbo: () -> Unit,
    onToggleUsbTethering: (Boolean) -> Unit,
    onToggleDirectUsbNcm: (Boolean, Boolean) -> Unit,
    onToggleReceiver: () -> Unit,
    onOpenGuide: () -> Unit,
    showRestoreCardInside: Boolean,
    localPulseRestoreStatus: LocalPulseFolderStatus,
    isRestoringLocalPulse: Boolean,
    onRefreshLocalPulseRestoreStatus: () -> Unit,
    onRestoreFromLocalPulse: (Boolean, Boolean, Boolean, Boolean) -> Unit
) {
    val isDualPathReady = targetIp.isNotBlank() &&
        secondaryTargetIp.isNotBlank() &&
        targetIp.trim() != secondaryTargetIp.trim()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("root_advanced_settings_toggle"),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Advanced Settings & Diagnostics",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Manual IPs, USB .1/.2 override, streams, Kernel Turbo & Receiver toggle",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse advanced settings" else "Expand advanced settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Manual IP & Stream Override Card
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
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Manual Link & Stream Override",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (manualOverride) {
                                TextButton(
                                    onClick = onResetToAuto,
                                    modifier = Modifier.testTag("reset_auto_connect_button")
                                ) {
                                    Text("Reset to Auto")
                                }
                            }
                        }

                        OutlinedTextField(
                            value = targetIp,
                            onValueChange = onTargetIpChange,
                            label = { Text("Primary Target IP (Auto-filled)") },
                            placeholder = { Text("e.g., 192.168.77.2") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("root_target_ip_input")
                        )

                        OutlinedTextField(
                            value = secondaryTargetIp,
                            onValueChange = onSecondaryTargetIpChange,
                            label = { Text("2nd Link IP for Dual-Path (Optional)") },
                            placeholder = { Text("e.g., 192.168.1.45") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("root_secondary_ip_input")
                        )

                        CloneOptionCheckboxRow(
                            checked = skipExistingFiles,
                            onCheckedChange = onSkipExistingFilesChange,
                            title = "Skip Existing Identical Files (Delta Sync)",
                            subtitle = "Resumes cancelled transfers & skips unchanged files",
                            testTag = "checkbox_skip_existing"
                        )
                        CloneOptionCheckboxRow(
                            checked = compressAppData,
                            onCheckedChange = onCompressAppDataChange,
                            title = "Fast Compression (App Data & DBs)",
                            subtitle = "Deflate on SQLite/XML only (photos/videos stay raw)",
                            testTag = "checkbox_compress_data"
                        )

                        Text(
                            text = if (isDualPathReady) {
                                "Dual-Path Streams ($parallelStreams total)"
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
                                    else -> "${count}x"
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
                }

                RootDiagnosticsCard(
                    status = rootStatus,
                    isChecking = isCheckingRoot,
                    onRefresh = onRefreshDiagnostics,
                    onApplyKernelTurbo = onApplyKernelTurbo,
                    onToggleUsbTethering = onToggleUsbTethering,
                    onToggleDirectUsbNcm = onToggleDirectUsbNcm,
                    onOpenGuide = onOpenGuide
                )

                RootReceiverCard(
                    status = rootStatus,
                    transferState = transferState,
                    onToggleReceiver = onToggleReceiver
                )

                RootTransferOptionsCard(
                    rootTurboBuffersEnabled = rootTurboBuffersEnabled,
                    useRootInNormalMode = useRootInNormalMode,
                    onUpdateRootTurboEnabled = onUpdateRootTurboEnabled,
                    onUpdateUseRootInNormalMode = onUpdateUseRootInNormalMode
                )

                if (showRestoreCardInside) {
                    LocalPulseRestoreCard(
                        rootGranted = rootStatus.isRootGranted,
                        folderStatus = localPulseRestoreStatus,
                        isRestoring = isRestoringLocalPulse,
                        onRefreshStatus = onRefreshLocalPulseRestoreStatus,
                        onRestore = onRestoreFromLocalPulse
                    )
                }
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
    onPause: () -> Unit = {},
    onResume: () -> Unit = {},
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
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Text(
                        text = state.phase.name.replace('_', ' '),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                if (state.isRunning) {
                    Text(
                        text = "${NetworkUtils.formatSpeed(state.bytesPerSecond)} ($rateBadge)",
                        style = MonoMetricStyle,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                } else if (state.phase == RootClonePhase.COMPLETED) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Completed",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (state.isRunning && state.isMultipathActive && state.secondaryLinkLabel.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("root_per_link_speed_meter")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.primaryLinkLabel.ifBlank { "Primary Link" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = NetworkUtils.formatSpeed(state.primaryLinkSpeedBps),
                                style = MonoMetricStyle,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.End
                        ) {
                            Text(
                                text = state.secondaryLinkLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = NetworkUtils.formatSpeed(state.secondaryLinkSpeedBps),
                                style = MonoMetricStyle,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1
                            )
                        }
                    }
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

            if (state.activeStreamsCount > 1 || state.isMultipathActive || state.skippedFilesCount > 0 || state.compressionSavedBytes > 0L || state.boostActive || state.zeroForkDirectActive) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (state.zeroForkDirectActive) {
                        AssistChip(
                            onClick = {},
                            label = { Text("Zero-Fork Direct") },
                            leadingIcon = {
                                Icon(Icons.Rounded.RocketLaunch, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.isSending) {
                        FilledTonalButton(
                            onClick = if (state.isPaused) onResume else onPause,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("pause_resume_root_transfer_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = if (state.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.isPaused) "Resume" else "Pause")
                        }
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("cancel_root_transfer_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel Stream")
                    }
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


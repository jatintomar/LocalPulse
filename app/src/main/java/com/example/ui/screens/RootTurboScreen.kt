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
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.DiscoveredDevice
import com.example.network.NetworkUtils
import com.example.root.InstalledAppItem
import com.example.root.RootCloneCheckpoint
import com.example.root.RootCloneOptions
import com.example.root.RootClonePhase
import com.example.root.RootDirEntry
import com.example.root.RootEnvironmentStatus
import com.example.root.RootTurboStreamEngine
import com.example.root.RootTurboTransferState
import com.example.ui.components.LocalFolderBrowserDialog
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
    onBack: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() }
) {
    BackHandler { onBack() }

    var activeTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var targetIp by rememberSaveable { mutableStateOf("") }
    var secondaryTargetIp by rememberSaveable { mutableStateOf("") }
    var includeInternalStorage by rememberSaveable { mutableStateOf(true) }
    var includeAndroidData by rememberSaveable { mutableStateOf(true) }
    var includeWhatsApp by rememberSaveable { mutableStateOf(true) }
    var skipExistingFiles by rememberSaveable { mutableStateOf(true) }
    var compressAppData by rememberSaveable { mutableStateOf(true) }
    var parallelStreams by rememberSaveable { mutableIntStateOf(2) }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedClonePaths by rememberSaveable { mutableStateOf(listOf<String>()) }
    var showAppPickerDialog by remember { mutableStateOf(false) }
    var showClonePathBrowser by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!rootStatus.checked) {
            onRefreshDiagnostics()
        }
    }

    // Auto-prefer USB 3.2 peer IP when available
    LaunchedEffect(discoveredDevices, rootStatus.usbTetherIp) {
        if (discoveredDevices.isNotEmpty()) {
            val usbPrefix = rootStatus.usbTetherIp?.substringBeforeLast('.')
            val usbPeer = if (usbPrefix != null) {
                discoveredDevices.firstOrNull { it.ip.startsWith("$usbPrefix.") }
            } else null
            if (targetIp.isBlank()) {
                targetIp = (usbPeer ?: discoveredDevices.first()).ip
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Root Turbo & Device Clone",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Optional • USB 3.2 Gen 1 & Wi-Fi 6 Zero-FUSE Engine",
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = activeTab == 0,
                            onClick = { activeTab = 0 },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            icon = {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_engine")
                        ) {
                            Text("Turbo & Clone")
                        }
                        SegmentedButton(
                            selected = activeTab == 1,
                            onClick = { activeTab = 1 },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            icon = {
                                Icon(Icons.Rounded.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("root_tab_guide")
                        ) {
                            Text("Setup Guide")
                        }
                    }
                }

                if (activeTab == 1) {
                    item {
                        RootTurboGuideSections()
                    }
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
                            onOpenGuide = { activeTab = 1 }
                        )
                    }

                    // 2) Live Pipeline Status Card (when running, armed, completed, or failed)
                    if (transferState.phase != RootClonePhase.IDLE || transferState.recentLogs.isNotEmpty()) {
                        item {
                            RootTurboLiveProgressCard(
                                state = transferState,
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

                    // 4) Full Phone -> Tablet Clone Sender Card
                    item {
                        RootCloneSenderCard(
                            rootGranted = rootStatus.isRootGranted,
                            isBusy = transferState.isRunning,
                            targetIp = targetIp,
                            onTargetIpChange = { targetIp = it },
                            secondaryTargetIp = secondaryTargetIp,
                            onSecondaryTargetIpChange = { secondaryTargetIp = it },
                            usbTetherIp = rootStatus.usbTetherIp,
                            discoveredDevices = discoveredDevices,
                            includeInternalStorage = includeInternalStorage,
                            onIncludeInternalStorageChange = { includeInternalStorage = it },
                            includeAndroidData = includeAndroidData,
                            onIncludeAndroidDataChange = { includeAndroidData = it },
                            includeWhatsApp = includeWhatsApp,
                            onIncludeWhatsAppChange = { includeWhatsApp = it },
                            skipExistingFiles = skipExistingFiles,
                            onSkipExistingFilesChange = { skipExistingFiles = it },
                            compressAppData = compressAppData,
                            onCompressAppDataChange = { compressAppData = it },
                            parallelStreams = parallelStreams,
                            onParallelStreamsChange = { parallelStreams = it },
                            selectedAppCount = selectedPackages.size,
                            onOpenAppPicker = {
                                onLoadInstalledApps()
                                showAppPickerDialog = true
                            },
                            selectedClonePaths = selectedClonePaths,
                            onOpenPathPicker = { showClonePathBrowser = true },
                            onClearSelectedPaths = { selectedClonePaths = emptyList() },
                            onStartClone = {
                                onStartCloneSend(
                                    targetIp,
                                    RootCloneOptions(
                                        includeInternalStorage = includeInternalStorage,
                                        includeAndroidDataAndObb = includeAndroidData,
                                        includeWhatsAppFull = includeWhatsApp,
                                        selectedAppPackages = selectedPackages.toList(),
                                        selectedPaths = selectedClonePaths,
                                        skipExistingFiles = skipExistingFiles,
                                        compressAppData = compressAppData,
                                        parallelStreams = parallelStreams,
                                        secondaryTargetIp = secondaryTargetIp
                                    )
                                )
                            }
                        )
                    }

                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    if (showAppPickerDialog) {
        InstalledAppsPickerDialog(
            apps = installedApps,
            isLoading = isLoadingApps,
            selectedPackages = selectedPackages,
            onTogglePackage = { pkg ->
                selectedPackages = if (selectedPackages.contains(pkg)) {
                    selectedPackages - pkg
                } else {
                    selectedPackages + pkg
                }
            },
            onSelectAll = { selectedPackages = installedApps.map { it.packageName }.toSet() },
            onClearAll = { selectedPackages = emptySet() },
            onDismiss = { showAppPickerDialog = false }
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
    discoveredDevices: List<DiscoveredDevice>,
    includeInternalStorage: Boolean,
    onIncludeInternalStorageChange: (Boolean) -> Unit,
    includeAndroidData: Boolean,
    onIncludeAndroidDataChange: (Boolean) -> Unit,
    includeWhatsApp: Boolean,
    onIncludeWhatsAppChange: (Boolean) -> Unit,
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
    onStartClone: () -> Unit
) {
    val canStart = rootGranted && !isBusy && targetIp.isNotBlank() &&
        (includeInternalStorage || includeAndroidData || includeWhatsApp || selectedAppCount > 0 || selectedClonePaths.isNotEmpty())

    val usbPrefix = usbTetherIp?.substringBeforeLast('.')
    val orderedDevices = remember(discoveredDevices, usbPrefix) {
        if (usbPrefix == null) {
            discoveredDevices
        } else {
            discoveredDevices.sortedByDescending { it.ip.startsWith("$usbPrefix.") }
        }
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
                label = { Text("Primary Target IP (USB 3.2 preferred)") },
                placeholder = { Text("e.g., 192.168.42.129") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("root_target_ip_input")
            )

            OutlinedTextField(
                value = secondaryTargetIp,
                onValueChange = onSecondaryTargetIpChange,
                label = { Text("Optional 2nd Link IP (Dual-Link USB + Wi-Fi 6)") },
                placeholder = { Text("Leave blank for single link") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("root_secondary_ip_input")
            )

            if (orderedDevices.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(orderedDevices, key = { it.fingerprint + it.ip }) { peer ->
                        val isUsbPeer = usbPrefix != null && peer.ip.startsWith("$usbPrefix.")
                        AssistChip(
                            onClick = {
                                if (targetIp.isBlank() || targetIp == peer.ip || isUsbPeer) {
                                    onTargetIpChange(peer.ip)
                                } else {
                                    onSecondaryTargetIpChange(peer.ip)
                                }
                            },
                            label = {
                                Text(
                                    if (isUsbPeer) "${peer.alias} (${peer.ip} • USB)"
                                    else "${peer.alias} (${peer.ip})"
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            CloneOptionCheckboxRow(
                checked = skipExistingFiles,
                onCheckedChange = onSkipExistingFilesChange,
                title = "Incremental Sync (Skip Existing Files)",
                subtitle = "Compares size & mtime via root to skip unchanged files & resume cleanly",
                testTag = "checkbox_skip_existing"
            )
            CloneOptionCheckboxRow(
                checked = compressAppData,
                onCheckedChange = onCompressAppDataChange,
                title = "Fast Compression (App Data & DBs)",
                subtitle = "Adaptive native Deflate on SQLite/XML chunks (media stays raw)",
                testTag = "checkbox_compress_data"
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Parallel TCP Streams ($parallelStreams active)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(1, 2, 3).forEach { count ->
                        FilterChip(
                            selected = parallelStreams == count,
                            onClick = { onParallelStreamsChange(count) },
                            label = { Text("${count}x Stream${if (count > 1) "s" else ""}") },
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

            OutlinedButton(
                onClick = onOpenAppPicker,
                enabled = rootGranted && !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("pick_clone_apps_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (selectedAppCount > 0) "Installed Apps + Data ($selectedAppCount selected)"
                    else "Select Installed Apps + Data to Clone"
                )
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
                Text("Start Root Turbo Clone")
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
    onCancel: () -> Unit
) {
    val mbps = (state.bytesPerSecond * 8.0) / 1_000_000.0
    val rateBadge = if (mbps >= 1000.0) {
        String.format(Locale.US, "%.2f Gbps", mbps / 1000.0)
    } else {
        String.format(Locale.US, "%.0f Mbps", mbps)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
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

            if (state.isRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Text(
                text = state.currentSectionLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Streamed: ${NetworkUtils.formatBytes(state.bytesTransferred)}",
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (state.totalAppsCount > 0) {
                    Text(
                        text = "Apps: ${state.completedAppsCount} / ${state.totalAppsCount}",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (state.activeStreamsCount > 1 || state.skippedFilesCount > 0 || state.compressionSavedBytes > 0L || state.boostActive) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (state.activeStreamsCount > 1) {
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
                                Text("Skipped ${state.skippedFilesCount} (${NetworkUtils.formatBytes(state.skippedBytesSaved)})")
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

@Composable
private fun InstalledAppsPickerDialog(
    apps: List<InstalledAppItem>,
    isLoading: Boolean,
    selectedPackages: Set<String>,
    onTogglePackage: (String) -> Unit,
    onSelectAll: () -> Unit,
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
                    Text(
                        text = "Select Apps to Clone (${selectedPackages.size})",
                        style = MaterialTheme.typography.titleLarge
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Filter installed apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onSelectAll) { Text("Select All (${apps.size})") }
                    TextButton(onClick = onClearAll) { Text("Clear") }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 320.dp)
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
                                                text = app.packageName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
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
                    Text("Done")
                }
            }
        }
    }
}

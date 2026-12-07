package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.network.NetworkUtils
import com.example.root.AppSsaidBackupOptions
import com.example.root.AppSsaidRestoreOptions
import com.example.root.ExternalBackupSnapshot
import com.example.root.ExternalUsbCloneOptions
import com.example.root.ExternalUsbDrive
import com.example.root.ExternalUsbRestoreSelection
import com.example.root.ExternalUsbTransferState
import com.example.root.InstalledAppSsaidInfo
import com.example.root.RootDirEntry
import com.example.ui.components.LocalFolderBrowserDialog
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExternalUsbBackupSection(
    rootGranted: Boolean,
    usbDrives: List<ExternalUsbDrive>,
    selectedDrive: ExternalUsbDrive?,
    isScanningDrives: Boolean,
    snapshots: List<ExternalBackupSnapshot>,
    isScanningSnapshots: Boolean,
    transferState: ExternalUsbTransferState,
    installedApps: List<InstalledAppSsaidInfo>,
    isLoadingApps: Boolean,
    downloadsDir: File?,
    storageRootDir: File?,
    hasAllFilesAccess: Boolean,
    onRefreshAccessCheck: () -> Boolean,
    onRequestAllFilesAccess: () -> Unit,
    onListRootDirectory: (suspend (String) -> List<RootDirEntry>)?,
    onRefreshDrives: () -> Unit,
    onSelectDrive: (ExternalUsbDrive) -> Unit,
    onEjectDrive: (ExternalUsbDrive) -> Unit,
    onRefreshSnapshots: () -> Unit,
    onRefreshApps: () -> Unit,
    onStartUsbBackup: (ExternalUsbDrive, ExternalUsbCloneOptions) -> Unit,
    onStartUsbRestore: (ExternalUsbDrive, ExternalUsbRestoreSelection) -> Unit,
    onCancelTransfer: () -> Unit,
    onRebootDevice: () -> Unit
) {
    var modeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Backup to SSD, 1 = Restore from SSD
    var showRebootConfirm by remember { mutableStateOf(false) }

    // Backup to SSD state
    var snapshotName by rememberSaveable {
        mutableStateOf(NetworkUtils.getDeviceModel().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "My_Phone" })
    }
    var bkInternalStorage by rememberSaveable { mutableStateOf(true) }
    var bkSelectedPaths by rememberSaveable { mutableStateOf(listOf<String>()) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var bkWhatsAppFull by rememberSaveable { mutableStateOf(true) }
    var bkAndroidData by rememberSaveable { mutableStateOf(false) }
    var bkDeltaSync by rememberSaveable { mutableStateOf(true) }
    var bkAppIncludeApk by rememberSaveable { mutableStateOf(true) }
    var bkAppIncludeData by rememberSaveable { mutableStateOf(true) }
    var bkAppIncludeExt by rememberSaveable { mutableStateOf(true) }
    var bkAppIncludeSsaid by rememberSaveable { mutableStateOf(true) }
    var bkAppIncludePerms by rememberSaveable { mutableStateOf(true) }
    var bkAppSearch by rememberSaveable { mutableStateOf("") }
    var bkSelectedAppPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Restore from SSD state
    var selectedSnapshotPath by rememberSaveable { mutableStateOf("") }
    var rsSelectedStorageNames by remember { mutableStateOf<Set<String>>(emptySet()) }
    var rsRestoreWhatsApp by rememberSaveable { mutableStateOf(true) }
    var rsRestoreAndroidData by rememberSaveable { mutableStateOf(false) }
    var rsSelectedAppPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var rsApk by rememberSaveable { mutableStateOf(true) }
    var rsData by rememberSaveable { mutableStateOf(true) }
    var rsExt by rememberSaveable { mutableStateOf(true) }
    var rsSsaid by rememberSaveable { mutableStateOf(true) }
    var rsPerms by rememberSaveable { mutableStateOf(true) }
    var rsDeltaSync by rememberSaveable { mutableStateOf(true) }
    var rsAppSearch by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(rootGranted) {
        if (rootGranted) {
            onRefreshDrives()
            if (installedApps.isEmpty() && !isLoadingApps) {
                onRefreshApps()
            }
        }
    }

    val activeSnapshot = remember(snapshots, selectedSnapshotPath) {
        snapshots.firstOrNull { it.snapshotPath == selectedSnapshotPath } ?: snapshots.firstOrNull()
    }

    LaunchedEffect(activeSnapshot?.snapshotPath) {
        if (activeSnapshot != null) {
            selectedSnapshotPath = activeSnapshot.snapshotPath
            rsSelectedStorageNames = activeSnapshot.storageEntries.map { it.name }.toSet()
            rsRestoreWhatsApp = activeSnapshot.hasWhatsAppMedia
            rsRestoreAndroidData = false
            rsSelectedAppPkgs = activeSnapshot.apps.map { it.packageName }.toSet()
        }
    }

    val dateFormatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1) Connected USB SSD / Pendrive Header & Drive Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(
                1.dp,
                if (selectedDrive != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.outlineVariant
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
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (selectedDrive != null) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Usb,
                                contentDescription = "External USB drive",
                                tint = if (selectedDrive != null) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "USB SSD & Pendrive Backup",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Zero-FUSE direct root clone & selective restore on external drives",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = onRefreshDrives,
                        enabled = rootGranted && !isScanningDrives && !transferState.isRunning,
                        modifier = Modifier.testTag("usb_ssd_refresh_drives_button")
                    ) {
                        if (isScanningDrives) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Rescan USB drives")
                        }
                    }
                }

                if (!rootGranted) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Root access is required for Zero-FUSE USB SSD cloning and App Data + SSAID backup.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                } else if (usbDrives.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = "No External USB SSD or Pendrive Detected",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Plug in a USB-C SSD, NVMe enclosure, or OTG pendrive and tap Scan Drives.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FilledTonalButton(
                                onClick = onRefreshDrives,
                                enabled = !isScanningDrives,
                                modifier = Modifier.testTag("usb_ssd_scan_empty_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Scan USB Drives")
                            }
                        }
                    }
                } else {
                    if (usbDrives.size > 1) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            usbDrives.forEach { drive ->
                                FilterChip(
                                    selected = selectedDrive?.id == drive.id,
                                    onClick = { onSelectDrive(drive) },
                                    leadingIcon = { Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    label = { Text(drive.label) }
                                )
                            }
                        }
                    }

                    selectedDrive?.let { drive ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth()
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
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = drive.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Zero-FUSE Mount: ${drive.mountPath}",
                                            style = MonoMetricStyle,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { onEjectDrive(drive) },
                                        enabled = !transferState.isRunning,
                                        modifier = Modifier.testTag("usb_ssd_safe_eject_button")
                                    ) {
                                        Icon(Icons.Rounded.Eject, contentDescription = "Safe eject drive", modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Eject")
                                    }
                                }

                                LinearProgressIndicator(
                                    progress = { drive.usedFraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Free: ${NetworkUtils.formatBytes(drive.freeBytes)}",
                                        style = MonoMetricStyle,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Total: ${NetworkUtils.formatBytes(drive.totalBytes)}",
                                        style = MonoMetricStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                if (drive.isFat32) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.tertiaryContainer,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(16.dp))
                                            Text(
                                                text = "FAT32 drive detected: single files larger than 4 GB cannot be stored. Format drive as exFAT or ext4 for multi-GB videos.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onTertiaryContainer
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2) Reboot Banner if SSAIDs were restored from USB SSD
        if (transferState.ssaidModifiedRequiresReboot && !transferState.isRunning) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Reboot Recommended to Activate Restored SSAIDs",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Button(
                        onClick = { showRebootConfirm = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("usb_ssaid_reboot_button")
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Reboot Device Now")
                    }
                }
            }
        }

        // 3) Live USB SSD Transfer Progress Card
        if (transferState.isRunning || transferState.lastSummary != null || transferState.lastError != null) {
            Card(
                modifier = Modifier.fillMaxWidth().testTag("usb_ssd_progress_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)),
                border = BorderStroke(
                    1.dp,
                    if (transferState.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = when {
                                    transferState.isRunning && transferState.isRestoring -> "RESTORING FROM USB SSD"
                                    transferState.isRunning -> "BACKING UP TO USB SSD"
                                    transferState.lastError != null -> "USB ERROR"
                                    else -> "USB TRANSFER COMPLETE"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        if (transferState.isRunning && transferState.bytesPerSecond > 0L) {
                            Text(
                                text = NetworkUtils.formatSpeed(transferState.bytesPerSecond),
                                style = MonoMetricStyle,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    if (transferState.isRunning) {
                        if (transferState.totalItems > 0) {
                            LinearProgressIndicator(
                                progress = { (transferState.completedItems.toFloat() / transferState.totalItems.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp))
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)))
                        }
                    }

                    Text(
                        text = transferState.currentItemLabel.ifBlank { transferState.phaseLabel },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Items: ${transferState.completedItems}/${transferState.totalItems} • ${NetworkUtils.formatBytes(transferState.bytesTransferred)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (transferState.skippedFilesCount > 0) {
                            Text(
                                text = "Skipped ${transferState.skippedFilesCount} (${NetworkUtils.formatBytes(transferState.skippedBytesSaved)})",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }

                    if (transferState.recentLogs.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                transferState.recentLogs.takeLast(4).forEach { log ->
                                    Text(
                                        text = "• $log",
                                        style = MonoMetricStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    if (transferState.isRunning) {
                        OutlinedButton(
                            onClick = onCancelTransfer,
                            modifier = Modifier.fillMaxWidth().testTag("usb_ssd_cancel_button")
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cancel USB Transfer")
                        }
                    }
                }
            }
        }

        // 4) Mode Toggle: Backup to SSD vs Restore from SSD
        if (rootGranted && selectedDrive != null) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = modeTab == 0,
                    onClick = { modeTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = { Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.testTag("usb_mode_backup_tab")
                ) {
                    Text("Backup to SSD", maxLines = 1)
                }
                SegmentedButton(
                    selected = modeTab == 1,
                    onClick = {
                        modeTab = 1
                        onRefreshSnapshots()
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = { Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.testTag("usb_mode_restore_tab")
                ) {
                    Text("Restore (${snapshots.size})", maxLines = 1)
                }
            }

            if (modeTab == 0) {
                // --- BACKUP TO EXTERNAL USB SSD / PENDRIVE ---
                val filteredApps = remember(installedApps, bkAppSearch) {
                    val q = bkAppSearch.trim().lowercase(Locale.US)
                    if (q.isEmpty()) installedApps
                    else installedApps.filter {
                        it.label.lowercase(Locale.US).contains(q) || it.packageName.lowercase(Locale.US).contains(q)
                    }
                }
                val chosenApps = remember(installedApps, bkSelectedAppPkgs) {
                    installedApps.filter { bkSelectedAppPkgs.contains(it.packageName) }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Whole Device / Selective Backup → USB SSD",
                            style = MonoHeaderStyle,
                            color = MaterialTheme.colorScheme.primary
                        )

                        OutlinedTextField(
                            value = snapshotName,
                            onValueChange = { snapshotName = it },
                            label = { Text("Backup Snapshot Folder Name") },
                            supportingText = { Text("Saved in /LocalPulse_Backups/$snapshotName — reuse the same name for instant Delta Sync updates!") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().testTag("usb_snapshot_name_input")
                        )

                        // Category Toggles
                        UsbToggleRow(
                            title = "Internal Storage (Photos, Videos, Documents, Downloads)",
                            subtitle = if (bkSelectedPaths.isNotEmpty()) "${bkSelectedPaths.size} custom folder(s)/file(s) selected"
                            else "Backs up all user folders via Zero-FUSE",
                            checked = bkInternalStorage || bkSelectedPaths.isNotEmpty(),
                            onCheckedChange = { checked ->
                                bkInternalStorage = checked
                                if (!checked) bkSelectedPaths = emptyList()
                            }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showFolderPicker = true },
                                modifier = Modifier.weight(1f).testTag("usb_pick_folders_button")
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (bkSelectedPaths.isEmpty()) "Pick Specific Folders/Files" else "Picked (${bkSelectedPaths.size})")
                            }
                            if (bkSelectedPaths.isNotEmpty()) {
                                TextButton(onClick = { bkSelectedPaths = emptyList() }) {
                                    Text("Use All")
                                }
                            }
                        }

                        if (bkSelectedPaths.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                bkSelectedPaths.forEach { path ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = path.substringAfterLast('/'),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer
                                            )
                                            IconButton(
                                                onClick = { bkSelectedPaths = bkSelectedPaths - path },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Rounded.Close, contentDescription = "Remove path", modifier = Modifier.size(14.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        UsbToggleRow(
                            title = "WhatsApp Full (Chats, Media, APK & SSAID)",
                            subtitle = "Mirrors WhatsApp media + private database with Delta Sync",
                            checked = bkWhatsAppFull,
                            onCheckedChange = { bkWhatsAppFull = it }
                        )

                        UsbToggleRow(
                            title = "Android/data & Android/obb",
                            subtitle = "Game OBBs & app external storage folders",
                            checked = bkAndroidData,
                            onCheckedChange = { bkAndroidData = it }
                        )

                        UsbToggleRow(
                            title = "Delta Sync (Skip Unchanged Files)",
                            subtitle = "Only copies new or modified files on repeat backups",
                            checked = bkDeltaSync,
                            onCheckedChange = { bkDeltaSync = it }
                        )

                        HorizontalDivider()

                        // App Selection inside USB Backup
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Apps + Data + SSAID (${chosenApps.size} selected)",
                                style = MonoHeaderStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = { bkSelectedAppPkgs = filteredApps.map { it.packageName }.toSet() },
                                    enabled = filteredApps.isNotEmpty()
                                ) { Text("All") }
                                if (bkSelectedAppPkgs.isNotEmpty()) {
                                    TextButton(onClick = { bkSelectedAppPkgs = emptySet() }) { Text("Clear") }
                                }
                                IconButton(onClick = onRefreshApps, enabled = !isLoadingApps) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh apps")
                                }
                            }
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = bkAppIncludeApk, onClick = { bkAppIncludeApk = !bkAppIncludeApk }, label = { Text("APKs") })
                            FilterChip(selected = bkAppIncludeData, onClick = { bkAppIncludeData = !bkAppIncludeData }, label = { Text("/data/data") })
                            FilterChip(selected = bkAppIncludeExt, onClick = { bkAppIncludeExt = !bkAppIncludeExt }, label = { Text("Ext/OBB/Media") })
                            FilterChip(selected = bkAppIncludeSsaid, onClick = { bkAppIncludeSsaid = !bkAppIncludeSsaid }, label = { Text("Same SSAID") })
                            FilterChip(selected = bkAppIncludePerms, onClick = { bkAppIncludePerms = !bkAppIncludePerms }, label = { Text("Perms & AppOps") })
                        }

                        OutlinedTextField(
                            value = bkAppSearch,
                            onValueChange = { bkAppSearch = it },
                            placeholder = { Text("Filter installed apps...") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        val cloneOptions = ExternalUsbCloneOptions(
                            snapshotName = snapshotName,
                            includeInternalStorage = bkInternalStorage && bkSelectedPaths.isEmpty(),
                            selectedStoragePaths = bkSelectedPaths,
                            includeAndroidDataAndObb = bkAndroidData,
                            includeWhatsAppFull = bkWhatsAppFull,
                            selectedApps = chosenApps,
                            appBackupOptions = AppSsaidBackupOptions(
                                includeApk = bkAppIncludeApk,
                                includeUserData = bkAppIncludeData,
                                includeExternalDataAndObb = bkAppIncludeExt,
                                includeSsaid = bkAppIncludeSsaid,
                                includePermissionsAndAppOps = bkAppIncludePerms,
                                compressArchives = false
                            ),
                            skipExistingDeltaSync = bkDeltaSync
                        )

                        Button(
                            onClick = { onStartUsbBackup(selectedDrive, cloneOptions) },
                            enabled = !transferState.isRunning && cloneOptions.hasAnythingSelected,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("usb_start_backup_button")
                        ) {
                            Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Start Backup to ${selectedDrive.fsType} USB Drive")
                        }

                        if (isLoadingApps) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("Loading installed apps & SSAIDs...", style = MaterialTheme.typography.bodySmall)
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                filteredApps.take(60).forEach { app ->
                                    val isPicked = bkSelectedAppPkgs.contains(app.packageName)
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                bkSelectedAppPkgs = if (isPicked) bkSelectedAppPkgs - app.packageName else bkSelectedAppPkgs + app.packageName
                                            },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isPicked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isPicked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Icon(Icons.Rounded.Android, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(app.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    text = "${NetworkUtils.formatBytes(app.totalBytes)} • v${app.versionName}" +
                                                        if (!app.currentSsaid.isNullOrBlank()) " • SSAID ✓" else "",
                                                    style = MonoMetricStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Checkbox(
                                                checked = isPicked,
                                                onCheckedChange = { c ->
                                                    bkSelectedAppPkgs = if (c) bkSelectedAppPkgs + app.packageName else bkSelectedAppPkgs - app.packageName
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // --- SELECTIVE RESTORE FROM EXTERNAL USB SSD / PENDRIVE ---
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Select Snapshot to Restore",
                                style = MonoHeaderStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                            IconButton(
                                onClick = onRefreshSnapshots,
                                enabled = !isScanningSnapshots && !transferState.isRunning
                            ) {
                                if (isScanningSnapshots) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh USB snapshots")
                                }
                            }
                        }

                        if (snapshots.isEmpty()) {
                            Text(
                                text = if (isScanningSnapshots) "Scanning /LocalPulse_Backups on USB drive..."
                                else "No LocalPulse backups found on this drive yet. Switch to Backup to SSD to create one.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            // Snapshot picker cards
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                snapshots.forEach { snap ->
                                    val isSelected = activeSnapshot?.snapshotPath == snap.snapshotPath
                                    val dateStr = if (snap.updatedAtMs > 0L) dateFormatter.format(Date(snap.updatedAtMs)) else "Saved"
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable { selectedSnapshotPath = snap.snapshotPath },
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = snap.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    text = "${snap.deviceName} • $dateStr • ${NetworkUtils.formatBytes(snap.totalBytes)}",
                                                    style = MonoMetricStyle,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                                Text(
                                                    text = "${snap.storageEntries.size} folder(s) • ${snap.apps.size} app(s)" +
                                                        if (snap.hasWhatsAppMedia) " • WhatsApp Media" else "",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (isSelected) {
                                                Icon(Icons.Rounded.CheckCircle, contentDescription = "Selected snapshot", tint = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                    }
                                }
                            }

                            activeSnapshot?.let { snap ->
                                HorizontalDivider()

                                // Selective Storage Folders / Files
                                if (snap.storageEntries.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Storage Folders & Files (${rsSelectedStorageNames.size}/${snap.storageEntries.size})",
                                            style = MonoHeaderStyle,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Row {
                                            TextButton(onClick = { rsSelectedStorageNames = snap.storageEntries.map { it.name }.toSet() }) { Text("All") }
                                            TextButton(onClick = { rsSelectedStorageNames = emptySet() }) { Text("None") }
                                        }
                                    }

                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        snap.storageEntries.forEach { entry ->
                                            val checked = rsSelectedStorageNames.contains(entry.name)
                                            Surface(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .clickable {
                                                        rsSelectedStorageNames = if (checked) rsSelectedStorageNames - entry.name else rsSelectedStorageNames + entry.name
                                                    },
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(entry.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        Text(NetworkUtils.formatBytes(entry.sizeBytes), style = MonoMetricStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    }
                                                    Checkbox(
                                                        checked = checked,
                                                        onCheckedChange = { c ->
                                                            rsSelectedStorageNames = if (c) rsSelectedStorageNames + entry.name else rsSelectedStorageNames - entry.name
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (snap.hasWhatsAppMedia) {
                                    UsbToggleRow(
                                        title = "Restore WhatsApp Media",
                                        subtitle = "Size: ${NetworkUtils.formatBytes(snap.whatsAppMediaBytes)}",
                                        checked = rsRestoreWhatsApp,
                                        onCheckedChange = { rsRestoreWhatsApp = it }
                                    )
                                }

                                if (snap.hasAndroidData) {
                                    UsbToggleRow(
                                        title = "Restore Android/data & OBB",
                                        subtitle = "Size: ${NetworkUtils.formatBytes(snap.androidDataBytes)}",
                                        checked = rsRestoreAndroidData,
                                        onCheckedChange = { rsRestoreAndroidData = it }
                                    )
                                }

                                UsbToggleRow(
                                    title = "Delta Sync (Skip Already-Existing Files)",
                                    subtitle = "Skips identical files already on this phone",
                                    checked = rsDeltaSync,
                                    onCheckedChange = { rsDeltaSync = it }
                                )

                                // Selective Backed-Up Apps Restore
                                if (snap.apps.isNotEmpty()) {
                                    HorizontalDivider()
                                    val filteredSnapApps = remember(snap.apps, rsAppSearch) {
                                        val q = rsAppSearch.trim().lowercase(Locale.US)
                                        if (q.isEmpty()) snap.apps
                                        else snap.apps.filter {
                                            it.label.lowercase(Locale.US).contains(q) || it.packageName.lowercase(Locale.US).contains(q)
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Apps to Restore (${rsSelectedAppPkgs.size}/${snap.apps.size})",
                                            style = MonoHeaderStyle,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Row {
                                            TextButton(onClick = { rsSelectedAppPkgs = filteredSnapApps.map { it.packageName }.toSet() }) { Text("All") }
                                            TextButton(onClick = { rsSelectedAppPkgs = emptySet() }) { Text("None") }
                                        }
                                    }

                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilterChip(selected = rsApk, onClick = { rsApk = !rsApk }, label = { Text("Install APKs") })
                                        FilterChip(selected = rsData, onClick = { rsData = !rsData }, label = { Text("/data/data") })
                                        FilterChip(selected = rsExt, onClick = { rsExt = !rsExt }, label = { Text("Ext/OBB/Media") })
                                        FilterChip(selected = rsSsaid, onClick = { rsSsaid = !rsSsaid }, label = { Text("Same SSAID") })
                                        FilterChip(selected = rsPerms, onClick = { rsPerms = !rsPerms }, label = { Text("Grant Perms & AppOps") })
                                    }

                                    if (snap.apps.size > 6) {
                                        OutlinedTextField(
                                            value = rsAppSearch,
                                            onValueChange = { rsAppSearch = it },
                                            placeholder = { Text("Filter backed-up apps...") },
                                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                            singleLine = true,
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        filteredSnapApps.forEach { bk ->
                                            val isPicked = rsSelectedAppPkgs.contains(bk.packageName)
                                            Surface(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .clickable {
                                                        rsSelectedAppPkgs = if (isPicked) rsSelectedAppPkgs - bk.packageName else rsSelectedAppPkgs + bk.packageName
                                                    },
                                                shape = RoundedCornerShape(12.dp),
                                                color = if (isPicked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
                                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (isPicked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                                )
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Android, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(bk.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        Text(
                                                            text = "${NetworkUtils.formatBytes(bk.totalBytes)} • v${bk.versionName}" +
                                                                if (!bk.ssaid.isNullOrBlank()) " • SSAID: ${bk.ssaid.take(8)}…" else "",
                                                            style = MonoMetricStyle,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    Checkbox(
                                                        checked = isPicked,
                                                        onCheckedChange = { c ->
                                                            rsSelectedAppPkgs = if (c) rsSelectedAppPkgs + bk.packageName else rsSelectedAppPkgs - bk.packageName
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                val restoreSelection = ExternalUsbRestoreSelection(
                                    snapshotPath = snap.snapshotPath,
                                    snapshotName = snap.name,
                                    selectedStorageNames = rsSelectedStorageNames.toList(),
                                    restoreAndroidDataAndObb = rsRestoreAndroidData && snap.hasAndroidData,
                                    restoreWhatsAppMedia = rsRestoreWhatsApp && snap.hasWhatsAppMedia,
                                    selectedApps = snap.apps.filter { rsSelectedAppPkgs.contains(it.packageName) },
                                    appRestoreOptions = AppSsaidRestoreOptions(
                                        restoreApk = rsApk,
                                        restoreUserData = rsData,
                                        restoreExternalDataAndObb = rsExt,
                                        restoreSsaid = rsSsaid,
                                        restorePermissionsAndAppOps = rsPerms
                                    ),
                                    skipExistingDeltaSync = rsDeltaSync
                                )

                                Button(
                                    onClick = { onStartUsbRestore(selectedDrive, restoreSelection) },
                                    enabled = !transferState.isRunning && restoreSelection.hasAnythingSelected,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .testTag("usb_start_restore_button")
                                ) {
                                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Restore Selected Items from USB Drive")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFolderPicker && storageRootDir != null && downloadsDir != null) {
        LocalFolderBrowserDialog(
            downloadsDir = downloadsDir,
            storageRootDir = storageRootDir,
            initialHasAllFilesAccess = hasAllFilesAccess,
            onRefreshAccessCheck = onRefreshAccessCheck,
            onRequestAllFilesAccess = onRequestAllFilesAccess,
            onSelectLocalEntries = { entries ->
                val paths = entries.map { it.absolutePath }.distinct()
                if (paths.isNotEmpty()) {
                    bkSelectedPaths = (bkSelectedPaths + paths).distinct()
                    bkInternalStorage = true
                }
                showFolderPicker = false
            },
            onUseSystemSafPicker = {},
            onDismiss = { showFolderPicker = false },
            isRootAvailable = rootGranted,
            initialRootMode = rootGranted,
            onListRootDirectory = onListRootDirectory,
            showDownloadShortcut = false,
            showSystemPicker = false,
            dialogTitle = "Select Files & Folders to Backup",
            confirmActionPrefix = "Select"
        )
    }

    if (showRebootConfirm) {
        AlertDialog(
            onDismissRequest = { showRebootConfirm = false },
            title = { Text("Reboot Device?") },
            text = { Text("Rebooting activates restored app SSAIDs immediately so apps recognize their original device identity.") },
            confirmButton = {
                Button(onClick = {
                    showRebootConfirm = false
                    onRebootDevice()
                }) { Text("Reboot Now") }
            },
            dismissButton = {
                TextButton(onClick = { showRebootConfirm = false }) { Text("Later") }
            }
        )
    }
}

@Composable
private fun UsbToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

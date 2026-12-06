package com.example.ui.components

import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.ExternalCopyDirection
import com.example.data.ExternalCopyJobConfig
import com.example.data.ExternalCopyState
import com.example.data.ExternalCopyStatus
import com.example.data.ExternalVolumeInfo
import com.example.model.ConflictPolicy
import com.example.network.NetworkUtils
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExternalDriveCopyDialog(
    volumes: List<ExternalVolumeInfo>,
    copyState: ExternalCopyState,
    initialSourcePath: String? = null,
    onRefreshVolumes: () -> Unit,
    onStartCopy: (ExternalCopyJobConfig) -> Unit,
    onPauseCopy: () -> Unit,
    onCancelCopy: () -> Unit,
    onResetCopy: () -> Unit,
    onTakeTreePermission: (Uri) -> String,
    onDismiss: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    @Suppress("DEPRECATION")
    val storageRoot = remember { Environment.getExternalStorageDirectory() }
    val phoneRestoreDir = remember(storageRoot) { File(storageRoot, "Download/LocalPulse_USB_Import") }

    var direction by remember { mutableStateOf(ExternalCopyDirection.PHONE_TO_DRIVE) }
    var selectedVolume by remember(volumes) { mutableStateOf(volumes.firstOrNull()) }
    var safDriveVolume by remember { mutableStateOf<ExternalVolumeInfo?>(null) }
    var driveSourceSafUri by remember { mutableStateOf<String?>(null) }
    var driveSourceSafLabel by remember { mutableStateOf<String?>(null) }
    var driveSubfolder by remember { mutableStateOf("LocalPulse_Backup") }
    var conflictPolicy by remember { mutableStateOf(ConflictPolicy.SKIP_IDENTICAL) }
    var verifySha256 by remember { mutableStateOf(false) }

    val selectedPhoneSources = remember { mutableStateListOf<Pair<String, String>>() }
    LaunchedEffect(initialSourcePath) {
        if (!initialSourcePath.isNullOrBlank() && selectedPhoneSources.none { it.second == initialSourcePath }) {
            selectedPhoneSources.add(File(initialSourcePath).name.ifBlank { "Folder" } to initialSourcePath)
        }
    }

    LaunchedEffect(Unit) {
        onRefreshVolumes()
    }

    val quickPhoneFolders = remember(storageRoot) {
        listOf(
            "Camera" to File(storageRoot, "DCIM/Camera").absolutePath,
            "Downloads" to File(storageRoot, "Download").absolutePath,
            "Documents" to File(storageRoot, "Documents").absolutePath,
            "Pictures" to File(storageRoot, "Pictures").absolutePath,
            "WhatsApp Media" to File(storageRoot, "Android/media/com.whatsapp/WhatsApp/Media").absolutePath
        ).filter { File(it.second).exists() }.ifEmpty {
            listOf(
                "Camera" to File(storageRoot, "DCIM/Camera").absolutePath,
                "Downloads" to File(storageRoot, "Download").absolutePath
            )
        }
    }

    val pickDriveSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val label = onTakeTreePermission(uri)
            val vol = ExternalVolumeInfo(
                id = uri.toString(),
                label = "USB / SD ($label)",
                rootPath = null,
                safTreeUri = uri.toString(),
                isWritableDirectly = false
            )
            safDriveVolume = vol
            selectedVolume = vol
            if (direction == ExternalCopyDirection.DRIVE_TO_PHONE) {
                driveSourceSafUri = uri.toString()
                driveSourceSafLabel = label
            }
        }
    }

    val pickSourceSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val label = onTakeTreePermission(uri)
            if (direction == ExternalCopyDirection.PHONE_TO_DRIVE) {
                if (selectedPhoneSources.none { it.second == uri.toString() }) {
                    selectedPhoneSources.add(label to uri.toString())
                }
            } else {
                driveSourceSafUri = uri.toString()
                driveSourceSafLabel = label
            }
        }
    }

    val effectiveVolumes = remember(volumes, safDriveVolume) {
        val list = volumes.toMutableList()
        safDriveVolume?.let { saf ->
            if (list.none { it.id == saf.id }) list.add(0, saf)
        }
        list
    }
    val activeVolume = selectedVolume ?: effectiveVolumes.firstOrNull()
    val isRunning = copyState.status == ExternalCopyStatus.SCANNING ||
        copyState.status == ExternalCopyStatus.COPYING ||
        copyState.status == ExternalCopyStatus.VERIFYING

    Dialog(
        onDismissRequest = { if (!isRunning) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 580.dp)
                .heightIn(max = 780.dp)
                .testTag("external_drive_copy_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.tertiaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Usb,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "USB-C SSD & SD Turbo Copy",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Zero-FUSE Kernel Copy • 4 MB Zero-Copy • Delta Sync",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row {
                        IconButton(
                            onClick = onRefreshVolumes,
                            enabled = !isRunning,
                            modifier = Modifier.testTag("otg_refresh_volumes_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Scan USB drives")
                        }
                        IconButton(onClick = onDismiss, enabled = !isRunning) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close USB drive copy")
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 580.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Live Progress / Sparkline / Summary Card when job active or finished
                    if (copyState.status != ExternalCopyStatus.IDLE) {
                        item {
                            ExternalDriveProgressCard(
                                state = copyState,
                                onPause = onPauseCopy,
                                onResume = {
                                    if (activeVolume != null) {
                                        onStartCopy(
                                            ExternalCopyJobConfig(
                                                direction = direction,
                                                sourcePaths = selectedPhoneSources.map { it.second },
                                                sourceSafTreeUri = driveSourceSafUri,
                                                driveVolume = activeVolume,
                                                phoneDestinationDir = phoneRestoreDir,
                                                driveSubfolderName = driveSubfolder.trim().ifBlank { "LocalPulse_Backup" },
                                                conflictPolicy = conflictPolicy,
                                                verifySha256 = verifySha256
                                            )
                                        )
                                    }
                                },
                                onCancel = onCancelCopy,
                                onReset = onResetCopy
                            )
                        }
                    }

                    // 1. Detected USB / SD Drives
                    item {
                        Text(
                            text = "1. External USB-C SSD / Flash / SD Drive",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        if (effectiveVolumes.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "No USB-C drive or SD card auto-detected yet",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Plug in a USB-C SSD, pen drive, or microSD card, then tap Refresh or select its root folder with the SAF picker below.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                effectiveVolumes.forEach { vol ->
                                    val chosen = activeVolume?.id == vol.id
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (chosen) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable(enabled = !isRunning) { selectedVolume = vol }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.SdStorage,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = vol.label,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                val details = buildString {
                                                    if (vol.totalBytes > 0L) {
                                                        append("${NetworkUtils.formatBytes(vol.freeBytes)} free / ${NetworkUtils.formatBytes(vol.totalBytes)}")
                                                    } else {
                                                        append("SAF Drive Access Granted")
                                                    }
                                                    if (vol.zeroFusePath != null) append(" • Zero-FUSE Kernel I/O")
                                                    else if (vol.isWritableDirectly) append(" • 4 MB Zero-Copy I/O")
                                                    else if (vol.safTreeUri != null) append(" • SAF Stream")
                                                    else append(" • Tap Pick Folder to grant write")
                                                }
                                                Text(
                                                    text = details,
                                                    style = MonoMetricStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (chosen) {
                                                Icon(
                                                    imageVector = Icons.Rounded.CheckCircle,
                                                    contentDescription = "Selected drive",
                                                    tint = pulseColors.verified,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { pickDriveSafLauncher.launch(null) },
                            enabled = !isRunning,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("otg_pick_drive_saf_button")
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pick USB-C / SD Drive Folder (SAF)")
                        }
                    }

                    // 2. Direction Toggle
                    item {
                        Text(
                            text = "2. Copy Direction",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = direction == ExternalCopyDirection.PHONE_TO_DRIVE,
                                onClick = { if (!isRunning) direction = ExternalCopyDirection.PHONE_TO_DRIVE },
                                shape = SegmentedButtonDefaults.itemShape(0, 2)
                            ) {
                                Text("Phone → USB Drive", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                            SegmentedButton(
                                selected = direction == ExternalCopyDirection.DRIVE_TO_PHONE,
                                onClick = { if (!isRunning) direction = ExternalCopyDirection.DRIVE_TO_PHONE },
                                shape = SegmentedButtonDefaults.itemShape(1, 2)
                            ) {
                                Text("USB Drive → Phone", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    // 3. Source Selection
                    item {
                        Text(
                            text = if (direction == ExternalCopyDirection.PHONE_TO_DRIVE) "3. Phone Folders to Offload"
                            else "3. USB Drive Folder to Import",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        if (direction == ExternalCopyDirection.PHONE_TO_DRIVE) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                quickPhoneFolders.forEach { (label, path) ->
                                    val chosen = selectedPhoneSources.any { it.second == path }
                                    FilterChip(
                                        selected = chosen,
                                        onClick = {
                                            if (!isRunning) {
                                                if (chosen) selectedPhoneSources.removeAll { it.second == path }
                                                else selectedPhoneSources.add(label to path)
                                            }
                                        },
                                        label = { Text(label) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = { pickSourceSafLauncher.launch(null) },
                                enabled = !isRunning,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add Any Phone Folder")
                            }
                            if (selectedPhoneSources.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Queued: ${selectedPhoneSources.joinToString(", ") { it.first }}",
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = driveSubfolder,
                                onValueChange = { driveSubfolder = it },
                                enabled = !isRunning,
                                label = { Text("Destination Folder on USB Drive") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            OutlinedButton(
                                onClick = { pickSourceSafLauncher.launch(null) },
                                enabled = !isRunning,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(driveSourceSafLabel?.let { "Source: $it (Change)" } ?: "Select Folder on USB Drive")
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Imports into Downloads/LocalPulse_USB_Import",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // 4. Delta Sync & SHA-256 Options
                    item {
                        Text(
                            text = "4. Delta Sync & Integrity",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        val policies = listOf(
                            ConflictPolicy.SKIP_IDENTICAL to "Skip Same",
                            ConflictPolicy.OVERWRITE_IF_NEWER to "Newer Only",
                            ConflictPolicy.KEEP_BOTH to "Keep Both"
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            policies.forEachIndexed { idx, (pol, lbl) ->
                                SegmentedButton(
                                    selected = conflictPolicy == pol,
                                    onClick = { if (!isRunning) conflictPolicy = pol },
                                    shape = SegmentedButtonDefaults.itemShape(idx, policies.size)
                                ) {
                                    Text(lbl, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Verify SHA-256 After Writing", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Off for max pendrive speed • Turn on to read back & hash every byte",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = verifySha256,
                                enabled = !isRunning,
                                onCheckedChange = { verifySha256 = it }
                            )
                        }
                    }
                }

                // Bottom CTA
                val canStart = !isRunning && activeVolume != null && (
                    (direction == ExternalCopyDirection.PHONE_TO_DRIVE && selectedPhoneSources.isNotEmpty()) ||
                        (direction == ExternalCopyDirection.DRIVE_TO_PHONE && (driveSourceSafUri != null || activeVolume.rootPath != null))
                    )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        enabled = canStart,
                        onClick = {
                            val vol = activeVolume ?: return@Button
                            onStartCopy(
                                ExternalCopyJobConfig(
                                    direction = direction,
                                    sourcePaths = selectedPhoneSources.map { it.second },
                                    sourceSafTreeUri = driveSourceSafUri,
                                    driveVolume = vol,
                                    phoneDestinationDir = phoneRestoreDir,
                                    driveSubfolderName = driveSubfolder.trim().ifBlank { "LocalPulse_Backup" },
                                    conflictPolicy = conflictPolicy,
                                    verifySha256 = verifySha256
                                )
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("otg_start_turbo_copy_button")
                    ) {
                        Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (copyState.status == ExternalCopyStatus.PAUSED) "Resume Turbo Copy" else "Start Turbo Copy")
                    }
                    OutlinedButton(onClick = onDismiss, enabled = !isRunning) {
                        Text("Close")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExternalDriveProgressCard(
    state: ExternalCopyState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onReset: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val accent = when (state.status) {
        ExternalCopyStatus.COMPLETED -> pulseColors.verified
        ExternalCopyStatus.FAILED -> MaterialTheme.colorScheme.error
        ExternalCopyStatus.PAUSED -> pulseColors.checkpoint
        else -> MaterialTheme.colorScheme.primary
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = state.statusBanner.ifBlank { state.status.name },
                    style = MaterialTheme.typography.titleSmall,
                    color = accent,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(
                    text = "${(state.progressFraction * 100).toInt()}%",
                    containerColor = accent.copy(alpha = 0.16f),
                    contentColor = accent
                )
            }

            if (state.currentFileName.isNotBlank() && state.status != ExternalCopyStatus.COMPLETED) {
                Text(
                    text = state.currentFileName,
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            LinearProgressIndicator(
                progress = { state.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = accent,
                trackColor = MaterialTheme.colorScheme.surface,
                strokeCap = StrokeCap.Round
            )

            // Live Throughput Sparkline
            if (state.speedHistory.size >= 2) {
                ExternalDriveSparkline(
                    samplesMbPerSec = state.speedHistory,
                    currentBps = state.bytesPerSecond,
                    peakBps = state.peakBytesPerSecond,
                    accent = accent
                )
            }

            // Completed Summary Metrics
            if (state.status == ExternalCopyStatus.COMPLETED) {
                val sec = (state.elapsedMs / 1000L).coerceAtLeast(1L)
                val timeLabel = if (sec < 60L) "${sec}s" else "${sec / 60}m ${sec % 60}s"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SummaryChip("Total", NetworkUtils.formatBytes(state.transferredBytes), Modifier.weight(1f))
                    SummaryChip("Avg Speed", NetworkUtils.formatSpeed(state.averageBytesPerSecond), Modifier.weight(1f))
                    SummaryChip("Time", timeLabel, Modifier.weight(1f))
                    SummaryChip("SHA-256", "${state.verifiedFiles} OK", Modifier.weight(1f))
                }
            }

            if (!state.errorMessage.isNullOrBlank()) {
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (state.status) {
                    ExternalCopyStatus.SCANNING, ExternalCopyStatus.COPYING, ExternalCopyStatus.VERIFYING -> {
                        OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pause")
                        }
                        OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cancel")
                        }
                    }
                    ExternalCopyStatus.PAUSED, ExternalCopyStatus.FAILED -> {
                        Button(onClick = onResume, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Resume From Byte Offset")
                        }
                        OutlinedButton(onClick = onReset) {
                            Text("Clear")
                        }
                    }
                    else -> {
                        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Dismiss Summary")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryChip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(value, style = MonoMetricStyle, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ExternalDriveSparkline(
    samplesMbPerSec: List<Float>,
    currentBps: Long,
    peakBps: Long,
    accent: Color
) {
    val maxMb = (samplesMbPerSec.maxOrNull() ?: 1f).coerceAtLeast(1f)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Live ${NetworkUtils.formatSpeed(currentBps)}",
                style = MonoMetricStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Peak ${NetworkUtils.formatSpeed(peakBps)}",
                style = MonoMetricStyle,
                color = accent
            )
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            ) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f || samplesMbPerSec.size < 2) return@Canvas
                val stepX = w / (samplesMbPerSec.size - 1)
                val line = Path()
                val fill = Path()
                samplesMbPerSec.forEachIndexed { idx, mb ->
                    val x = idx * stepX
                    val y = h - ((mb / maxMb).coerceIn(0f, 1f) * h * 0.86f) - h * 0.07f
                    if (idx == 0) {
                        line.moveTo(x, y)
                        fill.moveTo(x, h)
                        fill.lineTo(x, y)
                    } else {
                        line.lineTo(x, y)
                        fill.lineTo(x, y)
                    }
                }
                fill.lineTo(w, h)
                fill.close()
                drawPath(
                    path = fill,
                    brush = Brush.verticalGradient(listOf(accent.copy(alpha = 0.28f), accent.copy(alpha = 0.02f)))
                )
                drawPath(
                    path = line,
                    color = accent,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
    }
}

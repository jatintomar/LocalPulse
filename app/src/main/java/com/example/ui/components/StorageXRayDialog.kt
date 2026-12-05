package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.DuplicateGroup
import com.example.data.StorageMediaCategory
import com.example.data.StorageXRayState
import com.example.network.NetworkUtils
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageXRayDialog(
    state: StorageXRayState,
    hasAllFilesAccess: Boolean,
    onRequestAllFilesAccess: () -> Unit,
    onRunScan: () -> Unit,
    onDeleteDuplicates: (List<String>) -> Unit,
    onQueuePathToSend: (String) -> Unit,
    onQueuePathToUsbCopy: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Folder X-Ray, 1 = Exact Duplicates
    var selectedDuplicatePaths by remember { mutableStateOf(setOf<String>()) }
    var showConfirmDeleteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!state.isScanning && state.lastScanCompletedAtMs == null) {
            onRunScan()
        }
    }

    // Prune deleted paths automatically
    LaunchedEffect(state.duplicateGroups) {
        val allExisting = state.duplicateGroups.flatMap { g -> g.files.map { it.path } }.toHashSet()
        selectedDuplicatePaths = selectedDuplicatePaths.filter { allExisting.contains(it) }.toSet()
    }

    val selectedBytes = remember(selectedDuplicatePaths, state.duplicateGroups) {
        var total = 0L
        state.duplicateGroups.forEach { g ->
            g.files.forEach { f ->
                if (selectedDuplicatePaths.contains(f.path)) total += f.sizeBytes
            }
        }
        total
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 600.dp)
                .heightIn(max = 800.dp)
                .testTag("storage_xray_dialog"),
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
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PieChart,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Storage X-Ray & Duplicates",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Non-root folder breakdown + 3-stage SHA-256 cleaner",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row {
                        IconButton(
                            onClick = onRunScan,
                            enabled = !state.isScanning,
                            modifier = Modifier.testTag("xray_rescan_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Rescan storage")
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close storage X-Ray")
                        }
                    }
                }

                // All Files Access prompt if not yet granted
                if (!hasAllFilesAccess) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = pulseColors.checkpointContainer.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, pulseColors.checkpoint.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = pulseColors.checkpoint
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Grant All Files Access for full X-Ray",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = pulseColors.checkpoint
                                )
                                Text(
                                    text = "Needed to scan all folders (WhatsApp, Downloads, DCIM) and remove duplicates.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            OutlinedButton(onClick = onRequestAllFilesAccess) {
                                Text("Grant")
                            }
                        }
                    }
                }

                // Live Scan Banner
                if (state.isScanning) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = state.stageLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${state.scannedFiles} files • ${NetworkUtils.formatBytes(state.scannedBytes)} scanned",
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                // Tabs: Folder X-Ray | Exact Duplicates
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        modifier = Modifier.testTag("xray_tab_folders")
                    ) {
                        Text("Folder X-Ray (${state.folders.size})", maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                    SegmentedButton(
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        modifier = Modifier.testTag("xray_tab_duplicates")
                    ) {
                        val dupLabel = if (state.totalDuplicateExtraFiles > 0) {
                            "Duplicates (${state.totalDuplicateExtraFiles})"
                        } else "Duplicates (0)"
                        Text(dupLabel, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                }

                // Body
                if (activeTab == 0) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 500.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Visual Category Breakdown Bar
                        if (state.categories.isNotEmpty()) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Scanned: ${NetworkUtils.formatBytes(state.scannedBytes)}",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            if (state.volumeTotalBytes > 0L) {
                                                Text(
                                                    text = "${NetworkUtils.formatBytes(state.volumeFreeBytes)} free",
                                                    style = MonoMetricStyle,
                                                    color = pulseColors.verified
                                                )
                                            }
                                        }

                                        // Color-coded proportional bar
                                        val total = state.scannedBytes.coerceAtLeast(1L).toFloat()
                                        Canvas(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(14.dp)
                                                .clip(RoundedCornerShape(999.dp))
                                        ) {
                                            var curX = 0f
                                            state.categories.forEach { bucket ->
                                                val w = (bucket.totalBytes.toFloat() / total) * size.width
                                                if (w >= 1f) {
                                                    drawRect(
                                                        color = colorForCategory(bucket.category),
                                                        topLeft = Offset(curX, 0f),
                                                        size = Size(w, size.height)
                                                    )
                                                    curX += w
                                                }
                                            }
                                        }

                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            state.categories.forEach { bucket ->
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(8.dp)
                                                            .clip(CircleShape)
                                                            .background(colorForCategory(bucket.category))
                                                    )
                                                    Text(
                                                        text = "${bucket.category.label}: ${NetworkUtils.formatBytes(bucket.totalBytes)}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (state.folders.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Biggest Folders (1-Tap Queue to Send or USB SSD)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            items(state.folders.take(25), key = { it.path }) { folder ->
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Folder,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = folder.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${NetworkUtils.formatBytes(folder.totalBytes)} • ${folder.fileCount} files",
                                                    style = MonoMetricStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            TextButton(
                                                onClick = { onQueuePathToSend(folder.path) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                            ) {
                                                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Send", style = MaterialTheme.typography.labelMedium)
                                            }
                                            TextButton(
                                                onClick = { onQueuePathToUsbCopy(folder.path) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                            ) {
                                                Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(3.dp))
                                                Text("USB", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                        LinearProgressIndicator(
                                            progress = { folder.shareOfRoot.coerceAtLeast(0.02f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(999.dp)),
                                            color = MaterialTheme.colorScheme.primary,
                                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                            strokeCap = StrokeCap.Round
                                        )
                                    }
                                }
                            }
                        }

                        if (state.largestFiles.isNotEmpty()) {
                            item {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Largest Files (>20 MB)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            items(state.largestFiles.take(15), key = { it.path }) { file ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(colorForCategory(file.category))
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = file.name,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${file.parentName} • ${NetworkUtils.formatBytes(file.sizeBytes)}",
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        TextButton(
                                            onClick = { onQueuePathToSend(file.path) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Send", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Tab 2: Exact SHA-256 Duplicates
                    if (state.duplicateGroups.isEmpty() && !state.isScanning) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = pulseColors.verifiedContainer.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = pulseColors.verified,
                                    modifier = Modifier.size(34.dp)
                                )
                                Text(
                                    text = "No Exact Duplicates Found",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = pulseColors.verified
                                )
                                Text(
                                    text = "Your storage has no byte-identical duplicate copies across scanned folders.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        // Reclaimable Banner + Smart Select
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${NetworkUtils.formatBytes(state.totalReclaimableDuplicateBytes)} Reclaimable",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "${state.totalDuplicateExtraFiles} extra copies across ${state.duplicateGroups.size} SHA-256 verified groups",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        val autoPicked = state.duplicateGroups
                                            .flatMap { group -> group.files.filterNot { it.isSuggestedOriginal } }
                                            .map { it.path }
                                            .toSet()
                                        selectedDuplicatePaths = autoPicked
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("xray_smart_select_dups_button")
                                ) {
                                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Smart Select", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 420.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(state.duplicateGroups, key = { it.sha256 }) { group ->
                                DuplicateGroupCard(
                                    group = group,
                                    selectedPaths = selectedDuplicatePaths,
                                    onTogglePath = { path ->
                                        selectedDuplicatePaths = if (selectedDuplicatePaths.contains(path)) {
                                            selectedDuplicatePaths - path
                                        } else {
                                            selectedDuplicatePaths + path
                                        }
                                    }
                                )
                            }
                        }

                        if (selectedDuplicatePaths.isNotEmpty()) {
                            Button(
                                onClick = { showConfirmDeleteDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("xray_delete_selected_dups_button")
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Delete ${selectedDuplicatePaths.size} Duplicate(s) • Free ${NetworkUtils.formatBytes(selectedBytes)}")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showConfirmDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDeleteDialog = false },
            title = { Text("Delete Exact Duplicates?") },
            text = {
                Text(
                    "Permanently remove ${selectedDuplicatePaths.size} SHA-256 verified duplicate file(s) and reclaim ${NetworkUtils.formatBytes(selectedBytes)}? Your kept originals will not be touched."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val toDelete = selectedDuplicatePaths.toList()
                        showConfirmDeleteDialog = false
                        selectedDuplicatePaths = emptySet()
                        onDeleteDuplicates(toDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDeleteDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    selectedPaths: Set<String>,
    onTogglePath: (String) -> Unit
) {
    val pulseColors = LocalPulseColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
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
                        imageVector = Icons.Rounded.FileCopy,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "${group.files.size} identical • ${NetworkUtils.formatBytes(group.fileSizeBytes)} each",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                StatusPill(
                    text = "SHA ${group.sha256.take(6)}",
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HorizontalDivider()
            group.files.forEach { file ->
                val checked = selectedPaths.contains(file.path)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { onTogglePath(file.path) }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = file.name,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = file.folderPath,
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (file.isSuggestedOriginal) {
                        StatusPill(
                            text = "Keep",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified
                        )
                    }
                }
            }
        }
    }
}

private fun colorForCategory(category: StorageMediaCategory): Color = when (category) {
    StorageMediaCategory.VIDEOS -> Color(0xFF5C6BC0)
    StorageMediaCategory.PHOTOS -> Color(0xFF26A69A)
    StorageMediaCategory.ARCHIVES -> Color(0xFFFFA726)
    StorageMediaCategory.APKS -> Color(0xFF66BB6A)
    StorageMediaCategory.DOCS -> Color(0xFF42A5F5)
    StorageMediaCategory.AUDIO -> Color(0xFFAB47BC)
    StorageMediaCategory.OTHER -> Color(0xFF90A4AE)
}

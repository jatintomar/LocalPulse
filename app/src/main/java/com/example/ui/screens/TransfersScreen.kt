package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.CompletedTransferRecord
import com.example.model.PartialStagingMeta
import com.example.model.PersistedSessionRecord
import com.example.network.NetworkUtils
import com.example.ui.components.StatusPill
import com.example.ui.components.iconForMimeType
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TransfersScreen(
    resumableSessions: List<PersistedSessionRecord>,
    stagedPartials: List<PartialStagingMeta>,
    history: List<CompletedTransferRecord>,
    syncProfilesCount: Int = 0,
    externalVolumesCount: Int = 0,
    duplicateReclaimableBytes: Long = 0L,
    diagnosticLogCount: Int = 0,
    onOpenSyncProfiles: () -> Unit = {},
    onOpenExternalDriveCopy: () -> Unit = {},
    onOpenStorageXRay: () -> Unit = {},
    onOpenDiagnosticLogs: () -> Unit = {},
    onExportHistoryReceipt: () -> Unit = {},
    onResumeSession: (PersistedSessionRecord) -> Unit,
    onDiscardSession: (String) -> Unit,
    onDiscardPartial: (String) -> Unit,
    onOpenCompletedFile: (CompletedTransferRecord) -> Unit,
    onRetryFailedRecord: (CompletedTransferRecord) -> Unit = {},
    onRetryAllFailed: () -> Unit = {},
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedSegment by remember { mutableIntStateOf(0) }
    val resumableTotalCount = resumableSessions.size + stagedPartials.size
    val failedHistoryCount = remember(history) { history.count { it.failed } }
    val totalBytesMoved = remember(history) {
        history.filter { !it.failed }.sumOf { it.size.coerceAtLeast(0L) }
    }
    val verifiedCount = remember(history) {
        history.count { !it.failed && it.verifiedSha256 }
    }
    val deltaSavedBytes = remember(history) {
        history.sumOf { it.deltaBytesSaved.coerceAtLeast(0L) }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Transfers",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Disk-persisted checkpoints & SHA-256 verified history",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (history.isNotEmpty()) {
                            IconButton(
                                onClick = onExportHistoryReceipt,
                                modifier = Modifier.testTag("export_history_receipt_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Description,
                                    contentDescription = "Export transfer receipt (.txt or .json)",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(
                            onClick = onOpenDiagnosticLogs,
                            modifier = Modifier.testTag("open_diagnostic_logs_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = "Open diagnostic transfer logs ($diagnosticLogCount events)",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (selectedSegment == 1 && history.isNotEmpty()) {
                            IconButton(
                                onClick = onClearHistory,
                                modifier = Modifier.testTag("clear_history_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteSweep,
                                    contentDescription = "Clear transfer history"
                                )
                            }
                        }
                    }
                }
            }

            // 3-Tile Backup & Storage Utilities Row
            item {
                val pulseColors = LocalPulseColors.current
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TransferUtilityTile(
                        title = "Sync Presets",
                        subtitle = if (syncProfilesCount > 0) "$syncProfilesCount active" else "Auto backup",
                        icon = Icons.Rounded.Sync,
                        accent = MaterialTheme.colorScheme.primary,
                        isHighlighted = syncProfilesCount > 0,
                        onClick = onOpenSyncProfiles,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfers_open_sync_presets_button")
                    )
                    TransferUtilityTile(
                        title = "USB-C SSD",
                        subtitle = if (externalVolumesCount > 0) "$externalVolumesCount mounted" else "OTG / SD",
                        icon = Icons.Rounded.Usb,
                        accent = if (externalVolumesCount > 0) pulseColors.verified else MaterialTheme.colorScheme.tertiary,
                        isHighlighted = externalVolumesCount > 0,
                        onClick = onOpenExternalDriveCopy,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfers_open_otg_copy_button")
                    )
                    TransferUtilityTile(
                        title = "X-Ray",
                        subtitle = if (duplicateReclaimableBytes > 0L) {
                            "${NetworkUtils.formatBytes(duplicateReclaimableBytes)} dup"
                        } else "Scan junk",
                        icon = Icons.Rounded.Analytics,
                        accent = MaterialTheme.colorScheme.secondary,
                        isHighlighted = duplicateReclaimableBytes > 0L,
                        onClick = onOpenStorageXRay,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfers_open_storage_xray_button")
                    )
                }
            }

            // Telemetry Summary Header (shown whenever history or resumable transfers exist)
            if (history.isNotEmpty() || resumableTotalCount > 0) {
                item {
                    TransferTelemetrySummaryStrip(
                        totalMovedBytes = totalBytesMoved,
                        verifiedCount = verifiedCount,
                        totalCompletedCount = history.count { !it.failed },
                        deltaSavedBytes = deltaSavedBytes,
                        resumableCount = resumableTotalCount
                    )
                }
            }

            item {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = selectedSegment == 0,
                        onClick = { selectedSegment = 0 },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        modifier = Modifier.testTag("segment_resumable")
                    ) {
                        Text("Resumable ($resumableTotalCount)")
                    }
                    SegmentedButton(
                        selected = selectedSegment == 1,
                        onClick = { selectedSegment = 1 },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        modifier = Modifier.testTag("segment_history")
                    ) {
                        Text("History (${history.size})")
                    }
                }
            }

            if (selectedSegment == 0) {
                if (resumableSessions.isEmpty() && stagedPartials.isEmpty()) {
                    item {
                        EmptyTransferStateCard(
                            icon = Icons.Rounded.Replay,
                            title = "No Interrupted Transfers",
                            subtitle = "Paused sends, dropped Wi-Fi sessions, and half-received .part files are automatically saved here so you can resume from the exact byte."
                        )
                    }
                } else {
                    if (resumableSessions.isNotEmpty()) {
                        item {
                            Text(
                                text = "Paused / Incomplete Outbound Sessions",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(resumableSessions, key = { it.sessionId }) { session ->
                            ResumableSessionCard(
                                session = session,
                                onResume = { onResumeSession(session) },
                                onDiscard = { onDiscardSession(session.sessionId) }
                            )
                        }
                    }

                    if (stagedPartials.isNotEmpty()) {
                        item {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Staged Incoming Partials (.part)",
                                style = MaterialTheme.typography.titleSmall,
                                color = LocalPulseColors.current.checkpoint
                            )
                        }
                        items(stagedPartials, key = { it.stagingKey }) { partial ->
                            StagedPartialCard(
                                partial = partial,
                                onDiscard = { onDiscardPartial(partial.stagingKey) }
                            )
                        }
                    }
                }
            } else {
                if (history.isEmpty()) {
                    item {
                        EmptyTransferStateCard(
                            icon = Icons.Rounded.History,
                            title = "No Completed Transfers Yet",
                            subtitle = "Files you send or receive over LAN will appear here with SHA-256 verification status, Delta savings, and 1-tap retry for failures."
                        )
                    }
                } else {
                    if (failedHistoryCount > 0) {
                        item {
                            val pulseColors = LocalPulseColors.current
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("retry_all_failed_banner"),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                                ),
                                border = BorderStroke(1.dp, pulseColors.danger.copy(alpha = 0.5f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ErrorOutline,
                                            contentDescription = null,
                                            tint = pulseColors.danger,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Column {
                                            Text(
                                                text = "$failedHistoryCount Failed Transfer(s)",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer
                                            )
                                            Text(
                                                text = "Re-send failed items without picking files again",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Button(
                                        onClick = onRetryAllFailed,
                                        modifier = Modifier.testTag("retry_all_failed_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Retry All")
                                    }
                                }
                            }
                        }
                    }
                    items(history, key = { it.id }) { record ->
                        CompletedHistoryCard(
                            record = record,
                            onClick = { onOpenCompletedFile(record) },
                            onRetry = { onRetryFailedRecord(record) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ResumableSessionCard(
    session: PersistedSessionRecord,
    onResume: () -> Unit,
    onDiscard: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val totalBytes = session.files.sumOf { it.size }
    val sentBytes = session.files.sumOf { it.bytesTransferred.coerceAtMost(it.size) }
    val frac = if (totalBytes > 0L) (sentBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
    val doneCount = session.files.count { it.status == "COMPLETED" || it.status == "SKIPPED_COMPLETED" }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("resumable_session_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, pulseColors.checkpoint.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "To ${session.peerAlias}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${session.peerIp}:${session.peerPort} • $doneCount/${session.files.size} files complete",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(
                    text = "${(frac * 100).toInt()}%",
                    containerColor = pulseColors.checkpointContainer,
                    contentColor = pulseColors.checkpoint
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            LinearProgressIndicator(
                progress = { frac },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = pulseColors.checkpoint,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "${NetworkUtils.formatBytes(sentBytes)} / ${NetworkUtils.formatBytes(totalBytes)} • Updated ${formatTime(session.updatedAtEpochMs)}",
                style = MonoMetricStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onResume,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("resume_persisted_session_button")
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Resume")
                }
                TextButton(
                    onClick = onDiscard,
                    modifier = Modifier.testTag("discard_persisted_session_button")
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Discard")
                }
            }
        }
    }
}

@Composable
private fun StagedPartialCard(
    partial: PartialStagingMeta,
    onDiscard: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val frac = if (partial.totalSize > 0L) {
        (partial.receivedBytes.toDouble() / partial.totalSize.toDouble()).toFloat().coerceIn(0f, 1f)
    } else 0f

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("staged_partial_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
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
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(pulseColors.checkpointContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.HourglassTop,
                            contentDescription = "Staged partial file",
                            tint = pulseColors.checkpoint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = partial.relativePath ?: partial.fileName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "From ${partial.senderAlias} • ${NetworkUtils.formatBytes(partial.receivedBytes)} / ${NetworkUtils.formatBytes(partial.totalSize)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onDiscard,
                    modifier = Modifier.testTag("discard_partial_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Discard staged partial",
                        tint = pulseColors.danger
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            LinearProgressIndicator(
                progress = { frac },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = pulseColors.checkpoint,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round
            )

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Auto-resumes from byte ${partial.receivedBytes} when sender reconnects",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CompletedHistoryCard(
    record: CompletedTransferRecord,
    onClick: () -> Unit,
    onRetry: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val isReceive = record.direction == "RECEIVE"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("history_item_card"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (record.failed) pulseColors.danger.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        when {
                            record.failed -> MaterialTheme.colorScheme.errorContainer
                            isReceive -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (record.failed) Icons.Rounded.ErrorOutline else iconForMimeType(record.mimeType, record.fileName),
                    contentDescription = null,
                    tint = when {
                        record.failed -> MaterialTheme.colorScheme.onErrorContainer
                        isReceive -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = record.relativePath ?: record.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (isReceive) Icons.AutoMirrored.Rounded.CallReceived else Icons.AutoMirrored.Rounded.CallMade,
                        contentDescription = if (isReceive) "Received" else "Sent",
                        tint = if (record.failed) pulseColors.danger else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "${if (isReceive) "From" else "To"} ${record.peerAlias} • ${NetworkUtils.formatBytes(record.size)}",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (record.failed && !record.errorMessage.isNullOrBlank()) {
                    Text(
                        text = record.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = pulseColors.danger,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = formatTime(record.completedAtEpochMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (record.failed) {
                        StatusPill(
                            text = "Failed",
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = pulseColors.danger,
                            icon = Icons.Rounded.ErrorOutline
                        )
                    } else if (record.verifiedSha256) {
                        StatusPill(
                            text = "SHA-256",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified,
                            icon = Icons.Rounded.VerifiedUser
                        )
                    }
                    if (record.deltaBytesSaved > 0L) {
                        StatusPill(
                            text = "Delta -${NetworkUtils.formatBytes(record.deltaBytesSaved)}",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified,
                            icon = Icons.Rounded.Bolt
                        )
                    }
                    if (record.resumedFromBytes > 0L) {
                        StatusPill(
                            text = "Resumed",
                            containerColor = pulseColors.checkpointContainer,
                            contentColor = pulseColors.checkpoint,
                            icon = Icons.Rounded.Replay
                        )
                    }
                }
            }

            if (record.failed) {
                FilledTonalButton(
                    onClick = onRetry,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("retry_failed_history_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Retry failed transfer",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Retry")
                }
            }
        }
    }
}

@Composable
private fun EmptyTransferStateCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp)
                )
            }
            Text(
                text = title,
                style = MonoHeaderStyle,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

@Composable
private fun TransferUtilityTile(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: androidx.compose.ui.graphics.Color,
    isHighlighted: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isHighlighted) 1.4.dp else 1.dp,
            color = if (isHighlighted) accent.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = accent.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MonoMetricStyle,
                color = if (isHighlighted) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatTime(epochMs: Long): String {
    val formatter = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
    return formatter.format(Date(epochMs))
}

@Composable
private fun TransferTelemetrySummaryStrip(
    totalMovedBytes: Long,
    verifiedCount: Int,
    totalCompletedCount: Int,
    deltaSavedBytes: Long,
    resumableCount: Int
) {
    val pulseColors = LocalPulseColors.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("transfers_telemetry_summary"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TelemetryStatCell(
                label = "Total Moved",
                value = NetworkUtils.formatBytes(totalMovedBytes),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            TelemetryStatCell(
                label = "SHA-256 OK",
                value = "$verifiedCount / $totalCompletedCount",
                accent = pulseColors.verified,
                modifier = Modifier.weight(1f)
            )
            TelemetryStatCell(
                label = if (deltaSavedBytes > 0L) "Delta Saved" else "Checkpoints",
                value = if (deltaSavedBytes > 0L) NetworkUtils.formatBytes(deltaSavedBytes) else "$resumableCount queued",
                accent = if (deltaSavedBytes > 0L) MaterialTheme.colorScheme.secondary else pulseColors.checkpoint,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun TelemetryStatCell(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MonoHeaderStyle,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

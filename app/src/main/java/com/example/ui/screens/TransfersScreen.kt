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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
    onOpenSyncProfiles: () -> Unit = {},
    onOpenExternalDriveCopy: () -> Unit = {},
    onOpenStorageXRay: () -> Unit = {},
    onResumeSession: (PersistedSessionRecord) -> Unit,
    onDiscardSession: (String) -> Unit,
    onDiscardPartial: (String) -> Unit,
    onOpenCompletedFile: (CompletedTransferRecord) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedSegment by remember { mutableIntStateOf(0) }
    val resumableTotalCount = resumableSessions.size + stagedPartials.size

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
                    Column {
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

            // 3-Tile Backup & Storage Utilities Row
            item {
                val pulseColors = LocalPulseColors.current
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TransferUtilityTile(
                        title = "Sync Presets",
                        subtitle = if (syncProfilesCount > 0) "$syncProfilesCount saved" else "Auto backup",
                        icon = Icons.Rounded.Sync,
                        accent = MaterialTheme.colorScheme.primary,
                        onClick = onOpenSyncProfiles,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfers_open_sync_presets_button")
                    )
                    TransferUtilityTile(
                        title = "USB-C SSD",
                        subtitle = if (externalVolumesCount > 0) "$externalVolumesCount drive" else "OTG / SD",
                        icon = Icons.Rounded.Usb,
                        accent = if (externalVolumesCount > 0) pulseColors.verified else MaterialTheme.colorScheme.tertiary,
                        onClick = onOpenExternalDriveCopy,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfers_open_otg_copy_button")
                    )
                    TransferUtilityTile(
                        title = "X-Ray",
                        subtitle = if (duplicateReclaimableBytes > 0L) {
                            "${NetworkUtils.formatBytes(duplicateReclaimableBytes)} dup"
                        } else "Cleaner",
                        icon = Icons.Rounded.PieChart,
                        accent = MaterialTheme.colorScheme.secondary,
                        onClick = onOpenStorageXRay,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfers_open_storage_xray_button")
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
                            subtitle = "Files you send or receive over LAN will appear here with SHA-256 verification status and resume stats."
                        )
                    }
                } else {
                    items(history, key = { it.id }) { record ->
                        CompletedHistoryCard(
                            record = record,
                            onClick = { onOpenCompletedFile(record) }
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
    onClick: () -> Unit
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
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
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
                        if (isReceive) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.secondaryContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = iconForMimeType(record.mimeType, record.fileName),
                    contentDescription = null,
                    tint = if (isReceive) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSecondaryContainer,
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
                        tint = MaterialTheme.colorScheme.primary,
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = formatTime(record.completedAtEpochMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (record.verifiedSha256) {
                        StatusPill(
                            text = "SHA-256",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified,
                            icon = Icons.Rounded.VerifiedUser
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
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(38.dp)
            )
            Text(
                text = title,
                style = MonoHeaderStyle,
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

@Composable
private fun TransferUtilityTile(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

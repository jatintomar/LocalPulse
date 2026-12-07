package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.network.NetworkUtils
import com.example.root.DeltaDryRunFileStatus
import com.example.root.DeltaDryRunReport
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle

@Composable
fun DeltaDryRunDialog(
    report: DeltaDryRunReport?,
    isScanning: Boolean,
    errorMessage: String?,
    onRescan: () -> Unit,
    onStartCloneNow: () -> Unit,
    onDismiss: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val pulseEmerald = pulseColors.verified
    val pulseAmber = pulseColors.checkpoint
    val pulseError = pulseColors.danger
    var filterMode by remember(report?.scannedAtMs) { mutableStateOf("ALL") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Difference,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Column {
                            Text(
                                text = "Pre-Clone Delta Preview",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = report?.let {
                                    "Peer ${it.targetIp} • scanned in ${String.format("%.1fs", it.durationMs / 1000.0)}"
                                } ?: "Comparing file indexes before transferring a single byte",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("delta_dry_run_close_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close delta preview")
                    }
                }

                when {
                    isScanning -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(36.dp),
                                    strokeWidth = 3.dp
                                )
                                Text(
                                    text = "Comparing indexes with 2nd phone…",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Zero bytes will be written. Checking exact sizes, timestamps, and receiver free space.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    !errorMessage.isNullOrBlank() -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    report != null -> {
                        // Top 2 KPI tiles: Unchanged (Skipped) vs Will Send (Delta)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            DeltaSummaryKpiTile(
                                title = "Unchanged (Skip)",
                                primaryValue = NetworkUtils.formatBytes(report.skippedBytes),
                                subtitle = "${report.skippedFilesCount} identical files",
                                accent = pulseEmerald,
                                modifier = Modifier.weight(1f)
                            )
                            DeltaSummaryKpiTile(
                                title = "Will Send (Delta)",
                                primaryValue = NetworkUtils.formatBytes(report.toSendBytes),
                                subtitle = "${report.newFilesCount} new • ${report.modifiedFilesCount} modified",
                                accent = if (report.toSendFilesCount == 0) pulseEmerald else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // Receiver Free Space check pill
                        report.receiverFreeBytes?.let { freeNow ->
                            val freeAfter = report.receiverFreeAfterSyncBytes ?: freeNow
                            val ok = report.hasEnoughSpace
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = if (ok) {
                                    pulseEmerald.copy(alpha = 0.12f)
                                } else {
                                    pulseError.copy(alpha = 0.14f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    (if (ok) pulseEmerald else pulseError).copy(alpha = 0.4f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (ok) Icons.Rounded.Storage else Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = if (ok) pulseEmerald else pulseError,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = if (ok) {
                                            "Receiver free: ${NetworkUtils.formatBytes(freeNow)} → ${NetworkUtils.formatBytes(freeAfter.coerceAtLeast(0L))} after sync"
                                        } else {
                                            "Low space on 2nd phone: ${NetworkUtils.formatBytes(freeNow)} free, needs ${NetworkUtils.formatBytes(report.toSendBytes)}"
                                        },
                                        style = MonoMetricStyle,
                                        color = if (ok) pulseEmerald else pulseError,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Per-section breakdown
                        if (report.sections.isNotEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "SECTION BREAKDOWN",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    report.sections.forEach { sec ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = sec.sectionName,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "Skip ${sec.skippedFiles} • Send ${sec.toSendFiles} (${NetworkUtils.formatBytes(sec.toSendBytes)})",
                                                style = MonoMetricStyle,
                                                color = if (sec.toSendFiles == 0) pulseEmerald else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Changed files diff preview list
                        if (report.sampleChangedFiles.isEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = pulseEmerald.copy(alpha = 0.12f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = pulseEmerald
                                    )
                                    Text(
                                        text = "Both phones are already 100% synced for the selected sections! Nothing new to transfer.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = filterMode == "ALL",
                                    onClick = { filterMode = "ALL" },
                                    label = { Text("All (${report.sampleChangedFiles.size})") },
                                    modifier = Modifier.testTag("delta_filter_all")
                                )
                                FilterChip(
                                    selected = filterMode == "NEW",
                                    onClick = { filterMode = "NEW" },
                                    label = { Text("New (${report.newFilesCount})") },
                                    modifier = Modifier.testTag("delta_filter_new")
                                )
                                FilterChip(
                                    selected = filterMode == "MODIFIED",
                                    onClick = { filterMode = "MODIFIED" },
                                    label = { Text("Modified (${report.modifiedFilesCount})") },
                                    modifier = Modifier.testTag("delta_filter_modified")
                                )
                            }

                            val filteredFiles = remember(report.sampleChangedFiles, filterMode) {
                                when (filterMode) {
                                    "NEW" -> report.sampleChangedFiles.filter { it.status == DeltaDryRunFileStatus.NEW }
                                    "MODIFIED" -> report.sampleChangedFiles.filter { it.status == DeltaDryRunFileStatus.MODIFIED }
                                    else -> report.sampleChangedFiles
                                }
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 100.dp, max = 210.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            ) {
                                LazyColumn(
                                    contentPadding = PaddingValues(vertical = 6.dp, horizontal = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(filteredFiles, key = { "${it.sectionName}:${it.relativePath}" }) { item ->
                                        val isNew = item.status == DeltaDryRunFileStatus.NEW
                                        val badgeColor = if (isNew) pulseEmerald else pulseAmber
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = badgeColor.copy(alpha = 0.16f)
                                            ) {
                                                Text(
                                                    text = if (isNew) "NEW" else "MOD",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = badgeColor,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                            Text(
                                                text = item.relativePath,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                text = NetworkUtils.formatBytes(item.sizeBytes),
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        HorizontalDivider(
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onRescan,
                        enabled = !isScanning,
                        modifier = Modifier.testTag("delta_dry_run_rescan_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Re-Scan")
                    }

                    Button(
                        onClick = onStartCloneNow,
                        enabled = !isScanning && report != null && report.toSendFilesCount > 0,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("delta_dry_run_start_clone_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(
                            imageVector = if (report != null && report.toSendFilesCount == 0) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.Bolt
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                report == null -> "Start Clone"
                                report.toSendFilesCount == 0 -> "Already 100% Synced"
                                else -> "Start Delta Clone (${NetworkUtils.formatBytes(report.toSendBytes)})"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeltaSummaryKpiTile(
    title: String,
    primaryValue: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = accent.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.32f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = primaryValue,
                style = MonoHeaderStyle,
                color = accent,
                fontWeight = FontWeight.Bold,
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

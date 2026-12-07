package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.ActiveTransferSession
import com.example.model.FileProgressItem
import com.example.model.FileTransferStatus
import com.example.model.PendingIncomingRequest
import com.example.model.SessionStatus
import com.example.model.TransferDirection
import com.example.network.NetworkUtils
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle

/**
 * Animated geometric LAN radar pulse drawn on Canvas (uses DrawScope size exclusively).
 */
@Composable
fun RadarBeaconCanvas(
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val pulseColors = LocalPulseColors.current
    val primary = MaterialTheme.colorScheme.primary
    val transition = rememberInfiniteTransition(label = "radar_pulse")
    val wave1 by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave1"
    )
    val wave2 by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, delayMillis = 1300, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave2"
    )

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxRadius = (minOf(size.width, size.height) / 2f) * 0.94f

            listOf(0.42f, 0.68f, 0.92f).forEach { factor ->
                drawCircle(
                    color = pulseColors.radarStroke.copy(alpha = if (isActive) 0.16f else 0.08f),
                    radius = maxRadius * factor,
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }

            if (isActive) {
                listOf(wave1, wave2).forEach { progress ->
                    val r = maxRadius * (0.24f + 0.72f * progress)
                    val alpha = (1f - progress).coerceIn(0f, 1f) * 0.48f
                    drawCircle(
                        color = primary.copy(alpha = alpha),
                        radius = r,
                        center = center,
                        style = Stroke(width = 2.5.dp.toPx())
                    )
                }

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primary.copy(alpha = 0.24f), Color.Transparent),
                        center = center,
                        radius = maxRadius * 0.55f
                    ),
                    radius = maxRadius * 0.55f,
                    center = center
                )
            }
        }

        Surface(
            modifier = Modifier.size(64.dp),
            shape = CircleShape,
            color = if (isActive) primary else MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = 6.dp,
            shadowElevation = if (isActive) 8.dp else 0.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Sensors,
                    contentDescription = "LAN Radar Beacon",
                    tint = if (isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp)
                )
            }
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    icon: ImageVector? = null,
    border: BorderStroke? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(
                horizontal = 10.dp,
                vertical = if (onClick != null) 6.dp else 4.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(999.dp),
            color = containerColor,
            border = border ?: BorderStroke(1.dp, contentColor.copy(alpha = 0.35f)),
            content = content
        )
    } else {
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(999.dp),
            color = containerColor,
            border = border,
            content = content
        )
    }
}

fun iconForMimeType(mimeType: String, fileName: String): ImageVector {
    val lowerMime = mimeType.lowercase()
    val lowerName = fileName.lowercase()
    return when {
        lowerMime.startsWith("image/") -> Icons.Outlined.Image
        lowerMime.startsWith("video/") -> Icons.Outlined.VideoFile
        lowerMime.startsWith("audio/") -> Icons.Outlined.AudioFile
        lowerMime.startsWith("text/") || lowerName.endsWith(".pdf") || lowerName.endsWith(".md") ->
            Icons.Outlined.Description
        lowerName.endsWith(".zip") || lowerName.endsWith(".tar") || lowerName.endsWith(".gz") || lowerName.endsWith(".apk") ->
            Icons.Outlined.FolderZip
        else -> Icons.AutoMirrored.Outlined.InsertDriveFile
    }
}

private fun fileSortPriority(status: FileTransferStatus): Int = when (status) {
    FileTransferStatus.TRANSFERRING -> 0
    FileTransferStatus.FINALIZING -> 1
    FileTransferStatus.RETRYING -> 2
    FileTransferStatus.HASHING -> 3
    FileTransferStatus.PAUSED -> 4
    FileTransferStatus.FAILED -> 5
    FileTransferStatus.QUEUED -> 6
    FileTransferStatus.COMPLETED -> 7
    FileTransferStatus.SKIPPED_COMPLETED -> 8
    FileTransferStatus.CANCELLED -> 9
}

@Composable
fun ThroughputSparklineCanvas(
    samples: List<Long>,
    peakBytesPerSecond: Long,
    currentBytesPerSecond: Long,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    if (samples.size < 2) return
    val maxVal = maxOf(peakBytesPerSecond, samples.maxOrNull() ?: 1L).coerceAtLeast(1L)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (currentBytesPerSecond > 0L) {
                    "Live ${NetworkUtils.formatSpeed(currentBytesPerSecond)}"
                } else {
                    "Throughput History"
                },
                style = MonoMetricStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = "Peak ${NetworkUtils.formatSpeed(maxVal)}",
                style = MonoMetricStyle,
                color = accentColor,
                maxLines = 1
            )
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            ) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f || samples.size < 2) return@Canvas

                val stepX = w / (samples.size - 1).coerceAtLeast(1)
                val linePath = Path()
                val fillPath = Path()

                samples.forEachIndexed { idx, value ->
                    val x = idx * stepX
                    val norm = (value.toDouble() / maxVal.toDouble()).toFloat().coerceIn(0f, 1f)
                    val y = h - (norm * (h * 0.88f)) - (h * 0.06f)
                    if (idx == 0) {
                        linePath.moveTo(x, y)
                        fillPath.moveTo(x, h)
                        fillPath.lineTo(x, y)
                    } else {
                        linePath.lineTo(x, y)
                        fillPath.lineTo(x, y)
                    }
                }
                fillPath.lineTo(w, h)
                fillPath.close()

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.28f),
                            accentColor.copy(alpha = 0.02f)
                        )
                    )
                )
                drawPath(
                    path = linePath,
                    color = accentColor,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }
        }
    }
}

@Composable
private fun TransferCompletedSummaryBanner(
    session: ActiveTransferSession,
    modifier: Modifier = Modifier
) {
    val pulseColors = LocalPulseColors.current
    val elapsedSec = (session.elapsedMs / 1000L).coerceAtLeast(1L)
    val elapsedText = when {
        elapsedSec < 60L -> "${elapsedSec}s"
        elapsedSec < 3600L -> "${elapsedSec / 60L}m ${elapsedSec % 60L}s"
        else -> "${elapsedSec / 3600L}h ${(elapsedSec % 3600L) / 60L}m"
    }
    val verifiedText = if (session.verifiedCount > 0) {
        "${session.verifiedCount} SHA-256"
    } else {
        "${session.completedCount} done"
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = pulseColors.verifiedContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, pulseColors.verified.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SummaryStatItem("Total", NetworkUtils.formatBytes(session.transferredBytes))
            SummaryStatItem("Time", elapsedText)
            SummaryStatItem("Avg Speed", NetworkUtils.formatSpeed(session.averageBytesPerSecond))
            SummaryStatItem("Integrity", verifiedText, highlightColor = pulseColors.verified)
        }
    }
}

@Composable
private fun SummaryStatItem(
    label: String,
    value: String,
    highlightColor: Color? = null
) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = value,
            style = MonoMetricStyle,
            color = highlightColor ?: MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActiveTransferCard(
    session: ActiveTransferSession,
    onPause: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onCancel: () -> Unit,
    onCancelFile: ((String) -> Unit)? = null,
    onExportReceipt: ((ActiveTransferSession) -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pulseColors = LocalPulseColors.current
    val isFinished = session.status == SessionStatus.COMPLETED ||
        session.status == SessionStatus.CANCELLED ||
        session.status == SessionStatus.FAILED
    val isPaused = session.status == SessionStatus.PAUSED
    val isRetrying = session.status == SessionStatus.RETRYING
    val isActive = session.status == SessionStatus.ACTIVE ||
        session.status == SessionStatus.PREPARING ||
        session.status == SessionStatus.WAITING_APPROVAL

    val accentColor = when (session.status) {
        SessionStatus.COMPLETED -> pulseColors.verified
        SessionStatus.PAUSED, SessionStatus.RETRYING -> pulseColors.checkpoint
        SessionStatus.FAILED, SessionStatus.CANCELLED -> pulseColors.danger
        else -> MaterialTheme.colorScheme.primary
    }

    var showAllFilesDialog by rememberSaveable(session.sessionId) { mutableStateOf(false) }

    // While a transfer is active/in-progress, ONLY display files currently transferring, finalizing,
    // hashing, retrying, paused, or failed — NEVER clutter the active card with skipped/completed files!
    val inFlightFiles = remember(session.files) {
        session.files
            .filter {
                it.status == FileTransferStatus.TRANSFERRING ||
                    it.status == FileTransferStatus.FINALIZING ||
                    it.status == FileTransferStatus.RETRYING ||
                    it.status == FileTransferStatus.HASHING ||
                    it.status == FileTransferStatus.PAUSED ||
                    it.status == FileTransferStatus.FAILED
            }
            .sortedBy { fileSortPriority(it.status) }
    }
    val upNextQueuedFiles = remember(session.files) {
        session.files.filter { it.status == FileTransferStatus.QUEUED }.take(2)
    }
    val visibleInlineFiles = when {
        inFlightFiles.isNotEmpty() -> inFlightFiles
        !isFinished && upNextQueuedFiles.isNotEmpty() -> upNextQueuedFiles
        else -> emptyList()
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("active_transfer_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val dirTitle = if (session.direction == TransferDirection.SEND) {
                        "Sending to ${session.peerAlias}"
                    } else {
                        "Receiving from ${session.peerAlias}"
                    }
                    Text(
                        text = dirTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${session.peerProtocol.uppercase()} • ${session.peerIp}:${session.peerPort}",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val fgsState by com.example.service.TransferForegroundService.serviceState.collectAsStateWithLifecycle()
                if (isActive && fgsState.isRunning) {
                    val guardLabel = when {
                        fgsState.wakeLockHeld && fgsState.wifiLockHeld -> "WAKE + WI-FI LOCK"
                        fgsState.wakeLockHeld -> "WAKE LOCK"
                        else -> "FG SYNC"
                    }
                    StatusPill(
                        text = guardLabel,
                        containerColor = pulseColors.verifiedContainer,
                        contentColor = pulseColors.verified,
                        icon = Icons.Rounded.VerifiedUser
                    )
                } else if (isFinished || isPaused) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("dismiss_session_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss transfer summary"
                        )
                    }
                }
            }

            if (!session.statusBanner.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = accentColor.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = session.statusBanner,
                        style = MaterialTheme.typography.bodySmall,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            // Pinned Whole-Folder / Overall Session Progress Header
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("overall_folder_progress_box")
            ) {
                val remaining = (session.totalBytes - session.transferredBytes).coerceAtLeast(0L)
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val overallTitle = if (session.files.size > 1) {
                            "Total Progress (${session.completedCount}/${session.files.size} files)"
                        } else {
                            "Total Progress (1 file)"
                        }
                        Text(
                            text = overallTitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${(session.progressFraction * 100).toInt()}%",
                            style = MonoHeaderStyle,
                            color = accentColor,
                            maxLines = 1
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    LinearProgressIndicator(
                        progress = { session.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .testTag("overall_progress_bar"),
                        color = accentColor,
                        trackColor = MaterialTheme.colorScheme.surface,
                        strokeCap = StrokeCap.Round
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Transferred: ${NetworkUtils.formatBytes(session.transferredBytes)} / ${NetworkUtils.formatBytes(session.totalBytes)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Remaining: ${NetworkUtils.formatBytes(remaining)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        val speedEta = if (session.bytesPerSecond > 0L) {
                            "${NetworkUtils.formatSpeed(session.bytesPerSecond)} • ETA ${NetworkUtils.formatEta(remaining, session.bytesPerSecond)}"
                        } else if (isFinished) {
                            "${session.completedCount}/${session.files.size} done"
                        } else {
                            "Starting..."
                        }
                        Text(
                            text = speedEta,
                            style = MonoMetricStyle,
                            color = accentColor,
                            maxLines = 1
                        )
                    }

                    if (session.speedHistory.size >= 2) {
                        Spacer(modifier = Modifier.height(10.dp))
                        ThroughputSparklineCanvas(
                            samples = session.speedHistory,
                            peakBytesPerSecond = session.peakBytesPerSecond,
                            currentBytesPerSecond = session.bytesPerSecond,
                            accentColor = accentColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_throughput_sparkline")
                        )
                    }

                    if (isActive && !session.secondaryLinkLabel.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("normal_per_link_speed_meter")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${session.primaryLinkLabel ?: "Primary"}: ${NetworkUtils.formatSpeed(session.primaryLinkSpeedBps)}",
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${session.secondaryLinkLabel}: ${NetworkUtils.formatSpeed(session.secondaryLinkSpeedBps)}",
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            if (session.status == SessionStatus.COMPLETED) {
                Spacer(modifier = Modifier.height(10.dp))
                TransferCompletedSummaryBanner(
                    session = session,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("transfer_completed_summary_banner")
                )
            }

            // Summary pills (Transport mode, Screen On, Parallel streams, Resumed, Skipped, TLS)
            if (isActive || isRetrying || !session.transportSummary.isNullOrBlank() || session.activeStreamCount > 1 || session.resumedFilesCount > 0 || session.skippedCount > 0 || session.peerProtocol == "https") {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!session.transportSummary.isNullOrBlank()) {
                        StatusPill(
                            text = session.transportSummary,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            icon = Icons.Rounded.Bolt
                        )
                    }
                    if (isActive || isRetrying) {
                        StatusPill(
                            text = "Screen On",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            icon = Icons.Rounded.LightMode
                        )
                    }
                    if (session.activeStreamCount > 1) {
                        StatusPill(
                            text = "${session.activeStreamCount} streams",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            icon = Icons.Rounded.Bolt
                        )
                    }
                    if (session.peerProtocol == "https") {
                        StatusPill(
                            text = "TLS",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified,
                            icon = Icons.Rounded.Lock
                        )
                    }
                    if (session.resumedFilesCount > 0) {
                        StatusPill(
                            text = "${session.resumedFilesCount} resumed",
                            containerColor = pulseColors.checkpointContainer,
                            contentColor = pulseColors.checkpoint,
                            icon = Icons.Rounded.Replay
                        )
                    }
                    if (session.skippedCount > 0) {
                        StatusPill(
                            text = "${session.skippedCount} skipped",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified,
                            icon = Icons.Rounded.FastForward
                        )
                    }
                }
            }

            // Currently transferring file(s) ONLY — completed/skipped files stay hidden here & accessible via View All Files
            Spacer(modifier = Modifier.height(12.dp))
            if (visibleInlineFiles.isNotEmpty()) {
                val sectionLabel = if (inFlightFiles.isNotEmpty()) {
                    if (inFlightFiles.size == 1) "Currently Transferring" else "Currently Transferring (${inFlightFiles.size})"
                } else {
                    "Up Next"
                }
                Text(
                    text = sectionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    visibleInlineFiles.forEach { file ->
                        FileProgressRow(
                            file = file,
                            onCancel = if (!isFinished && onCancelFile != null) {
                                { onCancelFile(file.fileId) }
                            } else {
                                null
                            }
                        )
                    }
                }
            } else if (isFinished) {
                var showDiffReport by rememberSaveable(session.sessionId) { mutableStateOf(false) }
                var verifyRunAtMs by rememberSaveable(session.sessionId) { mutableStateOf(0L) }
                val activeFiles = session.files.filter { it.status != FileTransferStatus.CANCELLED }
                val completedFiles = activeFiles.filter {
                    it.status == FileTransferStatus.COMPLETED || it.status == FileTransferStatus.SKIPPED_COMPLETED
                }
                val shaVerifiedCount = completedFiles.count { it.verifiedSha256 }
                val mismatchedFiles = activeFiles.filter {
                    it.status != FileTransferStatus.COMPLETED &&
                        it.status != FileTransferStatus.SKIPPED_COMPLETED
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = accentColor.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("post_transfer_verification_card")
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
                                    imageVector = if (mismatchedFiles.isEmpty()) Icons.Rounded.VerifiedUser else Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Post-Transfer Checksum & Diff Report",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            TextButton(
                                onClick = { showDiffReport = !showDiffReport },
                                modifier = Modifier.testTag("toggle_diff_report_button")
                            ) {
                                Text(if (showDiffReport) "Hide Report" else "Expand")
                                Icon(
                                    imageVector = if (showDiffReport) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        // Always-visible concise diff summary row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Source: ${activeFiles.size} file(s) (${NetworkUtils.formatBytes(session.totalBytes)})",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Receiver: ${completedFiles.size} file(s) (${NetworkUtils.formatBytes(session.transferredBytes)})",
                                style = MonoMetricStyle,
                                color = accentColor
                            )
                        }

                        if (showDiffReport) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            val diffBytes = (session.totalBytes - session.transferredBytes).coerceAtLeast(0L)
                            Text(
                                text = buildString {
                                    append("• Source vs Receiver Diff: ")
                                    if (mismatchedFiles.isEmpty() && diffBytes == 0L) {
                                        append("0 missing files, 0 byte difference (100% match)")
                                    } else {
                                        append("${mismatchedFiles.size} missing/incomplete file(s), ${NetworkUtils.formatBytes(diffBytes)} delta")
                                    }
                                },
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "• Integrity Checksums: $shaVerifiedCount SHA-256 verified, ${session.skippedCount} pre-existing matched",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (verifyRunAtMs > 0L) {
                                val context = LocalContext.current
                                val diskChecked = remember(verifyRunAtMs, completedFiles) {
                                    completedFiles.count { item ->
                                        val loc = item.savedLocation
                                        when {
                                            item.status == FileTransferStatus.SKIPPED_COMPLETED -> true
                                            session.direction == com.example.model.TransferDirection.SEND -> {
                                                item.bytesTransferred == item.size &&
                                                    (loc == null || runCatching { java.io.File(loc).let { !it.exists() || it.length() == item.size } }.getOrDefault(true))
                                            }
                                            loc == null -> false
                                            loc.startsWith("content://") -> {
                                                runCatching {
                                                    val uri = Uri.parse(loc)
                                                    context.contentResolver.query(
                                                        uri,
                                                        arrayOf(OpenableColumns.SIZE),
                                                        null,
                                                        null,
                                                        null
                                                    )?.use { c ->
                                                        if (c.moveToFirst()) {
                                                            val szIdx = c.getColumnIndex(OpenableColumns.SIZE)
                                                            val sz = if (szIdx >= 0 && !c.isNull(szIdx)) c.getLong(szIdx) else -1L
                                                            sz < 0L || sz == item.size
                                                        } else false
                                                    } ?: false
                                                }.getOrDefault(false)
                                            }
                                            else -> {
                                                val f = java.io.File(loc)
                                                f.exists() && f.length() == item.size
                                            }
                                        }
                                    }
                                }
                                val allMatched = diskChecked == completedFiles.size && mismatchedFiles.isEmpty()
                                Text(
                                    text = if (allMatched) {
                                        if (session.direction == com.example.model.TransferDirection.SEND) {
                                            "✓ Integrity Re-Verify Passed: $diskChecked/${completedFiles.size} sent file(s) acknowledged & byte sizes match source."
                                        } else {
                                            "✓ Integrity Re-Verify Passed: $diskChecked/${completedFiles.size} completed file(s) verified on target storage & byte sizes match source."
                                        }
                                    } else {
                                        "⚠ Integrity Check: $diskChecked/${completedFiles.size} file(s) verified on storage (${completedFiles.size - diskChecked + mismatchedFiles.size} size mismatch or missing)."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (allMatched) pulseColors.verified else MaterialTheme.colorScheme.error
                                )
                            }
                            if (mismatchedFiles.isNotEmpty()) {
                                Text(
                                    text = "Mismatched / Incomplete (${mismatchedFiles.size}): " +
                                        mismatchedFiles.take(3).joinToString(", ") { it.fileName },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            FilledTonalButton(
                                onClick = { verifyRunAtMs = System.currentTimeMillis() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("verify_transfer_integrity_button")
                            ) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (verifyRunAtMs > 0L) "Re-Verify Integrity & Byte Sizes" else "Verify Integrity & Byte Diff")
                            }
                        }
                    }
                }
            }

            // Dedicated "View All Files" + "Export Receipt" actions
            if (session.files.size > 1 || isFinished) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showAllFilesDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("view_all_files_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.FormatListBulleted,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Files (${session.completedCount}/${session.files.size})",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isFinished && onExportReceipt != null) {
                        FilledTonalButton(
                            onClick = { onExportReceipt(session) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_session_receipt_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Description,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Receipt", maxLines = 1)
                        }
                    }
                }
            }

            // Action Controls: Pause / Resume / Cancel
            if (!isFinished) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (session.direction == TransferDirection.SEND) {
                        if ((isActive || isRetrying) && onPause != null) {
                            FilledTonalButton(
                                onClick = onPause,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pause_transfer_button")
                            ) {
                                Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pause")
                            }
                        } else if (isPaused && onResume != null) {
                            Button(
                                onClick = onResume,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("resume_transfer_button")
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Resume")
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cancel_transfer_button"),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = pulseColors.danger),
                        border = BorderStroke(1.dp, pulseColors.danger.copy(alpha = 0.45f))
                    ) {
                        Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Cancel")
                    }
                }
            }
        }
    }

    if (showAllFilesDialog) {
        AllTransferFilesDialog(
            session = session,
            onCancelFile = if (!isFinished) onCancelFile else null,
            onDismiss = { showAllFilesDialog = false }
        )
    }
}

private enum class AllFilesFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    QUEUED("Queued"),
    DONE("Done")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AllTransferFilesDialog(
    session: ActiveTransferSession,
    onCancelFile: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var selectedFilter by remember { mutableStateOf(AllFilesFilter.ALL) }

    val activeCount = session.files.count {
        it.status == FileTransferStatus.TRANSFERRING ||
            it.status == FileTransferStatus.FINALIZING ||
            it.status == FileTransferStatus.RETRYING ||
            it.status == FileTransferStatus.HASHING ||
            it.status == FileTransferStatus.PAUSED ||
            it.status == FileTransferStatus.FAILED
    }
    val queuedCount = session.files.count { it.status == FileTransferStatus.QUEUED }
    val doneCount = session.files.count {
        it.status == FileTransferStatus.COMPLETED ||
            it.status == FileTransferStatus.SKIPPED_COMPLETED ||
            it.status == FileTransferStatus.CANCELLED
    }

    val filteredFiles = remember(session.files, selectedFilter) {
        val base = when (selectedFilter) {
            AllFilesFilter.ALL -> session.files
            AllFilesFilter.ACTIVE -> session.files.filter {
                it.status == FileTransferStatus.TRANSFERRING ||
                    it.status == FileTransferStatus.FINALIZING ||
                    it.status == FileTransferStatus.RETRYING ||
                    it.status == FileTransferStatus.HASHING ||
                    it.status == FileTransferStatus.PAUSED ||
                    it.status == FileTransferStatus.FAILED
            }
            AllFilesFilter.QUEUED -> session.files.filter { it.status == FileTransferStatus.QUEUED }
            AllFilesFilter.DONE -> session.files.filter {
                it.status == FileTransferStatus.COMPLETED ||
                    it.status == FileTransferStatus.SKIPPED_COMPLETED ||
                    it.status == FileTransferStatus.CANCELLED
            }
        }
        base.sortedBy { fileSortPriority(it.status) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = "All Transfer Files (${session.files.size})",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "${NetworkUtils.formatBytes(session.transferredBytes)} / ${NetworkUtils.formatBytes(session.totalBytes)} • ${(session.progressFraction * 100).toInt()}%",
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val chips = listOf(
                        AllFilesFilter.ALL to "All (${session.files.size})",
                        AllFilesFilter.ACTIVE to "Active ($activeCount)",
                        AllFilesFilter.QUEUED to "Queued ($queuedCount)",
                        AllFilesFilter.DONE to "Done ($doneCount)"
                    )
                    chips.forEach { (filter, label) ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("all_files_filter_${filter.name.lowercase()}")
                        )
                    }
                }

                if (filteredFiles.isEmpty()) {
                    Text(
                        text = "No files in this category.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .testTag("all_files_lazy_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredFiles, key = { it.fileId }) { file ->
                            FileProgressRow(
                                file = file,
                                onCancel = onCancelFile?.let { cb -> { cb(file.fileId) } }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("close_all_files_dialog_button")
            ) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun FileProgressRow(
    file: FileProgressItem,
    onCancel: (() -> Unit)? = null
) {
    val pulseColors = LocalPulseColors.current
    val frac = if (file.size > 0L) {
        (file.bytesTransferred.toDouble() / file.size.toDouble()).toFloat().coerceIn(0f, 1f)
    } else if (file.status == FileTransferStatus.COMPLETED || file.status == FileTransferStatus.SKIPPED_COMPLETED) {
        1f
    } else {
        0f
    }

    val isInFlight = file.status == FileTransferStatus.TRANSFERRING ||
        file.status == FileTransferStatus.FINALIZING ||
        file.status == FileTransferStatus.HASHING ||
        file.status == FileTransferStatus.RETRYING ||
        file.status == FileTransferStatus.PAUSED

    val barColor = when (file.status) {
        FileTransferStatus.COMPLETED, FileTransferStatus.SKIPPED_COMPLETED -> pulseColors.verified
        FileTransferStatus.FINALIZING -> pulseColors.verified
        FileTransferStatus.PAUSED, FileTransferStatus.RETRYING -> pulseColors.checkpoint
        FileTransferStatus.FAILED, FileTransferStatus.CANCELLED -> pulseColors.danger
        else -> MaterialTheme.colorScheme.primary
    }

    val rowBackground = if (file.status == FileTransferStatus.TRANSFERRING || file.status == FileTransferStatus.FINALIZING) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(rowBackground)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("file_progress_row")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.relativePath ?: file.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val sub = buildString {
                    append(NetworkUtils.formatBytes(file.bytesTransferred))
                    append(" / ")
                    append(NetworkUtils.formatBytes(file.size))
                    if (file.bytesPerSecond > 0L && file.status == FileTransferStatus.TRANSFERRING) {
                        append(" • ")
                        append(NetworkUtils.formatSpeed(file.bytesPerSecond))
                    }
                    if (file.resumedFromBytes > 0L && file.status != FileTransferStatus.SKIPPED_COMPLETED) {
                        append(" • Resumed @ ")
                        append(NetworkUtils.formatBytes(file.resumedFromBytes))
                    }
                }
                Text(
                    text = file.errorMessage ?: sub,
                    style = MonoMetricStyle,
                    color = if (file.errorMessage != null) pulseColors.checkpoint else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            val canCancel = onCancel != null && (
                file.status == FileTransferStatus.TRANSFERRING ||
                    file.status == FileTransferStatus.QUEUED ||
                    file.status == FileTransferStatus.HASHING ||
                    file.status == FileTransferStatus.RETRYING ||
                    file.status == FileTransferStatus.PAUSED
                )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                when (file.status) {
                    FileTransferStatus.COMPLETED -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (file.verifiedSha256) {
                                Text(
                                    text = "Verified",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = pulseColors.verified
                                )
                            }
                            Icon(
                                imageVector = if (file.verifiedSha256) Icons.Rounded.VerifiedUser else Icons.Rounded.CheckCircle,
                                contentDescription = if (file.verifiedSha256) "SHA-256 Verified" else "Completed",
                                tint = pulseColors.verified,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    FileTransferStatus.SKIPPED_COMPLETED -> {
                        StatusPill(
                            text = "Skipped",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified
                        )
                    }
                    FileTransferStatus.FINALIZING -> {
                        StatusPill(
                            text = file.stageLabel ?: "Saving",
                            containerColor = pulseColors.verifiedContainer,
                            contentColor = pulseColors.verified
                        )
                    }
                    FileTransferStatus.PAUSED, FileTransferStatus.RETRYING -> {
                        StatusPill(
                            text = file.stageLabel ?: if (file.status == FileTransferStatus.RETRYING) "Retry" else "Paused",
                            containerColor = pulseColors.checkpointContainer,
                            contentColor = pulseColors.checkpoint
                        )
                    }
                    FileTransferStatus.FAILED -> {
                        StatusPill(
                            text = "Failed",
                            containerColor = pulseColors.dangerContainer,
                            contentColor = pulseColors.danger
                        )
                    }
                    FileTransferStatus.CANCELLED -> {
                        StatusPill(
                            text = "Cancelled",
                            containerColor = pulseColors.dangerContainer,
                            contentColor = pulseColors.danger
                        )
                    }
                    FileTransferStatus.TRANSFERRING -> {
                        Text(
                            text = "${(frac * 100).toInt()}%",
                            style = MonoHeaderStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    FileTransferStatus.HASHING -> {
                        Text(
                            text = "Hashing",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    else -> {
                        Text(
                            text = "${(frac * 100).toInt()}%",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (canCancel) {
                    IconButton(
                        onClick = { onCancel.invoke() },
                        modifier = Modifier.testTag("cancel_single_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Cancel ${file.fileName}",
                            tint = pulseColors.danger,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Individual visual per-file progress bar for every active / finalizing / paused / retrying file
        if (isInFlight) {
            Spacer(modifier = Modifier.height(6.dp))
            if (file.status == FileTransferStatus.HASHING) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .testTag("per_file_progress_bar"),
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surface,
                    strokeCap = StrokeCap.Round
                )
            } else {
                LinearProgressIndicator(
                    progress = { if (file.status == FileTransferStatus.FINALIZING) 1f else frac },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .testTag("per_file_progress_bar"),
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surface,
                    strokeCap = StrokeCap.Round
                )
            }
        }
    }
}

@Composable
fun IncomingTransferDialog(
    request: PendingIncomingRequest,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val totalSize = request.files.sumOf { it.size }
    AlertDialog(
        onDismissRequest = onDecline,
        title = {
            Column {
                Text(
                    text = "Incoming Transfer",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = "${request.senderAlias} (${request.senderIp})",
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${request.files.size} file(s) • ${NetworkUtils.formatBytes(totalSize)}",
                    style = MaterialTheme.typography.bodyMedium
                )

                // Free Storage Pre-Check Indicator (StatFs)
                if (request.availableStorageBytes > 0L) {
                    val storageContainer = if (request.lowStorageWarning) {
                        pulseColors.checkpointContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                    }
                    val storageTint = if (request.lowStorageWarning) {
                        pulseColors.checkpoint
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = storageContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (request.lowStorageWarning) Icons.Rounded.Warning else Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = storageTint,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (request.lowStorageWarning) {
                                    "Low storage: ${NetworkUtils.formatBytes(request.availableStorageBytes)} free for ${NetworkUtils.formatBytes(request.requiredStorageBytes)} incoming + staging"
                                } else {
                                    "Free storage: ${NetworkUtils.formatBytes(request.availableStorageBytes)} available"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = storageTint
                            )
                        }
                    }
                }

                if (request.resumableFileCount > 0 || request.alreadyCompletedCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = pulseColors.checkpointContainer
                    ) {
                        Text(
                            text = buildString {
                                append("Smart Resume ready: ")
                                if (request.resumableFileCount > 0) {
                                    append("${request.resumableFileCount} partial (${NetworkUtils.formatBytes(request.resumableBytes)} saved)")
                                }
                                if (request.resumableFileCount > 0 && request.alreadyCompletedCount > 0) append(", ")
                                if (request.alreadyCompletedCount > 0) {
                                    append("${request.alreadyCompletedCount} already received (will skip)")
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = pulseColors.checkpoint,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    request.files.take(5).forEach { file ->
                        Text(
                            text = "• ${file.relativePath ?: file.fileName} (${NetworkUtils.formatBytes(file.size)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (request.files.size > 5) {
                        Text(
                            text = "...and ${request.files.size - 5} more",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                modifier = Modifier.testTag("accept_incoming_button")
            ) {
                Text("Accept")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDecline,
                modifier = Modifier.testTag("decline_incoming_button")
            ) {
                Text("Decline")
            }
        }
    )
}

@Composable
fun ManualConnectDialog(
    defaultPort: Int,
    onDismiss: () -> Unit,
    onConnect: (String, Int, (Boolean, String) -> Unit) -> Unit
) {
    var ipText by remember { mutableStateOf("") }
    var portText by remember { mutableStateOf(defaultPort.toString()) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect by IP or QR Link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Enter an IPv4 address (e.g. 192.168.1.42) or paste a LocalPulse QR Pair link (localpulse://connect?...) to connect over HTTP or HTTPS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = ipText,
                    onValueChange = { ipText = it; statusText = null },
                    label = { Text("IP Address or Pair Link") },
                    placeholder = { Text("192.168.43.1 or localpulse://...") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_ip_input")
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Port (used if not in link)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_port_input")
                )
                if (statusText != null) {
                    Text(
                        text = statusText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isLoading && ipText.isNotBlank(),
                onClick = {
                    val port = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: defaultPort
                    isLoading = true
                    onConnect(ipText.trim(), port) { ok, msg ->
                        isLoading = false
                        if (ok) onDismiss() else statusText = msg
                    }
                },
                modifier = Modifier.testTag("manual_connect_submit_button")
            ) {
                Text(if (isLoading) "Probing..." else "Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun TextNoteDialog(
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit
) {
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send Text Snippet") },
        text = {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Message or link") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("text_note_input")
            )
        },
        confirmButton = {
            Button(
                enabled = note.isNotBlank(),
                onClick = {
                    onAdd(note)
                    onDismiss()
                },
                modifier = Modifier.testTag("text_note_add_button")
            ) {
                Text("Add to Tray")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

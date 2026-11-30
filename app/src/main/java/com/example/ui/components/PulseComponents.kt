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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

            // Subtle static technical rings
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

                // Soft central radial glow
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

        // Core beacon badge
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
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
        else -> Icons.Outlined.InsertDriveFile
    }
}

@Composable
fun ActiveTransferCard(
    session: ActiveTransferSession,
    onPause: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onCancel: () -> Unit,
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
                        text = "${session.peerIp}:${session.peerPort}",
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

            Spacer(modifier = Modifier.height(12.dp))

            // Overall byte progress + speed + ETA
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${NetworkUtils.formatBytes(session.transferredBytes)} / ${NetworkUtils.formatBytes(session.totalBytes)}",
                    style = MonoHeaderStyle,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val remaining = (session.totalBytes - session.transferredBytes).coerceAtLeast(0L)
                val speedText = if (session.bytesPerSecond > 0L) {
                    "${NetworkUtils.formatSpeed(session.bytesPerSecond)} • ${NetworkUtils.formatEta(remaining, session.bytesPerSecond)}"
                } else {
                    "${(session.progressFraction * 100).toInt()}%"
                }
                Text(
                    text = speedText,
                    style = MonoMetricStyle,
                    color = accentColor
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            LinearProgressIndicator(
                progress = { session.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = accentColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round
            )

            // Resume & Folder-Skip Summary Pills
            if (session.resumedFilesCount > 0 || session.skippedCount > 0) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

            // Per-file list (up to 6 displayed cleanly, with overflow indicator)
            Spacer(modifier = Modifier.height(12.dp))
            val displayedFiles = session.files.take(6)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                displayedFiles.forEach { file ->
                    FileProgressRow(file = file)
                }
                if (session.files.size > displayedFiles.size) {
                    Text(
                        text = "+${session.files.size - displayedFiles.size} more files (${session.completedCount}/${session.files.size} complete)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Action Controls: Pause / Resume / Cancel
            if (!isFinished) {
                Spacer(modifier = Modifier.height(14.dp))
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
}

@Composable
private fun FileProgressRow(file: FileProgressItem) {
    val pulseColors = LocalPulseColors.current
    val frac = if (file.size > 0L) {
        (file.bytesTransferred.toDouble() / file.size.toDouble()).toFloat().coerceIn(0f, 1f)
    } else if (file.status == FileTransferStatus.COMPLETED || file.status == FileTransferStatus.SKIPPED_COMPLETED) {
        1f
    } else {
        0f
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 10.dp, vertical = 8.dp)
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
                    if (file.resumedFromBytes > 0L && file.status != FileTransferStatus.SKIPPED_COMPLETED) {
                        append(" (offset ")
                        append(NetworkUtils.formatBytes(file.resumedFromBytes))
                        append(")")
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

            when (file.status) {
                FileTransferStatus.COMPLETED -> {
                    Icon(
                        imageVector = if (file.verifiedSha256) Icons.Rounded.VerifiedUser else Icons.Rounded.CheckCircle,
                        contentDescription = if (file.verifiedSha256) "SHA-256 Verified" else "Completed",
                        tint = pulseColors.verified,
                        modifier = Modifier.size(18.dp)
                    )
                }
                FileTransferStatus.SKIPPED_COMPLETED -> {
                    StatusPill(
                        text = "Skipped",
                        containerColor = pulseColors.verifiedContainer,
                        contentColor = pulseColors.verified
                    )
                }
                FileTransferStatus.PAUSED, FileTransferStatus.RETRYING -> {
                    StatusPill(
                        text = if (file.status == FileTransferStatus.RETRYING) "Retry" else "Paused",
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
                else -> {
                    Text(
                        text = "${(frac * 100).toInt()}%",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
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
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    request.files.take(4).forEach { file ->
                        Text(
                            text = "• ${file.relativePath ?: file.fileName} (${NetworkUtils.formatBytes(file.size)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (request.files.size > 4) {
                        Text(
                            text = "...and ${request.files.size - 4} more",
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
        title = { Text("Connect by IP Address") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Connect directly to any LocalPulse or LocalSend v2 peer on your Wi-Fi network (or 127.0.0.1 for local loopback test).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = ipText,
                    onValueChange = { ipText = it; statusText = null },
                    label = { Text("IPv4 Address") },
                    placeholder = { Text("e.g. 192.168.1.42") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_ip_input")
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Port") },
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

package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.NetworkPing
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.DiscoveredDevice
import com.example.network.LinkBenchmarkProgress
import com.example.network.LinkBenchmarkResult
import com.example.network.NetworkUtils
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LinkBenchmarkDialog(
    target: DiscoveredDevice,
    progress: LinkBenchmarkProgress,
    result: LinkBenchmarkResult?,
    onRunBenchmark: () -> Unit,
    onApplyRecommended: (LinkBenchmarkResult) -> Unit,
    onDismiss: () -> Unit
) {
    val pulseColors = LocalPulseColors.current

    LaunchedEffect(target.ip, target.port) {
        if (result?.peerIp != target.ip && !progress.isRunning) {
            onRunBenchmark()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 520.dp)
                .testTag("link_benchmark_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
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
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = "Link Benchmark",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Column {
                            Text(
                                text = "Hardware Bottleneck Profiler",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${target.alias} • ${target.ip}:${target.port}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("benchmark_close_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close benchmark")
                    }
                }

                if (progress.isRunning) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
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
                                    text = progress.stageTitle.ifBlank { "Running speed & latency test..." },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${(progress.fraction * 100).toInt()}%",
                                    style = MonoHeaderStyle,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { progress.fraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(999.dp)),
                                strokeCap = StrokeCap.Round
                            )
                            if (progress.liveBytesPerSecond > 0L) {
                                Text(
                                    text = "Live throughput: ${NetworkUtils.formatSpeed(progress.liveBytesPerSecond)}",
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                if (!progress.error.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = pulseColors.dangerContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = progress.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = pulseColors.danger,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (result != null && !progress.isRunning) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusPill(
                            text = result.linkTypeLabel,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            icon = Icons.Rounded.Wifi
                        )
                        result.wifiBandLabel?.let { band ->
                            StatusPill(
                                text = band,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        result.usbNegotiatedSpeedLabel?.let { usbLabel ->
                            val isUsb2 = usbLabel.contains("USB 2.0", ignoreCase = true)
                            StatusPill(
                                text = usbLabel,
                                containerColor = if (isUsb2) pulseColors.checkpointContainer else pulseColors.verifiedContainer,
                                contentColor = if (isUsb2) pulseColors.checkpoint else pulseColors.verified,
                                icon = Icons.Rounded.Usb
                            )
                        }
                        if (result.diskRandom4kIops > 0) {
                            StatusPill(
                                text = "${result.diskRandom4kIops} 4K IOPS",
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(
                            text = if (result.tlsActive) "HTTPS TLS" else "Plain HTTP",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }

                    // 3-Stage Hardware Bottleneck Breakdown Bars ("Why Am I Getting X MB/s?")
                    val netPeakBps = maxOf(
                        result.uploadBytesPerSec,
                        result.downloadBytesPerSec,
                        result.dualPathUploadBytesPerSec
                    )
                    val maxStageBps = maxOf(
                        result.diskReadBytesPerSec,
                        netPeakBps,
                        result.diskWriteBytesPerSec,
                        1L
                    )
                    val limitingStage = when {
                        result.bottleneckStage == "STORAGE_READ" -> "READ"
                        result.bottleneckStage == "STORAGE_WRITE" -> "WRITE"
                        result.bottleneckStage == "LINK" || result.bottleneckStage == "TLS_CPU" || result.bottleneckStage == "LATENCY" -> "LINK"
                        else -> {
                            val minVal = minOf(
                                result.diskReadBytesPerSec.takeIf { it > 0L } ?: Long.MAX_VALUE,
                                netPeakBps.takeIf { it > 0L } ?: Long.MAX_VALUE,
                                result.diskWriteBytesPerSec.takeIf { it > 0L } ?: Long.MAX_VALUE
                            )
                            when (minVal) {
                                result.diskReadBytesPerSec -> "READ"
                                result.diskWriteBytesPerSec -> "WRITE"
                                else -> "LINK"
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("benchmark_3stage_bars_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "3-Stage Speed Pipeline",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            ProfilerStageBarRow(
                                label = "1. Source UFS Read",
                                speedBps = result.diskReadBytesPerSec,
                                maxBps = maxStageBps,
                                isLimiter = limitingStage == "READ" && result.bottleneckStage != "HEALTHY",
                                accentColor = if (limitingStage == "READ" && result.bottleneckStage != "HEALTHY") pulseColors.checkpoint else MaterialTheme.colorScheme.primary
                            )
                            ProfilerStageBarRow(
                                label = "2. ${result.linkTypeLabel} Link",
                                speedBps = netPeakBps,
                                maxBps = maxStageBps,
                                isLimiter = limitingStage == "LINK" && result.bottleneckStage != "HEALTHY",
                                accentColor = if (limitingStage == "LINK" && result.bottleneckStage != "HEALTHY") pulseColors.checkpoint else MaterialTheme.colorScheme.primary
                            )
                            ProfilerStageBarRow(
                                label = "3. Local Storage Write",
                                speedBps = result.diskWriteBytesPerSec,
                                maxBps = maxStageBps,
                                isLimiter = limitingStage == "WRITE" && result.bottleneckStage != "HEALTHY",
                                accentColor = if (limitingStage == "WRITE" && result.bottleneckStage != "HEALTHY") pulseColors.checkpoint else MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    // Primary Throughput Metrics (Tabular Monospace)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BenchmarkMetricBox(
                            label = "Upload",
                            value = NetworkUtils.formatSpeed(result.uploadBytesPerSec),
                            icon = Icons.Rounded.Upload,
                            modifier = Modifier.weight(1f)
                        )
                        BenchmarkMetricBox(
                            label = "Download",
                            value = NetworkUtils.formatSpeed(result.downloadBytesPerSec),
                            icon = Icons.Rounded.Download,
                            modifier = Modifier.weight(1f)
                        )
                        BenchmarkMetricBox(
                            label = "UFS Write",
                            value = NetworkUtils.formatSpeed(result.diskWriteBytesPerSec),
                            icon = Icons.Rounded.Storage,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Peer RTT Latency & Jitter Card
                    if (result.avgRttMs > 0.0) {
                        val (latencyQuality, latencyColor, latencyBg) = when {
                            result.avgRttMs < 5.0 && result.jitterMs < 3.0 ->
                                Triple("Ultra-Low", pulseColors.verified, pulseColors.verifiedContainer)
                            result.avgRttMs < 15.0 && result.jitterMs < 8.0 ->
                                Triple("Great LAN", pulseColors.verified, pulseColors.verifiedContainer)
                            result.avgRttMs < 35.0 ->
                                Triple("Moderate", pulseColors.checkpoint, pulseColors.checkpointContainer)
                            else ->
                                Triple("High Jitter", pulseColors.danger, pulseColors.dangerContainer)
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("benchmark_latency_card")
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
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.NetworkPing,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "Peer Latency (RTT Ping)",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    StatusPill(
                                        text = latencyQuality,
                                        containerColor = latencyBg,
                                        contentColor = latencyColor
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    LatencyStatCell(
                                        label = "Avg RTT",
                                        value = String.format(Locale.US, "%.1f ms", result.avgRttMs)
                                    )
                                    LatencyStatCell(
                                        label = "Min / Max",
                                        value = String.format(Locale.US, "%.1f / %.1f ms", result.minRttMs, result.maxRttMs)
                                    )
                                    LatencyStatCell(
                                        label = "Jitter",
                                        value = String.format(Locale.US, "±%.1f ms", result.jitterMs)
                                    )
                                }
                            }
                        }
                    }

                    // Dual-Path Multipath Breakdown Card (when peer reachable on 2 paths)
                    if (!result.secondaryIp.isNullOrBlank() && result.dualPathUploadBytesPerSec > 0L) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("benchmark_dual_path_card")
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
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Bolt,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "Dual-Path Multipath Breakdown",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    val gainSign = if (result.dualPathGainPercent >= 0) "+" else ""
                                    StatusPill(
                                        text = "$gainSign${result.dualPathGainPercent}% Boost",
                                        containerColor = if (result.dualPathGainPercent > 0) pulseColors.verifiedContainer else MaterialTheme.colorScheme.surfaceVariant,
                                        contentColor = if (result.dualPathGainPercent > 0) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    LatencyStatCell(
                                        label = "Primary (${result.linkTypeLabel.take(10)})",
                                        value = NetworkUtils.formatSpeed(result.uploadBytesPerSec)
                                    )
                                    LatencyStatCell(
                                        label = "Path 2 (${(result.secondaryLinkLabel ?: "LAN").take(10)})",
                                        value = NetworkUtils.formatSpeed(result.secondaryUploadBytesPerSec)
                                    )
                                    LatencyStatCell(
                                        label = "Combined",
                                        value = NetworkUtils.formatSpeed(result.dualPathUploadBytesPerSec)
                                    )
                                }
                            }
                        }
                    }

                    // Bottleneck Diagnosis & Auto-Tune Recommendation
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = pulseColors.verifiedContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, pulseColors.verified.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = result.bottleneckTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = result.bottleneckDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Recommended: ${result.recommendedStreams}× parallel streams • " +
                                    "${if (result.recommendedHttps) "HTTPS" else "HTTP"} • Chunked ON",
                                style = MonoMetricStyle,
                                color = pulseColors.verified
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRunBenchmark,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("benchmark_rerun_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Re-Test")
                        }
                        Button(
                            onClick = { onApplyRecommended(result) },
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("benchmark_apply_tune_button")
                        ) {
                            Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Apply Auto-Tune")
                        }
                    }
                } else if (!progress.isRunning) {
                    Button(
                        onClick = onRunBenchmark,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("benchmark_start_button")
                    ) {
                        Text("Run Speed & Latency Test")
                    }
                }
            }
        }
    }
}

@Composable
private fun LatencyStatCell(
    label: String,
    value: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@Composable
private fun BenchmarkMetricBox(
    label: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            Text(
                text = value,
                style = MonoHeaderStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ProfilerStageBarRow(
    label: String,
    speedBps: Long,
    maxBps: Long,
    isLimiter: Boolean,
    accentColor: androidx.compose.ui.graphics.Color
) {
    val fraction = if (maxBps > 0L) (speedBps.toFloat() / maxBps.toFloat()).coerceIn(0.06f, 1f) else 0f
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isLimiter) FontWeight.Bold else FontWeight.Medium,
                    color = if (isLimiter) accentColor else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isLimiter) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = accentColor.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "BOTTLENECK",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Text(
                text = if (speedBps > 0L) NetworkUtils.formatSpeed(speedBps) else "—",
                style = MonoMetricStyle,
                fontWeight = FontWeight.SemiBold,
                color = if (isLimiter) accentColor else MaterialTheme.colorScheme.onSurface
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = accentColor,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round
        )
    }
}

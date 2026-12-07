package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeviceThermostat
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.ActiveJobBanner
import com.example.data.DeviceHealthSnapshot
import com.example.data.ThermalLevel
import com.example.network.NetworkUtils
import com.example.ui.theme.AmberCheckpointDark
import com.example.ui.theme.CoralErrorDark
import com.example.ui.theme.EmeraldVerifiedDark
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure `#000000` AMOLED Black Screen Transfer Mode:
 * Turns off nearly all OLED pixels during multi-100 GB clones/backups to save battery and
 * prevent heat & screen burn-in (with gentle pixel drift every 45 seconds).
 */
@Composable
fun AmoledTransferSaverOverlay(
    banner: ActiveJobBanner?,
    health: DeviceHealthSnapshot,
    onPauseOrCancel: () -> Unit,
    onResume: () -> Unit,
    onExitSaver: () -> Unit
) {
    BackHandler(onBack = onExitSaver)

    var clockText by remember { mutableStateOf(formatCurrentTime()) }
    var driftIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            clockText = formatCurrentTime()
            if (tick > 0 && tick % 45 == 0) {
                driftIndex = (driftIndex + 1) % 5
            }
            tick++
            delay(1_000L)
        }
    }

    val driftTargetX = when (driftIndex) {
        1 -> 12.dp
        2 -> (-10).dp
        3 -> 8.dp
        4 -> (-12).dp
        else -> 0.dp
    }
    val driftTargetY = when (driftIndex) {
        1 -> (-10).dp
        2 -> 12.dp
        3 -> 10.dp
        4 -> (-8).dp
        else -> 0.dp
    }
    val driftX by animateDpAsState(targetValue = driftTargetX, animationSpec = tween(1200), label = "oledDriftX")
    val driftY by animateDpAsState(targetValue = driftTargetY, animationSpec = tween(1200), label = "oledDriftY")

    val dimText = Color(0xFFA0A8B4)
    val softMuted = Color(0xFF626A76)
    val dimAccent = Color(0xFF34D399).copy(alpha = 0.78f)
    val ringTrack = Color(0xFF1A1D22)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {} // Swallow clicks so background UI cannot be tapped accidentally
            )
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp)
            .testTag("amoled_transfer_saver_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .offset(x = driftX, y = driftY),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Dim Clock + Battery Temp
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = clockText,
                    style = MonoHeaderStyle.copy(fontSize = 26.sp),
                    color = dimText,
                    fontWeight = FontWeight.Light
                )
                if (health.batteryTempC > 0f) {
                    val tempColor = when (health.thermalLevel) {
                        ThermalLevel.HOT -> CoralErrorDark.copy(alpha = 0.85f)
                        ThermalLevel.WARM -> AmberCheckpointDark.copy(alpha = 0.85f)
                        ThermalLevel.COOL -> dimAccent
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF0E1115),
                        border = BorderStroke(1.dp, tempColor.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeviceThermostat,
                                contentDescription = null,
                                tint = tempColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f°C", health.batteryTempC),
                                style = MonoMetricStyle,
                                color = tempColor
                            )
                            if (health.batteryPercent >= 0) {
                                Text(
                                    text = "• ${health.batteryPercent}%",
                                    style = MonoMetricStyle,
                                    color = softMuted
                                )
                            }
                        }
                    }
                }
            }

            if (banner != null) {
                // Dim Circular Progress Ring + Live Speed
                Box(
                    modifier = Modifier.size(196.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val sweep = if (banner.indeterminate) 0.25f else banner.progressFraction.coerceIn(0f, 1f)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokePx = 9.dp.toPx()
                        drawArc(
                            color = ringTrack,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = if (banner.isPaused) AmberCheckpointDark.copy(alpha = 0.7f) else dimAccent,
                            startAngle = -90f,
                            sweepAngle = 360f * sweep,
                            useCenter = false,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (banner.indeterminate) "ACTIVE" else "${banner.progressPercent}%",
                            style = MonoHeaderStyle.copy(fontSize = 36.sp),
                            color = Color(0xFFDDE4EE),
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = when {
                                banner.isPaused -> "PAUSED"
                                banner.bytesPerSecond > 0L -> NetworkUtils.formatSpeed(banner.bytesPerSecond)
                                else -> "Processing…"
                            },
                            style = MonoMetricStyle.copy(fontSize = 14.sp),
                            color = if (banner.isPaused) AmberCheckpointDark.copy(alpha = 0.85f) else dimAccent
                        )
                    }
                }

                // Active Link badge (e.g., 4x USB + 2x Wi-Fi)
                banner.activeLinkLabel?.takeIf { it.isNotBlank() }?.let { link ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF0D1412),
                        border = BorderStroke(1.dp, dimAccent.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = dimAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = link,
                                style = MonoMetricStyle,
                                color = dimAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Job title + Transferred / Remaining + ETA
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = banner.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFFC9D2DF),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (banner.totalBytes > 0L) {
                        Text(
                            text = "${NetworkUtils.formatBytes(banner.transferredBytes)} / ${NetworkUtils.formatBytes(banner.totalBytes)}",
                            style = MonoMetricStyle.copy(fontSize = 14.sp),
                            color = dimText
                        )
                        val rem = banner.remainingBytes
                        val eta = if (banner.bytesPerSecond > 0L && rem > 0L) {
                            NetworkUtils.formatEta(rem, banner.bytesPerSecond)
                        } else {
                            "--"
                        }
                        Text(
                            text = "Remaining ${NetworkUtils.formatBytes(rem)} • ETA $eta",
                            style = MonoMetricStyle,
                            color = softMuted
                        )
                    } else if (!banner.detail.isNullOrBlank()) {
                        Text(
                            text = banner.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = softMuted,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Dim bottom controls: Pause/Resume/Stop + Wake UI
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = if (banner.canResume) onResume else onPauseOrCancel,
                        border = BorderStroke(1.dp, Color(0xFF2B313B)),
                        modifier = Modifier.testTag("amoled_saver_pause_stop_button")
                    ) {
                        Icon(
                            imageVector = when {
                                banner.canResume -> Icons.Rounded.PlayArrow
                                banner.canPause -> Icons.Rounded.PauseCircle
                                else -> Icons.Rounded.StopCircle
                            },
                            contentDescription = null,
                            tint = when {
                                banner.canResume -> EmeraldVerifiedDark.copy(alpha = 0.85f)
                                banner.canPause -> AmberCheckpointDark.copy(alpha = 0.85f)
                                else -> CoralErrorDark.copy(alpha = 0.85f)
                            },
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                banner.canResume -> "Resume"
                                banner.canPause -> "Pause"
                                else -> "Stop"
                            },
                            color = dimText
                        )
                    }

                    OutlinedButton(
                        onClick = onExitSaver,
                        border = BorderStroke(1.dp, dimAccent.copy(alpha = 0.4f)),
                        modifier = Modifier.testTag("amoled_saver_wake_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Visibility,
                            contentDescription = null,
                            tint = dimAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(text = "Wake Screen", color = Color(0xFFDDE4EE))
                    }
                }
            } else {
                Text(
                    text = "Transfer Complete",
                    style = MaterialTheme.typography.titleLarge,
                    color = dimAccent
                )
                OutlinedButton(
                    onClick = onExitSaver,
                    border = BorderStroke(1.dp, dimAccent.copy(alpha = 0.45f)),
                    modifier = Modifier.testTag("amoled_saver_done_wake_button")
                ) {
                    Text("Return to LocalPulse", color = Color(0xFFDDE4EE))
                }
            }

            Text(
                text = "AMOLED Black Transfer Mode • Pixel-shift active",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF3E4550)
            )
        }
    }
}

private fun formatCurrentTime(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

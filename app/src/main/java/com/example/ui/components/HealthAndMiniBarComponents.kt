package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeviceThermostat
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.ActiveJobBanner
import com.example.data.DeviceHealthSnapshot
import com.example.data.ThermalLevel
import com.example.network.NetworkUtils
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle
import java.util.Locale

/**
 * Floating live mini transfer pill rendered above the navigation bar whenever any
 * transfer, backup, stream, or USB copy job is running while the user browses another tab.
 */
@Composable
fun FloatingMiniTransferBar(
    banner: ActiveJobBanner?,
    health: DeviceHealthSnapshot,
    onTapOpen: () -> Unit,
    onPauseOrCancel: () -> Unit,
    onEnterAmoledSaver: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val pulseColors = LocalPulseColors.current
    AnimatedVisibility(
        visible = banner != null,
        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
        modifier = modifier
    ) {
        val job = banner ?: return@AnimatedVisibility
        val isHot = health.batteryTempC > 0f && health.thermalLevel == ThermalLevel.HOT
        val isWarm = health.batteryTempC > 0f && health.thermalLevel == ThermalLevel.WARM

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(18.dp))
                .clickable(onClick = onTapOpen)
                .testTag("floating_mini_transfer_bar"),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 4.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(
                1.dp,
                if (isHot) MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            )
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (job.isSending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                            contentDescription = if (job.isSending) "Active outgoing job" else "Active incoming job",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = job.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isHot || isWarm) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isHot) MaterialTheme.colorScheme.errorContainer else pulseColors.checkpointContainer
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "%.0f°C", health.batteryTempC),
                                        style = MonoMetricStyle,
                                        color = if (isHot) MaterialTheme.colorScheme.onErrorContainer else pulseColors.checkpoint,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        val metricsText = buildString {
                            if (job.bytesPerSecond > 0L) {
                                append(NetworkUtils.formatSpeed(job.bytesPerSecond))
                            }
                            if (!job.indeterminate && job.progressFraction > 0f) {
                                if (isNotEmpty()) append(" • ")
                                append("${job.progressPercent}%")
                            }
                            if (job.bytesPerSecond > 0L && job.totalBytes > job.transferredBytes) {
                                val eta = NetworkUtils.formatEta(
                                    job.totalBytes - job.transferredBytes,
                                    job.bytesPerSecond
                                )
                                if (eta != "--") {
                                    if (isNotEmpty()) append(" • ")
                                    append("ETA $eta")
                                }
                            }
                            if (isEmpty()) {
                                append(job.currentFileName ?: job.detail ?: "Tap to view progress")
                            }
                        }
                        Text(
                            text = metricsText,
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (onEnterAmoledSaver != null) {
                        IconButton(
                            onClick = onEnterAmoledSaver,
                            modifier = Modifier.testTag("floating_mini_bar_oled_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DarkMode,
                                contentDescription = "Enter AMOLED Black Screen Transfer Mode",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = onPauseOrCancel,
                        modifier = Modifier.testTag("floating_mini_bar_action_button")
                    ) {
                        Icon(
                            imageVector = if (job.canPause) Icons.Rounded.PauseCircle else Icons.Rounded.StopCircle,
                            contentDescription = if (job.canPause) "Pause active transfer" else "Stop active job",
                            tint = if (job.canPause) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                if (job.indeterminate) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { job.progressFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }
        }
    }
}

/**
 * Live hardware telemetry HUD showing Wi-Fi negotiated standard/band/Mbps, USB cable link speed,
 * battery level + temperature thermal state, free storage, and the Thermal Guard toggle.
 */
@Composable
fun ThermalAndLinkHealthCard(
    health: DeviceHealthSnapshot,
    thermalGuardEnabled: Boolean,
    thermalAlertBanner: String? = null,
    onDismissThermalAlert: () -> Unit = {},
    onToggleThermalGuard: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val pulseColors = LocalPulseColors.current
    val (thermalBg, thermalFg) = when (health.thermalLevel) {
        ThermalLevel.COOL -> pulseColors.verifiedContainer to pulseColors.verified
        ThermalLevel.WARM -> pulseColors.checkpointContainer to pulseColors.checkpoint
        ThermalLevel.HOT -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    val borderColor = when {
        !thermalAlertBanner.isNullOrBlank() || health.thermalLevel == ThermalLevel.HOT ->
            MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
        health.thermalLevel == ThermalLevel.WARM ->
            pulseColors.checkpoint.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("thermal_link_health_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeviceThermostat,
                        contentDescription = null,
                        tint = thermalFg,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Link & Thermal Health",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (health.batteryTempC > 0f) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = thermalBg
                        ) {
                            Text(
                                text = "${health.thermalLevel.label} • ${String.format(Locale.US, "%.1f°C", health.batteryTempC)}",
                                style = MonoMetricStyle,
                                color = thermalFg,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                FilterChip(
                    selected = thermalGuardEnabled,
                    onClick = { onToggleThermalGuard(!thermalGuardEnabled) },
                    label = {
                        Text(
                            text = if (thermalGuardEnabled) "Guard ${health.thermalGuardThresholdC}°C" else "Guard Off",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                    },
                    modifier = Modifier.testTag("thermal_guard_chip")
                )
            }

            if (!thermalAlertBanner.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("thermal_alert_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = "Thermal Guard Alert",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = thermalAlertBanner,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onDismissThermalAlert,
                            modifier = Modifier.testTag("dismiss_thermal_banner_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss thermal alert",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Row 1: Wi-Fi negotiated link + USB cable link
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HealthMetricPill(
                    icon = Icons.Rounded.Wifi,
                    label = "Wi-Fi Link",
                    value = health.wifiSummary,
                    accentColor = if (health.wifiConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                HealthMetricPill(
                    icon = Icons.Rounded.Usb,
                    label = "USB Link",
                    value = health.usbLinkLabel,
                    accentColor = if (health.isUsbHighSpeed) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }

            // Row 2: Battery status + Free internal storage
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val batteryLabel = buildString {
                    if (health.batteryPercent >= 0) {
                        append("${health.batteryPercent}%")
                        if (health.isCharging) append(" Charging")
                    } else {
                        append("--")
                    }
                    if (health.batteryTempC > 0f) {
                        append(" • ${String.format(Locale.US, "%.1f°C", health.batteryTempC)}")
                    }
                }
                HealthMetricPill(
                    icon = if (health.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                    label = "Battery",
                    value = batteryLabel,
                    accentColor = thermalFg,
                    modifier = Modifier.weight(1f)
                )
                val freeText = if (health.freeStorageBytes > 0L) {
                    "${NetworkUtils.formatBytes(health.freeStorageBytes)} free"
                } else {
                    "--"
                }
                HealthMetricPill(
                    icon = Icons.Rounded.Storage,
                    label = "Storage",
                    value = freeText,
                    accentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HealthMetricPill(
    icon: ImageVector,
    label: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(16.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                Text(
                    text = value,
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

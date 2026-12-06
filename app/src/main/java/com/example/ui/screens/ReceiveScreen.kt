package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.DeviceHealthSnapshot
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.network.NetworkUtils
import com.example.ui.components.ActiveTransferCard
import com.example.ui.components.RadarBeaconCanvas
import com.example.ui.components.StatusPill
import com.example.ui.components.ThermalAndLinkHealthCard
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReceiveScreen(
    settings: AppSettings,
    localIps: List<String>,
    isServerRunning: Boolean,
    boundPort: Int,
    isHttpsActive: Boolean,
    serverError: String?,
    activeReceiveSession: ActiveTransferSession?,
    stagedPartialsCount: Int,
    stagedBytesTotal: Long,
    usbCablePlugged: Boolean = false,
    usbTetherEnabled: Boolean = false,
    usbTetherIp: String? = null,
    isUsbActionBusy: Boolean = false,
    isWifiDirectConnected: Boolean = false,
    onOpenWifiDirect: () -> Unit = {},
    onOpenUsbWizard: () -> Unit = {},
    onToggleServer: () -> Unit,
    onToggleQuickSave: (Boolean) -> Unit,
    onRandomizeAlias: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onShowQrPair: () -> Unit,
    onCopiedMessage: (String) -> Unit = {},
    onCancelReceive: (String) -> Unit,
    onCancelReceiveFile: (String, String) -> Unit = { _, _ -> },
    onDismissReceive: () -> Unit,
    onOpenTransfersTab: () -> Unit,
    deviceHealth: DeviceHealthSnapshot = DeviceHealthSnapshot(),
    thermalPausedBanner: String? = null,
    onToggleThermalGuard: (Boolean) -> Unit = {},
    onDismissThermalBanner: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val clipboardManager = LocalClipboardManager.current
    val pulseColors = LocalPulseColors.current
    val primaryIp = localIps.firstOrNull() ?: "127.0.0.1"
    val protoLabel = if (isHttpsActive) "HTTPS" else "HTTP"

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
            // Minimal Header with Quick USB, QR & Refresh Actions
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "LocalPulse",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Offline LAN & USB Receiver",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = onOpenWifiDirect,
                            modifier = Modifier.testTag("receive_wifi_direct_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WifiTethering,
                                contentDescription = "Wi-Fi Direct P2P Mode",
                                tint = if (isWifiDirectConnected) pulseColors.verified else MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = onOpenUsbWizard,
                            modifier = Modifier.testTag("receive_usb_wizard_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cable,
                                contentDescription = "USB Cable Transfer Setup",
                                tint = if (!usbTetherIp.isNullOrBlank()) pulseColors.verified else MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = onShowQrPair,
                            modifier = Modifier.testTag("qr_pair_icon_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCode2,
                                contentDescription = "Show QR Quick Pair code",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = onRefreshNetwork,
                            modifier = Modifier.testTag("refresh_network_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh local network address",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Slimmer Receive Hero Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        if (isServerRunning) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        MaterialTheme.colorScheme.primary.copy(alpha = if (isServerRunning) 0.08f else 0.02f),
                                        MaterialTheme.colorScheme.surface
                                    )
                                )
                            )
                            .padding(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Compact horizontal beacon + identity row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                RadarBeaconCanvas(
                                    isActive = isServerRunning,
                                    modifier = Modifier.size(84.dp)
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StatusPill(
                                            text = if (isServerRunning) "$protoLabel • $boundPort" else "PAUSED",
                                            containerColor = if (isServerRunning) pulseColors.verifiedContainer else MaterialTheme.colorScheme.surfaceVariant,
                                            contentColor = if (isServerRunning) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                                            icon = if (isHttpsActive) Icons.Rounded.Lock else Icons.Rounded.Wifi
                                        )
                                        if (settings.pin.isNotBlank()) {
                                            StatusPill(
                                                text = "PIN",
                                                containerColor = pulseColors.checkpointContainer,
                                                contentColor = pulseColors.checkpoint,
                                                icon = Icons.Rounded.Lock
                                            )
                                        }
                                    }

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = settings.alias,
                                            style = MaterialTheme.typography.titleLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        IconButton(
                                            onClick = onRandomizeAlias,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .testTag("randomize_alias_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Casino,
                                                contentDescription = "Generate random device alias",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            // Tap-to-copy IP Pills (Wi-Fi & USB)
                            val displayIps = localIps.ifEmpty { listOf(primaryIp) }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                displayIps.forEach { ip ->
                                    val isUsbIp = ip.startsWith("192.168.42.") ||
                                        ip.startsWith("192.168.47.") ||
                                        ip.startsWith("192.168.48.") ||
                                        ip.startsWith("192.168.50.")
                                    val copyValue = "$ip:$boundPort"
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isUsbIp) {
                                            pulseColors.verifiedContainer.copy(alpha = 0.85f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                                        },
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                clipboardManager.setText(AnnotatedString(copyValue))
                                                onCopiedMessage("Copied $copyValue")
                                            }
                                            .testTag("copy_ip_pill_$ip")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = (if (isUsbIp) "USB " else "") + copyValue,
                                                style = MonoMetricStyle,
                                                color = if (isUsbIp) pulseColors.verified else MaterialTheme.colorScheme.primary
                                            )
                                            Icon(
                                                imageVector = Icons.Rounded.ContentCopy,
                                                contentDescription = "Copy $copyValue",
                                                tint = if (isUsbIp) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            if (!serverError.isNullOrBlank()) {
                                Text(
                                    text = serverError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }

                            // Single compact control row: Quick Save + Power + QR Pair
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = settings.quickSave,
                                    onClick = { onToggleQuickSave(!settings.quickSave) },
                                    label = { Text(if (settings.quickSave) "Quick Save" else "Confirm", maxLines = 1) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.Bolt,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("quick_save_chip")
                                )

                                FilledTonalButton(
                                    onClick = onToggleServer,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    modifier = Modifier.testTag("toggle_server_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PowerSettingsNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isServerRunning) "Stop" else "Start")
                                }

                                OutlinedButton(
                                    onClick = onShowQrPair,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    modifier = Modifier.testTag("show_qr_pair_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.QrCode2,
                                        contentDescription = "Show QR Pair",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("QR")
                                }
                            }
                        }
                    }
                }
            }

            // Active Receive Transfer Progress Card (if any)
            if (activeReceiveSession != null) {
                item {
                    ActiveTransferCard(
                        session = activeReceiveSession,
                        onCancel = { onCancelReceive(activeReceiveSession.sessionId) },
                        onCancelFile = { fileId -> onCancelReceiveFile(activeReceiveSession.sessionId, fileId) },
                        onDismiss = onDismissReceive
                    )
                }
            }

            // Live Link & Thermal Health Monitor + Auto Thermal Guard HUD
            item {
                ThermalAndLinkHealthCard(
                    health = deviceHealth,
                    thermalGuardEnabled = settings.thermalGuardEnabled,
                    thermalAlertBanner = thermalPausedBanner,
                    onDismissThermalAlert = onDismissThermalBanner,
                    onToggleThermalGuard = onToggleThermalGuard
                )
            }

            // Staged partials checkpoint banner
            if (stagedPartialsCount > 0) {
                item {
                    Card(
                        onClick = onOpenTransfersTab,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("staged_partials_banner"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = pulseColors.checkpointContainer.copy(alpha = 0.7f)),
                        border = BorderStroke(1.dp, pulseColors.checkpoint.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "$stagedPartialsCount Partial File(s) Ready to Resume",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = pulseColors.checkpoint
                                )
                                Text(
                                    text = "${NetworkUtils.formatBytes(stagedBytesTotal)} staged safely",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "View",
                                style = MaterialTheme.typography.labelLarge,
                                color = pulseColors.checkpoint
                            )
                        }
                    }
                }
            }

            // Compact Destination & Integrity Summary Row
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CapabilityTile(
                        title = "Saves To",
                        value = settings.saveFolderDisplayName,
                        icon = Icons.Rounded.FolderOpen,
                        modifier = Modifier.weight(1f)
                    )
                    CapabilityTile(
                        title = "Integrity",
                        value = if (settings.verifySha256) "SHA-256" else "Fast Stream",
                        icon = Icons.Rounded.VerifiedUser,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CapabilityTile(
    title: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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

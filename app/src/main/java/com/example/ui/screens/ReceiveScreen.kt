package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.network.NetworkUtils
import com.example.ui.components.ActiveTransferCard
import com.example.ui.components.RadarBeaconCanvas
import com.example.ui.components.StatusPill
import com.example.ui.components.UsbTetheringDetectedBanner
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle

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
    onEnableOrScanUsb: () -> Unit = {},
    onToggleServer: () -> Unit,
    onToggleQuickSave: (Boolean) -> Unit,
    onRandomizeAlias: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onShowQrPair: () -> Unit,
    onCancelReceive: (String) -> Unit,
    onCancelReceiveFile: (String, String) -> Unit = { _, _ -> },
    onDismissReceive: () -> Unit,
    onOpenTransfersTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pulseColors = LocalPulseColors.current
    val primaryIp = localIps.firstOrNull() ?: "127.0.0.1"
    val protoLabel = if (isHttpsActive) "HTTPS TLS" else "HTTP LAN"

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header row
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
                            text = "LocalSend v2 • Resumable LAN Receiver",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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

            // Auto-Detect & One-Tap USB Tethering Banner (when USB cable is plugged in)
            if (usbCablePlugged || usbTetherEnabled || !usbTetherIp.isNullOrBlank()) {
                item {
                    UsbTetheringDetectedBanner(
                        usbCablePlugged = usbCablePlugged,
                        usbTetherEnabled = usbTetherEnabled,
                        usbTetherIp = usbTetherIp,
                        isBusy = isUsbActionBusy,
                        onEnableOrScanUsb = onEnableOrScanUsb
                    )
                }
            }

            // Hero Radar Beacon Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(26.dp),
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
                                Brush.verticalGradient(
                                    colors = listOf(
                                        MaterialTheme.colorScheme.primary.copy(alpha = if (isServerRunning) 0.08f else 0.02f),
                                        MaterialTheme.colorScheme.surface
                                    )
                                )
                            )
                            .padding(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StatusPill(
                                    text = if (isServerRunning) "$protoLabel • $boundPort" else "RECEIVER PAUSED",
                                    containerColor = if (isServerRunning) pulseColors.verifiedContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = if (isServerRunning) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                                    icon = if (isHttpsActive) Icons.Rounded.Lock else Icons.Rounded.Wifi
                                )
                                if (settings.pin.isNotBlank()) {
                                    StatusPill(
                                        text = "PIN LOCKED",
                                        containerColor = pulseColors.checkpointContainer,
                                        contentColor = pulseColors.checkpoint,
                                        icon = Icons.Rounded.Lock
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            RadarBeaconCanvas(
                                isActive = isServerRunning,
                                modifier = Modifier.size(164.dp)
                            )

                            Spacer(modifier = Modifier.height(10.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = settings.alias,
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                IconButton(
                                    onClick = onRandomizeAlias,
                                    modifier = Modifier.testTag("randomize_alias_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Casino,
                                        contentDescription = "Generate random device alias",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            // Monospace LAN & USB Tethering IP Address Pills
                            val displayIps = localIps.ifEmpty { listOf(primaryIp) }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                displayIps.forEach { ip ->
                                    val isUsbIp = ip.startsWith("192.168.42.") ||
                                        ip.startsWith("192.168.47.") ||
                                        ip.startsWith("192.168.48.") ||
                                        ip.startsWith("192.168.50.")
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isUsbIp) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                                        }
                                    ) {
                                        Text(
                                            text = (if (isUsbIp) "USB • " else "") +
                                                "${if (isHttpsActive) "https" else "http"}://$ip:$boundPort",
                                            style = MonoHeaderStyle,
                                            color = if (isUsbIp) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }

                            if (!serverError.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = serverError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center
                                )
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            // Quick Save, QR Pair & Receiver Power Controls
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = settings.quickSave,
                                    onClick = { onToggleQuickSave(!settings.quickSave) },
                                    label = { Text(if (settings.quickSave) "Quick Save ON" else "Quick Save") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.Bolt,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("quick_save_chip")
                                )

                                FilledTonalButton(
                                    onClick = onToggleServer,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("toggle_server_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PowerSettingsNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isServerRunning) "Stop" else "Start")
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            OutlinedButton(
                                onClick = onShowQrPair,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("show_qr_pair_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.QrCode2,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("QR Code Quick Pair")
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
                                    text = "${NetworkUtils.formatBytes(stagedBytesTotal)} staged safely in app-private storage",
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

            // Receiver Capability Summary Tiles
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CapabilityTile(
                        title = "Destination",
                        value = settings.saveFolderDisplayName,
                        icon = Icons.Rounded.FolderOpen,
                        modifier = Modifier.weight(1f)
                    )
                    CapabilityTile(
                        title = "Integrity",
                        value = if (settings.verifySha256) "SHA-256 Strict" else "Fast Stream",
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
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MonoMetricStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

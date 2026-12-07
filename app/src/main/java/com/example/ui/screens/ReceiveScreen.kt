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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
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
    discoveredPeersCount: Int = 0,
    onRunQuickBenchmark: () -> Unit = {},
    onToggleHttps: (Boolean) -> Unit = {},
    onUpdatePin: (String) -> Unit = {},
    onExportReceipt: (ActiveTransferSession) -> Unit = {},
    onOpenPhoneSwitchWizard: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val clipboardManager = LocalClipboardManager.current
    val pulseColors = LocalPulseColors.current
    val primaryIp = localIps.firstOrNull() ?: "127.0.0.1"
    val protoLabel = if (isHttpsActive) "HTTPS" else "HTTP"
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showQuickPinDialog by remember { mutableStateOf(false) }
    var quickPinInput by remember(settings.pin) { mutableStateOf(settings.pin) }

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

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalIconButton(
                            onClick = onShowQrPair,
                            modifier = Modifier.testTag("qr_pair_icon_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCode2,
                                contentDescription = "Show QR Quick Pair code",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Box {
                            FilledTonalIconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier.testTag("receive_overflow_menu_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "More connection actions",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Wi-Fi Direct P2P") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.WifiTethering,
                                            contentDescription = null,
                                            tint = if (isWifiDirectConnected) pulseColors.verified else MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenWifiDirect()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("USB Cable Transfer") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Cable,
                                            contentDescription = null,
                                            tint = if (!usbTetherIp.isNullOrBlank()) pulseColors.verified else MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenUsbWizard()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Refresh Network IPs") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onRefreshNetwork()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("LAN Speed & Ping Test") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Speed,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onRunQuickBenchmark()
                                    }
                                )
                            }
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
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StatusPill(
                                            text = if (isServerRunning) "$protoLabel • $boundPort" else "PAUSED",
                                            containerColor = if (isServerRunning) pulseColors.verifiedContainer else MaterialTheme.colorScheme.surfaceVariant,
                                            contentColor = if (isServerRunning) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                                            icon = if (isHttpsActive) Icons.Rounded.Lock else Icons.Rounded.Wifi,
                                            onClick = { onToggleHttps(!isHttpsActive) },
                                            modifier = Modifier.testTag("hero_protocol_pill")
                                        )
                                        StatusPill(
                                            text = if (settings.pin.isNotBlank()) "PIN ON" else "Set PIN",
                                            containerColor = if (settings.pin.isNotBlank()) {
                                                pulseColors.checkpointContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant
                                            },
                                            contentColor = if (settings.pin.isNotBlank()) {
                                                pulseColors.checkpoint
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            icon = if (settings.pin.isNotBlank()) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                            onClick = {
                                                quickPinInput = settings.pin
                                                showQuickPinDialog = true
                                            },
                                            modifier = Modifier.testTag("hero_pin_pill")
                                        )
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

                            // Single compact control row: Quick Save / Ask First + Power + QR Pair
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    onClick = { onToggleQuickSave(!settings.quickSave) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (settings.quickSave) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    border = BorderStroke(
                                        width = if (settings.quickSave) 1.5.dp else 1.dp,
                                        color = if (settings.quickSave) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        }
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 42.dp)
                                        .testTag("quick_save_chip")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            imageVector = if (settings.quickSave) Icons.Rounded.Bolt else Icons.Rounded.VerifiedUser,
                                            contentDescription = if (settings.quickSave) "Quick Save enabled" else "Ask before saving",
                                            tint = if (settings.quickSave) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = if (settings.quickSave) "Quick Save" else "Ask First",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (settings.quickSave) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                FilledTonalButton(
                                    onClick = onToggleServer,
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .heightIn(min = 42.dp)
                                        .testTag("toggle_server_button")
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
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .heightIn(min = 42.dp)
                                        .testTag("show_qr_pair_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.QrCode2,
                                        contentDescription = "Show QR Pair",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("QR", color = MaterialTheme.colorScheme.primary)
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
                        onExportReceipt = onExportReceipt,
                        onDismiss = onDismissReceive
                    )
                }
            }

            // Compact Phone Switch Wizard Card (5 GHz Hotspot QR + Contacts/SMS/Wi-Fi Restore)
            item {
                Card(
                    onClick = onOpenPhoneSwitchWizard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("receive_phone_switch_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PhoneAndroid,
                                contentDescription = "Open Phone Switch Wizard",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(8.dp).size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Phone Switch Wizard (Clone Phone)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "5 GHz Hotspot QR & 1-tap restore for Contacts, SMS, Calls & Wi-Fi",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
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

            // Active Paths, Security & Quick Benchmark Strip (Interactive Pills)
            item {
                ActivePathsAndBenchmarkCard(
                    wifiBandLabel = deviceHealth.wifiBandLabel,
                    wifiSpeedMbps = deviceHealth.wifiLinkMbps,
                    usbTetherIp = usbTetherIp,
                    usbCablePlugged = usbCablePlugged,
                    isHttpsActive = isHttpsActive,
                    hasPinSet = settings.pin.isNotBlank(),
                    parallelStreams = settings.maxParallelStreams,
                    discoveredPeersCount = discoveredPeersCount,
                    onTapWifi = onOpenWifiDirect,
                    onTapUsb = onOpenUsbWizard,
                    onTapSecurity = { onToggleHttps(!isHttpsActive) },
                    onTapPin = {
                        quickPinInput = settings.pin
                        showQuickPinDialog = true
                    },
                    onTapQr = onShowQrPair,
                    onRunQuickBenchmark = onRunQuickBenchmark
                )
            }
        }
    }

    if (showQuickPinDialog) {
        AlertDialog(
            onDismissRequest = { showQuickPinDialog = false },
            title = { Text("Receive PIN Protection") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Require a PIN before incoming devices can send or remotely browse files. Leave blank to disable.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = quickPinInput,
                        onValueChange = { quickPinInput = it.take(8) },
                        label = { Text("Receive PIN") },
                        placeholder = { Text("e.g. 4829") },
                        textStyle = MonoMetricStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("quick_pin_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdatePin(quickPinInput)
                        showQuickPinDialog = false
                    },
                    modifier = Modifier.testTag("quick_pin_save_button")
                ) {
                    Text(if (quickPinInput.isBlank()) "Disable PIN" else "Save PIN")
                }
            },
            dismissButton = {
                TextButton(onClick = { showQuickPinDialog = false }) { Text("Cancel") }
            }
        )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivePathsAndBenchmarkCard(
    wifiBandLabel: String,
    wifiSpeedMbps: Int,
    usbTetherIp: String?,
    usbCablePlugged: Boolean,
    isHttpsActive: Boolean,
    hasPinSet: Boolean,
    parallelStreams: Int,
    discoveredPeersCount: Int,
    onTapWifi: () -> Unit,
    onTapUsb: () -> Unit,
    onTapSecurity: () -> Unit,
    onTapPin: () -> Unit,
    onTapQr: () -> Unit,
    onRunQuickBenchmark: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val hasUsbIp = !usbTetherIp.isNullOrBlank()
    val wifiConnected = wifiSpeedMbps > 0

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Interactive Path Controls",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${parallelStreams}× streams · ${if (discoveredPeersCount == 1) "1 peer online" else "$discoveredPeersCount peers online"} · Tap any pill",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                FilledTonalButton(
                    onClick = onRunQuickBenchmark,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .testTag("receive_quick_benchmark_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = "Run LAN speed and latency benchmark",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("Speed Test", style = MaterialTheme.typography.labelLarge)
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill(
                    text = if (wifiConnected) "$wifiBandLabel · ${wifiSpeedMbps} Mbps" else "Wi-Fi Direct",
                    containerColor = if (wifiConnected) pulseColors.verifiedContainer else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (wifiConnected) pulseColors.verified else MaterialTheme.colorScheme.onSurface,
                    icon = Icons.Rounded.Wifi,
                    onClick = onTapWifi,
                    modifier = Modifier.testTag("path_pill_wifi")
                )
                StatusPill(
                    text = when {
                        hasUsbIp -> "USB Active"
                        usbCablePlugged -> "USB Plugged"
                        else -> "USB Link"
                    },
                    containerColor = when {
                        hasUsbIp -> pulseColors.verifiedContainer
                        usbCablePlugged -> pulseColors.checkpointContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = when {
                        hasUsbIp -> pulseColors.verified
                        usbCablePlugged -> pulseColors.checkpoint
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    icon = Icons.Rounded.Cable,
                    onClick = onTapUsb,
                    modifier = Modifier.testTag("path_pill_usb")
                )
                StatusPill(
                    text = if (isHttpsActive) "HTTPS TLS" else "HTTP Plain",
                    containerColor = if (isHttpsActive) pulseColors.verifiedContainer else pulseColors.checkpointContainer.copy(alpha = 0.75f),
                    contentColor = if (isHttpsActive) pulseColors.verified else pulseColors.checkpoint,
                    icon = if (isHttpsActive) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    onClick = onTapSecurity,
                    modifier = Modifier.testTag("path_pill_https")
                )
                StatusPill(
                    text = if (hasPinSet) "PIN Protected" else "PIN Off",
                    containerColor = if (hasPinSet) pulseColors.checkpointContainer else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (hasPinSet) pulseColors.checkpoint else MaterialTheme.colorScheme.onSurface,
                    icon = Icons.Rounded.Lock,
                    onClick = onTapPin,
                    modifier = Modifier.testTag("path_pill_pin")
                )
                StatusPill(
                    text = "QR Pair",
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    icon = Icons.Rounded.QrCode2,
                    onClick = onTapQr,
                    modifier = Modifier.testTag("path_pill_qr")
                )
            }
        }
    }
}

package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.SendableApkAppItem
import com.example.model.ActiveTransferSession
import com.example.model.ConflictPolicy
import com.example.model.DiscoveredDevice
import com.example.model.SelectedTransferItem
import com.example.network.NetworkUtils
import com.example.ui.components.ActiveTransferCard
import com.example.ui.components.StatusPill
import com.example.ui.components.iconForMimeType
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SendScreen(
    selectedItems: List<SelectedTransferItem>,
    isResolvingSelection: Boolean,
    discoveredDevices: List<DiscoveredDevice>,
    activeSendSession: ActiveTransferSession?,
    sendableApkApps: List<SendableApkAppItem> = emptyList(),
    isLoadingSendableApks: Boolean = false,
    onLoadSendableApks: (Boolean) -> Unit = {},
    onAddSelectedApks: (List<SendableApkAppItem>) -> Unit = {},
    usbCablePlugged: Boolean = false,
    usbTetherEnabled: Boolean = false,
    usbTetherIp: String? = null,
    isUsbActionBusy: Boolean = false,
    conflictPolicy: ConflictPolicy = ConflictPolicy.SKIP_IDENTICAL,
    onUpdateConflictPolicy: (ConflictPolicy) -> Unit = {},
    isWifiDirectConnected: Boolean = false,
    onOpenWifiDirect: () -> Unit = {},
    onOpenSyncProfiles: () -> Unit = {},
    onBrowseDevice: (DiscoveredDevice) -> Unit = {},
    onBenchmarkDevice: (DiscoveredDevice) -> Unit = {},
    onOpenUsbWizard: () -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onPickMedia: () -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenTextNoteDialog: () -> Unit,
    onRemoveSelectedItem: (String) -> Unit,
    onClearSelection: () -> Unit,
    onScanDevices: () -> Unit,
    onOpenManualConnect: () -> Unit,
    onSendToDevice: (DiscoveredDevice, String?) -> Unit,
    onPauseSend: () -> Unit,
    onResumeSend: () -> Unit,
    onCancelSend: () -> Unit,
    onCancelSendFile: (String) -> Unit = {},
    onExportReceipt: (ActiveTransferSession) -> Unit = {},
    onDismissSend: () -> Unit,
    trustedFingerprints: Set<String> = emptySet(),
    sharedFromExternalCount: Int = 0,
    onDismissSharedBanner: () -> Unit = {},
    onToggleTrustedPeer: (String, String) -> Unit = { _, _ -> },
    onOpenPhoneSwitchWizard: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val pulseColors = LocalPulseColors.current
    var pinPromptDevice by remember { mutableStateOf<DiscoveredDevice?>(null) }
    var pinInput by remember { mutableStateOf("") }
    var showApkPickerDialog by remember { mutableStateOf(false) }
    var showSendOverflowMenu by remember { mutableStateOf(false) }

    val selectedTotalBytes = remember(selectedItems) { selectedItems.sumOf { it.size } }
    val sortedDevices = remember(discoveredDevices, trustedFingerprints) {
        discoveredDevices.sortedByDescending {
            it.fingerprint.isNotBlank() && it.fingerprint in trustedFingerprints
        }
    }
    val quickShareTarget = remember(sortedDevices, trustedFingerprints) {
        sortedDevices.firstOrNull {
            it.fingerprint.isNotBlank() && it.fingerprint in trustedFingerprints
        } ?: sortedDevices.firstOrNull()
    }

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
            // Minimal Header with USB Wizard, Scan QR & Add IP shortcuts
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Send",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Pick files, folders, or apps and tap a device",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalIconButton(
                            onClick = onOpenQrScanner,
                            modifier = Modifier.testTag("send_scan_qr_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCodeScanner,
                                contentDescription = "Scan device QR code",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Box {
                            FilledTonalIconButton(
                                onClick = { showSendOverflowMenu = true },
                                modifier = Modifier.testTag("send_overflow_menu_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "More send tools",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            DropdownMenu(
                                expanded = showSendOverflowMenu,
                                onDismissRequest = { showSendOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Folder Sync Presets") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Sync,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        showSendOverflowMenu = false
                                        onOpenSyncProfiles()
                                    }
                                )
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
                                        showSendOverflowMenu = false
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
                                        showSendOverflowMenu = false
                                        onOpenUsbWizard()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Connect by Manual IP") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.AddLink,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        showSendOverflowMenu = false
                                        onOpenManualConnect()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Highlighted Share-Sheet Quick-Send Banner when arriving from Android Share menu
            if (sharedFromExternalCount > 0 && selectedItems.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shared_from_app_banner"),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = "Shared from another app",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Shared to LocalPulse ($sharedFromExternalCount item${if (sharedFromExternalCount == 1) "" else "s"})",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = if (quickShareTarget != null) {
                                            "Ready to send immediately (${NetworkUtils.formatBytes(selectedTotalBytes)})"
                                        } else {
                                            "Scanning nearby Wi-Fi & USB peers..."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                    )
                                }
                                IconButton(
                                    onClick = onDismissSharedBanner,
                                    modifier = Modifier.testTag("dismiss_shared_banner_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss share banner",
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            if (quickShareTarget != null) {
                                val targetTrusted = quickShareTarget.fingerprint.isNotBlank() &&
                                    quickShareTarget.fingerprint in trustedFingerprints
                                Button(
                                    onClick = {
                                        onDismissSharedBanner()
                                        onSendToDevice(quickShareTarget, null)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(end = 8.dp)
                                        .testTag("quick_send_shared_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = if (targetTrusted) {
                                            "1-Tap Send to Trusted: ${quickShareTarget.alias}"
                                        } else {
                                            "Send Now to ${quickShareTarget.alias}"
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

            // Clean 5-Chip Quick-Pick Row (Zero Root Cards!)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickPickChip(
                        label = "Media",
                        icon = Icons.Outlined.PermMedia,
                        onClick = onPickMedia,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pick_media_button")
                    )
                    QuickPickChip(
                        label = "Files",
                        icon = Icons.Outlined.Description,
                        onClick = onPickFiles,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pick_files_button")
                    )
                    QuickPickChip(
                        label = "Folder",
                        icon = Icons.Outlined.Folder,
                        onClick = onPickFolder,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pick_folder_button")
                    )
                    QuickPickChip(
                        label = "Apps",
                        icon = Icons.Outlined.Android,
                        onClick = {
                            onLoadSendableApks(false)
                            showApkPickerDialog = true
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pick_apps_apk_button")
                    )
                    QuickPickChip(
                        label = "Text",
                        icon = Icons.Outlined.TextFields,
                        onClick = onOpenTextNoteDialog,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pick_text_button")
                    )
                }
            }

            // Compact Phone Switch Banner (Contacts, SMS, Calls, Calendar, Wallpaper, Apps & Media)
            item {
                Card(
                    onClick = onOpenPhoneSwitchWizard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("send_phone_switch_card"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhoneAndroid,
                            contentDescription = "Open Phone Switch Wizard",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Phone Switch Wizard",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Migrate Contacts, SMS, Call Logs, Calendar, Wallpaper & Apps",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Interactive Transport Path Pills (1-tap quick connect)
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(
                        text = if (isWifiDirectConnected) "Wi-Fi P2P On" else "Wi-Fi P2P",
                        containerColor = if (isWifiDirectConnected) pulseColors.verifiedContainer else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (isWifiDirectConnected) pulseColors.verified else MaterialTheme.colorScheme.onSurface,
                        icon = Icons.Rounded.WifiTethering,
                        onClick = onOpenWifiDirect,
                        modifier = Modifier.testTag("send_path_pill_wifi_direct")
                    )
                    StatusPill(
                        text = when {
                            !usbTetherIp.isNullOrBlank() -> "USB Active"
                            usbCablePlugged -> "USB Plugged"
                            else -> "USB Link"
                        },
                        containerColor = when {
                            !usbTetherIp.isNullOrBlank() -> pulseColors.verifiedContainer
                            usbCablePlugged -> pulseColors.checkpointContainer
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        },
                        contentColor = when {
                            !usbTetherIp.isNullOrBlank() -> pulseColors.verified
                            usbCablePlugged -> pulseColors.checkpoint
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        icon = Icons.Rounded.Cable,
                        onClick = onOpenUsbWizard,
                        modifier = Modifier.testTag("send_path_pill_usb")
                    )
                    StatusPill(
                        text = "QR Pair",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        icon = Icons.Rounded.QrCodeScanner,
                        onClick = onOpenQrScanner,
                        modifier = Modifier.testTag("send_path_pill_qr")
                    )
                    StatusPill(
                        text = "Manual IP",
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        icon = Icons.Rounded.AddLink,
                        onClick = onOpenManualConnect,
                        modifier = Modifier.testTag("send_path_pill_manual_ip")
                    )
                }
            }

            // Active Upload Session Card
            if (activeSendSession != null) {
                item {
                    ActiveTransferCard(
                        session = activeSendSession,
                        onPause = onPauseSend,
                        onResume = onResumeSend,
                        onCancel = onCancelSend,
                        onCancelFile = onCancelSendFile,
                        onExportReceipt = onExportReceipt,
                        onDismiss = onDismissSend
                    )
                }
            }

            // Compact Staged Payload Bar right above Nearby Devices (expandable to review/edit items)
            if (isResolvingSelection || selectedItems.isNotEmpty()) {
                item {
                    SelectionTrayCard(
                        items = selectedItems,
                        isResolving = isResolvingSelection,
                        conflictPolicy = conflictPolicy,
                        onUpdateConflictPolicy = onUpdateConflictPolicy,
                        onRemove = onRemoveSelectedItem,
                        onClear = onClearSelection
                    )
                }
            }

            // Prominent Nearby Devices Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Nearby Devices",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "${discoveredDevices.size} peer(s) ready on Wi-Fi or USB",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalIconButton(
                            onClick = onOpenQrScanner,
                            modifier = Modifier.testTag("nearby_scan_qr_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCodeScanner,
                                contentDescription = "Scan peer QR code"
                            )
                        }
                        FilledTonalIconButton(
                            onClick = onOpenManualConnect,
                            modifier = Modifier.testTag("manual_connect_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AddLink,
                                contentDescription = "Connect by IP address"
                            )
                        }
                        FilledTonalIconButton(
                            onClick = onScanDevices,
                            modifier = Modifier.testTag("scan_devices_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = "Scan for nearby devices"
                            )
                        }
                    }
                }
            }

            if (discoveredDevices.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(34.dp)
                            )
                            Text(
                                text = "Looking for nearby devices...",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Open LocalPulse on the other phone over the same Wi-Fi, connect via USB Cable, or scan its QR code.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onOpenQrScanner,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("empty_scan_qr_button")
                                ) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Scan QR")
                                }
                                OutlinedButton(
                                    onClick = onOpenManualConnect,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("empty_manual_connect_button")
                                ) {
                                    Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add IP")
                                }
                            }
                        }
                    }
                }
            } else {
                items(sortedDevices, key = { "${it.fingerprint}_${it.ip}_${it.port}" }) { device ->
                    val hasDualPath = device.fingerprint.isNotBlank() &&
                        sortedDevices.count { it.fingerprint == device.fingerprint } >= 2
                    val isTrusted = device.fingerprint.isNotBlank() &&
                        device.fingerprint in trustedFingerprints
                    PeerDeviceCard(
                        device = device,
                        canSend = selectedItems.isNotEmpty(),
                        hasDualPath = hasDualPath,
                        isTrusted = isTrusted,
                        selectedTotalBytes = selectedTotalBytes,
                        onToggleTrusted = { onToggleTrustedPeer(device.fingerprint, device.alias) },
                        onSendClick = { onSendToDevice(device, null) },
                        onSendWithPinClick = {
                            pinInput = ""
                            pinPromptDevice = device
                        },
                        onBrowseClick = { onBrowseDevice(device) },
                        onBenchmarkClick = { onBenchmarkDevice(device) }
                    )
                }
            }
        }
    }

    if (pinPromptDevice != null) {
        val target = pinPromptDevice!!
        AlertDialog(
            onDismissRequest = { pinPromptDevice = null },
            title = { Text("Send with PIN") },
            text = {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it },
                    label = { Text("Receiver PIN for ${target.alias}") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pin = pinInput.trim().ifBlank { null }
                        pinPromptDevice = null
                        onSendToDevice(target, pin)
                    }
                ) {
                    Text("Send")
                }
            },
            dismissButton = {
                TextButton(onClick = { pinPromptDevice = null }) { Text("Cancel") }
            }
        )
    }

    if (showApkPickerDialog) {
        InstalledApkSendPickerDialog(
            apps = sendableApkApps,
            isLoading = isLoadingSendableApks,
            onRefresh = { onLoadSendableApks(true) },
            onConfirmSelection = { chosenApps ->
                showApkPickerDialog = false
                onAddSelectedApks(chosenApps)
            },
            onDismiss = { showApkPickerDialog = false }
        )
    }
}

@Composable
private fun QuickPickChip(
    label: String,
    icon: ImageVector,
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
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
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
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private enum class SelectionCategory(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    APKS("APKs"),
    DOCS("Docs"),
    OTHER("Other")
}

private fun classifyTransferItem(item: SelectedTransferItem): SelectionCategory {
    val mime = item.mimeType.lowercase()
    val name = item.fileName.lowercase()
    return when {
        mime.startsWith("image/") || name.endsWith(".jpg") || name.endsWith(".jpeg") ||
            name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".heic") -> SelectionCategory.PHOTOS
        mime.startsWith("video/") || name.endsWith(".mp4") || name.endsWith(".mkv") ||
            name.endsWith(".mov") || name.endsWith(".webm") -> SelectionCategory.VIDEOS
        mime == "application/vnd.android.package-archive" || name.endsWith(".apk") ||
            name.endsWith(".apks") || name.endsWith(".xapk") -> SelectionCategory.APKS
        mime.startsWith("text/") || mime.contains("pdf") || mime.contains("document") ||
            mime.contains("spreadsheet") || mime.contains("presentation") ||
            name.endsWith(".pdf") || name.endsWith(".doc") || name.endsWith(".docx") ||
            name.endsWith(".txt") || name.endsWith(".csv") || name.endsWith(".xls") ||
            name.endsWith(".xlsx") || name.endsWith(".ppt") || name.endsWith(".pptx") -> SelectionCategory.DOCS
        else -> SelectionCategory.OTHER
    }
}

@Composable
private fun SelectionTrayCard(
    items: List<SelectedTransferItem>,
    isResolving: Boolean,
    conflictPolicy: ConflictPolicy,
    onUpdateConflictPolicy: (ConflictPolicy) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit
) {
    val totalBytes = remember(items) { items.sumOf { it.size } }
    val folderCount = remember(items) { items.count { !it.relativePath.isNullOrBlank() } }
    var activeCategory by remember { mutableStateOf(SelectionCategory.ALL) }
    var expanded by remember { mutableStateOf(false) }

    val categoryCounts = remember(items) {
        val map = mutableMapOf<SelectionCategory, Int>()
        map[SelectionCategory.ALL] = items.size
        items.forEach { item ->
            val cat = classifyTransferItem(item)
            map[cat] = (map[cat] ?: 0) + 1
        }
        map
    }

    val effectiveCategory = if ((categoryCounts[activeCategory] ?: 0) == 0) {
        SelectionCategory.ALL
    } else {
        activeCategory
    }

    val filteredItems = remember(items, effectiveCategory) {
        if (effectiveCategory == SelectionCategory.ALL) items
        else items.filter { classifyTransferItem(it) == effectiveCategory }
    }

    val availableCategories = remember(categoryCounts) {
        SelectionCategory.entries.filter { (categoryCounts[it] ?: 0) > 0 }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("staged_payload_bar"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)),
        border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { expanded = !expanded }
                ) {
                    Text(
                        text = if (isResolving) {
                            "Preparing selection..."
                        } else {
                            "Staged Payload • ${items.size} item${if (items.size == 1) "" else "s"}"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = buildString {
                            append(NetworkUtils.formatBytes(totalBytes))
                            if (folderCount > 0) append(" • $folderCount in folders")
                            append(" • ${conflictPolicy.shortLabel}")
                        },
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isResolving) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        TextButton(
                            onClick = { expanded = !expanded },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("toggle_staged_payload_review_button")
                        ) {
                            Text(if (expanded) "Hide" else "Edit")
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (expanded) "Collapse staged items" else "Review staged items",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(
                            onClick = onClear,
                            modifier = Modifier.testTag("clear_selection_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = "Clear selected items",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded && !isResolving,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Quick File Category Filter Chips (shown whenever more than 1 category exists)
                    if (availableCategories.size > 2) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(availableCategories, key = { it.name }) { cat ->
                                val count = categoryCounts[cat] ?: 0
                                FilterChip(
                                    selected = effectiveCategory == cat,
                                    onClick = { activeCategory = cat },
                                    label = { Text("${cat.label} ($count)", maxLines = 1) },
                                    modifier = Modifier.testTag("tray_filter_${cat.name.lowercase()}")
                                )
                            }
                        }
                    }

                    if (filteredItems.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            filteredItems.take(4).forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = iconForMimeType(item.mimeType, item.fileName),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.relativePath ?: item.fileName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = NetworkUtils.formatBytes(item.size),
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { onRemove(item.id) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove ${item.fileName}",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                    if (filteredItems.size > 4) {
                        var showAllSelected by remember { mutableStateOf(false) }
                        TextButton(
                            onClick = { showAllSelected = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("view_all_selected_files_button")
                        ) {
                            Text("View all ${filteredItems.size} ${if (effectiveCategory == SelectionCategory.ALL) "selected files" else effectiveCategory.label.lowercase()} (+${filteredItems.size - 4} more)")
                        }
                        if (showAllSelected) {
                            AlertDialog(
                                onDismissRequest = { showAllSelected = false },
                                title = { Text("${effectiveCategory.label} (${filteredItems.size})") },
                                text = {
                                    LazyColumn(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(360.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        items(filteredItems, key = { it.id }) { item ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = iconForMimeType(item.mimeType, item.fileName),
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = item.relativePath ?: item.fileName,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = NetworkUtils.formatBytes(item.size),
                                                        style = MonoMetricStyle,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { onRemove(item.id) },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Close,
                                                        contentDescription = "Remove ${item.fileName}",
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    TextButton(onClick = { showAllSelected = false }) {
                                        Text("Close")
                                    }
                                }
                            )
                        }
                    }
                }
            }
            if (items.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                Text(
                    text = "Delta Sync & Duplicate Rule",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                val policyOptions = listOf(
                    ConflictPolicy.SKIP_IDENTICAL to "Skip",
                    ConflictPolicy.OVERWRITE_IF_NEWER to "Newer",
                    ConflictPolicy.KEEP_BOTH to "Keep Both"
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    policyOptions.forEachIndexed { idx, (policy, label) ->
                        SegmentedButton(
                            selected = conflictPolicy == policy,
                            onClick = { onUpdateConflictPolicy(policy) },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = policyOptions.size),
                            modifier = Modifier.testTag("tray_conflict_${policy.name.lowercase()}")
                        ) {
                            Text(label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
                }
            }
        }
    }
}

@Composable
private fun PeerDeviceCard(
    device: DiscoveredDevice,
    canSend: Boolean,
    hasDualPath: Boolean,
    isTrusted: Boolean,
    selectedTotalBytes: Long,
    onToggleTrusted: () -> Unit,
    onSendClick: () -> Unit,
    onSendWithPinClick: () -> Unit,
    onBrowseClick: () -> Unit,
    onBenchmarkClick: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val deviceIcon = when (device.deviceType.lowercase()) {
        "desktop", "laptop" -> Icons.Rounded.Computer
        "tablet" -> Icons.Rounded.TabletAndroid
        else -> Icons.Rounded.PhoneAndroid
    }
    val hasHealthTelemetry = device.batteryPercent != null || device.freeStorageBytes != null
    val peerFreeBytes = device.freeStorageBytes
    val isStorageTight = peerFreeBytes != null && selectedTotalBytes > 0L && selectedTotalBytes > peerFreeBytes

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("peer_device_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isTrusted) 1.5.dp else 1.dp,
            color = if (isTrusted) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            if (isTrusted) pulseColors.verifiedContainer
                            else MaterialTheme.colorScheme.primaryContainer
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = deviceIcon,
                        contentDescription = device.deviceType,
                        tint = if (isTrusted) pulseColors.verified
                        else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = device.alias,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isTrusted) {
                            StatusPill(
                                text = "Trusted",
                                containerColor = pulseColors.verifiedContainer,
                                contentColor = pulseColors.verified,
                                icon = Icons.Rounded.Star
                            )
                        }
                        val isUsbPeer = device.ip.startsWith("192.168.42.") ||
                            device.ip.startsWith("192.168.47.") ||
                            device.ip.startsWith("192.168.48.") ||
                            device.ip.startsWith("192.168.50.")
                        val isWifiDirectPeer = device.ip.startsWith("192.168.49.")
                        if (hasDualPath) {
                            StatusPill(
                                text = "Dual-Path",
                                containerColor = pulseColors.verifiedContainer,
                                contentColor = pulseColors.verified,
                                icon = Icons.Rounded.Hub
                            )
                        } else if (isUsbPeer) {
                            StatusPill(
                                text = "USB",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                icon = Icons.Rounded.Bolt
                            )
                        } else if (isWifiDirectPeer) {
                            StatusPill(
                                text = "P2P",
                                containerColor = pulseColors.verifiedContainer,
                                contentColor = pulseColors.verified,
                                icon = Icons.Rounded.WifiTethering
                            )
                        }
                        if (device.protocol.equals("https", ignoreCase = true)) {
                            StatusPill(
                                text = "TLS",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                icon = Icons.Rounded.Lock
                            )
                        }
                        if (device.supportsResume && !hasDualPath && !isTrusted) {
                            StatusPill(
                                text = "Resume",
                                containerColor = pulseColors.verifiedContainer,
                                contentColor = pulseColors.verified,
                                icon = Icons.Rounded.Replay
                            )
                        }
                    }
                    Text(
                        text = "${device.ip}:${device.port}" + (device.deviceModel?.let { " • $it" } ?: ""),
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (device.fingerprint.isNotBlank()) {
                    IconButton(
                        onClick = onToggleTrusted,
                        modifier = Modifier.testTag("peer_trust_button_${device.ip}")
                    ) {
                        Icon(
                            imageVector = if (isTrusted) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                            contentDescription = if (isTrusted) "Unpin ${device.alias} from Trusted Devices" else "Pin ${device.alias} as Trusted Device",
                            tint = if (isTrusted) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Button(
                    enabled = canSend,
                    onClick = onSendClick,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("send_to_peer_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Send to ${device.alias}",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Send")
                }
            }

            // Live Peer Health Badges (Battery % + Charging + Free Storage + Low-Space Warning)
            if (hasHealthTelemetry) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    device.batteryPercent?.let { pct ->
                        val lowBattery = pct < 20 && device.isCharging != true
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (lowBattery) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (device.isCharging == true) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                                    contentDescription = "Peer battery level",
                                    tint = when {
                                        lowBattery -> MaterialTheme.colorScheme.onErrorContainer
                                        device.isCharging == true -> pulseColors.verified
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "$pct%" + if (device.isCharging == true) " ⚡" else "",
                                    style = MonoMetricStyle,
                                    color = if (lowBattery) MaterialTheme.colorScheme.onErrorContainer
                                    else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    peerFreeBytes?.let { free ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isStorageTight) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (isStorageTight) Icons.Rounded.WarningAmber else Icons.Rounded.Storage,
                                    contentDescription = "Peer free storage",
                                    tint = if (isStorageTight) MaterialTheme.colorScheme.onErrorContainer
                                    else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (isStorageTight) {
                                        "Low space: ${NetworkUtils.formatBytes(free)} free"
                                    } else {
                                        "${NetworkUtils.formatBytes(free)} free"
                                    },
                                    style = MonoMetricStyle,
                                    color = if (isStorageTight) MaterialTheme.colorScheme.onErrorContainer
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Peer utility bar: Two-Way Remote Browse, 5s Speed Benchmark, and Send with PIN
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onBrowseClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("peer_browse_button_${device.ip}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("Browse & Pull", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }

                OutlinedButton(
                    onClick = onBenchmarkClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("peer_benchmark_button_${device.ip}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("5s Speed Test", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }

                if (canSend) {
                    TextButton(
                        onClick = onSendWithPinClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("peer_pin_send_button_${device.ip}")
                    ) {
                        Text("PIN", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledApkSendPickerDialog(
    apps: List<SendableApkAppItem>,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onConfirmSelection: (List<SendableApkAppItem>) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var includeSystemApps by remember { mutableStateOf(false) }
    var selectedPackages by remember { mutableStateOf(setOf<String>()) }

    val filteredApps = remember(apps, searchQuery, includeSystemApps) {
        val q = searchQuery.trim().lowercase()
        apps.filter { app ->
            val matchesType = includeSystemApps || !app.isSystemApp
            val matchesQuery = q.isEmpty() ||
                app.label.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q) ||
                app.versionName.lowercase().contains(q)
            matchesType && matchesQuery
        }
    }

    val selectedApps = remember(apps, selectedPackages) {
        apps.filter { selectedPackages.contains(it.packageName) }
    }
    val selectedTotalBytes = remember(selectedApps) {
        selectedApps.sumOf { it.apkSizeBytes }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 600.dp)
                .padding(vertical = 20.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Installed Apps (APK)",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Pick single or multiple apps to send their .apk installer (no root required)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onRefresh,
                            enabled = !isLoading,
                            modifier = Modifier.testTag("refresh_apk_list_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh installed apps"
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close APK picker"
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search app name, package, or version...") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Clear search"
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search_apk_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !includeSystemApps,
                            onClick = { includeSystemApps = false },
                            label = {
                                val userCount = apps.count { !it.isSystemApp }
                                Text("User Apps ($userCount)")
                            }
                        )
                        FilterChip(
                            selected = includeSystemApps,
                            onClick = { includeSystemApps = !includeSystemApps },
                            label = { Text("All (${apps.size})") }
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                selectedPackages = selectedPackages + filteredApps.map { it.packageName }
                            },
                            enabled = filteredApps.isNotEmpty()
                        ) {
                            Text("Select All")
                        }
                        if (selectedPackages.isNotEmpty()) {
                            TextButton(onClick = { selectedPackages = emptySet() }) {
                                Text("Clear")
                            }
                        }
                    }
                }

                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = "Scanning installed apps via PackageManager...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (filteredApps.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Android,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = if (apps.isEmpty()) {
                                    "No readable APK installers found"
                                } else {
                                    "No apps match your search filter"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!includeSystemApps && apps.any { it.isSystemApp }) {
                                TextButton(onClick = { includeSystemApps = true }) {
                                    Text("Include System Apps")
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val isSelected = selectedPackages.contains(app.packageName)
                            val iconBitmap = remember(app.packageName) {
                                runCatching {
                                    drawableToImageBitmap(
                                        context.packageManager.getApplicationIcon(app.packageName)
                                    )
                                }.getOrNull()
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        selectedPackages = if (isSelected) {
                                            selectedPackages - app.packageName
                                        } else {
                                            selectedPackages + app.packageName
                                        }
                                    },
                                shape = RoundedCornerShape(14.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                    }
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    if (iconBitmap != null) {
                                        Image(
                                            bitmap = iconBitmap,
                                            contentDescription = app.label,
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Android,
                                                contentDescription = app.label,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                    }

                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = app.label,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.secondaryContainer
                                            ) {
                                                Text(
                                                    text = "v${app.versionName}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = app.packageName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${NetworkUtils.formatBytes(app.apkSizeBytes)} • .APK Installer",
                                            style = MonoMetricStyle,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = { checked ->
                                            selectedPackages = if (checked) {
                                                selectedPackages + app.packageName
                                            } else {
                                                selectedPackages - app.packageName
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${selectedApps.size} app(s) selected",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Total APK size: ${NetworkUtils.formatBytes(selectedTotalBytes)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onDismiss) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = { onConfirmSelection(selectedApps) },
                            enabled = selectedApps.isNotEmpty(),
                            modifier = Modifier.testTag("confirm_add_apks_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (selectedApps.size == 1) {
                                    "Add 1 APK"
                                } else {
                                    "Add ${selectedApps.size} APKs"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun drawableToImageBitmap(drawable: Drawable, targetPx: Int = 96): ImageBitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap.asImageBitmap()
    }
    val w = drawable.intrinsicWidth.takeIf { it in 1..256 } ?: targetPx
    val h = drawable.intrinsicHeight.takeIf { it in 1..256 } ?: targetPx
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap.asImageBitmap()
}

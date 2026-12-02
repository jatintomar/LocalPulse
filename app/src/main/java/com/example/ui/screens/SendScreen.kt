package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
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
import com.example.model.DiscoveredDevice
import com.example.model.SelectedTransferItem
import com.example.network.NetworkUtils
import com.example.ui.components.ActiveTransferCard
import com.example.ui.components.StatusPill
import com.example.ui.components.UsbTetheringDetectedBanner
import com.example.ui.components.iconForMimeType
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle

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
    onEnableOrScanUsb: () -> Unit = {},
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
    onDismissSend: () -> Unit,
    onOpenRootTurbo: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var pinPromptDevice by remember { mutableStateOf<DiscoveredDevice?>(null) }
    var pinInput by remember { mutableStateOf("") }
    var showApkPickerDialog by remember { mutableStateOf(false) }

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
            item {
                Column {
                    Text(
                        text = "Send",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Pick photos, files, or entire folders with resumable checkpoints",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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

            // Selection Picker Grid (Zero-permission Photo Picker + SAF Documents + SAF Folder Tree + Apps APK + Text)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PickerActionTile(
                            label = "Media",
                            sublabel = "Photo Picker",
                            icon = Icons.Outlined.PermMedia,
                            onClick = onPickMedia,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_media_button")
                        )
                        PickerActionTile(
                            label = "Files",
                            sublabel = "Any type",
                            icon = Icons.Outlined.Description,
                            onClick = onPickFiles,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_files_button")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PickerActionTile(
                            label = "Folder",
                            sublabel = "Folder resume",
                            icon = Icons.Outlined.Folder,
                            onClick = onPickFolder,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_folder_button")
                        )
                        PickerActionTile(
                            label = "Apps (APK)",
                            sublabel = "Installed APKs",
                            icon = Icons.Outlined.Android,
                            onClick = {
                                onLoadSendableApks(false)
                                showApkPickerDialog = true
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_apps_apk_button")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PickerActionTile(
                            label = "Text",
                            sublabel = "Snippet / Note",
                            icon = Icons.Outlined.TextFields,
                            onClick = onOpenTextNoteDialog,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pick_text_button")
                        )
                    }
                }
            }

            // Optional Root Turbo Clone & USB 3.2 / Wi-Fi 6 Guide shortcut
            item {
                Card(
                    onClick = { onOpenRootTurbo(0) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("send_root_turbo_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Root Turbo & Phone Clone",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "USB 3.2 / Wi-Fi 6 • Android/data, Apps & WhatsApp",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = { onOpenRootTurbo(1) },
                            modifier = Modifier.testTag("send_root_guide_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MenuBook,
                                contentDescription = "Open Guide",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Guide")
                        }
                    }
                }
            }

            // Selection Tray Summary
            if (isResolvingSelection || selectedItems.isNotEmpty()) {
                item {
                    SelectionTrayCard(
                        items = selectedItems,
                        isResolving = isResolvingSelection,
                        onRemove = onRemoveSelectedItem,
                        onClear = onClearSelection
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
                        onDismiss = onDismissSend
                    )
                }
            }

            // Nearby Devices Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Nearby Devices",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "${discoveredDevices.size} peer(s) ready on local Wi-Fi / USB Tethering",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "Listening on UDP 224.0.0.167:53317",
                                style = MonoHeaderStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Open LocalPulse or LocalSend on another device on the same Wi-Fi, or add a peer manually by IP.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = onOpenManualConnect,
                                modifier = Modifier.testTag("empty_manual_connect_button")
                            ) {
                                Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add Peer by IP")
                            }
                        }
                    }
                }
            } else {
                items(discoveredDevices, key = { "${it.fingerprint}_${it.ip}_${it.port}" }) { device ->
                    PeerDeviceCard(
                        device = device,
                        canSend = selectedItems.isNotEmpty(),
                        onSendClick = { onSendToDevice(device, null) },
                        onSendWithPinClick = {
                            pinInput = ""
                            pinPromptDevice = device
                        }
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
private fun PickerActionTile(
    label: String,
    sublabel: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = sublabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SelectionTrayCard(
    items: List<SelectedTransferItem>,
    isResolving: Boolean,
    onRemove: (String) -> Unit,
    onClear: () -> Unit
) {
    val totalBytes = items.sumOf { it.size }
    val folderCount = items.count { !it.relativePath.isNullOrBlank() }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Selection Tray (${items.size} file${if (items.size == 1) "" else "s"})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = buildString {
                            append("Total to Transfer: ${NetworkUtils.formatBytes(totalBytes)}")
                            if (folderCount > 0) append(" • $folderCount folder item(s)")
                        },
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (isResolving) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier.testTag("clear_selection_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "Clear selected items",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (items.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.take(5).forEach { item ->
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
                    if (items.size > 5) {
                        var showAllSelected by remember { mutableStateOf(false) }
                        TextButton(
                            onClick = { showAllSelected = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("view_all_selected_files_button")
                        ) {
                            Text("View all ${items.size} selected files (+${items.size - 5} more)")
                        }
                        if (showAllSelected) {
                            AlertDialog(
                                onDismissRequest = { showAllSelected = false },
                                title = { Text("Selected Files (${items.size})") },
                                text = {
                                    LazyColumn(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(360.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        items(items, key = { it.id }) { item ->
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
        }
    }
}

@Composable
private fun PeerDeviceCard(
    device: DiscoveredDevice,
    canSend: Boolean,
    onSendClick: () -> Unit,
    onSendWithPinClick: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val deviceIcon = when (device.deviceType.lowercase()) {
        "desktop", "laptop" -> Icons.Rounded.Computer
        "tablet" -> Icons.Rounded.TabletAndroid
        else -> Icons.Rounded.PhoneAndroid
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("peer_device_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = deviceIcon,
                    contentDescription = device.deviceType,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = device.alias,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val isUsbPeer = device.ip.startsWith("192.168.42.") ||
                        device.ip.startsWith("192.168.47.") ||
                        device.ip.startsWith("192.168.48.") ||
                        device.ip.startsWith("192.168.50.")
                    if (isUsbPeer) {
                        StatusPill(
                            text = "USB",
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            icon = Icons.Rounded.Bolt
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
                    if (device.supportsResume) {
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

            Column(horizontalAlignment = Alignment.End) {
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
                if (canSend) {
                    TextButton(
                        onClick = onSendWithPinClick,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("Use PIN", style = MaterialTheme.typography.labelSmall)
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

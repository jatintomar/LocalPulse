package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.DiscoveredDevice
import com.example.network.NetworkUtils
import com.example.root.RemoteRootDirListing
import com.example.root.RootDirEntry
import com.example.ui.theme.MonoMetricStyle

/**
 * Root-mode Remote Selective Folder & File Restore Dialog:
 * Connects to the 2nd phone over Root Turbo TCP port 53318 (`su -mm`),
 * lets the user browse `/LocalPulse/` or `/data/media/0` (Photos, Downloads,
 * WhatsApp, `Android/data`, `Android/obb`, or individual files), multi-select
 * items across folders, and pull-restore them directly into the primary phone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteRootRestoreDialog(
    initialPeerIp: String,
    discoveredDevices: List<DiscoveredDevice>,
    onListRemoteRootDirectory: suspend (peerIp: String, dirPath: String) -> Result<RemoteRootDirListing>,
    onStartSelectiveRestore: (
        sourceIp: String,
        sourceAlias: String,
        selectedPaths: List<String>,
        restoreToLiveStorage: Boolean,
        skipExistingFiles: Boolean
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val distinctPeers = remember(discoveredDevices) {
        discoveredDevices.distinctBy { it.ip }
    }
    var peerIp by rememberSaveable {
        mutableStateOf(initialPeerIp.ifBlank { distinctPeers.firstOrNull()?.ip.orEmpty() })
    }
    var manualIpDraft by rememberSaveable(peerIp) { mutableStateOf(peerIp) }
    var currentPath by rememberSaveable { mutableStateOf("__AUTO__") }
    var refreshNonce by rememberSaveable { mutableStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var localPulseExists by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<RootDirEntry>>(emptyList()) }
    var selectedMap by remember { mutableStateOf<Map<String, RootDirEntry>>(emptyMap()) }

    var restoreToLiveStorage by rememberSaveable { mutableStateOf(true) }
    var skipExistingFiles by rememberSaveable { mutableStateOf(true) }

    val activePeerAlias = remember(peerIp, distinctPeers) {
        distinctPeers.firstOrNull { it.ip == peerIp }?.alias ?: peerIp.ifBlank { "2nd Phone" }
    }

    LaunchedEffect(peerIp, currentPath, refreshNonce) {
        if (peerIp.isBlank()) {
            isLoading = false
            entries = emptyList()
            errorMessage = "Enter or select your 2nd phone IP first."
            return@LaunchedEffect
        }
        isLoading = true
        errorMessage = null
        val res = onListRemoteRootDirectory(peerIp, currentPath)
        res.onSuccess { listing ->
            currentPath = listing.resolvedPath
            localPulseExists = listing.localPulseExists
            entries = listing.entries
        }.onFailure { err ->
            entries = emptyList()
            errorMessage = err.message ?: "Unable to connect to 2nd phone (ensure LocalPulse Root Mode is open)"
        }
        isLoading = false
    }

    val canNavigateUp = currentPath != "__AUTO__" && currentPath != "/" && currentPath != "/data/media/0"
    BackHandler(enabled = canNavigateUp) {
        val parent = currentPath.trimEnd('/').substringBeforeLast('/', "/data/media/0").ifBlank { "/data/media/0" }
        currentPath = parent
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 18.dp)
                .widthIn(max = 620.dp)
                .heightIn(max = 760.dp)
                .testTag("remote_root_restore_dialog"),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header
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
                        Icon(
                            imageVector = Icons.Rounded.Restore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "Restore From 2nd Phone",
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Source: $activePeerAlias • Zero-FUSE Root Pull",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = { refreshNonce++ },
                        modifier = Modifier.testTag("remote_restore_refresh_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh 2nd phone folder")
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("remote_restore_close_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close selective restore browser")
                    }
                }

                // Peer selector chips or quick IP input if needed
                if (distinctPeers.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        distinctPeers.forEach { dev ->
                            FilterChip(
                                selected = dev.ip == peerIp,
                                onClick = {
                                    peerIp = dev.ip
                                    manualIpDraft = dev.ip
                                    currentPath = "__AUTO__"
                                },
                                label = { Text("${dev.alias} (${dev.ip})") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                modifier = Modifier.testTag("remote_restore_peer_${dev.ip}")
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = manualIpDraft,
                            onValueChange = { manualIpDraft = it },
                            label = { Text("2nd Phone IP (Wi-Fi or USB 192.168.77.x)") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("remote_restore_manual_ip_input")
                        )
                        Button(
                            onClick = {
                                peerIp = manualIpDraft.trim()
                                currentPath = "__AUTO__"
                                refreshNonce++
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("remote_restore_connect_ip_button")
                        ) {
                            Text("Connect")
                        }
                    }
                }

                // Quick Jump Shortcuts on the 2nd phone
                val baseRoot = if (localPulseExists) "/data/media/0/LocalPulse" else "/data/media/0"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (localPulseExists) {
                        FilterChip(
                            selected = currentPath == "/data/media/0/LocalPulse",
                            onClick = { currentPath = "/data/media/0/LocalPulse" },
                            label = { Text("LocalPulse/") },
                            leadingIcon = { Icon(Icons.Rounded.FolderSpecial, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("remote_jump_localpulse")
                        )
                    }
                    FilterChip(
                        selected = currentPath == "/data/media/0",
                        onClick = { currentPath = "/data/media/0" },
                        label = { Text("Storage Root") },
                        leadingIcon = { Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("remote_jump_storage_root")
                    )
                    FilterChip(
                        selected = currentPath.endsWith("/DCIM"),
                        onClick = { currentPath = "$baseRoot/DCIM" },
                        label = { Text("DCIM") },
                        modifier = Modifier.testTag("remote_jump_dcim")
                    )
                    FilterChip(
                        selected = currentPath.endsWith("/Download"),
                        onClick = { currentPath = "$baseRoot/Download" },
                        label = { Text("Download") },
                        leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("remote_jump_download")
                    )
                    FilterChip(
                        selected = currentPath.contains("com.whatsapp"),
                        onClick = { currentPath = "$baseRoot/Android/media/com.whatsapp" },
                        label = { Text("WhatsApp") },
                        modifier = Modifier.testTag("remote_jump_whatsapp")
                    )
                    FilterChip(
                        selected = currentPath.endsWith("/Android/data"),
                        onClick = { currentPath = "$baseRoot/Android/data" },
                        label = { Text("Android/data") },
                        leadingIcon = { Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("remote_jump_android_data")
                    )
                }

                // Current path bar + up/select all
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (canNavigateUp) {
                                IconButton(
                                    onClick = {
                                        currentPath = currentPath.trimEnd('/')
                                            .substringBeforeLast('/', "/data/media/0")
                                            .ifBlank { "/data/media/0" }
                                    },
                                    modifier = Modifier.size(40.dp).testTag("remote_restore_up_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Go up one folder")
                                }
                            }
                            Text(
                                text = currentPath.replace("/data/media/0", "/Internal Storage"),
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                        if (entries.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    val allSelected = entries.all { selectedMap.containsKey(it.path) }
                                    selectedMap = if (allSelected) {
                                        selectedMap - entries.map { it.path }.toSet()
                                    } else {
                                        selectedMap + entries.associateBy { it.path }
                                    }
                                },
                                modifier = Modifier.testTag("remote_restore_select_all_button")
                            ) {
                                Text(if (entries.all { selectedMap.containsKey(it.path) }) "Unselect All" else "Select All")
                            }
                        }
                    }
                }

                // Directory list
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    when {
                        isLoading -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 42.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(32.dp))
                                Text(
                                    text = "Reading 2nd phone storage via Root...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        errorMessage != null -> {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                        Text(
                                            text = "Cannot Reach 2nd Phone",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    Text(
                                        text = errorMessage.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    OutlinedButton(
                                        onClick = { refreshNonce++ },
                                        modifier = Modifier.testTag("remote_restore_retry_button")
                                    ) {
                                        Text("Retry")
                                    }
                                }
                            }
                        }
                        entries.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "This folder is empty on the 2nd phone.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        else -> {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(entries, key = { it.path }) { entry ->
                                    val checked = selectedMap.containsKey(entry.path)
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (checked) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                        },
                                        border = if (checked) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)) else null,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable {
                                                if (entry.isDirectory) {
                                                    currentPath = entry.path
                                                } else {
                                                    selectedMap = if (checked) selectedMap - entry.path else selectedMap + (entry.path to entry)
                                                }
                                            }
                                            .testTag("remote_entry_${entry.name}")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = checked,
                                                onCheckedChange = { want ->
                                                    selectedMap = if (want) selectedMap + (entry.path to entry) else selectedMap - entry.path
                                                },
                                                modifier = Modifier.size(48.dp)
                                            )
                                            Icon(
                                                imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                                                contentDescription = null,
                                                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = entry.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (entry.isDirectory) FontWeight.Medium else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = if (entry.isDirectory) {
                                                        "Folder • Tap to open"
                                                    } else {
                                                        NetworkUtils.formatBytes(entry.size)
                                                    },
                                                    style = MonoMetricStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (entry.isDirectory) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                                    contentDescription = "Open ${entry.name}",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Selected summary + restore mode toggles
                if (selectedMap.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Selected: ${selectedMap.size} item(s) • " + selectedMap.values.take(2).joinToString(", ") { it.name } +
                                    if (selectedMap.size > 2) " +${selectedMap.size - 2}" else "",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { selectedMap = emptyMap() },
                                modifier = Modifier.testTag("remote_restore_clear_selection_button")
                            ) {
                                Text("Clear")
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { restoreToLiveStorage = !restoreToLiveStorage }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Restore directly to original paths",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = if (restoreToLiveStorage) {
                                    "Writes directly to Internal Storage & Android/data with UID + SELinux fix"
                                } else {
                                    "Stages pulled files safely into /Internal Storage/LocalPulse/"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = restoreToLiveStorage,
                            onCheckedChange = { restoreToLiveStorage = it },
                            modifier = Modifier.testTag("remote_restore_live_switch")
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { skipExistingFiles = !skipExistingFiles }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Delta Sync (skip identical existing files)",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = skipExistingFiles,
                            onCheckedChange = { skipExistingFiles = it },
                            modifier = Modifier.testTag("remote_restore_delta_switch")
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("remote_restore_cancel_button")
                    ) {
                        Text("Close")
                    }
                    Button(
                        onClick = {
                            onStartSelectiveRestore(
                                peerIp,
                                activePeerAlias,
                                selectedMap.keys.toList(),
                                restoreToLiveStorage,
                                skipExistingFiles
                            )
                            onDismiss()
                        },
                        enabled = peerIp.isNotBlank() && selectedMap.isNotEmpty(),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("remote_restore_start_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Restore Selected (${selectedMap.size})")
                    }
                }
            }
        }
    }
}

package com.example.ui.components

import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.example.data.SyncDiffPreview
import com.example.data.SyncProfile
import com.example.model.ConflictPolicy
import com.example.model.DiscoveredDevice
import com.example.network.NetworkUtils
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncProfilesDialog(
    profiles: List<SyncProfile>,
    diffPreviews: Map<String, SyncDiffPreview>,
    discoveredDevices: List<DiscoveredDevice>,
    defaultPort: Int,
    onRefreshPreviews: () -> Unit,
    onRunProfileSync: (SyncProfile) -> Unit,
    onSaveProfile: (SyncProfile) -> Unit,
    onToggleAutoSync: (SyncProfile, Boolean) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onTakeTreePermission: (Uri) -> String,
    onDismiss: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    var showCreateForm by remember { mutableStateOf(false) }

    LaunchedEffect(profiles.size) {
        if (profiles.isNotEmpty()) {
            onRefreshPreviews()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 580.dp)
                .heightIn(max = 760.dp)
                .testTag("sync_profiles_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Saved Folder Sync Presets",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "One-tap incremental backups & charging Wi-Fi auto-sync",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row {
                        if (!showCreateForm && profiles.isNotEmpty()) {
                            IconButton(
                                onClick = onRefreshPreviews,
                                modifier = Modifier.testTag("sync_refresh_previews_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh pending changes")
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close sync presets")
                        }
                    }
                }

                if (showCreateForm) {
                    CreateSyncProfileForm(
                        discoveredDevices = discoveredDevices,
                        defaultPort = defaultPort,
                        onTakeTreePermission = onTakeTreePermission,
                        onSave = { profile ->
                            onSaveProfile(profile)
                            showCreateForm = false
                        },
                        onCancel = { showCreateForm = false }
                    )
                } else {
                    if (profiles.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Sync,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(34.dp)
                                )
                                Text(
                                    text = "No Sync Presets Yet",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Save a folder + target device once (e.g., Camera → Tablet) to preview new files and sync in a single tap.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 460.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(profiles, key = { it.id }) { profile ->
                                SyncProfileCard(
                                    profile = profile,
                                    preview = diffPreviews[profile.id],
                                    onSyncNow = { onRunProfileSync(profile) },
                                    onToggleAutoSync = { enabled -> onToggleAutoSync(profile, enabled) },
                                    onDelete = { onDeleteProfile(profile.id) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { showCreateForm = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("sync_new_preset_button")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("New Sync Preset")
                        }
                        OutlinedButton(onClick = onDismiss) {
                            Text("Close")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncProfileCard(
    profile: SyncProfile,
    preview: SyncDiffPreview?,
    onSyncNow: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    val policyLabel = when (profile.conflictPolicy) {
        ConflictPolicy.SKIP_IDENTICAL -> "Skip Same"
        ConflictPolicy.OVERWRITE_IF_NEWER -> "Newer Only"
        ConflictPolicy.KEEP_BOTH -> "Keep Both"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sync_profile_card_${profile.id}"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (preview?.peerOnline == true) {
                            StatusPill(
                                text = "Online",
                                containerColor = pulseColors.verifiedContainer,
                                contentColor = pulseColors.verified
                            )
                        }
                    }
                    Text(
                        text = "${profile.sourceLabels.joinToString(", ")} → ${profile.targetAlias} (${preview?.resolvedPeerIp ?: profile.targetIp})",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete preset ${profile.name}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Live Pending Diff Preview Strip
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (preview == null || preview.isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Checking pending changes...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = if (preview.pendingFiles > 0) MaterialTheme.colorScheme.primary else pulseColors.verified,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = preview.statusText,
                            style = MonoMetricStyle,
                            color = if (preview.pendingFiles > 0) MaterialTheme.colorScheme.onSurface else pulseColors.verified,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(
                        text = policyLabel,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    if (profile.lastSyncedAtMs != null) {
                        val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
                        Text(
                            text = "Last: ${fmt.format(Date(profile.lastSyncedAtMs))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Button(
                    onClick = onSyncNow,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("sync_run_now_${profile.id}")
                ) {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Sync Now", style = MaterialTheme.typography.labelMedium)
                }
            }

            HorizontalDivider()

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
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = if (profile.autoSyncChargingWifi) pulseColors.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Auto-sync when charging on Wi-Fi",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Switch(
                    checked = profile.autoSyncChargingWifi,
                    onCheckedChange = onToggleAutoSync,
                    modifier = Modifier.testTag("sync_auto_switch_${profile.id}")
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateSyncProfileForm(
    discoveredDevices: List<DiscoveredDevice>,
    defaultPort: Int,
    onTakeTreePermission: (Uri) -> String,
    onSave: (SyncProfile) -> Unit,
    onCancel: () -> Unit
) {
    @Suppress("DEPRECATION")
    val storageRoot = remember { Environment.getExternalStorageDirectory() }
    val quickFolders = remember(storageRoot) {
        listOf(
            "Camera" to File(storageRoot, "DCIM/Camera").absolutePath,
            "Screenshots" to File(storageRoot, "Pictures/Screenshots").absolutePath,
            "Downloads" to File(storageRoot, "Download").absolutePath,
            "Documents" to File(storageRoot, "Documents").absolutePath,
            "WhatsApp Media" to File(storageRoot, "Android/media/com.whatsapp/WhatsApp/Media").absolutePath,
            "Pictures" to File(storageRoot, "Pictures").absolutePath
        ).filter { File(it.second).exists() }.ifEmpty {
            listOf(
                "Camera" to File(storageRoot, "DCIM/Camera").absolutePath,
                "Downloads" to File(storageRoot, "Download").absolutePath,
                "Documents" to File(storageRoot, "Documents").absolutePath
            )
        }
    }

    val chosenPaths = remember { mutableStateListOf<Pair<String, String>>() } // label to pathOrUri
    var presetName by remember { mutableStateOf("") }
    var selectedPeer by remember { mutableStateOf(discoveredDevices.firstOrNull()) }
    var manualIp by remember { mutableStateOf(discoveredDevices.firstOrNull()?.ip ?: "") }
    var manualAlias by remember { mutableStateOf(discoveredDevices.firstOrNull()?.alias ?: "Backup Device") }
    var pinInput by remember { mutableStateOf("") }
    var conflictPolicy by remember { mutableStateOf(ConflictPolicy.SKIP_IDENTICAL) }
    var autoSyncChargingWifi by remember { mutableStateOf(false) }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val label = onTakeTreePermission(uri)
            if (chosenPaths.none { it.second == uri.toString() }) {
                chosenPaths.add(label to uri.toString())
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "1. Pick Source Folder(s)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                quickFolders.forEach { (label, path) ->
                    val isSelected = chosenPaths.any { it.second == path }
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            if (isSelected) chosenPaths.removeAll { it.second == path }
                            else chosenPaths.add(label to path)
                        },
                        label = { Text(label) }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { safFolderLauncher.launch(null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add Any Folder (SAF Picker)")
            }
            if (chosenPaths.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Selected: ${chosenPaths.joinToString(", ") { it.first }}",
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        item {
            Text(
                text = "2. Choose Target Peer",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            if (discoveredDevices.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    discoveredDevices.forEach { dev ->
                        FilterChip(
                            selected = selectedPeer?.ip == dev.ip && selectedPeer?.port == dev.port,
                            onClick = {
                                selectedPeer = dev
                                manualIp = dev.ip
                                manualAlias = dev.alias
                            },
                            leadingIcon = {
                                Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            label = { Text("${dev.alias} (${dev.ip})") }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = manualAlias,
                    onValueChange = { manualAlias = it },
                    label = { Text("Device Name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = manualIp,
                    onValueChange = { manualIp = it },
                    label = { Text("Target IP") },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            OutlinedTextField(
                value = presetName,
                onValueChange = { presetName = it },
                label = { Text("Preset Name (optional)") },
                placeholder = {
                    val autoHint = if (chosenPaths.isNotEmpty()) {
                        "${chosenPaths.first().first} → $manualAlias"
                    } else "Camera → Pixel Tablet"
                    Text(autoHint)
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        item {
            Text(
                text = "3. Incremental Conflict Policy",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            val policies = listOf(
                ConflictPolicy.SKIP_IDENTICAL to "Skip Same",
                ConflictPolicy.OVERWRITE_IF_NEWER to "Newer Only",
                ConflictPolicy.KEEP_BOTH to "Keep Both"
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                policies.forEachIndexed { idx, (pol, lbl) ->
                    SegmentedButton(
                        selected = conflictPolicy == pol,
                        onClick = { conflictPolicy = pol },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = policies.size)
                    ) {
                        Text(lbl, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Sync on Charging + Wi-Fi", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Runs periodically via WorkManager when plugged in on Wi-Fi",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoSyncChargingWifi,
                    onCheckedChange = { autoSyncChargingWifi = it }
                )
            }
        }

        item {
            OutlinedTextField(
                value = pinInput,
                onValueChange = { pinInput = it.take(8) },
                label = { Text("Optional Receiver PIN") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        item {
            val canSave = chosenPaths.isNotEmpty() && manualIp.trim().isNotBlank()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                    Text("Cancel")
                }
                Button(
                    enabled = canSave,
                    onClick = {
                        val finalAlias = manualAlias.trim().ifBlank { "Peer Device" }
                        val finalName = presetName.trim().ifBlank {
                            "${chosenPaths.first().first} → $finalAlias"
                        }
                        val peer = selectedPeer?.takeIf { it.ip == manualIp.trim() }
                        onSave(
                            SyncProfile(
                                name = finalName,
                                sourcePaths = chosenPaths.map { it.second },
                                sourceLabels = chosenPaths.map { it.first },
                                targetAlias = finalAlias,
                                targetFingerprint = peer?.fingerprint.orEmpty(),
                                targetIp = manualIp.trim(),
                                targetPort = peer?.port ?: defaultPort,
                                targetProtocol = peer?.protocol ?: "http",
                                pin = pinInput.trim().ifBlank { null },
                                conflictPolicyName = conflictPolicy.name,
                                autoSyncChargingWifi = autoSyncChargingWifi
                            )
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sync_save_preset_confirm_button")
                ) {
                    Text("Save Preset")
                }
            }
        }
    }
}

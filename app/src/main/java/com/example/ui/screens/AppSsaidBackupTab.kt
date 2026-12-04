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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.network.NetworkUtils
import com.example.root.AppSsaidBackupOptions
import com.example.root.AppSsaidBackupRecord
import com.example.root.AppSsaidJobOperation
import com.example.root.AppSsaidJobState
import com.example.root.AppSsaidRestoreOptions
import com.example.root.InstalledAppSsaidInfo
import com.example.root.RootAppSsaidBackupManager
import com.example.ui.theme.MonoHeaderStyle
import com.example.ui.theme.MonoMetricStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppSsaidBackupTabSection(
    rootGranted: Boolean,
    installedApps: List<InstalledAppSsaidInfo>,
    backups: List<AppSsaidBackupRecord>,
    isLoadingApps: Boolean,
    isLoadingBackups: Boolean,
    jobState: AppSsaidJobState,
    onRefreshApps: () -> Unit,
    onRefreshBackups: () -> Unit,
    onStartBackup: (List<InstalledAppSsaidInfo>, AppSsaidBackupOptions) -> Unit,
    onStartRestore: (List<AppSsaidBackupRecord>, AppSsaidRestoreOptions) -> Unit,
    onCancelJob: () -> Unit,
    onDeleteBackup: (String) -> Unit,
    onQueueBackupsToSend: () -> Unit,
    onRebootDevice: () -> Unit
) {
    val context = LocalContext.current
    var modeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Backup, 1 = Restore
    var searchQuery by rememberSaveable { mutableStateOf("") }

    // Backup options
    var bkIncludeApk by rememberSaveable { mutableStateOf(true) }
    var bkIncludeUserData by rememberSaveable { mutableStateOf(true) }
    var bkIncludeExtObb by rememberSaveable { mutableStateOf(true) }
    var bkIncludeSsaid by rememberSaveable { mutableStateOf(true) }
    var bkCompress by rememberSaveable { mutableStateOf(true) }
    var selectedBackupPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Restore options
    var rsRestoreApk by rememberSaveable { mutableStateOf(true) }
    var rsRestoreUserData by rememberSaveable { mutableStateOf(true) }
    var rsRestoreExtObb by rememberSaveable { mutableStateOf(true) }
    var rsRestoreSsaid by rememberSaveable { mutableStateOf(true) }
    var selectedRestorePkgs by remember { mutableStateOf<Set<String>>(emptySet()) }

    var pendingDeleteBackup by remember { mutableStateOf<AppSsaidBackupRecord?>(null) }
    var showRebootConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(rootGranted) {
        if (rootGranted) {
            if (installedApps.isEmpty() && !isLoadingApps) onRefreshApps()
            if (backups.isEmpty() && !isLoadingBackups) onRefreshBackups()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1) Overview & Root Capability Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fingerprint,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "App Backup & Restore (Same SSAID)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Preserves split APKs, /data/data, DE data, OBB & exact Android SSAID",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Backup Folder: /Internal Storage/LocalPulse/AppBackups",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Reads & restores per-app SSAIDs from settings_ssaid.xml (plain XML & Android 12+ ABX binary XML) with automatic backup & UID/SELinux fixes. Note: Banking/UPI hardware TEE keys cannot bypass re-login on a different physical device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (!rootGranted) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Root access (su) is required to read/write /data/data and settings_ssaid.xml. Grant superuser access and tap Refresh.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        }

        // 2) Reboot Recommended Banner after SSAID modification
        if (jobState.ssaidModifiedRequiresReboot && !jobState.isRunning) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = "Reboot Recommended to Activate Restored SSAIDs",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                    Text(
                        text = "Android's SettingsProvider caches settings_ssaid.xml in memory. Reboot once before opening the restored apps so they read their restored SSAID immediately.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Button(
                        onClick = { showRebootConfirm = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ssaid_reboot_device_button")
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Reboot Device Now")
                    }
                }
            }
        }

        // 3) Live Job Progress & Logs Card
        if (jobState.isRunning || jobState.recentLogs.isNotEmpty() || jobState.lastSummary != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(
                    1.dp,
                    if (jobState.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = when {
                                jobState.isRunning && jobState.operation == AppSsaidJobOperation.BACKUP ->
                                    "Backing Up Apps (${jobState.completedCount}/${jobState.totalCount})"
                                jobState.isRunning && jobState.operation == AppSsaidJobOperation.RESTORE ->
                                    "Restoring Apps & SSAID (${jobState.completedCount}/${jobState.totalCount})"
                                else -> "Last Operation Status"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (jobState.isRunning) {
                            OutlinedButton(
                                onClick = onCancelJob,
                                modifier = Modifier.testTag("cancel_ssaid_job_button")
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                        }
                    }

                    if (jobState.isRunning) {
                        LinearProgressIndicator(
                            progress = { jobState.progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                    }

                    if (jobState.statusMessage.isNotBlank()) {
                        Text(
                            text = jobState.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (jobState.recentLogs.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                jobState.recentLogs.takeLast(6).forEach { line ->
                                    Text(
                                        text = line,
                                        style = MonoMetricStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4) Sub-mode Switcher: Backup Apps vs Restore Backups
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = modeTab == 0,
                onClick = { modeTab = 0 },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                icon = {
                    Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                modifier = Modifier.testTag("ssaid_mode_backup")
            ) {
                Text("Backup Apps (${installedApps.size})")
            }
            SegmentedButton(
                selected = modeTab == 1,
                onClick = {
                    modeTab = 1
                    if (rootGranted && !isLoadingBackups) onRefreshBackups()
                },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                icon = {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                modifier = Modifier.testTag("ssaid_mode_restore")
            ) {
                Text("Restore (${backups.size})")
            }
        }

        // 5) Search & Quick Actions Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    if (modeTab == 0) "Search installed apps or SSAID..."
                    else "Search saved backups or SSAID..."
                )
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ssaid_search_input")
        )

        if (modeTab == 0) {
            // --- BACKUP APPS SECTION ---
            val filteredApps = remember(installedApps, searchQuery) {
                val q = searchQuery.trim().lowercase(Locale.US)
                if (q.isEmpty()) installedApps
                else installedApps.filter {
                    it.label.lowercase(Locale.US).contains(q) ||
                        it.packageName.lowercase(Locale.US).contains(q) ||
                        it.currentSsaid.orEmpty().lowercase(Locale.US).contains(q)
                }
            }
            val chosenApps = remember(installedApps, selectedBackupPkgs) {
                installedApps.filter { selectedBackupPkgs.contains(it.packageName) }
            }
            val chosenTotalBytes = remember(chosenApps) { chosenApps.sumOf { it.totalBytes } }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "What to Include in Backup",
                        style = MonoHeaderStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = bkIncludeApk,
                            onClick = { bkIncludeApk = !bkIncludeApk },
                            label = { Text("APKs + Splits") }
                        )
                        FilterChip(
                            selected = bkIncludeUserData,
                            onClick = { bkIncludeUserData = !bkIncludeUserData },
                            label = { Text("/data/data + DE") }
                        )
                        FilterChip(
                            selected = bkIncludeExtObb,
                            onClick = { bkIncludeExtObb = !bkIncludeExtObb },
                            label = { Text("Android/data & OBB") }
                        )
                        FilterChip(
                            selected = bkIncludeSsaid,
                            onClick = { bkIncludeSsaid = !bkIncludeSsaid },
                            label = { Text("Same SSAID") }
                        )
                        FilterChip(
                            selected = bkCompress,
                            onClick = { bkCompress = !bkCompress },
                            label = { Text("Gzip Compress") }
                        )
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${chosenApps.size} selected • ${NetworkUtils.formatBytes(chosenTotalBytes)}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { selectedBackupPkgs = filteredApps.map { it.packageName }.toSet() },
                                enabled = filteredApps.isNotEmpty()
                            ) { Text("All") }
                            if (selectedBackupPkgs.isNotEmpty()) {
                                TextButton(onClick = { selectedBackupPkgs = emptySet() }) { Text("Clear") }
                            }
                            IconButton(
                                onClick = onRefreshApps,
                                enabled = rootGranted && !isLoadingApps,
                                modifier = Modifier.testTag("ssaid_refresh_apps_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh installed apps")
                            }
                        }
                    }

                    Button(
                        onClick = {
                            onStartBackup(
                                chosenApps,
                                AppSsaidBackupOptions(
                                    includeApk = bkIncludeApk,
                                    includeUserData = bkIncludeUserData,
                                    includeExternalDataAndObb = bkIncludeExtObb,
                                    includeSsaid = bkIncludeSsaid,
                                    compressArchives = bkCompress
                                )
                            )
                        },
                        enabled = rootGranted && !jobState.isRunning && chosenApps.isNotEmpty() &&
                            (bkIncludeApk || bkIncludeUserData || bkIncludeExtObb || bkIncludeSsaid),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("start_ssaid_backup_button")
                    ) {
                        Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (chosenApps.isEmpty()) "Select Apps to Backup with SSAID"
                            else "Backup ${chosenApps.size} App(s) with SSAID"
                        )
                    }

                    if (isLoadingApps) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Reading user apps, sizes & settings_ssaid.xml...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (filteredApps.isEmpty()) {
                        Text(
                            text = if (!rootGranted) "Grant root access to list user apps and their SSAIDs."
                            else "No matching user apps found. Tap Refresh to rescan.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp)
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            filteredApps.forEach { app ->
                                val isSelected = selectedBackupPkgs.contains(app.packageName)
                                val iconBitmap = remember(app.packageName) {
                                    runCatching {
                                        ssaidDrawableToBitmap(
                                            context.packageManager.getApplicationIcon(app.packageName)
                                        )
                                    }.getOrNull()
                                }
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            selectedBackupPkgs = if (isSelected) {
                                                selectedBackupPkgs - app.packageName
                                            } else {
                                                selectedBackupPkgs + app.packageName
                                            }
                                        },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSelected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        if (iconBitmap != null) {
                                            Image(
                                                bitmap = iconBitmap,
                                                contentDescription = app.label,
                                                modifier = Modifier
                                                    .size(40.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(40.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Android,
                                                    contentDescription = app.label,
                                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.size(22.dp)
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
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (app.hasExistingBackup) {
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = MaterialTheme.colorScheme.secondaryContainer
                                                    ) {
                                                        Text(
                                                            text = "Backed up",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            Text(
                                                text = "${app.packageName} • v${app.versionName}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "Total ${NetworkUtils.formatBytes(app.totalBytes)} (APK ${NetworkUtils.formatBytes(app.apkBytes)} • Data ${NetworkUtils.formatBytes(app.dataBytes)})",
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (!app.currentSsaid.isNullOrBlank()) {
                                                    "SSAID: ${app.currentSsaid}"
                                                } else {
                                                    "SSAID: Not assigned yet"
                                                },
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.tertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = { checked ->
                                                selectedBackupPkgs = if (checked) {
                                                    selectedBackupPkgs + app.packageName
                                                } else {
                                                    selectedBackupPkgs - app.packageName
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
        } else {
            // --- RESTORE BACKUPS SECTION ---
            val filteredBackups = remember(backups, searchQuery) {
                val q = searchQuery.trim().lowercase(Locale.US)
                if (q.isEmpty()) backups
                else backups.filter {
                    it.label.lowercase(Locale.US).contains(q) ||
                        it.packageName.lowercase(Locale.US).contains(q) ||
                        it.ssaid.orEmpty().lowercase(Locale.US).contains(q)
                }
            }
            val chosenBackups = remember(backups, selectedRestorePkgs) {
                backups.filter { selectedRestorePkgs.contains(it.packageName) }
            }
            val dateFormatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "What to Restore",
                        style = MonoHeaderStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = rsRestoreApk,
                            onClick = { rsRestoreApk = !rsRestoreApk },
                            label = { Text("Install APKs") }
                        )
                        FilterChip(
                            selected = rsRestoreUserData,
                            onClick = { rsRestoreUserData = !rsRestoreUserData },
                            label = { Text("Restore /data/data + DE") }
                        )
                        FilterChip(
                            selected = rsRestoreExtObb,
                            onClick = { rsRestoreExtObb = !rsRestoreExtObb },
                            label = { Text("Android/data & OBB") }
                        )
                        FilterChip(
                            selected = rsRestoreSsaid,
                            onClick = { rsRestoreSsaid = !rsRestoreSsaid },
                            label = { Text("Restore Same SSAID") }
                        )
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${chosenBackups.size} backup(s) selected",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { selectedRestorePkgs = filteredBackups.map { it.packageName }.toSet() },
                                enabled = filteredBackups.isNotEmpty()
                            ) { Text("All") }
                            if (selectedRestorePkgs.isNotEmpty()) {
                                TextButton(onClick = { selectedRestorePkgs = emptySet() }) { Text("Clear") }
                            }
                            IconButton(
                                onClick = onRefreshBackups,
                                enabled = rootGranted && !isLoadingBackups,
                                modifier = Modifier.testTag("ssaid_refresh_backups_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh saved backups")
                            }
                        }
                    }

                    Button(
                        onClick = {
                            onStartRestore(
                                chosenBackups,
                                AppSsaidRestoreOptions(
                                    restoreApk = rsRestoreApk,
                                    restoreUserData = rsRestoreUserData,
                                    restoreExternalDataAndObb = rsRestoreExtObb,
                                    restoreSsaid = rsRestoreSsaid
                                )
                            )
                        },
                        enabled = rootGranted && !jobState.isRunning && chosenBackups.isNotEmpty() &&
                            (rsRestoreApk || rsRestoreUserData || rsRestoreExtObb || rsRestoreSsaid),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("start_ssaid_restore_button")
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (chosenBackups.isEmpty()) "Select Backups to Restore"
                            else "Restore ${chosenBackups.size} App(s) with Same SSAID"
                        )
                    }

                    if (backups.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = onQueueBackupsToSend,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("queue_ssaid_backups_to_send_button")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Send AppBackups Folder to Another Phone")
                        }
                    }

                    if (isLoadingBackups) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Scanning /LocalPulse/AppBackups...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (filteredBackups.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "No app backups found in ${RootAppSsaidBackupManager.APP_BACKUPS_SDCARD_PATH}. Back up apps on your old phone first, or transfer the LocalPulse/AppBackups folder here.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            filteredBackups.forEach { bk ->
                                val isSelected = selectedRestorePkgs.contains(bk.packageName)
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            selectedRestorePkgs = if (isSelected) {
                                                selectedRestorePkgs - bk.packageName
                                            } else {
                                                selectedRestorePkgs + bk.packageName
                                            }
                                        },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSelected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.secondaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${bk.label} (v${bk.versionName})",
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = bk.packageName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val parts = buildList {
                                                if (bk.hasApk) add("APK${if (bk.apkCount > 1) "×${bk.apkCount}" else ""}")
                                                if (bk.hasUserData) add("Data")
                                                if (bk.hasDeData) add("DE")
                                                if (bk.hasExternalData) add("Ext")
                                                if (bk.hasObb) add("OBB")
                                            }.joinToString(" • ")
                                            val dateText = if (bk.backedUpAtMs > 0L) {
                                                " • ${dateFormatter.format(Date(bk.backedUpAtMs))}"
                                            } else ""
                                            Text(
                                                text = "${NetworkUtils.formatBytes(bk.totalBytes)} • $parts$dateText",
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (!bk.ssaid.isNullOrBlank()) {
                                                    "Saved SSAID: ${bk.ssaid}"
                                                } else {
                                                    "Saved SSAID: None"
                                                },
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.tertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        IconButton(
                                            onClick = { pendingDeleteBackup = bk },
                                            enabled = !jobState.isRunning
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = "Delete backup for ${bk.label}",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }

                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = { checked ->
                                                selectedRestorePkgs = if (checked) {
                                                    selectedRestorePkgs + bk.packageName
                                                } else {
                                                    selectedRestorePkgs - bk.packageName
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
        }
    }

    pendingDeleteBackup?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteBackup = null },
            title = { Text("Delete App Backup?") },
            text = {
                Text("Remove saved APK, data archives, and SSAID for ${target.label} (${target.packageName}) from /LocalPulse/AppBackups?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pkg = target.packageName
                        pendingDeleteBackup = null
                        selectedRestorePkgs = selectedRestorePkgs - pkg
                        onDeleteBackup(pkg)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteBackup = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showRebootConfirm) {
        AlertDialog(
            onDismissRequest = { showRebootConfirm = false },
            title = { Text("Reboot Device Now?") },
            text = {
                Text("Android will reload settings_ssaid.xml on boot so restored apps immediately see their original SSAID.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRebootConfirm = false
                        onRebootDevice()
                    }
                ) {
                    Text("Reboot")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRebootConfirm = false }) {
                    Text("Later")
                }
            }
        )
    }
}

private fun ssaidDrawableToBitmap(drawable: Drawable, targetPx: Int = 96): ImageBitmap {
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

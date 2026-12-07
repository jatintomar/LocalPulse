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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Usb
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
import androidx.compose.material3.Switch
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
import androidx.compose.material.icons.rounded.HealthAndSafety
import com.example.model.DiscoveredDevice
import com.example.network.NetworkUtils
import com.example.root.AppRestoreHealthItem
import com.example.root.AppSsaidBackupOptions
import com.example.root.AppSsaidBackupRecord
import com.example.root.AppSsaidJobOperation
import com.example.root.AppSsaidJobState
import com.example.root.AppSsaidRestoreOptions
import com.example.root.DirectAppStreamEngine
import com.example.root.DirectAppStreamState
import com.example.root.ExternalUsbDrive
import com.example.root.InstalledAppSsaidInfo
import com.example.root.RemoteAppBackupEntry
import com.example.root.RootAppSsaidBackupManager
import com.example.root.RootAutoConnectState
import com.example.ui.components.AppRestoreHealthDialog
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
    directStreamState: DirectAppStreamState = DirectAppStreamState(),
    remotePeerBackups: List<RemoteAppBackupEntry> = emptyList(),
    isLoadingRemotePeerBackups: Boolean = false,
    remotePeerBackupsSourceIp: String? = null,
    localUsbIp: String? = null,
    autoConnectState: RootAutoConnectState = RootAutoConnectState(),
    discoveredDevices: List<DiscoveredDevice> = emptyList(),
    onRefreshApps: () -> Unit,
    onRefreshBackups: () -> Unit,
    onStartBackup: (List<InstalledAppSsaidInfo>, AppSsaidBackupOptions) -> Unit,
    onStartBackupAndSend: (List<InstalledAppSsaidInfo>, AppSsaidBackupOptions, DiscoveredDevice?) -> Unit = { apps, opts, _ -> onStartBackup(apps, opts) },
    onStartZeroTempDirectStream: (String, String, List<InstalledAppSsaidInfo>, AppSsaidBackupOptions, Boolean) -> Unit = { _, _, _, _, _ -> },
    onFetchRemotePeerBackups: (String) -> Unit = {},
    onPullAndRestoreRemoteBackups: (String, String, List<RemoteAppBackupEntry>, AppSsaidRestoreOptions, Boolean) -> Unit = { _, _, _, _, _ -> },
    onPushSavedBackupsAndRestoreOnPeer: (String, String, List<AppSsaidBackupRecord>, Boolean, Boolean) -> Unit = { _, _, _, _, _ -> },
    onCancelDirectStream: () -> Unit = {},
    onToggleDirectStreamReceiver: () -> Unit = {},
    onSendBackupsToDevice: (List<AppSsaidBackupRecord>, DiscoveredDevice?) -> Unit = { _, _ -> },
    onStartRestore: (List<AppSsaidBackupRecord>, AppSsaidRestoreOptions) -> Unit,
    onCancelJob: () -> Unit,
    onDeleteBackup: (String) -> Unit,
    onQueueBackupsToSend: () -> Unit,
    onRebootDevice: () -> Unit,
    usbDrives: List<ExternalUsbDrive> = emptyList(),
    onBackupToUsbDrive: (ExternalUsbDrive, List<InstalledAppSsaidInfo>, AppSsaidBackupOptions) -> Unit = { _, _, _ -> },
    healthItems: List<AppRestoreHealthItem> = emptyList(),
    isRunningHealthCheck: Boolean = false,
    onRunHealthCheck: (List<Pair<String, String>>, Boolean) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    var modeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Backup, 1 = Restore
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var targetPeerIp by rememberSaveable { mutableStateOf("") }
    var userEditedPeerIp by rememberSaveable { mutableStateOf(false) }
    var autoRestoreOnReceiver by rememberSaveable { mutableStateOf(false) }
    var deleteLocalCopyAfterPullRestore by rememberSaveable { mutableStateOf(true) }
    var deleteOnPeerAfterPushRestore by rememberSaveable { mutableStateOf(true) }
    var selectedRemotePullPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showAppHealthDialog by remember { mutableStateOf(false) }

    LaunchedEffect(autoConnectState.primaryIp, discoveredDevices, localUsbIp, userEditedPeerIp) {
        if (!userEditedPeerIp || targetPeerIp.isBlank()) {
            val directNcmPeer = when (localUsbIp) {
                "192.168.77.1" -> "192.168.77.2"
                "192.168.77.2" -> "192.168.77.1"
                else -> null
            }
            val bestIp = autoConnectState.primaryIp.ifBlank {
                directNcmPeer ?: discoveredDevices.firstOrNull()?.ip.orEmpty()
            }
            if (bestIp.isNotBlank()) {
                targetPeerIp = bestIp
            }
        }
    }

    val selectedTargetDevice = remember(discoveredDevices, targetPeerIp) {
        discoveredDevices.firstOrNull { it.ip == targetPeerIp.trim() } ?: discoveredDevices.firstOrNull()
    }

    // Backup options
    var bkIncludeApk by rememberSaveable { mutableStateOf(true) }
    var bkIncludeUserData by rememberSaveable { mutableStateOf(true) }
    var bkIncludeExtObb by rememberSaveable { mutableStateOf(true) }
    var bkIncludeSsaid by rememberSaveable { mutableStateOf(true) }
    var bkIncludePerms by rememberSaveable { mutableStateOf(true) }
    var bkCompress by rememberSaveable { mutableStateOf(false) }
    var selectedBackupPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Restore options
    var rsRestoreApk by rememberSaveable { mutableStateOf(true) }
    var rsRestoreUserData by rememberSaveable { mutableStateOf(true) }
    var rsRestoreExtObb by rememberSaveable { mutableStateOf(true) }
    var rsRestoreSsaid by rememberSaveable { mutableStateOf(true) }
    var rsRestorePerms by rememberSaveable { mutableStateOf(true) }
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
                            text = "Selective App Backup → 2nd Phone",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Backs up APKs, /data/data, Android/data + OBB + media & exact SSAID — no need to copy the whole Android folder",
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
                            text = "Stored in /LocalPulse/AppBackups (auto-detected on 2nd phone)",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Zero-Temp Direct Streaming pipes APKs, /data/data, Android/data + OBB + media & SSAID straight over USB/Wi-Fi into your 2nd phone's AppBackups folder without creating temp files on Phone 1.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (rootGranted) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (directStreamState.isReceiverArmed) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        },
                        border = BorderStroke(
                            1.dp,
                            if (directStreamState.isReceiverArmed) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (directStreamState.isReceiverArmed) {
                                        "Zero-Temp Receiver Armed (Port ${DirectAppStreamEngine.DIRECT_APP_STREAM_PORT})"
                                    } else {
                                        "Zero-Temp Receiver Off"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (directStreamState.isReceiverArmed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = if (directStreamState.isReceiverArmed) {
                                        "Ready to receive direct app streams from another phone"
                                    } else {
                                        "Tap Arm on your 2nd phone to receive Zero-Temp app streams"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = onToggleDirectStreamReceiver,
                                modifier = Modifier.testTag("toggle_direct_app_receiver_button")
                            ) {
                                Text(if (directStreamState.isReceiverArmed) "Stop" else "Arm")
                            }
                        }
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

        // 2b) Live Zero-Temp Direct App Stream Progress Card (Sender or Receiver)
        if (directStreamState.isRunning || directStreamState.lastSummary != null || directStreamState.lastError != null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("direct_app_stream_progress_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                ),
                border = BorderStroke(
                    1.dp,
                    if (directStreamState.isRunning) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outlineVariant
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
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            Text(
                                text = when {
                                    directStreamState.isRunning && directStreamState.isSending -> "ZERO-TEMP STREAMING"
                                    directStreamState.isRunning -> "RECEIVING DIRECT STREAM"
                                    directStreamState.lastError != null -> "STREAM ERROR"
                                    else -> "ZERO-TEMP COMPLETE"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        if (directStreamState.isRunning) {
                            Text(
                                text = NetworkUtils.formatSpeed(directStreamState.bytesPerSecond),
                                style = MonoMetricStyle,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                        }
                    }

                    if (directStreamState.activePathsSummary.isNotBlank() && directStreamState.isRunning) {
                        Text(
                            text = "⚡ ${directStreamState.activePathsSummary}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (directStreamState.isRunning) {
                        LinearProgressIndicator(
                            progress = { directStreamState.progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val totalText = if (directStreamState.expectedTotalBytes > 0L) {
                            NetworkUtils.formatBytes(directStreamState.expectedTotalBytes)
                        } else "Streaming..."
                        Text(
                            text = "${NetworkUtils.formatBytes(directStreamState.bytesTransferred)} / $totalText",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Apps: ${directStreamState.completedApps}/${directStreamState.totalApps}",
                            style = MonoMetricStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (directStreamState.currentStage.isNotBlank()) {
                        Text(
                            text = directStreamState.currentStage,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (directStreamState.lastError != null && !directStreamState.isRunning) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }

                    if (directStreamState.recentLogs.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                directStreamState.recentLogs.takeLast(5).forEach { line ->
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

                    if (directStreamState.isRunning && directStreamState.isSending) {
                        OutlinedButton(
                            onClick = onCancelDirectStream,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("cancel_direct_app_stream_button")
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cancel Zero-Temp Stream")
                        }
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
                        if (jobState.expectedTotalBytes > 0L || jobState.bytesProcessed > 0L || jobState.bytesPerSecond > 0L) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (jobState.expectedTotalBytes > 0L) {
                                        "${NetworkUtils.formatBytes(jobState.bytesProcessed)} / ${NetworkUtils.formatBytes(jobState.expectedTotalBytes)}"
                                    } else {
                                        NetworkUtils.formatBytes(jobState.bytesProcessed)
                                    },
                                    style = MonoMetricStyle,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (jobState.bytesPerSecond > 0L) {
                                    Text(
                                        text = NetworkUtils.formatSpeed(jobState.bytesPerSecond),
                                        style = MonoMetricStyle,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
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
                            label = { Text("Android/data + OBB + Media") }
                        )
                        FilterChip(
                            selected = bkIncludeSsaid,
                            onClick = { bkIncludeSsaid = !bkIncludeSsaid },
                            label = { Text("Same SSAID") }
                        )
                        FilterChip(
                            selected = bkIncludePerms,
                            onClick = { bkIncludePerms = !bkIncludePerms },
                            label = { Text("Permissions & AppOps") },
                            modifier = Modifier.testTag("ssaid_bk_include_perms_chip")
                        )
                        FilterChip(
                            selected = bkCompress,
                            onClick = { bkCompress = !bkCompress },
                            label = { Text(if (bkCompress) "Gzip On (Smaller)" else "Turbo Uncompressed") }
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

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = targetPeerIp,
                            onValueChange = {
                                userEditedPeerIp = it.isNotBlank()
                                targetPeerIp = it
                            },
                            label = { Text("2nd Phone IP (USB 3.2 NCM or Wi-Fi 6)") },
                            placeholder = { Text("e.g., 192.168.77.2 or 192.168.1.45") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("direct_app_target_ip_input")
                        )

                        if (discoveredDevices.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                discoveredDevices.forEach { device ->
                                    val isChosen = targetPeerIp.trim() == device.ip
                                    FilterChip(
                                        selected = isChosen,
                                        onClick = {
                                            userEditedPeerIp = true
                                            targetPeerIp = device.ip
                                        },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        label = { Text("${device.alias} (${device.ip})") }
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "Auto-Restore on 2nd Phone After Stream",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Automatically installs APKs, restores Android folder data & writes SSAID once received",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = autoRestoreOnReceiver,
                                onCheckedChange = { autoRestoreOnReceiver = it },
                                modifier = Modifier.testTag("direct_app_auto_restore_switch")
                            )
                        }
                    }

                    val currentBackupOptions = AppSsaidBackupOptions(
                        includeApk = bkIncludeApk,
                        includeUserData = bkIncludeUserData,
                        includeExternalDataAndObb = bkIncludeExtObb,
                        includeSsaid = bkIncludeSsaid,
                        includePermissionsAndAppOps = bkIncludePerms,
                        compressArchives = bkCompress
                    )
                    val isBusy = jobState.isRunning || directStreamState.isRunning
                    val canRunBackup = rootGranted && !isBusy && chosenApps.isNotEmpty() &&
                        (bkIncludeApk || bkIncludeUserData || bkIncludeExtObb || bkIncludeSsaid || bkIncludePerms)
                    val cleanTargetIp = targetPeerIp.trim()
                    val targetDisplayName = selectedTargetDevice?.takeIf { it.ip == cleanTargetIp }?.alias
                        ?: cleanTargetIp.ifBlank { "2nd Phone" }

                    Button(
                        onClick = {
                            if (cleanTargetIp.isNotEmpty()) {
                                onStartZeroTempDirectStream(
                                    cleanTargetIp,
                                    targetDisplayName,
                                    chosenApps,
                                    currentBackupOptions,
                                    autoRestoreOnReceiver
                                )
                            } else {
                                onStartBackupAndSend(chosenApps, currentBackupOptions, selectedTargetDevice)
                            }
                        },
                        enabled = canRunBackup,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("start_zero_temp_app_stream_button")
                    ) {
                        Icon(Icons.Rounded.RocketLaunch, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                chosenApps.isEmpty() -> "Select Apps for Zero-Temp Stream → 2nd Phone"
                                cleanTargetIp.isNotEmpty() -> "Zero-Temp Stream ${chosenApps.size} App(s) → $targetDisplayName"
                                else -> "Enter 2nd Phone IP or Queue ${chosenApps.size} App(s)"
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = { onStartBackup(chosenApps, currentBackupOptions) },
                        enabled = canRunBackup,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("start_ssaid_backup_button")
                    ) {
                        Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (chosenApps.isEmpty()) "Backup Locally Only (Turbo 4× Workers)"
                            else "Backup ${chosenApps.size} App(s) Locally (Turbo)"
                        )
                    }

                    usbDrives.firstOrNull()?.let { usbDrive ->
                        FilledTonalButton(
                            onClick = { onBackupToUsbDrive(usbDrive, chosenApps, currentBackupOptions) },
                            enabled = canRunBackup,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("start_ssaid_backup_usb_button")
                        ) {
                            Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (chosenApps.isEmpty()) "Select Apps → Backup to ${usbDrive.fsType} USB Drive"
                                else "Backup ${chosenApps.size} App(s) → ${usbDrive.label}"
                            )
                        }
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
                                            val androidSuffix = if (app.androidFolderBytes > 0L) {
                                                " • Android ${NetworkUtils.formatBytes(app.androidFolderBytes)}"
                                            } else ""
                                            Text(
                                                text = "Total ${NetworkUtils.formatBytes(app.totalBytes)} (APK ${NetworkUtils.formatBytes(app.apkBytes)} • Data ${NetworkUtils.formatBytes(app.dataBytes)}$androidSuffix)",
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

            val currentRestoreOptions = AppSsaidRestoreOptions(
                restoreApk = rsRestoreApk,
                restoreUserData = rsRestoreUserData,
                restoreExternalDataAndObb = rsRestoreExtObb,
                restoreSsaid = rsRestoreSsaid,
                restorePermissionsAndAppOps = rsRestorePerms
            )
            val cleanRestorePeerIp = targetPeerIp.trim()
            val restorePeerDisplayName = selectedTargetDevice?.takeIf { it.ip == cleanRestorePeerIp }?.alias
                ?: cleanRestorePeerIp.ifBlank { "Peer Phone" }
            val filteredRemoteBackups = remember(remotePeerBackups, searchQuery) {
                val q = searchQuery.trim().lowercase(Locale.US)
                if (q.isEmpty()) remotePeerBackups
                else remotePeerBackups.filter {
                    it.label.lowercase(Locale.US).contains(q) ||
                        it.packageName.lowercase(Locale.US).contains(q) ||
                        it.ssaid.orEmpty().lowercase(Locale.US).contains(q)
                }
            }
            val chosenRemoteBackups = remember(remotePeerBackups, selectedRemotePullPkgs) {
                remotePeerBackups.filter { selectedRemotePullPkgs.contains(it.packageName) }
            }
            val isRestoreBusy = jobState.isRunning || directStreamState.isRunning

            // --- OPTION 1: PULL & RESTORE DIRECTLY FROM 2ND PHONE (Run on Main Phone) ---
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Pull & Restore Directly from 2nd Phone",
                            style = MonoHeaderStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = "Browse backups stored on your 2nd phone over Port 53320 and pull + restore APKs, /data/data, Android folder & exact SSAID straight onto this phone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = targetPeerIp,
                        onValueChange = {
                            userEditedPeerIp = it.isNotBlank()
                            targetPeerIp = it
                        },
                        label = { Text("Peer Phone IP (USB Direct or Wi-Fi 6)") },
                        placeholder = { Text("e.g., 192.168.77.2 or 192.168.1.45") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("restore_peer_ip_input")
                    )

                    if (discoveredDevices.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            discoveredDevices.forEach { device ->
                                FilterChip(
                                    selected = cleanRestorePeerIp == device.ip,
                                    onClick = {
                                        userEditedPeerIp = true
                                        targetPeerIp = device.ip
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text("${device.alias} (${device.ip})") }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "Clean Up Received Archive After Restore",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Removes the temporary copy on Main Phone once restored (permanent backup stays on 2nd Phone)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = deleteLocalCopyAfterPullRestore,
                            onCheckedChange = { deleteLocalCopyAfterPullRestore = it },
                            modifier = Modifier.testTag("pull_delete_after_restore_switch")
                        )
                    }

                    FilledTonalButton(
                        onClick = { onFetchRemotePeerBackups(cleanRestorePeerIp) },
                        enabled = rootGranted && !isLoadingRemotePeerBackups && !isRestoreBusy && cleanRestorePeerIp.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("load_remote_app_backups_button")
                    ) {
                        if (isLoadingRemotePeerBackups) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Loading Backups from $restorePeerDisplayName...")
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (remotePeerBackupsSourceIp == cleanRestorePeerIp && remotePeerBackups.isNotEmpty()) {
                                    "Refresh Backups on $restorePeerDisplayName (${remotePeerBackups.size})"
                                } else {
                                    "Load Backups from $restorePeerDisplayName"
                                }
                            )
                        }
                    }

                    if (filteredRemoteBackups.isNotEmpty()) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val chosenRemoteBytes = chosenRemoteBackups.sumOf { it.totalBytes }
                            Text(
                                text = "${chosenRemoteBackups.size}/${filteredRemoteBackups.size} selected • ${NetworkUtils.formatBytes(chosenRemoteBytes)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = { selectedRemotePullPkgs = filteredRemoteBackups.map { it.packageName }.toSet() }
                                ) { Text("All") }
                                if (selectedRemotePullPkgs.isNotEmpty()) {
                                    TextButton(onClick = { selectedRemotePullPkgs = emptySet() }) { Text("Clear") }
                                }
                            }
                        }

                        Button(
                            onClick = {
                                onPullAndRestoreRemoteBackups(
                                    cleanRestorePeerIp,
                                    restorePeerDisplayName,
                                    chosenRemoteBackups,
                                    currentRestoreOptions,
                                    deleteLocalCopyAfterPullRestore
                                )
                            },
                            enabled = rootGranted && !isRestoreBusy && chosenRemoteBackups.isNotEmpty() &&
                                (rsRestoreApk || rsRestoreUserData || rsRestoreExtObb || rsRestoreSsaid || rsRestorePerms),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .testTag("pull_and_restore_remote_apps_button")
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (chosenRemoteBackups.isEmpty()) "Select Remote Backups to Pull & Restore"
                                else "Pull & Restore ${chosenRemoteBackups.size} App(s) Directly (Data + SSAID)"
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            filteredRemoteBackups.forEach { rb ->
                                val isSelected = selectedRemotePullPkgs.contains(rb.packageName)
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            selectedRemotePullPkgs = if (isSelected) {
                                                selectedRemotePullPkgs - rb.packageName
                                            } else {
                                                selectedRemotePullPkgs + rb.packageName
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
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${rb.label} (v${rb.versionName})",
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = rb.packageName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val parts = buildList {
                                                if (rb.hasApk) add("APK${if (rb.apkCount > 1) "×${rb.apkCount}" else ""}")
                                                if (rb.hasUserData) add("Data")
                                                if (rb.hasDeData) add("DE")
                                                if (rb.hasExternalData) add("Android/data")
                                                if (rb.hasObb) add("OBB")
                                                if (rb.hasExternalMedia) add("Media")
                                            }.joinToString(" • ")
                                            val dateText = if (rb.backedUpAtMs > 0L) {
                                                " • ${dateFormatter.format(Date(rb.backedUpAtMs))}"
                                            } else ""
                                            Text(
                                                text = "${NetworkUtils.formatBytes(rb.totalBytes)} • $parts$dateText",
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (!rb.ssaid.isNullOrBlank()) "Saved SSAID: ${rb.ssaid}" else "Saved SSAID: None",
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.tertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = { checked ->
                                                selectedRemotePullPkgs = if (checked) {
                                                    selectedRemotePullPkgs + rb.packageName
                                                } else {
                                                    selectedRemotePullPkgs - rb.packageName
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
                        text = "What to Restore (Local & Pulled Apps)",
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
                            label = { Text("Android/data + OBB + Media") }
                        )
                        FilterChip(
                            selected = rsRestoreSsaid,
                            onClick = { rsRestoreSsaid = !rsRestoreSsaid },
                            label = { Text("Restore Same SSAID") }
                        )
                        FilterChip(
                            selected = rsRestorePerms,
                            onClick = { rsRestorePerms = !rsRestorePerms },
                            label = { Text("Grant Perms & AppOps") },
                            modifier = Modifier.testTag("ssaid_rs_restore_perms_chip")
                        )
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${chosenBackups.size} local backup(s) selected",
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
                            onStartRestore(chosenBackups, currentRestoreOptions)
                        },
                        enabled = rootGranted && !isRestoreBusy && chosenBackups.isNotEmpty() &&
                            (rsRestoreApk || rsRestoreUserData || rsRestoreExtObb || rsRestoreSsaid || rsRestorePerms),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("start_ssaid_restore_button")
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (chosenBackups.isEmpty()) "Select Local Backups to Restore Here"
                            else "Restore ${chosenBackups.size} App(s) on This Phone (Same SSAID)"
                        )
                    }

                    // Post-Restore App Health & Permission Smoke-Test trigger
                    val healthTargetPairs = remember(chosenBackups, backups, installedApps) {
                        when {
                            chosenBackups.isNotEmpty() -> chosenBackups.map { it.packageName to it.label }
                            backups.isNotEmpty() -> backups.map { it.packageName to it.label }
                            else -> installedApps.take(25).map { it.packageName to it.label }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            showAppHealthDialog = true
                            onRunHealthCheck(healthTargetPairs, false)
                        },
                        enabled = rootGranted && !isRestoreBusy && healthTargetPairs.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("open_app_health_smoke_test_button")
                    ) {
                        Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        val targetLabel = when {
                            chosenBackups.isNotEmpty() -> "${chosenBackups.size} Selected App(s)"
                            backups.isNotEmpty() -> "${backups.size} Restored App(s)"
                            else -> "Installed Apps"
                        }
                        Text("Health Smoke-Test ($targetLabel)")
                    }

                    if (showAppHealthDialog) {
                        AppRestoreHealthDialog(
                            items = healthItems,
                            isRunning = isRunningHealthCheck,
                            onRescan = { onRunHealthCheck(healthTargetPairs, false) },
                            onAutoFixAll = { onRunHealthCheck(healthTargetPairs, true) },
                            onDismiss = { showAppHealthDialog = false }
                        )
                    }

                    // --- OPTION 2: PUSH SAVED BACKUPS & AUTO-RESTORE ON MAIN PHONE (Run on 2nd Phone) ---
                    if (backups.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Push & Auto-Restore Directly to Main Phone (Port 53320)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Delete temp archive on Main Phone after restore",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                                    )
                                    Switch(
                                        checked = deleteOnPeerAfterPushRestore,
                                        onCheckedChange = { deleteOnPeerAfterPushRestore = it },
                                        modifier = Modifier.testTag("push_delete_after_restore_switch")
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        val listToPush = if (chosenBackups.isNotEmpty()) chosenBackups else backups
                                        onPushSavedBackupsAndRestoreOnPeer(
                                            cleanRestorePeerIp,
                                            restorePeerDisplayName,
                                            listToPush,
                                            true,
                                            deleteOnPeerAfterPushRestore
                                        )
                                    },
                                    enabled = rootGranted && !isRestoreBusy && cleanRestorePeerIp.isNotEmpty(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("push_and_auto_restore_peer_button")
                                ) {
                                    Icon(Icons.Rounded.RocketLaunch, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    val countLabel = if (chosenBackups.isNotEmpty()) "${chosenBackups.size} Selected" else "All ${backups.size}"
                                    Text("Push & Auto-Restore $countLabel → $restorePeerDisplayName")
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (chosenBackups.isNotEmpty() || selectedTargetDevice != null) {
                                            onSendBackupsToDevice(chosenBackups, selectedTargetDevice)
                                        } else {
                                            onQueueBackupsToSend()
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 44.dp)
                                        .testTag("queue_ssaid_backups_to_send_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    val targetName = selectedTargetDevice?.alias ?: "2nd Phone"
                                    Text(
                                        if (chosenBackups.isNotEmpty()) "Copy ${chosenBackups.size} Backup Folder(s) Only → $targetName"
                                        else "Copy All Backup Folders Only → $targetName"
                                    )
                                }
                            }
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
                                                if (bk.hasExternalData) add("Android/data")
                                                if (bk.hasObb) add("OBB")
                                                if (bk.hasExternalMedia) add("Media")
                                                if (bk.hasPermissionsBundle) {
                                                    val permLabel = if (bk.permissionsCount > 0 || bk.appOpsCount > 0) {
                                                        "Perms(${bk.permissionsCount}/${bk.appOpsCount})"
                                                    } else "Perms"
                                                    add(permLabel)
                                                }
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

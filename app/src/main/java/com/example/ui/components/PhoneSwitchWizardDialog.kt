package com.example.ui.components

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.automirrored.rounded.Message
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.PersonalBackupBundleStatus
import com.example.data.PersonalDataDeviceCounts
import com.example.data.PrivilegedBridgeState
import com.example.data.SendableApkAppItem
import com.example.data.SystemStateSummary
import com.example.model.ActiveTransferSession
import com.example.model.DiscoveredDevice
import com.example.model.SessionStatus
import com.example.network.LocalHotspotState
import com.example.network.NetworkUtils
import com.example.root.RootTurboTransferState
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle
import com.example.viewmodel.SwitchWizardState
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

enum class SwitchPhoneRole {
    NEW_PHONE_RECEIVE,
    OLD_PHONE_SEND
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneSwitchWizardDialog(
    initialRole: SwitchPhoneRole = SwitchPhoneRole.OLD_PHONE_SEND,
    discoveredDevices: List<DiscoveredDevice>,
    localIps: List<String>,
    personalCounts: PersonalDataDeviceCounts,
    personalBundle: PersonalBackupBundleStatus,
    systemSummary: SystemStateSummary,
    bridgeState: PrivilegedBridgeState,
    hotspotState: LocalHotspotState,
    hotspotQrUri: String,
    wizardState: SwitchWizardState,
    activeSendSession: ActiveTransferSession?,
    activeReceiveSession: ActiveTransferSession?,
    rootTurboState: RootTurboTransferState,
    sendableApksCount: Int,
    sendableApkApps: List<SendableApkAppItem>,
    onLoadSendableApks: () -> Unit,
    onRefreshReadiness: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onStartHotspot: () -> Unit,
    onStopHotspot: () -> Unit,
    onOpenQrScanner: () -> Unit,
    onOpenUsbWizard: () -> Unit,
    onScanDevices: () -> Unit,
    onCreateBatteryOptIntent: () -> Intent,
    onCreateDefaultSmsIntent: () -> Intent?,
    onStartSwitchSend: (
        peer: DiscoveredDevice,
        includeContacts: Boolean,
        includeSms: Boolean,
        includeCallLogs: Boolean,
        includeCalendar: Boolean,
        includeWallpaper: Boolean,
        includeWifi: Boolean,
        includeSystemPrefs: Boolean,
        includeLauncher: Boolean,
        includeMediaFolders: Boolean,
        includeApps: Boolean,
        selectedApkApps: List<SendableApkAppItem>
    ) -> Unit,
    onRestoreReceived: (
        includeContacts: Boolean,
        includeSms: Boolean,
        includeCallLogs: Boolean,
        includeCalendar: Boolean,
        restoreWallpaper: Boolean,
        restoreWifi: Boolean,
        restoreSystemPrefs: Boolean,
        restoreLauncher: Boolean
    ) -> Unit,
    onPauseActive: () -> Unit,
    onResumeActive: () -> Unit,
    onCancelActive: () -> Unit,
    onEnterAmoledSaver: () -> Unit,
    onOpenRootHealthCheck: () -> Unit,
    onGrantPermissionsViaRoot: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val pulseColors = LocalPulseColors.current

    var step by rememberSaveable { mutableIntStateOf(0) } // 0: Role, 1: Connect, 2: Select, 3: Migrate
    var role by rememberSaveable { mutableStateOf(initialRole) }
    var selectedPeerIp by rememberSaveable { mutableStateOf<String?>(null) }
    var dismissedPermsBanner by rememberSaveable { mutableStateOf(false) }

    var includeContacts by rememberSaveable { mutableStateOf(true) }
    var includeSms by rememberSaveable { mutableStateOf(true) }
    var includeCallLogs by rememberSaveable { mutableStateOf(true) }
    var includeCalendar by rememberSaveable { mutableStateOf(true) }
    var includeWallpaper by rememberSaveable { mutableStateOf(true) }
    var includeWifi by rememberSaveable { mutableStateOf(true) }
    var includeSystemPrefs by rememberSaveable { mutableStateOf(true) }
    var includeLauncher by rememberSaveable { mutableStateOf(false) }
    var includeMediaFolders by rememberSaveable { mutableStateOf(true) }
    var includeApps by rememberSaveable { mutableStateOf(true) }

    val personalPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshReadiness()
    }

    val hotspotPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onStartHotspot()
        }
    }

    val defaultSmsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        onRefreshReadiness()
    }

    LaunchedEffect(Unit) {
        onRefreshReadiness()
        onLoadSendableApks()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshReadiness()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val selectedPeer = remember(discoveredDevices, selectedPeerIp) {
        discoveredDevices.firstOrNull { it.ip == selectedPeerIp } ?: discoveredDevices.firstOrNull()
    }

    BackHandler(enabled = step > 0) {
        step = (step - 1).coerceAtLeast(0)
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
                .fillMaxHeight(0.92f)
                .testTag("phone_switch_wizard_dialog"),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (step > 0) {
                            IconButton(
                                onClick = { step = (step - 1).coerceAtLeast(0) },
                                modifier = Modifier.testTag("switch_wizard_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "Previous step"
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PhoneAndroid,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column {
                            Text(
                                text = "Phone Switch Wizard",
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when (step) {
                                    0 -> "Step 1 of 4 • Choose Role & Device Readiness"
                                    1 -> "Step 2 of 4 • Pair Phones (Hotspot / Wi-Fi / USB)"
                                    2 -> if (role == SwitchPhoneRole.OLD_PHONE_SEND) {
                                        "Step 3 of 4 • Select Data to Migrate"
                                    } else {
                                        "Step 3 of 4 • Restore Received Data"
                                    }
                                    else -> "Step 4 of 4 • Live Switch Progress & Summary"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("switch_wizard_close_button")
                    ) {
                        Icon(imageVector = Icons.Rounded.Close, contentDescription = "Close Phone Switch Wizard")
                    }
                }

                // Step progress strip
                LinearProgressIndicator(
                    progress = { (step + 1) / 4f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                )

                // Body
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (step) {
                        // STEP 1: Role + Readiness
                        0 -> {
                            RoleChoiceCard(
                                title = "This is the Old Phone (Send)",
                                subtitle = "Migrate contacts, SMS, call history, calendar, Wi-Fi, wallpaper, photos & apps",
                                icon = Icons.AutoMirrored.Rounded.Send,
                                selected = role == SwitchPhoneRole.OLD_PHONE_SEND,
                                onClick = {
                                    role = SwitchPhoneRole.OLD_PHONE_SEND
                                    step = 1
                                },
                                modifier = Modifier.testTag("switch_role_old_phone_card")
                            )

                            RoleChoiceCard(
                                title = "This is the New Phone (Receive)",
                                subtitle = "Create a 5 GHz Hotspot QR for zero-router pairing & 1-tap restore contacts/SMS/Wi-Fi",
                                icon = Icons.Rounded.Download,
                                selected = role == SwitchPhoneRole.NEW_PHONE_RECEIVE,
                                onClick = {
                                    role = SwitchPhoneRole.NEW_PHONE_RECEIVE
                                    step = 1
                                },
                                modifier = Modifier.testTag("switch_role_new_phone_card")
                            )

                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                            Text(
                                text = "Device Readiness",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )

                            // Battery optimization guard
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (systemSummary.isBatteryOptimizationIgnored) {
                                        pulseColors.verifiedContainer.copy(alpha = 0.55f)
                                    } else {
                                        pulseColors.checkpointContainer.copy(alpha = 0.65f)
                                    }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.BatteryChargingFull,
                                        contentDescription = null,
                                        tint = if (systemSummary.isBatteryOptimizationIgnored) pulseColors.verified else pulseColors.checkpoint
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (systemSummary.isBatteryOptimizationIgnored) {
                                                "Unrestricted Background Transfer Active"
                                            } else {
                                                "Battery Optimization May Pause Long Clones"
                                            },
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Text(
                                            text = if (systemSummary.isBatteryOptimizationIgnored) {
                                                "Android won't kill LocalPulse during multi-GB migrations."
                                            } else {
                                                "Allow unrestricted battery for reliable screen-off migration."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (!systemSummary.isBatteryOptimizationIgnored) {
                                        FilledTonalButton(
                                            onClick = {
                                                runCatching { context.startActivity(onCreateBatteryOptIntent()) }
                                            },
                                            modifier = Modifier.testTag("switch_allow_battery_button")
                                        ) {
                                            Text("Allow")
                                        }
                                    }
                                }
                            }

                            // Power Engine (Root / Shizuku / Standard)
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bolt,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = bridgeState.modeLabel,
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Text(
                                            text = when {
                                                bridgeState.rootGranted -> "Full Root Turbo: silent multi-split APKs, /data/data, SSAID & saved Wi-Fi passwords."
                                                bridgeState.shizukuRunning && bridgeState.shizukuPermissionGranted ->
                                                    "Shizuku active: silent multi-APK installs without tapping every system prompt."
                                                bridgeState.shizukuRunning ->
                                                    "Shizuku service detected — grant permission for silent non-root APK batch installs."
                                                else ->
                                                    "Non-root mode ready: contacts, SMS, calls, media & multi-split APKs supported."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (!bridgeState.rootGranted && bridgeState.shizukuRunning && !bridgeState.shizukuPermissionGranted) {
                                        FilledTonalButton(
                                            onClick = onRequestShizukuPermission,
                                            modifier = Modifier.testTag("switch_grant_shizuku_button")
                                        ) {
                                            Text("Grant")
                                        }
                                    }
                                }
                            }
                        }

                        // STEP 2: Connect Phones
                        1 -> {
                            if (role == SwitchPhoneRole.NEW_PHONE_RECEIVE) {
                                Text(
                                    text = "Direct 5 GHz Hotspot Pairing (No Router Needed)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        if (hotspotState.isActive && hotspotQrUri.isNotBlank()) {
                                            HotspotInlineQrCanvas(uri = hotspotQrUri)
                                            Text(
                                                text = "SSID: ${hotspotState.ssid}  •  IP: ${hotspotState.hostIp.ifBlank { "192.168.43.1" }}",
                                                style = MonoMetricStyle,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = "On the Old Phone, open Phone Switch -> Old Phone -> Scan QR.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            OutlinedButton(
                                                onClick = onStopHotspot,
                                                modifier = Modifier.testTag("switch_stop_hotspot_button")
                                            ) {
                                                Text("Stop Hotspot")
                                            }
                                        } else if (hotspotState.isStarting) {
                                            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                                            Text("Starting routerless 5 GHz Wi-Fi Hotspot...", style = MaterialTheme.typography.bodySmall)
                                        } else {
                                            if (!hotspotState.errorMessage.isNullOrBlank()) {
                                                Text(
                                                    text = hotspotState.errorMessage,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            } else {
                                                Text(
                                                    text = "Creates an ad-hoc Wi-Fi link directly between both phones so the Old Phone connects with one QR scan.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Button(
                                                onClick = {
                                                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                        Manifest.permission.NEARBY_WIFI_DEVICES
                                                    } else {
                                                        Manifest.permission.ACCESS_FINE_LOCATION
                                                    }
                                                    hotspotPermLauncher.launch(perm)
                                                },
                                                modifier = Modifier.testTag("switch_start_hotspot_button")
                                            ) {
                                                Icon(Icons.Rounded.WifiTethering, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Start 5 GHz Hotspot QR")
                                            }
                                        }
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Rounded.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Text(
                                            text = "Same Wi-Fi / USB IPs: ${localIps.joinToString(", ").ifBlank { "Scanning..." }}",
                                            style = MonoMetricStyle
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = "Pair with New Phone",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = onOpenQrScanner,
                                        modifier = Modifier.testTag("switch_scan_qr_button")
                                    ) {
                                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Scan New Phone QR")
                                    }
                                    FilledTonalButton(
                                        onClick = onOpenUsbWizard,
                                        modifier = Modifier.testTag("switch_usb_button")
                                    ) {
                                        Text("USB-C Setup")
                                    }
                                    OutlinedButton(
                                        onClick = onScanDevices,
                                        modifier = Modifier.testTag("switch_rescan_peers_button")
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Scan")
                                    }
                                }

                                if (hotspotState.isJoiningHotspot) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Text(hotspotState.statusMessage ?: "Joining hotspot...", style = MaterialTheme.typography.bodySmall)
                                    }
                                }

                                if (discoveredDevices.isEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "No receiver found yet. Open LocalPulse -> Phone Switch (New Phone) on your destination phone or scan its 5 GHz Hotspot QR.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(14.dp)
                                        )
                                    }
                                } else {
                                    discoveredDevices.forEach { dev ->
                                        val isSelected = selectedPeer?.ip == dev.ip
                                        Card(
                                            onClick = { selectedPeerIp = dev.ip },
                                            shape = RoundedCornerShape(14.dp),
                                            colors = CardDefaults.cardColors(
                                                containerColor = if (isSelected) {
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                                }
                                            ),
                                            border = BorderStroke(
                                                width = if (isSelected) 1.5.dp else 1.dp,
                                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("switch_peer_card_${dev.ip}")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(dev.alias, style = MaterialTheme.typography.titleSmall)
                                                    Text(
                                                        text = "${dev.ip}:${dev.port} • ${dev.protocol.uppercase()}",
                                                        style = MonoMetricStyle,
                                                        color = MaterialTheme.colorScheme.primary
                                                    )
                                                }
                                                if (isSelected) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.CheckCircle,
                                                        contentDescription = "Selected target phone",
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // STEP 3: Select / Restore
                        2 -> {
                            val missingLabels = buildList {
                                if (!personalCounts.hasContactsPermission) add("Contacts")
                                if (!personalCounts.hasSmsPermission) add("SMS")
                                if (!personalCounts.hasCallLogPermission) add("Call Logs")
                                if (!personalCounts.hasCalendarPermission) add("Calendar")
                            }
                            val missingPermsToRequest = buildList {
                                if (!personalCounts.hasContactsPermission) {
                                    add(Manifest.permission.READ_CONTACTS)
                                    add(Manifest.permission.WRITE_CONTACTS)
                                }
                                if (!personalCounts.hasSmsPermission) {
                                    add(Manifest.permission.READ_SMS)
                                }
                                if (!personalCounts.hasCallLogPermission) {
                                    add(Manifest.permission.READ_CALL_LOG)
                                    add(Manifest.permission.WRITE_CALL_LOG)
                                }
                                if (!personalCounts.hasCalendarPermission) {
                                    add(Manifest.permission.READ_CALENDAR)
                                    add(Manifest.permission.WRITE_CALENDAR)
                                }
                            }

                            if (missingLabels.isNotEmpty() && !dismissedPermsBanner) {
                                val hasRestrictedHint = !personalCounts.hasSmsPermission || !personalCounts.hasCallLogPermission
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = pulseColors.checkpointContainer.copy(alpha = 0.65f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Missing Permission: ${missingLabels.joinToString(", ")}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = pulseColors.checkpoint
                                        )
                                        Text(
                                            text = if (hasRestrictedHint && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                "Android 13+ Restricted Settings often blocks SMS/Call Logs on sideloaded APKs even after tapping Allow. Use Root Auto-Grant or open App Info -> ⋮ (top right) -> Allow restricted settings."
                                            } else if (role == SwitchPhoneRole.OLD_PHONE_SEND) {
                                                "Required so LocalPulse can read and migrate these categories."
                                            } else {
                                                "Required so LocalPulse can write restored contacts, call history, and events."
                                            },
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Button(
                                                onClick = {
                                                    personalPermLauncher.launch(missingPermsToRequest.toTypedArray())
                                                },
                                                modifier = Modifier.testTag("switch_grant_personal_perms_button")
                                            ) {
                                                Text("Grant")
                                            }
                                            if (bridgeState.rootGranted) {
                                                FilledTonalButton(
                                                    onClick = onGrantPermissionsViaRoot,
                                                    modifier = Modifier.testTag("switch_auto_grant_root_perms_button")
                                                ) {
                                                    Text("Auto-Grant (Root)")
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    val appInfoIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                        data = Uri.parse("package:${context.packageName}")
                                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                    runCatching { context.startActivity(appInfoIntent) }
                                                },
                                                modifier = Modifier.testTag("switch_open_app_info_button")
                                            ) {
                                                Text("App Info")
                                            }
                                            TextButton(
                                                onClick = { dismissedPermsBanner = true },
                                                modifier = Modifier.testTag("switch_hide_perms_banner_button")
                                            ) {
                                                Text("Hide")
                                            }
                                        }
                                    }
                                }
                            }

                            if (role == SwitchPhoneRole.OLD_PHONE_SEND) {
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Contacts,
                                    title = "Contacts (${personalCounts.contactsCount})",
                                    subtitle = "Deduplicated JSON + standard .vcf vCard",
                                    checked = includeContacts,
                                    onCheckedChange = { includeContacts = it },
                                    tag = "switch_chk_contacts"
                                )
                                SwitchToggleRow(
                                    icon = Icons.AutoMirrored.Rounded.Message,
                                    title = "SMS Messages (${personalCounts.smsCount})",
                                    subtitle = "Text messages with sender, timestamps & read state",
                                    checked = includeSms,
                                    onCheckedChange = { includeSms = it },
                                    tag = "switch_chk_sms"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Call,
                                    title = "Call Logs (${personalCounts.callLogsCount})",
                                    subtitle = "Incoming, outgoing & missed call history",
                                    checked = includeCallLogs,
                                    onCheckedChange = { includeCallLogs = it },
                                    tag = "switch_chk_calls"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Event,
                                    title = "Calendar Events (${personalCounts.calendarCount})",
                                    subtitle = "Local calendar titles, times & locations",
                                    checked = includeCalendar,
                                    onCheckedChange = { includeCalendar = it },
                                    tag = "switch_chk_calendar"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Wallpaper,
                                    title = "Home/Lock Wallpaper & Display Settings",
                                    subtitle = "Timeout, font scale, rotation & haptics snapshot",
                                    checked = includeWallpaper && includeSystemPrefs,
                                    onCheckedChange = {
                                        includeWallpaper = it
                                        includeSystemPrefs = it
                                    },
                                    tag = "switch_chk_wallpaper_prefs"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Wifi,
                                    title = if (bridgeState.rootGranted) {
                                        "Saved Wi-Fi Networks (${systemSummary.savedWifiCountOnDevice} found)"
                                    } else {
                                        "Saved Wi-Fi Networks (Root Required)"
                                    },
                                    subtitle = if (bridgeState.rootGranted) {
                                        "Transfers WifiConfigStore.xml passwords cleanly via Root"
                                    } else {
                                        "Android blocks saved Wi-Fi passwords on unrooted devices"
                                    },
                                    checked = includeWifi && bridgeState.rootGranted,
                                    onCheckedChange = { includeWifi = it },
                                    tag = "switch_chk_wifi"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Folder,
                                    title = "Photos, Videos, Downloads & Docs",
                                    subtitle = if (bridgeState.rootGranted) {
                                        "Full Internal Storage + WhatsApp via Root Turbo"
                                    } else {
                                        "DCIM, Pictures, Movies, Documents & Download"
                                    },
                                    checked = includeMediaFolders,
                                    onCheckedChange = { includeMediaFolders = it },
                                    tag = "switch_chk_media"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Apps,
                                    title = "Installed Apps ($sendableApksCount available)",
                                    subtitle = when {
                                        bridgeState.rootGranted -> "Apps + data cloned natively via Root Turbo"
                                        bridgeState.canSilentBatchInstall -> "APKs + Shizuku silent batch install"
                                        else -> "Exports & transfers APK installers"
                                    },
                                    checked = includeApps,
                                    onCheckedChange = { includeApps = it },
                                    tag = "switch_chk_apps"
                                )
                            } else {
                                // New Phone Receive / Restore view
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Received Switch Bundle on This Phone", style = MaterialTheme.typography.titleSmall)
                                            IconButton(
                                                onClick = onRefreshReadiness,
                                                modifier = Modifier.testTag("switch_refresh_bundle_button")
                                            ) {
                                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh received bundle")
                                            }
                                        }
                                        Text(
                                            text = "Contacts: ${personalBundle.contactsBackedUp} • SMS: ${personalBundle.smsBackedUp} • Calls: ${personalBundle.callLogsBackedUp} • Calendar: ${personalBundle.calendarBackedUp}",
                                            style = MonoMetricStyle
                                        )
                                        Text(
                                            text = "Wi-Fi networks: ${systemSummary.backedUpWifiCount} • Wallpaper: ${if (systemSummary.hasBackedUpWallpaper) "Ready" else "None"} • Prefs: ${systemSummary.backedUpSettingsCount}",
                                            style = MonoMetricStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                SwitchToggleRow(
                                    icon = Icons.Rounded.Contacts,
                                    title = "Restore Contacts (${personalBundle.contactsBackedUp})",
                                    subtitle = "Deduplicated against existing contacts",
                                    checked = includeContacts,
                                    onCheckedChange = { includeContacts = it },
                                    tag = "switch_restore_contacts"
                                )
                                SwitchToggleRow(
                                    icon = Icons.AutoMirrored.Rounded.Message,
                                    title = "Restore SMS Messages (${personalBundle.smsBackedUp})",
                                    subtitle = "Uses Root or temporary Default SMS role",
                                    checked = includeSms,
                                    onCheckedChange = { includeSms = it },
                                    tag = "switch_restore_sms"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Call,
                                    title = "Restore Call Logs (${personalBundle.callLogsBackedUp})",
                                    subtitle = "Deduplicated by number + timestamp",
                                    checked = includeCallLogs,
                                    onCheckedChange = { includeCallLogs = it },
                                    tag = "switch_restore_calls"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Event,
                                    title = "Restore Calendar Events (${personalBundle.calendarBackedUp})",
                                    subtitle = "Imports into local device calendar",
                                    checked = includeCalendar,
                                    onCheckedChange = { includeCalendar = it },
                                    tag = "switch_restore_calendar"
                                )
                                SwitchToggleRow(
                                    icon = Icons.Rounded.Wallpaper,
                                    title = "Restore Wallpaper & Display Settings",
                                    subtitle = "Applies home/lock wallpaper & safe prefs",
                                    checked = includeWallpaper && includeSystemPrefs,
                                    onCheckedChange = {
                                        includeWallpaper = it
                                        includeSystemPrefs = it
                                    },
                                    tag = "switch_restore_wallpaper"
                                )
                                if (bridgeState.rootGranted) {
                                    SwitchToggleRow(
                                        icon = Icons.Rounded.Wifi,
                                        title = "Restore Saved Wi-Fi (${systemSummary.backedUpWifiCount})",
                                        subtitle = "Applies WifiConfigStore.xml with SELinux restorecon",
                                        checked = includeWifi,
                                        onCheckedChange = { includeWifi = it },
                                        tag = "switch_restore_wifi"
                                    )
                                }

                                if (wizardState.lastPersonalResult?.smsNeedsDefaultAppRole == true) {
                                    FilledTonalButton(
                                        onClick = {
                                            val smsIntent = onCreateDefaultSmsIntent()
                                            if (smsIntent != null) {
                                                runCatching { defaultSmsLauncher.launch(smsIntent) }
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("switch_set_default_sms_button")
                                    ) {
                                        Text("Set Temporary Default SMS App to Import SMS")
                                    }
                                }
                            }
                        }

                        // STEP 4: Progress & Keystore Warnings
                        else -> {
                            val activeUpload = activeSendSession
                            val activeDownload = activeReceiveSession
                            val rootActive = rootTurboState.isRunning

                            if (wizardState.isExporting || wizardState.isRestoring) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                                    Text(
                                        text = wizardState.statusMessage ?: "Working...",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            } else if (!wizardState.statusMessage.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = pulseColors.verifiedContainer.copy(alpha = 0.6f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = wizardState.statusMessage,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = pulseColors.verified,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }

                            if (activeUpload != null) {
                                ActiveTransferCard(
                                    session = activeUpload,
                                    onPause = onPauseActive,
                                    onResume = onResumeActive,
                                    onCancel = onCancelActive,
                                    onDismiss = onDismiss
                                )
                            } else if (activeDownload != null) {
                                ActiveTransferCard(
                                    session = activeDownload,
                                    onCancel = onCancelActive,
                                    onDismiss = onDismiss
                                )
                            } else if (rootActive || rootTurboState.bytesTransferred > 0L) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Root Turbo: ${rootTurboState.currentSectionLabel.ifBlank { rootTurboState.phase.name }}",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        LinearProgressIndicator(
                                            progress = { rootTurboState.progressFraction },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Text(
                                            text = "${NetworkUtils.formatBytes(rootTurboState.bytesTransferred)} • ${NetworkUtils.formatSpeed(rootTurboState.bytesPerSecond)}",
                                            style = MonoMetricStyle
                                        )
                                        if (rootTurboState.isRunning) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                FilledTonalButton(
                                                    onClick = if (rootTurboState.isPaused) onResumeActive else onPauseActive,
                                                    modifier = Modifier.testTag("switch_root_pause_resume_button")
                                                ) {
                                                    Icon(
                                                        imageVector = if (rootTurboState.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(if (rootTurboState.isPaused) "Resume" else "Pause")
                                                }
                                                OutlinedButton(
                                                    onClick = onCancelActive,
                                                    modifier = Modifier.testTag("switch_root_cancel_button")
                                                ) {
                                                    Text("Stop")
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            val isAnyRunning = rootActive ||
                                activeUpload?.status == SessionStatus.ACTIVE ||
                                activeDownload?.status == SessionStatus.ACTIVE
                            if (isAnyRunning) {
                                OutlinedButton(
                                    onClick = onEnterAmoledSaver,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("switch_amoled_saver_button")
                                ) {
                                    Icon(Icons.Rounded.DarkMode, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("AMOLED Black Screen Saver")
                                }
                            }

                            if (wizardState.keystoreWarnings.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = pulseColors.checkpointContainer.copy(alpha = 0.6f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = pulseColors.checkpoint)
                                            Text(
                                                text = "Banking / Keystore Apps to Re-Verify (${wizardState.keystoreWarnings.size})",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = pulseColors.checkpoint
                                            )
                                        }
                                        wizardState.keystoreWarnings.take(6).forEach { warn ->
                                            Text(
                                                text = "• ${warn.label} (${warn.packageName}): ${warn.reason}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }
                            }

                            FilledTonalButton(
                                onClick = {
                                    onDismiss()
                                    onOpenRootHealthCheck()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("switch_open_app_health_button")
                            ) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Run Post-Switch App Health Check")
                            }
                        }
                    }
                }

                // Footer action bar
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("switch_wizard_dismiss_button")
                    ) {
                        Text(if (step == 3) "Done" else "Close")
                    }

                    when (step) {
                        0 -> {
                            Button(
                                onClick = { step = 1 },
                                modifier = Modifier.testTag("switch_next_step_1_button")
                            ) {
                                Text("Continue")
                            }
                        }
                        1 -> {
                            val canAdvance = role == SwitchPhoneRole.NEW_PHONE_RECEIVE || selectedPeer != null
                            Button(
                                onClick = { step = 2 },
                                enabled = canAdvance,
                                modifier = Modifier.testTag("switch_next_step_2_button")
                            ) {
                                Text(if (role == SwitchPhoneRole.NEW_PHONE_RECEIVE) "Next: Restore" else "Next: Choose Data")
                            }
                        }
                        2 -> {
                            if (role == SwitchPhoneRole.OLD_PHONE_SEND) {
                                Button(
                                    onClick = {
                                        val peer = selectedPeer ?: return@Button
                                        step = 3
                                        onStartSwitchSend(
                                            peer,
                                            includeContacts,
                                            includeSms,
                                            includeCallLogs,
                                            includeCalendar,
                                            includeWallpaper,
                                            includeWifi && bridgeState.rootGranted,
                                            includeSystemPrefs,
                                            includeLauncher && bridgeState.rootGranted,
                                            includeMediaFolders,
                                            includeApps,
                                            if (includeApps) sendableApkApps else emptyList()
                                        )
                                    },
                                    enabled = selectedPeer != null && !wizardState.isExporting,
                                    modifier = Modifier.testTag("switch_start_migration_button")
                                ) {
                                    Text("Start Switch -> ${selectedPeer?.alias ?: "Peer"}")
                                }
                            } else {
                                Button(
                                    onClick = {
                                        step = 3
                                        onRestoreReceived(
                                            includeContacts,
                                            includeSms,
                                            includeCallLogs,
                                            includeCalendar,
                                            includeWallpaper,
                                            includeWifi && bridgeState.rootGranted,
                                            includeSystemPrefs,
                                            includeLauncher && bridgeState.rootGranted
                                        )
                                    },
                                    enabled = !wizardState.isRestoring,
                                    modifier = Modifier.testTag("switch_restore_now_button")
                                ) {
                                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Restore Received Data")
                                }
                            }
                        }
                        else -> {
                            if (role == SwitchPhoneRole.NEW_PHONE_RECEIVE) {
                                FilledTonalButton(
                                    onClick = { step = 2 },
                                    modifier = Modifier.testTag("switch_back_to_restore_button")
                                ) {
                                    Text("Restore Options")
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
private fun RoleChoiceCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            }
        ),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(10.dp).size(24.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SwitchToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onCheckedChange(!checked) }
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}

@Composable
private fun HotspotInlineQrCanvas(uri: String) {
    val bitMatrix = remember(uri) {
        runCatching {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 64, 64, hints)
        }.getOrNull()
    }
    Box(
        modifier = Modifier
            .size(196.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        if (bitMatrix != null) {
            Canvas(
                modifier = Modifier
                    .size(172.dp)
                    .testTag("switch_hotspot_qr_canvas")
            ) {
                val mw = bitMatrix.width
                val mh = bitMatrix.height
                if (mw > 0 && mh > 0) {
                    val cw = size.width / mw.toFloat()
                    val ch = size.height / mh.toFloat()
                    for (y in 0 until mh) {
                        for (x in 0 until mw) {
                            if (bitMatrix.get(x, y)) {
                                drawRect(
                                    color = Color(0xFF0A1618),
                                    topLeft = Offset(x * cw, y * ch),
                                    size = Size(cw + 0.5f, ch + 0.5f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

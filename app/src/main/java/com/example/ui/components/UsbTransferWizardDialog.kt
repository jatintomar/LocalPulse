package com.example.ui.components

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.model.DiscoveredDevice
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle

/**
 * Guided Non-Root USB Cable Transfer Wizard:
 * 1) Detects live USB cable connection
 * 2) Opens Android's native USB Tethering Settings in one tap (zero root needed)
 * 3) Auto-refreshes network interfaces on ON_RESUME and scans for the peer over USB
 *    (with an optional one-tap root shortcut shown only when root is already granted).
 */
@Composable
fun UsbTransferWizardDialog(
    usbCablePlugged: Boolean,
    usbTetherIp: String?,
    discoveredUsbPeers: List<DiscoveredDevice>,
    isRootGranted: Boolean,
    isBusy: Boolean,
    onRefreshAndScanUsb: () -> Unit,
    onEnableUsbViaRoot: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val pulseColors = LocalPulseColors.current

    val step1Done = usbCablePlugged || !usbTetherIp.isNullOrBlank() || discoveredUsbPeers.isNotEmpty()
    val step2Done = !usbTetherIp.isNullOrBlank() || discoveredUsbPeers.isNotEmpty()
    val step3Done = discoveredUsbPeers.isNotEmpty()

    // Auto-detect USB link immediately when returning from Android System Tethering Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshAndScanUsb()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 540.dp)
                .padding(vertical = 20.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Header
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
                                .size(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cable,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "USB Cable Transfer",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "High-speed offline link • No root required",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("usb_wizard_close_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close USB wizard")
                    }
                }

                // Step 1: Plug Cable
                UsbWizardStepCard(
                    stepNumber = 1,
                    title = "Connect both devices with a USB-C cable",
                    subtitle = if (step1Done) {
                        "USB cable connection detected."
                    } else {
                        "Plug a USB-C to USB-C (or OTG) cable between your two phones or tablet."
                    },
                    completed = step1Done
                )

                // Step 2: Open System Tethering Settings
                UsbWizardStepCard(
                    stepNumber = 2,
                    title = "Turn ON \"USB Tethering\" on ONE phone",
                    subtitle = if (step2Done) {
                        "USB network active (${usbTetherIp ?: "USB peer linked"})."
                    } else {
                        "Open Android Tethering Settings and toggle USB Tethering ON. LocalPulse will auto-detect it the moment you come back."
                    },
                    completed = step2Done
                ) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { openAndroidTetheringSettings(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("usb_wizard_open_settings_button")
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open Android Tethering Settings")
                    }
                    if (isRootGranted && !step2Done) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onEnableUsbViaRoot,
                            enabled = !isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("usb_wizard_root_toggle_button")
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Text("Or Enable Directly via Root")
                        }
                    }
                }

                // Step 3: Auto-Pair over USB
                UsbWizardStepCard(
                    stepNumber = 3,
                    title = "Pair & transfer at full cable speed",
                    subtitle = if (step3Done) {
                        "${discoveredUsbPeers.size} USB peer(s) ready! Close this window and tap Send."
                    } else if (step2Done) {
                        "Open LocalPulse on the other phone and tap Scan to pair over USB."
                    } else {
                        "Once USB Tethering is ON, both phones discover each other automatically without Wi-Fi."
                    },
                    completed = step3Done
                ) {
                    if (discoveredUsbPeers.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            discoveredUsbPeers.forEach { peer ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = pulseColors.verifiedContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PhoneAndroid,
                                            contentDescription = null,
                                            tint = pulseColors.verified,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = peer.alias,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = pulseColors.verified
                                            )
                                            Text(
                                                text = "${peer.ip}:${peer.port} • USB Link Ready",
                                                style = MonoMetricStyle,
                                                color = pulseColors.verified
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = onRefreshAndScanUsb,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("usb_wizard_scan_button")
                    ) {
                        Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Check USB Link & Scan Peers")
                    }
                }
            }
        }
    }
}

@Composable
private fun UsbWizardStepCard(
    stepNumber: Int,
    title: String,
    subtitle: String,
    completed: Boolean,
    extraContent: (@Composable () -> Unit)? = null
) {
    val pulseColors = LocalPulseColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (completed) {
            pulseColors.verifiedContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (completed) pulseColors.verified.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            if (completed) pulseColors.verified else MaterialTheme.colorScheme.primary
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (completed) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Completed",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Text(
                            text = stepNumber.toString(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (extraContent != null) {
                extraContent()
            }
        }
    }
}

/**
 * Opens Android's USB Tethering Settings screen across Pixel/AOSP, Samsung OneUI,
 * Xiaomi MIUI/HyperOS, and OnePlus OxygenOS with graceful fallbacks — zero root required.
 */
fun openAndroidTetheringSettings(context: Context) {
    val intents = listOf(
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.TetherSettings")),
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity")),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS)
    )
    for (candidate in intents) {
        val launched = runCatching {
            candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(candidate)
        }.isSuccess
        if (launched) return
    }
}

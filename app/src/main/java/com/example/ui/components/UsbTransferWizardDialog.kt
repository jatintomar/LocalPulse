package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.model.DiscoveredDevice
import com.example.network.NetworkUtils
import com.example.network.UsbAoaLinkState
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle

/**
 * Direct USB-C Transfer Dialog (Tether-Free):
 * - Direct USB-C Raw Bulk via Android Open Accessory 2.0 (zero tethering, zero root, zero Wi-Fi conflict)
 * - Root Direct USB 3.2 NCM with Jumbo MTU when root is granted
 * - One-tap Wi-Fi Direct 5 GHz pairing for combined Dual-Path speed
 */
@Composable
fun UsbTransferWizardDialog(
    usbCablePlugged: Boolean,
    usbTetherIp: String?,
    discoveredUsbPeers: List<DiscoveredDevice>,
    isRootGranted: Boolean,
    isBusy: Boolean,
    usbAoaState: UsbAoaLinkState = UsbAoaLinkState(),
    onConnectDirectUsbAoa: () -> Unit = {},
    onDisconnectDirectUsbAoa: () -> Unit = {},
    onEnableDirectUsbNcmViaRoot: () -> Unit = {},
    onOpenWifiDirect: () -> Unit = {},
    onRefreshAndScanUsb: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onEnableUsbViaRoot: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val pulseColors = LocalPulseColors.current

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
                                text = "Direct USB-C Transfer",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Direct cable link • No USB Tethering required",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("usb_wizard_close_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close USB dialog")
                    }
                }

                // Direct USB-C Bulk (AOA 2.0 — No Tethering, No Root, No Wi-Fi Conflict)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (usbAoaState.isConnected) {
                        pulseColors.verifiedContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (usbAoaState.isConnected) pulseColors.verified.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier.fillMaxWidth()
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
                                imageVector = Icons.Rounded.Usb,
                                contentDescription = null,
                                tint = if (usbAoaState.isConnected) pulseColors.verified else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Direct USB-C Bulk (No Root)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = usbAoaState.statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (usbAoaState.isConnected && usbAoaState.bytesPerSecond > 0L) {
                            Text(
                                text = "Live USB-C Bulk Rate: ${NetworkUtils.formatSpeed(usbAoaState.bytesPerSecond)}",
                                style = MonoMetricStyle,
                                color = pulseColors.verified
                            )
                        }

                        if (!usbAoaState.errorMessage.isNullOrBlank()) {
                            Text(
                                text = usbAoaState.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        Button(
                            onClick = {
                                if (usbAoaState.isConnected) onDisconnectDirectUsbAoa()
                                else onConnectDirectUsbAoa()
                            },
                            enabled = !usbAoaState.isConnecting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("usb_wizard_aoa_connect_button")
                        ) {
                            if (usbAoaState.isConnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Negotiating Direct USB-C Bulk...")
                            } else {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (usbAoaState.isConnected) "Disconnect Direct USB-C Bulk"
                                    else "Connect Direct USB-C Bulk"
                                )
                            }
                        }

                        if (isRootGranted) {
                            FilledTonalButton(
                                onClick = onEnableDirectUsbNcmViaRoot,
                                enabled = !isBusy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("usb_wizard_root_ncm_button")
                            ) {
                                Icon(Icons.Rounded.Cable, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Root Direct USB 3.2 NCM (Jumbo MTU)")
                            }
                        }

                        OutlinedButton(
                            onClick = onOpenWifiDirect,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("usb_wizard_wifi_direct_button")
                        ) {
                            Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Pair Wi-Fi Direct 5 GHz for Dual-Path Boost")
                        }
                    }
                }

                // Live USB Link & Discovered Peers
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val statusSummary = when {
                            usbAoaState.isConnected -> "Direct USB-C Bulk linked — peer ready in Send tab."
                            !usbTetherIp.isNullOrBlank() -> "USB interface active ($usbTetherIp)."
                            usbCablePlugged -> "USB-C cable detected — tap Connect Direct USB-C Bulk above."
                            else -> "Plug a USB-C data cable between both phones and tap Connect above."
                        }
                        Text(
                            text = statusSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (discoveredUsbPeers.isNotEmpty()) {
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

                        FilledTonalButton(
                            onClick = onRefreshAndScanUsb,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("usb_wizard_scan_button")
                        ) {
                            Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Refresh USB Link & Scan Peers")
                        }
                    }
                }
            }
        }
    }
}

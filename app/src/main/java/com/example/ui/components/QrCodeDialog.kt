package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.network.LocalHotspotState
import com.example.ui.theme.MonoMetricStyle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URLEncoder

/**
 * Generates a scannable QR code on Compose Canvas (via ZXing BitMatrix) supporting TWO modes:
 * 1) Same Wi-Fi QR (`localpulse://connect?...`) for devices already on the same LAN/Hotspot.
 * 2) 5 GHz Hotspot QR (`localpulse://hotspot?ssid=...&pass=...&ip=...`) for zero-router switching.
 */
@Composable
fun QrCodePairDialog(
    alias: String,
    ip: String,
    port: Int,
    httpsEnabled: Boolean,
    pin: String,
    hotspotState: LocalHotspotState = LocalHotspotState(),
    hotspotQrUri: String = "",
    onStartHotspot: () -> Unit = {},
    onStopHotspot: () -> Unit = {},
    onCopied: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    var hotspotMode by remember { mutableStateOf(hotspotState.isActive) }
    val proto = if (httpsEnabled) "https" else "http"

    val lanPairUri = remember(ip, port, proto, pin) {
        buildString {
            append("localpulse://connect?ip=").append(URLEncoder.encode(ip, "UTF-8"))
            append("&port=").append(port)
            append("&proto=").append(proto)
            if (pin.isNotBlank()) {
                append("&pin=").append(URLEncoder.encode(pin.trim(), "UTF-8"))
            }
        }
    }

    val activeUri = if (hotspotMode && hotspotState.isActive && hotspotQrUri.isNotBlank()) {
        hotspotQrUri
    } else {
        lanPairUri
    }

    val bitMatrix = remember(activeUri) {
        runCatching {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            QRCodeWriter().encode(activeUri, BarcodeFormat.QR_CODE, 64, 64, hints)
        }.getOrNull()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (hotspotMode) Icons.Rounded.WifiTethering else Icons.Rounded.QrCode2,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = if (hotspotMode) "5 GHz Hotspot QR" else "QR Quick Pair",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "$alias • ${proto.uppercase()}",
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    FilterChip(
                        selected = !hotspotMode,
                        onClick = { hotspotMode = false },
                        label = { Text("Same Wi-Fi") },
                        leadingIcon = { Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("qr_mode_wifi_chip")
                    )
                    FilterChip(
                        selected = hotspotMode,
                        onClick = {
                            hotspotMode = true
                            if (!hotspotState.isActive && !hotspotState.isStarting) {
                                onStartHotspot()
                            }
                        },
                        label = { Text("No-Router Hotspot") },
                        leadingIcon = { Icon(Icons.Rounded.WifiTethering, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("qr_mode_hotspot_chip")
                    )
                }

                if (hotspotMode && !hotspotState.isActive) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (hotspotState.isStarting) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                                Text(
                                    text = "Creating direct 5 GHz Hotspot...",
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center
                                )
                            } else {
                                Text(
                                    text = hotspotState.errorMessage
                                        ?: "Starts a temporary local Wi-Fi Hotspot so the old phone joins with one QR scan — no router needed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (hotspotState.errorMessage != null) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    textAlign = TextAlign.Center
                                )
                                Button(
                                    onClick = onStartHotspot,
                                    modifier = Modifier.testTag("qr_start_hotspot_button")
                                ) {
                                    Icon(Icons.Rounded.WifiTethering, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Start 5 GHz Hotspot")
                                }
                            }
                        }
                    }
                } else {
                    // High-contrast white quiet-zone container so any QR scanner reads reliably
                    Box(
                        modifier = Modifier
                            .size(216.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White)
                            .padding(14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (bitMatrix != null) {
                            Canvas(
                                modifier = Modifier
                                    .size(188.dp)
                                    .testTag("qr_code_canvas")
                            ) {
                                val matrixW = bitMatrix.width
                                val matrixH = bitMatrix.height
                                if (matrixW > 0 && matrixH > 0) {
                                    val cellW = size.width / matrixW.toFloat()
                                    val cellH = size.height / matrixH.toFloat()
                                    for (y in 0 until matrixH) {
                                        for (x in 0 until matrixW) {
                                            if (bitMatrix.get(x, y)) {
                                                drawRect(
                                                    color = Color(0xFF0A1618),
                                                    topLeft = Offset(x * cellW, y * cellH),
                                                    size = Size(cellW + 0.5f, cellH + 0.5f)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "Unable to generate QR",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Black
                            )
                        }
                    }

                    if (hotspotMode && hotspotState.isActive) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "SSID: ${hotspotState.ssid}",
                                    style = MonoMetricStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Pass: ${hotspotState.passphrase} • IP: ${hotspotState.hostIp.ifBlank { "192.168.43.1" }}",
                                    style = MonoMetricStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = onStopHotspot,
                            modifier = Modifier.testTag("qr_stop_hotspot_button")
                        ) {
                            Text("Stop Hotspot")
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "$proto://$ip:$port",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    }
                }

                if (pin.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "PIN included in QR link",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = if (hotspotMode) {
                        "Scan this QR from the old phone's LocalPulse scanner to auto-join Wi-Fi and pair instantly."
                    } else {
                        "Scan or copy this pair link and paste it into \"Connect by IP / QR Link\" on the sender device."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    clipboardManager.setText(AnnotatedString(activeUri))
                    onCopied("Pair link copied to clipboard")
                },
                modifier = Modifier.testTag("copy_qr_link_button")
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy Link")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

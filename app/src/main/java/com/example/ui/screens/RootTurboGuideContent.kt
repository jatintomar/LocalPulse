package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MonoMetricStyle

/**
 * Built-in step-by-step guide inside LocalPulse explaining how to achieve multi-Gbps speeds over
 * USB 3.2 Gen 1 and Wi-Fi 6 using Root Turbo, and how to clone full internal storage,
 * Android/data, installed apps, and WhatsApp backups from a phone to a tablet.
 */
@Composable
fun RootTurboGuideSections(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Real-world speed overview
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Expected Root Turbo Speeds",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                SpeedTierRow("USB 3.2 Gen 1 Cable (5 Gbps)", "250 – 480 MB/s  (2.0 – 3.8 Gbps)")
                SpeedTierRow("Wi-Fi 6 (160 MHz, 5/6 GHz)", "120 – 220 MB/s  (1.0 – 1.8 Gbps)")
                SpeedTierRow("5 GHz Wi-Fi 6 Hotspot", "65 – 140 MB/s  (520 – 1120 Mbps)")
                Text(
                    text = "Root Turbo bypasses Android's FUSE storage layer (reads/writes /data/media/0 directly), removes per-file HTTP overhead using a continuous raw-TCP tar stream, and tunes Linux TCP windows to 16 MB with BBR.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Method 1: USB 3.2 Gen 1 Direct Cable
        GuideSectionCard(
            icon = Icons.Rounded.Cable,
            title = "Method 1: USB 3.2 Gen 1 Cable (Fastest — 2+ Gbps)",
            subtitle = "Recommended for cloning 50 GB – 500 GB between Phone & Tablet"
        ) {
            GuideStepRow(
                step = 1,
                title = "Use a True USB 3.2 Gen 1 (5 Gbps / 10 Gbps) Cable",
                body = "Most phone charger cables are USB 2.0 (~35 MB/s max). Use a certified USB-C 3.2 Gen 1 / 3.2 Gen 2 / USB4 data cable rated 5 Gbps or higher."
            )
            GuideStepRow(
                step = 2,
                title = "One-Tap USB Tethering (NCM / RNDIS)",
                body = "Plug the USB-C cable directly between your phone and tablet, then tap \"Enable USB Tether\" right inside LocalPulse's Root Turbo card (or toggle USB Tethering in Android Settings). Check the live USB badge to confirm \"USB 3.2 Gen 1 (5 Gbps)\" — if it says USB 2.0 (480 Mbps), swap your cable."
            )
            GuideStepRow(
                step = 3,
                title = "Apply Kernel Turbo on Both Devices",
                body = "Open LocalPulse → Root Turbo on both devices, grant Magisk / KernelSU / APatch root access, and tap \"Apply 32 MB Kernel Turbo\". This raises Linux TCP windows, enables BBR (if supported), and disables power-save across all active Wi-Fi interfaces."
            )
            GuideStepRow(
                step = 4,
                title = "Arm Receiver, Enable Incremental Sync & Start",
                body = "On the Tablet, tap \"Arm Root Turbo Receiver (Port 53318)\". On the Phone, pick the Tablet's USB IP (optionally add its Wi-Fi 6 IP in Dual-Link for combined USB + Wi-Fi streams), keep \"Incremental Sync\" & \"Fast Compression\" checked, and tap \"Start Root Turbo Clone\"."
            )
        }

        // Method 2: Wi-Fi 6 Wireless Turbo
        GuideSectionCard(
            icon = Icons.Rounded.Wifi,
            title = "Method 2: Wi-Fi 6 Wireless & Dual-Link Turbo (1+ Gbps)",
            subtitle = "Cable-free 802.11ax or combined USB 3.2 + Wi-Fi 6 parallel streams"
        ) {
            GuideStepRow(
                step = 1,
                title = "Use 5 GHz / 6 GHz Wi-Fi 6 (80 or 160 MHz)",
                body = "Connect both Phone and Tablet to the same Wi-Fi 6 router (5 GHz or 6 GHz band), OR turn on the Phone's Hotspot with AP Band set to 5 GHz / 6 GHz (avoid 2.4 GHz which caps near 12 MB/s)."
            )
            GuideStepRow(
                step = 2,
                title = "Apply Kernel Turbo & Parallel Streams",
                body = "Tap \"Apply 32 MB Kernel Turbo\" on both devices to disable Wi-Fi power-save across wlan0/swlan0/ap0. Use 2x–4x Parallel Streams to saturate multi-core compression and Dual-Link (USB + Wi-Fi 6) transfers."
            )
            GuideStepRow(
                step = 3,
                title = "Incremental Resume & Safety",
                body = "If a 100+ GB clone is interrupted, just start again with \"Incremental Sync\" ON — LocalPulse compares file sizes and timestamps via root and skips everything already copied to the tablet."
            )
        }

        // Method 3: Full Phone Clone + Android/data + Apps + WhatsApp
        GuideSectionCard(
            icon = Icons.Rounded.PhoneAndroid,
            title = "Method 3: Full Phone → Tablet Clone & WhatsApp",
            subtitle = "Internal Storage, Android/data, User Apps & WhatsApp Backups"
        ) {
            GuideStepRow(
                step = 1,
                title = "What Gets Cloned Automatically",
                body = "• Internal Storage: /data/media/0 (DCIM, Download, Documents, Pictures, Movies)\n• Android/data & Android/obb: Full app external data & game OBBs (root bypasses Android 11+ restrictions)\n• Selected User Apps: Base + split APKs installed automatically via pm install-create, plus /data/data/<pkg> with automatic UID (chown) & SELinux (restorecon) repair."
            )
            GuideStepRow(
                step = 2,
                title = "Preparing WhatsApp Before Cloning",
                body = "Open WhatsApp on your phone → Settings → Chats → Chat backup → tap \"Back up\" so your latest local encrypted database (msgstore.db.crypt14/15) is freshly written in Android/media/com.whatsapp/WhatsApp/Databases/."
            )
            GuideStepRow(
                step = 3,
                title = "WhatsApp on the Tablet (Important Security Note)",
                body = "LocalPulse clones WhatsApp's APK, /data/data/com.whatsapp, and all local Databases + Media folders. Because Android hardware Keystore tokens are bound to your phone's security chip, WhatsApp may ask to verify your number on first launch — once verified, it will detect and restore your full local backup offline immediately. Tip: If you want WhatsApp active on BOTH your phone and tablet simultaneously without logging out your phone, use WhatsApp's built-in \"Link as companion device\" QR option."
            )
        }

        // Troubleshooting & Safety Checklist
        GuideSectionCard(
            icon = Icons.Rounded.Build,
            title = "Troubleshooting & Best Practices",
            subtitle = "Quick checks if speeds are slower than expected or folders look empty"
        ) {
            GuideBulletRow(
                icon = Icons.Rounded.Warning,
                text = "Stuck around 30–38 MB/s on USB? Your cable is USB 2.0 (480 Mbps). Swap to a USB 3.2 Gen 1/2 data cable (5–10 Gbps) to jump to 250–480 MB/s."
            )
            GuideBulletRow(
                icon = Icons.Rounded.Bolt,
                text = "Android/data appears empty? In Magisk Manager → Settings → Mount Namespace Mode, select \"Global Namespace\". LocalPulse also requests su -mm automatically."
            )
            GuideBulletRow(
                icon = Icons.Rounded.Chat,
                text = "Apps crashing after restore? Reboot the tablet once after a large /data/data clone so PackageManager and MediaStore re-index all restored permissions and media."
            )
            GuideBulletRow(
                icon = Icons.Rounded.PhoneAndroid,
                text = "Safety: Your sender phone is read-only during cloning — nothing on the source phone is modified or deleted. Kernel sysctl tuning automatically resets on reboot."
            )
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SpeedTierRow(label: String, speed: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = speed,
            style = MonoMetricStyle,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun GuideSectionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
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
            content()
        }
    }
}

@Composable
private fun GuideStepRow(
    step: Int,
    title: String,
    body: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = step.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun GuideBulletRow(
    icon: ImageVector,
    text: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

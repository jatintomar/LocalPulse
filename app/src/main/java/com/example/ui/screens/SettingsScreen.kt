package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.model.AppSettings
import com.example.model.SaveLocationMode
import com.example.model.ThemeMode
import com.example.network.NetworkUtils
import com.example.ui.theme.MonoMetricStyle

@Composable
fun SettingsScreen(
    settings: AppSettings,
    stagedPartialsCount: Int,
    stagedBytesTotal: Long,
    onUpdateAlias: (String) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onUpdatePin: (String) -> Unit,
    onUpdateQuickSave: (Boolean) -> Unit,
    onSelectSaveLocationMode: (SaveLocationMode) -> Unit,
    onPickSaveFolder: () -> Unit,
    onUpdateVerifySha256: (Boolean) -> Unit,
    onUpdateAutoRetry: (Boolean) -> Unit,
    onUpdateHttpsEnabled: (Boolean) -> Unit,
    onUpdateMaxParallelStreams: (Int) -> Unit,
    onUpdateRootTurboEnabled: (Boolean) -> Unit,
    onUpdateUseRootInNormalMode: (Boolean) -> Unit,
    onOpenRootTurbo: (Int) -> Unit,
    onUpdateThemeMode: (ThemeMode) -> Unit,
    onClearAllPartials: () -> Unit,
    modifier: Modifier = Modifier
) {
    var aliasInput by remember(settings.alias) { mutableStateOf(settings.alias) }
    var portInput by remember(settings.port) { mutableStateOf(settings.port.toString()) }
    var pinInput by remember(settings.pin) { mutableStateOf(settings.pin) }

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
                        text = "Settings",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Speed engine, TLS encryption, save destination, and resume policies",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Network & Identity
            item {
                SettingsSectionCard(title = "Network & Device Identity") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = aliasInput,
                            onValueChange = { aliasInput = it },
                            label = { Text("Device Alias") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_alias_input")
                        )
                        Button(
                            onClick = { onUpdateAlias(aliasInput) },
                            enabled = aliasInput.isNotBlank() && aliasInput != settings.alias,
                            modifier = Modifier.testTag("settings_save_alias_button")
                        ) {
                            Text("Save")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter { c -> c.isDigit() }.take(5) },
                            label = { Text("Server Port (default 53317)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_port_input")
                        )
                        Button(
                            onClick = {
                                val parsed = portInput.toIntOrNull() ?: 53317
                                onUpdatePort(parsed)
                            },
                            enabled = portInput.toIntOrNull() in 1024..65535 && portInput.toIntOrNull() != settings.port,
                            modifier = Modifier.testTag("settings_save_port_button")
                        ) {
                            Text("Apply")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = pinInput,
                            onValueChange = { pinInput = it.take(8) },
                            label = { Text("Optional Receive PIN") },
                            placeholder = { Text("Leave blank for no PIN") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_pin_input")
                        )
                        Button(
                            onClick = { onUpdatePin(pinInput) },
                            enabled = pinInput != settings.pin,
                            modifier = Modifier.testTag("settings_save_pin_button")
                        ) {
                            Text("Set")
                        }
                    }
                }
            }

            // Speed Engine, Encryption & Resume
            item {
                SettingsSectionCard(title = "Speed Engine & Security") {
                    Text(
                        text = "Parallel File Streams (Folder Speed Boost)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Send up to 3 files simultaneously over Keep-Alive connections with 1 MB TCP buffers",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val streamOptions = listOf(1 to "1× Safe", 2 to "2× Fast", 3 to "3× Turbo")
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        streamOptions.forEachIndexed { idx, (count, label) ->
                            SegmentedButton(
                                selected = settings.maxParallelStreams == count,
                                onClick = { onUpdateMaxParallelStreams(count) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = streamOptions.size),
                                modifier = Modifier.testTag("parallel_streams_$count")
                            ) {
                                Text(label)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    SettingsToggleRow(
                        title = "HTTPS / TLS Encryption",
                        subtitle = "Encrypt LAN transfers with self-signed TLS (compatible with LocalSend v2 HTTPS; keep OFF for maximum hotspot throughput)",
                        checked = settings.httpsEnabled,
                        onCheckedChange = onUpdateHttpsEnabled,
                        testTag = "settings_https_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Quick Save",
                        subtitle = "Auto-accept incoming LAN transfers without confirmation prompt",
                        checked = settings.quickSave,
                        onCheckedChange = onUpdateQuickSave,
                        testTag = "settings_quicksave_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Fast-Start SHA-256 Integrity",
                        subtitle = "Instant 0s start on large files with single-pass verify-while-copy & quickHash stale-partial check",
                        checked = settings.verifySha256,
                        onCheckedChange = onUpdateVerifySha256,
                        testTag = "settings_sha256_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Instant Reconnect Auto-Resume",
                        subtitle = "Automatically resume on Wi-Fi/Hotspot reconnect plus exponential backoff from exact byte offset",
                        checked = settings.autoRetryBackoff,
                        onCheckedChange = onUpdateAutoRetry,
                        testTag = "settings_autoretry_switch"
                    )
                }
            }

            // Optional Root Turbo & Phone-to-Tablet Clone
            item {
                SettingsSectionCard(title = "Root Turbo & Full Phone Clone (Optional)") {
                    SettingsToggleRow(
                        title = "4 MB Root Turbo Socket Buffers",
                        subtitle = "Scales HTTP/HTTPS & raw-TCP socket buffers to 4 MB for USB 3.2 Gen 1 and Wi-Fi 6 transfers",
                        checked = settings.rootTurboEnabled,
                        onCheckedChange = onUpdateRootTurboEnabled,
                        testTag = "settings_root_turbo_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Use Root Method in Normal Mode",
                        subtitle = "Browse Android/data & /data/data, stream large files via su -mm, and write directly to Downloads bypassing FUSE/SAF",
                        checked = settings.useRootInNormalMode,
                        onCheckedChange = onUpdateUseRootInNormalMode,
                        testTag = "settings_use_root_normal_mode_switch"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Rooted devices can bypass Android's FUSE storage layer, tune 16 MB Linux TCP/BBR windows, and stream internal storage, Android/data, user apps, and WhatsApp backups over USB 3.2 or Wi-Fi 6.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { onOpenRootTurbo(0) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_open_root_turbo_button")
                    ) {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open Root Turbo & Phone Clone")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onOpenRootTurbo(1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_open_root_guide_button")
                    ) {
                        Icon(Icons.Rounded.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("USB 3.2 & Wi-Fi 6 Speed Guide")
                    }
                }
            }

            // Storage & Download Destination (Fixes Android 11+ Downloads folder selection!)
            item {
                SettingsSectionCard(title = "Save Destination & Staging") {
                    Text(
                        text = "Completed files save directly to:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = settings.saveFolderDisplayName,
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    val locationModes = listOf(
                        SaveLocationMode.DOWNLOADS_ROOT to "Downloads",
                        SaveLocationMode.DOWNLOADS_LOCALPULSE to "LocalPulse",
                        SaveLocationMode.CUSTOM_SAF to "Custom"
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        locationModes.forEachIndexed { idx, (mode, label) ->
                            SegmentedButton(
                                selected = settings.saveLocationMode == mode,
                                onClick = {
                                    if (mode == SaveLocationMode.CUSTOM_SAF && settings.saveTreeUri == null) {
                                        onPickSaveFolder()
                                    } else {
                                        onSelectSaveLocationMode(mode)
                                    }
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = locationModes.size),
                                modifier = Modifier.testTag("save_mode_${mode.name.lowercase()}")
                            ) {
                                Text(label, maxLines = 1)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = onPickSaveFolder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_pick_folder_button")
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (settings.saveLocationMode == SaveLocationMode.CUSTOM_SAF) {
                                "Change Custom Folder (${settings.saveFolderDisplayName})"
                            } else {
                                "Pick Custom Subfolder (SAF)"
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tip: Select \"Downloads\" above to save directly into your Downloads folder with zero permissions. Android 11+ blocks picking the root Downloads folder in the system picker, so use \"Custom\" to pick or create a subfolder (e.g., Downloads/MyFiles).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "App-Private Partial Staging (.part)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "$stagedPartialsCount file(s) • ${NetworkUtils.formatBytes(stagedBytesTotal)}",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = onClearAllPartials,
                            enabled = stagedPartialsCount > 0 || stagedBytesTotal > 0L,
                            modifier = Modifier.testTag("settings_clear_partials_button")
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Clean")
                        }
                    }
                }
            }

            // Appearance
            item {
                SettingsSectionCard(title = "Appearance") {
                    val modes = listOf(
                        ThemeMode.SYSTEM to "System",
                        ThemeMode.LIGHT to "Light",
                        ThemeMode.DARK to "Dark"
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        modes.forEachIndexed { idx, (mode, label) ->
                            SegmentedButton(
                                selected = settings.themeMode == mode,
                                onClick = { onUpdateThemeMode(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                                modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                            ) {
                                Text(label)
                            }
                        }
                    }
                }
            }

            // About & Credits
            item {
                SettingsSectionCard(title = "About & Credits") {
                    Text(
                        text = "LocalPulse is an independent Android LAN file transfer app built on the open LocalSend v2 protocol with resumable streaming and parallel transfers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Special thanks to Tien Do Nam (@Tienisto) and the LocalSend open-source contributors for creating the original LocalSend app and protocol.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Fingerprint info footer
            item {
                Text(
                    text = "Device Fingerprint: ${settings.fingerprint.take(16)}… • Protocol: LocalSend v2 (${if (settings.httpsEnabled) "HTTPS" else "HTTP"}) + Resumable v1",
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

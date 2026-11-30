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
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Restore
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
    onPickSaveFolder: () -> Unit,
    onResetSaveFolder: () -> Unit,
    onUpdateVerifySha256: (Boolean) -> Unit,
    onUpdateAutoRetry: (Boolean) -> Unit,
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
                        text = "Identity, LocalSend v2 network port, SAF folder, and resume policies",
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
                            label = { Text("HTTP Port (default 53317)") },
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

            // Resumable Engine & Security
            item {
                SettingsSectionCard(title = "Transfer & Resumable Engine") {
                    SettingsToggleRow(
                        title = "Quick Save",
                        subtitle = "Auto-accept incoming LAN transfers without confirmation prompt",
                        checked = settings.quickSave,
                        onCheckedChange = onUpdateQuickSave,
                        testTag = "settings_quicksave_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "SHA-256 Integrity Check",
                        subtitle = "Hash files before send, detect stale partials, and verify completed .part files",
                        checked = settings.verifySha256,
                        onCheckedChange = onUpdateVerifySha256,
                        testTag = "settings_sha256_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Auto-Retry Exponential Backoff",
                        subtitle = "Automatically recover from Wi-Fi blips (1s → 2s → 4s → 8s → 15s) from exact byte offset",
                        checked = settings.autoRetryBackoff,
                        onCheckedChange = onUpdateAutoRetry,
                        testTag = "settings_autoretry_switch"
                    )
                }
            }

            // Storage & SAF Destination
            item {
                SettingsSectionCard(title = "Save Destination & Staging") {
                    Text(
                        text = "Completed files destination",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = settings.saveFolderDisplayName,
                        style = MonoMetricStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onPickSaveFolder,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_pick_folder_button")
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Choose SAF Folder")
                        }
                        if (settings.saveTreeUri != null) {
                            OutlinedButton(
                                onClick = onResetSaveFolder,
                                modifier = Modifier.testTag("settings_reset_folder_button")
                            ) {
                                Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Default")
                            }
                        }
                    }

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

            // Fingerprint info footer
            item {
                Text(
                    text = "Device Fingerprint: ${settings.fingerprint.take(16)}… • Protocol: LocalSend v2 + Resumable v1",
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

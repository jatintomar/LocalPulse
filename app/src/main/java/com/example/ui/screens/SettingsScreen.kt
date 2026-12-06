package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.ExcludePatternMatcher
import com.example.model.AppSettings
import com.example.model.ColorPalettePreset
import com.example.model.ConflictPolicy
import com.example.model.SaveLocationMode
import com.example.model.ThemeMode
import com.example.network.NetworkUtils
import com.example.ui.theme.CarbonCanvasDark
import com.example.ui.theme.CarbonCardDark
import com.example.ui.theme.CarbonPrimaryDark
import com.example.ui.theme.CarbonSecondaryDark
import com.example.ui.theme.CrispCanvasLight
import com.example.ui.theme.CrispCardLight
import com.example.ui.theme.CrispPrimaryLight
import com.example.ui.theme.CrispSecondaryLight
import com.example.ui.theme.CyberCanvasDark
import com.example.ui.theme.CyberCardDark
import com.example.ui.theme.CyberPrimaryDark
import com.example.ui.theme.CyberSecondaryDark
import com.example.ui.theme.MonoMetricStyle
import com.example.ui.theme.NordicCanvasDark
import com.example.ui.theme.NordicCardDark
import com.example.ui.theme.NordicPrimaryDark
import com.example.ui.theme.NordicSecondaryDark
import com.example.ui.theme.ObsidianCanvasDark
import com.example.ui.theme.ObsidianCardDark
import com.example.ui.theme.ObsidianPrimaryDark
import com.example.ui.theme.ObsidianSecondaryDark
import com.example.ui.theme.WarmPaperCanvasLight
import com.example.ui.theme.WarmPaperCardLight
import com.example.ui.theme.WarmPaperPrimaryLight
import com.example.ui.theme.WarmPaperSecondaryLight

private data class AccordionPill(
    val text: String,
    val active: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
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
    onUpdateConflictPolicy: (ConflictPolicy) -> Unit = {},
    onUpdateChunkedLargeFiles: (Boolean) -> Unit = {},
    onUpdateSmallFileBatch: (Boolean) -> Unit = {},
    onUpdateDualPathMultipath: (Boolean) -> Unit = {},
    onUpdateAllowRemoteBrowse: (Boolean) -> Unit = {},
    onUpdateThermalGuardEnabled: (Boolean) -> Unit = {},
    onUpdateThermalPauseTempC: (Int) -> Unit = {},
    onUpdateExcludeRulesEnabled: (Boolean) -> Unit = {},
    onUpdateExcludePatterns: (String) -> Unit = {},
    onClearTrustedPeers: () -> Unit = {},
    onUpdateThemeMode: (ThemeMode) -> Unit,
    onUpdateColorPalette: (ColorPalettePreset) -> Unit = {},
    onClearAllPartials: () -> Unit,
    modifier: Modifier = Modifier
) {
    var aliasInput by remember(settings.alias) { mutableStateOf(settings.alias) }
    var portInput by remember(settings.port) { mutableStateOf(settings.port.toString()) }
    var pinInput by remember(settings.pin) { mutableStateOf(settings.pin) }
    var excludeInput by remember(settings.excludePatterns) { mutableStateOf(settings.excludePatterns) }

    var networkExpanded by rememberSaveable { mutableStateOf(false) }
    var speedExpanded by rememberSaveable { mutableStateOf(false) }
    var storageExpanded by rememberSaveable { mutableStateOf(false) }
    var appearanceExpanded by rememberSaveable { mutableStateOf(false) }

    val aliasDirty = aliasInput.isNotBlank() && aliasInput != settings.alias
    val parsedPort = portInput.toIntOrNull()
    val portDirty = parsedPort in 1024..65535 && parsedPort != settings.port
    val pinDirty = pinInput != settings.pin
    val excludeDirty = ExcludePatternMatcher.formatPatterns(ExcludePatternMatcher.parsePatterns(excludeInput)) !=
        ExcludePatternMatcher.formatPatterns(ExcludePatternMatcher.parsePatterns(settings.excludePatterns))

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Device identity, speed, exclude rules, and palette",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 1) Network & Identity (Collapsible with Summary Pills)
            item {
                val networkPills = buildList {
                    add(AccordionPill(settings.alias, active = true))
                    add(AccordionPill("Port ${settings.port}"))
                    add(
                        if (settings.pin.isNotBlank()) AccordionPill("PIN Set", active = true)
                        else AccordionPill("No PIN")
                    )
                }
                CollapsibleSettingsCard(
                    title = "Network & Identity",
                    summaryPills = networkPills,
                    icon = Icons.Rounded.Wifi,
                    expanded = networkExpanded,
                    onToggle = { networkExpanded = !networkExpanded },
                    testTag = "settings_section_network"
                ) {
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
                        SettingsCommitButton(
                            actionLabel = "Save",
                            isDirty = aliasDirty,
                            onClick = { onUpdateAlias(aliasInput) },
                            testTag = "settings_save_alias_button"
                        )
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
                            textStyle = MonoMetricStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_port_input")
                        )
                        SettingsCommitButton(
                            actionLabel = "Apply",
                            isDirty = portDirty,
                            onClick = {
                                val validPort = portInput.toIntOrNull() ?: 53317
                                onUpdatePort(validPort)
                            },
                            testTag = "settings_save_port_button"
                        )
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
                            textStyle = MonoMetricStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_pin_input")
                        )
                        SettingsCommitButton(
                            actionLabel = "Set",
                            isDirty = pinDirty,
                            onClick = { onUpdatePin(pinInput) },
                            testTag = "settings_save_pin_button"
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    SettingsToggleRow(
                        title = "Allow Two-Way Remote Browse & Pull",
                        subtitle = "Let nearby LAN peers browse shared folders (DCIM, Download, Documents) and stream or pull files (protected by Receive PIN if set)",
                        checked = settings.allowRemoteBrowse,
                        onCheckedChange = onUpdateAllowRemoteBrowse,
                        testTag = "settings_remote_browse_switch"
                    )
                }
            }

            // 2) Speed & Security (Collapsible with Summary Pills)
            item {
                val speedPills = buildList {
                    add(AccordionPill("${settings.maxParallelStreams}× Streams", active = true))
                    add(
                        if (settings.httpsEnabled) AccordionPill("HTTPS TLS", active = true)
                        else AccordionPill("HTTP")
                    )
                    if (settings.quickSave) add(AccordionPill("Quick Save", active = true))
                    if (settings.thermalGuardEnabled) add(AccordionPill("${settings.thermalPauseTempC}°C Guard", active = true))
                }
                CollapsibleSettingsCard(
                    title = "Transfer Speed & Security",
                    summaryPills = speedPills,
                    icon = Icons.Rounded.Speed,
                    expanded = speedExpanded,
                    onToggle = { speedExpanded = !speedExpanded },
                    testTag = "settings_section_speed"
                ) {
                    Text(
                        text = "Parallel TCP Streams",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Up to 6 concurrent streams for multi-file batches & large-file parallel chunks",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val streamOptions = listOf(1 to "1×", 2 to "2×", 3 to "3×", 4 to "4×", 6 to "6×")
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        streamOptions.forEachIndexed { idx, (count, label) ->
                            SegmentedButton(
                                selected = settings.maxParallelStreams == count,
                                onClick = { onUpdateMaxParallelStreams(count) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = streamOptions.size),
                                modifier = Modifier.testTag("parallel_streams_$count")
                            ) {
                                Text(label, style = MonoMetricStyle, maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    SettingsToggleRow(
                        title = "Multi-Stream Chunking (>50 MB)",
                        subtitle = "Split single huge videos or backups across 4–6 parallel byte-range TCP streams with chunk-level resume",
                        checked = settings.chunkedLargeFilesEnabled,
                        onCheckedChange = onUpdateChunkedLargeFiles,
                        testTag = "settings_chunked_large_files_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Small-File Turbo Batching (<2 MB)",
                        subtitle = "Stream thousands of photos or voice notes continuously over one persistent connection (5×–10× faster)",
                        checked = settings.smallFileBatchEnabled,
                        onCheckedChange = onUpdateSmallFileBatch,
                        testTag = "settings_small_file_batch_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Dual-Path Multipath (USB + Wi-Fi)",
                        subtitle = "Automatically split files & chunks across both USB-C and Wi-Fi when the same peer is reachable on both",
                        checked = settings.dualPathMultipathEnabled,
                        onCheckedChange = onUpdateDualPathMultipath,
                        testTag = "settings_dual_path_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "HTTPS / TLS Encryption",
                        subtitle = "Encrypt LAN transfers with self-signed TLS (compatible with LocalSend v2 HTTPS)",
                        checked = settings.httpsEnabled,
                        onCheckedChange = onUpdateHttpsEnabled,
                        testTag = "settings_https_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Quick Save",
                        subtitle = "Auto-accept incoming transfers without confirmation prompt",
                        checked = settings.quickSave,
                        onCheckedChange = onUpdateQuickSave,
                        testTag = "settings_quicksave_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "SHA-256 Integrity Check",
                        subtitle = "Verify every completed file in a single streaming pass",
                        checked = settings.verifySha256,
                        onCheckedChange = onUpdateVerifySha256,
                        testTag = "settings_sha256_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingsToggleRow(
                        title = "Auto-Resume on Reconnect",
                        subtitle = "Automatically pick up from exact byte offset when Wi-Fi or USB reconnects",
                        checked = settings.autoRetryBackoff,
                        onCheckedChange = onUpdateAutoRetry,
                        testTag = "settings_autoretry_switch"
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                    SettingsToggleRow(
                        title = "Thermal Guard Auto-Pause",
                        subtitle = "Pause large transfers automatically if battery temperature hits the safety limit, and alert once cooled",
                        checked = settings.thermalGuardEnabled,
                        onCheckedChange = onUpdateThermalGuardEnabled,
                        testTag = "settings_thermal_guard_switch"
                    )
                    if (settings.thermalGuardEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val tempOptions = listOf(40 to "40°C", 43 to "43°C", 46 to "46°C")
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            tempOptions.forEachIndexed { idx, (temp, label) ->
                                SegmentedButton(
                                    selected = settings.thermalPauseTempC == temp,
                                    onClick = { onUpdateThermalPauseTempC(temp) },
                                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = tempOptions.size),
                                    modifier = Modifier.testTag("settings_thermal_temp_$temp")
                                ) {
                                    Text(label, style = MonoMetricStyle, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = "Trusted Devices (${settings.trustedFingerprints.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Pinned peers on the Send tab auto-accept incoming transfers even when Quick Save is off",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = onClearTrustedPeers,
                            enabled = settings.trustedFingerprints.isNotEmpty(),
                            modifier = Modifier.testTag("settings_clear_trusted_button")
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }

            // 3) Save Destination, Exclude Rules (.pulseignore) & Staging
            item {
                val saveModeLabel = when (settings.saveLocationMode) {
                    SaveLocationMode.DOWNLOADS_ROOT -> "Downloads"
                    SaveLocationMode.DOWNLOADS_LOCALPULSE -> "LocalPulse"
                    SaveLocationMode.CUSTOM_SAF -> settings.saveFolderDisplayName.take(14)
                }
                val conflictShort = when (settings.conflictPolicy) {
                    ConflictPolicy.SKIP_IDENTICAL -> "Skip"
                    ConflictPolicy.OVERWRITE_IF_NEWER -> "Newer"
                    ConflictPolicy.KEEP_BOTH -> "Keep Both"
                }
                val activePatternCount = ExcludePatternMatcher.parsePatterns(settings.excludePatterns).size
                val storagePills = buildList {
                    add(AccordionPill(saveModeLabel, active = true))
                    add(AccordionPill(conflictShort, active = true))
                    if (settings.excludeRulesEnabled && activePatternCount > 0) {
                        add(AccordionPill(".pulseignore ($activePatternCount)", active = true))
                    }
                    if (stagedPartialsCount > 0) {
                        add(AccordionPill("$stagedPartialsCount .part"))
                    }
                }
                CollapsibleSettingsCard(
                    title = "Save Destination & Exclude Rules",
                    summaryPills = storagePills,
                    icon = Icons.Rounded.FolderOpen,
                    expanded = storageExpanded,
                    onToggle = { storageExpanded = !storageExpanded },
                    testTag = "settings_section_storage"
                ) {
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
                                Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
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
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    Text(
                        text = "Delta Sync & Duplicate File Rule",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Controls how repeated folder sends handle files that already exist on the receiver",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val conflictOptions = listOf(
                        ConflictPolicy.SKIP_IDENTICAL to "Skip",
                        ConflictPolicy.OVERWRITE_IF_NEWER to "Newer",
                        ConflictPolicy.KEEP_BOTH to "Keep Both"
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        conflictOptions.forEachIndexed { idx, (policy, label) ->
                            SegmentedButton(
                                selected = settings.conflictPolicy == policy,
                                onClick = { onUpdateConflictPolicy(policy) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = conflictOptions.size),
                                modifier = Modifier.testTag("settings_conflict_${policy.name.lowercase()}")
                            ) {
                                Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    // .pulseignore Exclude Pattern Rules
                    SettingsToggleRow(
                        title = "Ignore / Exclude Rules (.pulseignore)",
                        subtitle = "Automatically skip caches, thumbnails, temp files & custom glob patterns during folder sends",
                        checked = settings.excludeRulesEnabled,
                        onCheckedChange = onUpdateExcludeRulesEnabled,
                        testTag = "settings_exclude_rules_switch"
                    )
                    if (settings.excludeRulesEnabled) {
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val presets = listOf(
                                "Thumbnails & Caches" to ExcludePatternMatcher.PRESET_THUMBNAILS_CACHE,
                                "Temp & Logs" to ExcludePatternMatcher.PRESET_TEMP_LOGS,
                                "System Junk" to ExcludePatternMatcher.PRESET_SYSTEM_JUNK,
                                "Dev / Build" to ExcludePatternMatcher.PRESET_DEV_BUILD
                            )
                            presets.forEach { (label, presetList) ->
                                val active = ExcludePatternMatcher.hasAllPresetPatterns(excludeInput, presetList)
                                FilterChip(
                                    selected = active,
                                    onClick = {
                                        val updated = ExcludePatternMatcher.togglePreset(excludeInput, presetList)
                                        excludeInput = updated
                                        onUpdateExcludePatterns(updated)
                                    },
                                    label = { Text(label, maxLines = 1) },
                                    modifier = Modifier.testTag("exclude_preset_${label.lowercase().replace(" ", "_")}")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = excludeInput,
                                onValueChange = { excludeInput = it },
                                label = { Text("Exclude patterns (comma-separated)") },
                                placeholder = { Text(".thumbnails, Cache, *.tmp, *.log") },
                                textStyle = MonoMetricStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                                maxLines = 3,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_exclude_patterns_input")
                            )
                            SettingsCommitButton(
                                actionLabel = "Apply",
                                isDirty = excludeDirty,
                                onClick = { onUpdateExcludePatterns(excludeInput) },
                                testTag = "settings_save_exclude_patterns_button"
                            )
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
                                text = "Partial Resume Staging (.part)",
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
                            enabled = stagedPartialsCount > 0,
                            modifier = Modifier.testTag("settings_clear_partials_button")
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Clear")
                        }
                    }
                }
            }

            // 4) Appearance & 6 Color Palettes (Options A–F)
            item {
                val themeLabel = when (settings.themeMode) {
                    ThemeMode.SYSTEM -> "System"
                    ThemeMode.LIGHT -> "Light"
                    ThemeMode.DARK -> "Dark"
                }
                val appearancePills = buildList {
                    add(AccordionPill(settings.colorPalette.displayName, active = true))
                    if (!settings.colorPalette.isLightOnly) {
                        add(AccordionPill(themeLabel))
                    } else {
                        add(AccordionPill("Light"))
                    }
                }
                CollapsibleSettingsCard(
                    title = "Appearance & Color Palette",
                    summaryPills = appearancePills,
                    icon = Icons.Rounded.Palette,
                    expanded = appearanceExpanded,
                    onToggle = { appearanceExpanded = !appearanceExpanded },
                    testTag = "settings_section_appearance"
                ) {
                    Text(
                        text = "Color Palette (Options A–F)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Pick your preferred high-contrast dark or daylight palette",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ColorPalettePreset.entries.forEach { preset ->
                            ColorPaletteOptionCard(
                                preset = preset,
                                selected = settings.colorPalette == preset,
                                onClick = { onUpdateColorPalette(preset) }
                            )
                        }
                    }

                    if (!settings.colorPalette.isLightOnly) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                        Text(
                            text = "Brightness Mode",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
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
                                    Text(label, maxLines = 1, softWrap = false)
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
private fun SettingsCommitButton(
    actionLabel: String,
    isDirty: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    if (isDirty) {
        Button(
            onClick = onClick,
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag)
        ) {
            Text(actionLabel)
        }
    } else {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "$actionLabel up to date",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Saved",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ColorPaletteOptionCard(
    preset: ColorPalettePreset,
    selected: Boolean,
    onClick: () -> Unit
) {
    val swatches = when (preset) {
        ColorPalettePreset.CYBER_MINT -> listOf(
            CyberCanvasDark,
            CyberCardDark,
            CyberPrimaryDark,
            CyberSecondaryDark
        )
        ColorPalettePreset.OBSIDIAN_COBALT -> listOf(
            ObsidianCanvasDark,
            ObsidianCardDark,
            ObsidianPrimaryDark,
            ObsidianSecondaryDark
        )
        ColorPalettePreset.CRISP_LIGHT -> listOf(
            CrispCanvasLight,
            CrispCardLight,
            CrispPrimaryLight,
            CrispSecondaryLight
        )
        ColorPalettePreset.NORDIC_GLACIER -> listOf(
            NordicCanvasDark,
            NordicCardDark,
            NordicPrimaryDark,
            NordicSecondaryDark
        )
        ColorPalettePreset.CARBON_COPPER -> listOf(
            CarbonCanvasDark,
            CarbonCardDark,
            CarbonPrimaryDark,
            CarbonSecondaryDark
        )
        ColorPalettePreset.WARM_PAPER -> listOf(
            WarmPaperCanvasLight,
            WarmPaperCardLight,
            WarmPaperPrimaryLight,
            WarmPaperSecondaryLight
        )
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("color_palette_${preset.name.lowercase()}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy((-4).dp)) {
                swatches.forEach { swatch ->
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(swatch)
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
                                shape = CircleShape
                            )
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preset.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = preset.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "${preset.displayName} selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollapsibleSettingsCard(
    title: String,
    summaryPills: List<AccordionPill>,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    testTag: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag(testTag),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!expanded && summaryPills.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            summaryPills.forEach { pill ->
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (pill.active) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (pill.active) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                        else MaterialTheme.colorScheme.outline
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        if (pill.active) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                        Text(
                                            text = pill.text,
                                            style = MonoMetricStyle,
                                            color = if (pill.active) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                ) {
                    HorizontalDivider(modifier = Modifier.padding(bottom = 12.dp))
                    content()
                }
            }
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
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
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

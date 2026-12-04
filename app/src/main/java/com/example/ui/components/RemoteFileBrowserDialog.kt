package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.model.DiscoveredDevice
import com.example.model.RemoteBrowseResponseDto
import com.example.model.RemoteFileEntryDto
import com.example.network.NetworkUtils
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricStyle

@Composable
fun RemoteFileBrowserDialog(
    target: DiscoveredDevice,
    onListDirectory: suspend (DiscoveredDevice, String, String?) -> Result<RemoteBrowseResponseDto>,
    onPullEntries: (DiscoveredDevice, List<RemoteFileEntryDto>, String?) -> Unit,
    onStreamEntry: (DiscoveredDevice, RemoteFileEntryDto, String?) -> Unit,
    onDismiss: () -> Unit
) {
    val pulseColors = LocalPulseColors.current
    var currentPath by remember(target.ip) { mutableStateOf("") }
    var pinInput by remember(target.ip) { mutableStateOf("") }
    var activePin by remember(target.ip) { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var response by remember { mutableStateOf<RemoteBrowseResponseDto?>(null) }
    var selectedMap by remember { mutableStateOf<Map<String, RemoteFileEntryDto>>(emptyMap()) }
    var reloadNonce by remember { mutableStateOf(0) }

    LaunchedEffect(target.ip, currentPath, activePin, reloadNonce) {
        isLoading = true
        errorMessage = null
        val res = onListDirectory(target, currentPath, activePin)
        res.onSuccess { dto ->
            response = dto
            errorMessage = null
        }.onFailure { err ->
            errorMessage = err.message ?: "Failed to list remote folder"
        }
        isLoading = false
    }

    val filteredEntries = remember(response?.entries, searchQuery) {
        val list = response?.entries.orEmpty()
        if (searchQuery.isBlank()) list
        else list.filter { it.name.contains(searchQuery.trim(), ignoreCase = true) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 580.dp)
                .testTag("remote_file_browser_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (currentPath.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    currentPath = response?.parentPath ?: ""
                                    searchQuery = ""
                                },
                                modifier = Modifier.testTag("remote_browser_up_button")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Go up folder")
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Browse ${target.alias}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (currentPath.isEmpty()) "Shared Folders • Pull or Stream" else "/$currentPath",
                                style = MonoMetricStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { reloadNonce++ },
                            modifier = Modifier.testTag("remote_browser_refresh_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh remote folder")
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("remote_browser_close_button")
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close browser")
                        }
                    }
                }

                // PIN prompt if peer requires PIN
                if (errorMessage?.contains("PIN", ignoreCase = true) == true) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("PIN Required by ${target.alias}", style = MaterialTheme.typography.titleSmall)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = pinInput,
                                    onValueChange = { pinInput = it },
                                    singleLine = true,
                                    label = { Text("Enter PIN") },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("remote_browser_pin_input")
                                )
                                Button(
                                    onClick = { activePin = pinInput.trim() },
                                    modifier = Modifier.testTag("remote_browser_pin_submit")
                                ) {
                                    Text("Unlock")
                                }
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Filter files or folders...") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("remote_browser_search_input")
                    )
                }

                if (!errorMessage.isNullOrBlank() && !errorMessage!!.contains("PIN", ignoreCase = true)) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = pulseColors.dangerContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = pulseColors.danger,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 380.dp)
                ) {
                    when {
                        isLoading -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = "Reading ${target.alias}...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        filteredEntries.isEmpty() -> {
                            Text(
                                text = "This folder is empty",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(filteredEntries, key = { it.relativePath }) { entry ->
                                    val isChecked = selectedMap.containsKey(entry.relativePath)
                                    val isStreamable = !entry.isDirectory && (
                                        entry.mimeType.startsWith("video/") ||
                                            entry.mimeType.startsWith("audio/") ||
                                            entry.mimeType.startsWith("image/") ||
                                            entry.mimeType == "application/pdf"
                                        )
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (isChecked) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            if (isChecked) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (entry.isDirectory) {
                                                    currentPath = entry.relativePath
                                                    searchQuery = ""
                                                } else {
                                                    selectedMap = if (isChecked) {
                                                        selectedMap - entry.relativePath
                                                    } else {
                                                        selectedMap + (entry.relativePath to entry)
                                                    }
                                                }
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Checkbox(
                                                checked = isChecked,
                                                onCheckedChange = { checked ->
                                                    selectedMap = if (checked) {
                                                        selectedMap + (entry.relativePath to entry)
                                                    } else {
                                                        selectedMap - entry.relativePath
                                                    }
                                                }
                                            )
                                            Icon(
                                                imageVector = if (entry.isDirectory) Icons.Rounded.Folder else iconForMimeType(entry.mimeType, entry.name),
                                                contentDescription = null,
                                                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = entry.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (entry.isDirectory) FontWeight.Medium else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = if (entry.isDirectory) {
                                                        val cnt = entry.childCount
                                                        if (cnt != null) "Folder • $cnt item(s)" else "Folder"
                                                    } else {
                                                        NetworkUtils.formatBytes(entry.size)
                                                    },
                                                    style = MonoMetricStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1
                                                )
                                            }
                                            if (isStreamable) {
                                                FilledTonalIconButton(
                                                    onClick = { onStreamEntry(target, entry, activePin) },
                                                    modifier = Modifier.testTag("remote_stream_${entry.name}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.PlayCircle,
                                                        contentDescription = "Stream ${entry.name} over LAN"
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

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedMap.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { selectedMap = emptyMap() },
                            modifier = Modifier.testTag("remote_browser_clear_button")
                        ) {
                            Text("Clear (${selectedMap.size})")
                        }
                    }
                    Button(
                        onClick = {
                            val chosen = selectedMap.values.toList()
                            if (chosen.isNotEmpty()) {
                                onPullEntries(target, chosen, activePin)
                                onDismiss()
                            }
                        },
                        enabled = selectedMap.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("remote_browser_pull_button")
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (selectedMap.isEmpty()) "Select Files or Folders to Pull"
                            else "Pull ${selectedMap.size} Item(s) Here"
                        )
                    }
                }
            }
        }
    }
}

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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.MonoMetricStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class FolderEntryInfo(
    val file: File,
    val directChildCount: Int
)

private data class DirectoryListingState(
    val isLoading: Boolean = true,
    val subfolders: List<FolderEntryInfo> = emptyList(),
    val directFileCount: Int = 0
)

/**
 * In-app folder browser and one-tap "Complete Download Folder" selector.
 * Solves Android 11+'s SAF OpenDocumentTree restriction ("Can't use this folder") on the root
 * Download directory by guiding the user to grant All Files Access and then letting them pick
 * the entire Download folder (or any other internal storage directory) with full subfolder paths.
 */
@Composable
fun LocalFolderBrowserDialog(
    downloadsDir: File,
    storageRootDir: File,
    initialHasAllFilesAccess: Boolean,
    onRefreshAccessCheck: () -> Boolean,
    onRequestAllFilesAccess: () -> Unit,
    onSelectLocalFolder: (File) -> Unit,
    onUseSystemSafPicker: () -> Unit,
    onDismiss: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasAccess by remember { mutableStateOf(initialHasAllFilesAccess) }
    var currentDir by remember {
        mutableStateOf(if (downloadsDir.exists()) downloadsDir else storageRootDir)
    }
    var listing by remember { mutableStateOf(DirectoryListingState()) }

    // Automatically re-check All Files Access permission when returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAccess = onRefreshAccessCheck()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(hasAccess, currentDir) {
        if (!hasAccess) return@LaunchedEffect
        listing = listing.copy(isLoading = true)
        val result = withContext(Dispatchers.IO) {
            val children = runCatching { currentDir.listFiles() }.getOrNull().orEmpty()
            val folders = children
                .filter { it.isDirectory && it.canRead() && it.name != ".trashed" && it.name != ".thumbnails" }
                .sortedBy { it.name.lowercase(Locale.US) }
                .map { dir ->
                    val count = runCatching { dir.listFiles()?.size ?: 0 }.getOrDefault(0)
                    FolderEntryInfo(file = dir, directChildCount = count)
                }
            val filesCount = children.count { it.isFile && it.canRead() }
            DirectoryListingState(
                isLoading = false,
                subfolders = folders,
                directFileCount = filesCount
            )
        }
        listing = result
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .widthIn(max = 560.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "Select Folder to Send",
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (hasAccess) {
                                    "Includes all nested subfolders"
                                } else {
                                    "Send complete Download or any folder"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_folder_browser_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close folder browser"
                        )
                    }
                }

                if (!hasAccess) {
                    AllFilesAccessPromptContent(
                        onRequestAllFilesAccess = onRequestAllFilesAccess,
                        onUseSystemSafPicker = onUseSystemSafPicker,
                        onDismiss = onDismiss
                    )
                } else {
                    LocalDirectoryBrowserContent(
                        downloadsDir = downloadsDir,
                        storageRootDir = storageRootDir,
                        currentDir = currentDir,
                        listing = listing,
                        onNavigateTo = { currentDir = it },
                        onSelectLocalFolder = onSelectLocalFolder,
                        onUseSystemSafPicker = onUseSystemSafPicker
                    )
                }
            }
        }
    }
}

@Composable
private fun AllFilesAccessPromptContent(
    onRequestAllFilesAccess: () -> Unit,
    onUseSystemSafPicker: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Why Android blocks the Download folder",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = "Android's built-in folder picker blocks selecting the root Download folder (\"Can't use this folder\").",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Allow \"All files access\" for LocalPulse once to select and send your entire Download folder (with all subfolders intact) or browse any storage folder directly.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }

    Button(
        onClick = onRequestAllFilesAccess,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("grant_all_files_access_button"),
        shape = RoundedCornerShape(14.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.FolderSpecial,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text("Grant All Files Access")
    }

    OutlinedButton(
        onClick = onUseSystemSafPicker,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("fallback_saf_folder_button"),
        shape = RoundedCornerShape(14.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.FolderOpen,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text("Use System Picker (Subfolders Only)")
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        TextButton(onClick = onDismiss) {
            Text("Cancel")
        }
    }
}

@Composable
private fun LocalDirectoryBrowserContent(
    downloadsDir: File,
    storageRootDir: File,
    currentDir: File,
    listing: DirectoryListingState,
    onNavigateTo: (File) -> Unit,
    onSelectLocalFolder: (File) -> Unit,
    onUseSystemSafPicker: () -> Unit
) {
    // One-tap shortcut card to send the entire Download folder immediately
    Card(
        onClick = { onSelectLocalFolder(downloadsDir) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("send_complete_download_folder_button"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Select Complete Download Folder",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = "Adds all files & subfolders in /Download",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }

    // Quick root switch chips
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val isInDownloads = currentDir.absolutePath == downloadsDir.absolutePath ||
            currentDir.absolutePath.startsWith(downloadsDir.absolutePath + File.separator)
        FilterChip(
            selected = isInDownloads,
            onClick = { if (downloadsDir.exists()) onNavigateTo(downloadsDir) },
            label = { Text("Download") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            },
            modifier = Modifier.testTag("chip_root_download")
        )
        FilterChip(
            selected = !isInDownloads,
            onClick = { if (storageRootDir.exists()) onNavigateTo(storageRootDir) },
            label = { Text("Internal Storage") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.PhoneAndroid,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            },
            modifier = Modifier.testTag("chip_root_storage")
        )
    }

    // Current path breadcrumb + Up button
    val canGoUp = currentDir.absolutePath != storageRootDir.absolutePath &&
        currentDir.parentFile != null &&
        currentDir.absolutePath.startsWith(storageRootDir.absolutePath)

    val displayPath = remember(currentDir, storageRootDir) {
        val rootPath = storageRootDir.absolutePath
        val curPath = currentDir.absolutePath
        when {
            curPath == rootPath -> "Internal Storage"
            curPath.startsWith("$rootPath/") -> "Internal Storage / " + curPath.removePrefix("$rootPath/").replace("/", " / ")
            else -> curPath
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (canGoUp) {
                IconButton(
                    onClick = { currentDir.parentFile?.let(onNavigateTo) },
                    modifier = Modifier.testTag("folder_browser_up_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Go to parent folder"
                    )
                }
            } else {
                Spacer(Modifier.width(8.dp))
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
            ) {
                Text(
                    text = displayPath,
                    style = MonoMetricStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!listing.isLoading) {
                    Text(
                        text = "${listing.subfolders.size} folder(s) • ${listing.directFileCount} direct file(s)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    // Subfolder list
    Surface(
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 160.dp, max = 270.dp)
    ) {
        when {
            listing.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            }

            listing.subfolders.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (listing.directFileCount > 0) {
                            "No subfolders here (${listing.directFileCount} files ready to send)"
                        } else {
                            "No subfolders in this directory"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            else -> {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(listing.subfolders, key = { it.file.absolutePath }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clickable { onNavigateTo(entry.file) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.file.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${entry.directChildCount} item(s)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "Open ${entry.file.name}",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }

    // Bottom action buttons
    val targetLabel = if (currentDir.absolutePath == storageRootDir.absolutePath) {
        "Internal Storage"
    } else {
        currentDir.name.ifBlank { "This Folder" }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        TextButton(
            onClick = onUseSystemSafPicker,
            modifier = Modifier.testTag("browser_system_picker_button")
        ) {
            Text("System Picker")
        }

        Button(
            onClick = { onSelectLocalFolder(currentDir) },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("select_current_local_folder_button"),
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Select \"$targetLabel\"",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

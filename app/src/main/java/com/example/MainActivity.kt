package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.components.IncomingTransferDialog
import com.example.ui.components.ManualConnectDialog
import com.example.ui.components.TextNoteDialog
import com.example.ui.screens.ReceiveScreen
import com.example.ui.screens.SendScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TransfersScreen
import com.example.ui.theme.LocalPulseTheme
import com.example.viewmodel.TransferViewModel
import kotlinx.coroutines.flow.collectLatest

private enum class PulseTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    RECEIVE("Receive", Icons.Rounded.Download, Icons.Outlined.Download, "nav_receive"),
    SEND("Send", Icons.AutoMirrored.Rounded.Send, Icons.AutoMirrored.Outlined.Send, "nav_send"),
    TRANSFERS("Transfers", Icons.Rounded.SwapVert, Icons.Outlined.SwapVert, "nav_transfers"),
    SETTINGS("Settings", Icons.Rounded.Settings, Icons.Outlined.Settings, "nav_settings")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: TransferViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            LocalPulseTheme(themeMode = settings.themeMode) {
                LocalPulseApp(viewModel = vm)
            }
        }
    }
}

@Composable
private fun LocalPulseApp(viewModel: TransferViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val localIps by viewModel.localIps.collectAsStateWithLifecycle()
    val isServerRunning by viewModel.isServerRunning.collectAsStateWithLifecycle()
    val boundPort by viewModel.serverBoundPort.collectAsStateWithLifecycle()
    val serverError by viewModel.serverError.collectAsStateWithLifecycle()
    val pendingRequest by viewModel.pendingIncomingRequest.collectAsStateWithLifecycle()
    val selectedItems by viewModel.selectedItems.collectAsStateWithLifecycle()
    val isResolvingSelection by viewModel.isResolvingSelection.collectAsStateWithLifecycle()
    val discoveredDevices by viewModel.discoveredDevices.collectAsStateWithLifecycle()
    val activeSendSession by viewModel.activeSendSession.collectAsStateWithLifecycle()
    val activeReceiveSession by viewModel.activeReceiveSession.collectAsStateWithLifecycle()
    val resumableSessions by viewModel.resumableSessions.collectAsStateWithLifecycle()
    val stagedPartials by viewModel.stagedPartials.collectAsStateWithLifecycle()
    val stagedBytesTotal by viewModel.stagedBytesTotal.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(PulseTab.RECEIVE) }
    var showManualConnectDialog by rememberSaveable { mutableStateOf(false) }
    var showTextNoteDialog by rememberSaveable { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    // Request POST_NOTIFICATIONS on Android 13+ for foreground transfer progress notification
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Transfer continues even if notification permission is declined */ }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessage.collectLatest { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Back button returns to Receive tab from secondary tabs
    BackHandler(enabled = currentTab != PulseTab.RECEIVE) {
        currentTab = PulseTab.RECEIVE
    }

    // Zero-permission Android Photo Picker (Play-policy compliant)
    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        viewModel.addPickedUris(uris)
    }

    // SAF Multi-Document Picker
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.addPickedUris(uris)
    }

    // SAF Folder Tree Picker (Feature 2: Folder Resume with relative paths)
    val sendFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        viewModel.addPickedFolderTree(uri)
    }

    // SAF Save Destination Tree Picker
    val saveFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.updateSaveTreeUri(uri)
        }
    }

    val resumableBadgeCount = resumableSessions.size + stagedPartials.size

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        PulseTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        badgeCount = if (tab == PulseTab.TRANSFERS) resumableBadgeCount else 0
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        PulseTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        badgeCount = if (tab == PulseTab.TRANSFERS) resumableBadgeCount else 0
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (currentTab) {
                        PulseTab.RECEIVE -> ReceiveScreen(
                            settings = settings,
                            localIps = localIps,
                            isServerRunning = isServerRunning,
                            boundPort = boundPort,
                            serverError = serverError,
                            activeReceiveSession = activeReceiveSession,
                            stagedPartialsCount = stagedPartials.size,
                            stagedBytesTotal = stagedBytesTotal,
                            onToggleServer = viewModel::toggleServer,
                            onToggleQuickSave = viewModel::updateQuickSave,
                            onRandomizeAlias = viewModel::randomizeAlias,
                            onRefreshNetwork = viewModel::refreshNetworkInterfaces,
                            onCancelReceive = viewModel::cancelActiveReceive,
                            onDismissReceive = viewModel::dismissReceiveSessionCard,
                            onOpenTransfersTab = { currentTab = PulseTab.TRANSFERS }
                        )

                        PulseTab.SEND -> SendScreen(
                            selectedItems = selectedItems,
                            isResolvingSelection = isResolvingSelection,
                            discoveredDevices = discoveredDevices,
                            activeSendSession = activeSendSession,
                            onPickMedia = {
                                mediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            },
                            onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                            onPickFolder = { sendFolderPickerLauncher.launch(null) },
                            onOpenTextNoteDialog = { showTextNoteDialog = true },
                            onRemoveSelectedItem = viewModel::removeSelectedItem,
                            onClearSelection = viewModel::clearSelection,
                            onScanDevices = viewModel::scanForDevices,
                            onOpenManualConnect = { showManualConnectDialog = true },
                            onSendToDevice = viewModel::sendSelectedToDevice,
                            onPauseSend = viewModel::pauseActiveSend,
                            onResumeSend = viewModel::resumeActiveSend,
                            onCancelSend = viewModel::cancelActiveSend,
                            onDismissSend = viewModel::dismissSendSessionCard
                        )

                        PulseTab.TRANSFERS -> TransfersScreen(
                            resumableSessions = resumableSessions,
                            stagedPartials = stagedPartials,
                            history = history,
                            onResumeSession = { record ->
                                viewModel.resumePersistedSession(record)
                                currentTab = PulseTab.SEND
                            },
                            onDiscardSession = viewModel::discardResumableSession,
                            onDiscardPartial = viewModel::discardStagedPartial,
                            onOpenCompletedFile = viewModel::openSavedFile,
                            onClearHistory = viewModel::clearHistory
                        )

                        PulseTab.SETTINGS -> SettingsScreen(
                            settings = settings,
                            stagedPartialsCount = stagedPartials.size,
                            stagedBytesTotal = stagedBytesTotal,
                            onUpdateAlias = viewModel::updateAlias,
                            onUpdatePort = viewModel::updatePort,
                            onUpdatePin = viewModel::updatePin,
                            onUpdateQuickSave = viewModel::updateQuickSave,
                            onPickSaveFolder = { saveFolderPickerLauncher.launch(null) },
                            onResetSaveFolder = { viewModel.updateSaveTreeUri(null) },
                            onUpdateVerifySha256 = viewModel::updateVerifySha256,
                            onUpdateAutoRetry = viewModel::updateAutoRetry,
                            onUpdateThemeMode = viewModel::updateThemeMode,
                            onClearAllPartials = viewModel::clearAllStagedPartials
                        )
                    }
                }
            }
        }
    }

    // Incoming transfer prompt (LocalSend v2 accept/decline with smart resume preview)
    val pending = pendingRequest
    if (pending != null) {
        IncomingTransferDialog(
            request = pending,
            onAccept = { viewModel.acceptIncomingRequest(pending.sessionId) },
            onDecline = { viewModel.declineIncomingRequest(pending.sessionId) }
        )
    }

    if (showManualConnectDialog) {
        ManualConnectDialog(
            defaultPort = settings.port,
            onDismiss = { showManualConnectDialog = false },
            onConnect = { ip, port, cb -> viewModel.connectManualPeer(ip, port, cb) }
        )
    }

    if (showTextNoteDialog) {
        TextNoteDialog(
            onDismiss = { showTextNoteDialog = false },
            onAdd = { text -> viewModel.addTextNote(text) }
        )
    }
}

@Composable
private fun TabIconWithBadge(
    tab: PulseTab,
    selected: Boolean,
    badgeCount: Int
) {
    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
    if (badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge { Text(if (badgeCount > 99) "99+" else badgeCount.toString()) }
            }
        ) {
            Icon(imageVector = icon, contentDescription = tab.label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = tab.label)
    }
}

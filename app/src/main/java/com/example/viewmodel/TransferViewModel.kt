package com.example.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.FileResolver
import com.example.data.PartialStorageManager
import com.example.data.SettingsStore
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.model.CompletedTransferRecord
import com.example.model.DiscoveredDevice
import com.example.model.PartialStagingMeta
import com.example.model.PendingIncomingRequest
import com.example.model.PersistedSessionRecord
import com.example.model.SelectedTransferItem
import com.example.model.SessionStatus
import com.example.model.ThemeMode
import com.example.network.LanDiscoveryManager
import com.example.network.LocalSendServer
import com.example.network.NetworkUtils
import com.example.network.ResumableUploadClient
import com.example.service.TransferForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class TransferViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsStore = SettingsStore(appContext)
    private val storage = PartialStorageManager(appContext)
    private val fileResolver = FileResolver(appContext)
    private val uploadClient = ResumableUploadClient(appContext, storage) { _settings.value }

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _localIps = MutableStateFlow<List<String>>(emptyList())
    val localIps: StateFlow<List<String>> = _localIps.asStateFlow()

    private val _selectedItems = MutableStateFlow<List<SelectedTransferItem>>(emptyList())
    val selectedItems: StateFlow<List<SelectedTransferItem>> = _selectedItems.asStateFlow()

    private val _activeSendSession = MutableStateFlow<ActiveTransferSession?>(null)
    val activeSendSession: StateFlow<ActiveTransferSession?> = _activeSendSession.asStateFlow()

    private val _activeReceiveSession = MutableStateFlow<ActiveTransferSession?>(null)
    val activeReceiveSession: StateFlow<ActiveTransferSession?> = _activeReceiveSession.asStateFlow()

    private val _resumableSessions = MutableStateFlow<List<PersistedSessionRecord>>(emptyList())
    val resumableSessions: StateFlow<List<PersistedSessionRecord>> = _resumableSessions.asStateFlow()

    private val _stagedPartials = MutableStateFlow<List<PartialStagingMeta>>(emptyList())
    val stagedPartials: StateFlow<List<PartialStagingMeta>> = _stagedPartials.asStateFlow()

    private val _stagedBytesTotal = MutableStateFlow(0L)
    val stagedBytesTotal: StateFlow<Long> = _stagedBytesTotal.asStateFlow()

    private val _history = MutableStateFlow<List<CompletedTransferRecord>>(emptyList())
    val history: StateFlow<List<CompletedTransferRecord>> = _history.asStateFlow()

    private val _snackbarMessage = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarMessage: SharedFlow<String> = _snackbarMessage.asSharedFlow()

    private val _isResolvingSelection = MutableStateFlow(false)
    val isResolvingSelection: StateFlow<Boolean> = _isResolvingSelection.asStateFlow()

    private val discoveryManager = LanDiscoveryManager(
        context = appContext,
        scope = viewModelScope,
        settingsProvider = { _settings.value }
    )

    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = discoveryManager.devices
    val isScanning: StateFlow<Boolean> = discoveryManager.isScanning

    private val server = LocalSendServer(
        scope = viewModelScope,
        storage = storage,
        settingsProvider = { _settings.value },
        onPeerRegistered = { info, ip ->
            discoveryManager.registerIncomingPeer(info, ip)
        },
        onReceiveSessionUpdated = { session ->
            _activeReceiveSession.value = session
            syncForegroundService()
        },
        onTransferCompleted = { record ->
            storage.appendHistory(record)
            refreshPersistedState()
        },
        onPartialsChanged = {
            refreshPersistedState()
        }
    )

    val isServerRunning: StateFlow<Boolean> = server.isRunning
    val serverBoundPort: StateFlow<Int> = server.boundPort
    val serverError: StateFlow<String?> = server.serverError
    val pendingIncomingRequest: StateFlow<PendingIncomingRequest?> = server.pendingRequest
    val foregroundServiceState = TransferForegroundService.serviceState

    private var activeSendJob: Job? = null
    private var lastBoundPort: Int = -1
    private var lastForegroundStatus: SessionStatus? = null

    init {
        TransferForegroundService.onPauseRequested = {
            pauseActiveSend()
            emitMessage("Transfer paused from notification — checkpoint saved")
        }
        TransferForegroundService.onCancelRequested = {
            cancelActiveSend()
            _activeReceiveSession.value?.let { cancelActiveReceive(it.sessionId) }
        }
        TransferForegroundService.onServiceTimeout = {
            pauseActiveSend()
            emitMessage("System background sync limit reached — transfer checkpoint saved")
        }

        viewModelScope.launch {
            val initial = settingsStore.ensureInitialized()
            _settings.value = initial
            refreshNetworkInterfaces()
            refreshPersistedState()
            lastBoundPort = initial.port
            server.start(initial.port)
            discoveryManager.start()

            settingsStore.settingsFlow.collectLatest { updated ->
                val portChanged = lastBoundPort != -1 && updated.port != lastBoundPort
                _settings.value = updated
                if (portChanged && server.isRunning.value) {
                    lastBoundPort = updated.port
                    server.start(updated.port)
                    discoveryManager.triggerImmediateScan()
                }
            }
        }
    }

    fun refreshNetworkInterfaces() {
        viewModelScope.launch(Dispatchers.IO) {
            _localIps.value = NetworkUtils.getLocalIpv4Addresses()
        }
    }

    fun refreshPersistedState() {
        viewModelScope.launch(Dispatchers.IO) {
            val envelope = storage.loadStore()
            _resumableSessions.value = envelope.resumableSessions
            _history.value = envelope.history
            _stagedPartials.value = storage.listActivePartials()
            _stagedBytesTotal.value = storage.totalStagedPartialBytes()
        }
    }

    fun toggleServer() {
        if (server.isRunning.value) {
            server.stop()
            emitMessage("LocalPulse receiver paused")
        } else {
            val port = _settings.value.port
            lastBoundPort = port
            server.start(port)
            discoveryManager.triggerImmediateScan()
            emitMessage("Receiver listening on port $port")
        }
    }

    fun scanForDevices() {
        refreshNetworkInterfaces()
        discoveryManager.triggerImmediateScan()
        emitMessage("Scanning local network...")
    }

    fun connectManualPeer(ip: String, port: Int, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val res = discoveryManager.probeManualPeer(ip, port)
            res.fold(
                onSuccess = { peer ->
                    onResult(true, "Connected to ${peer.alias} (${peer.ip}:${peer.port})")
                    emitMessage("Found ${peer.alias}")
                },
                onFailure = { err ->
                    onResult(false, err.message ?: "Could not reach $ip:$port")
                }
            )
        }
    }

    // --- Selection tray actions (Zero-permission Photo Picker, SAF Files, SAF Folder Tree, Text) ---

    fun addPickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val resolved = uris.mapNotNull { fileResolver.resolveSingleUri(it) }
            appendSelection(resolved)
            _isResolvingSelection.value = false
        }
    }

    fun addPickedFolderTree(treeUri: Uri?) {
        if (treeUri == null) return
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val items = fileResolver.resolveFolderTree(treeUri)
            if (items.isEmpty()) {
                emitMessage("Selected folder is empty")
            } else {
                appendSelection(items)
                emitMessage("Added ${items.size} files with folder paths")
            }
            _isResolvingSelection.value = false
        }
    }

    fun addTextNote(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val item = fileResolver.createTextItem(clean)
        appendSelection(listOf(item))
    }

    fun removeSelectedItem(id: String) {
        _selectedItems.value = _selectedItems.value.filterNot { it.id == id }
    }

    fun clearSelection() {
        _selectedItems.value = emptyList()
    }

    private fun appendSelection(newItems: List<SelectedTransferItem>) {
        val existingIds = _selectedItems.value.map { it.id }.toHashSet()
        val uniqueNew = newItems.filterNot { existingIds.contains(it.id) }
        _selectedItems.value = _selectedItems.value + uniqueNew
    }

    // --- Send & Resume Engine ---

    fun sendSelectedToDevice(device: DiscoveredDevice, pin: String? = null) {
        val items = _selectedItems.value
        if (items.isEmpty()) {
            emitMessage("Select at least one file, folder, or note first")
            return
        }
        startUploadJob(device = device, items = items, pin = pin, existingSessionId = null)
    }

    fun resumePersistedSession(record: PersistedSessionRecord, pin: String? = null) {
        val items = record.files.map { entry ->
            SelectedTransferItem(
                id = entry.fileId,
                fileName = entry.fileName,
                relativePath = entry.relativePath,
                size = entry.size,
                mimeType = entry.mimeType,
                uriString = entry.uriString,
                textContent = entry.textContent,
                lastModified = entry.lastModified
            )
        }
        if (items.isEmpty()) return

        // Prefer freshest IP for this peer fingerprint if discovered on LAN (handles DHCP IP change!)
        val livePeer = discoveredDevices.value.firstOrNull { it.fingerprint == record.peerFingerprint }
        val target = livePeer ?: DiscoveredDevice(
            alias = record.peerAlias,
            ip = record.peerIp,
            port = record.peerPort,
            fingerprint = record.peerFingerprint,
            deviceModel = null,
            deviceType = "mobile",
            supportsResume = true,
            isManual = true
        )
        startUploadJob(
            device = target,
            items = items,
            pin = pin,
            existingSessionId = record.sessionId
        )
        emitMessage("Resuming session with ${target.alias}...")
    }

    private fun startUploadJob(
        device: DiscoveredDevice,
        items: List<SelectedTransferItem>,
        pin: String?,
        existingSessionId: String?
    ) {
        activeSendJob?.cancel()
        activeSendJob = viewModelScope.launch {
            uploadClient.sendItems(
                target = device,
                items = items,
                pin = pin,
                existingSessionId = existingSessionId,
                onSessionUpdate = { session ->
                    _activeSendSession.value = session
                    syncForegroundService()
                    if (session.status == SessionStatus.COMPLETED ||
                        session.status == SessionStatus.PAUSED ||
                        session.status == SessionStatus.FAILED ||
                        session.status == SessionStatus.CANCELLED
                    ) {
                        refreshPersistedState()
                    }
                },
                onFileCompleted = { record ->
                    storage.appendHistory(record)
                    refreshPersistedState()
                }
            )
        }
    }

    fun pauseActiveSend() {
        uploadClient.requestPause()
    }

    fun resumeActiveSend() {
        val current = _activeSendSession.value ?: return
        val persisted = _resumableSessions.value.firstOrNull { it.sessionId == current.sessionId }
        if (persisted != null) {
            resumePersistedSession(persisted)
        } else {
            // Fallback to current selected items if still present
            val target = discoveredDevices.value.firstOrNull { it.fingerprint == current.peerFingerprint }
                ?: DiscoveredDevice(
                    alias = current.peerAlias,
                    ip = current.peerIp,
                    port = current.peerPort,
                    fingerprint = current.peerFingerprint,
                    deviceModel = null,
                    deviceType = "mobile"
                )
            if (_selectedItems.value.isNotEmpty()) {
                startUploadJob(target, _selectedItems.value, pin = null, existingSessionId = current.sessionId)
            }
        }
    }

    fun cancelActiveSend() {
        uploadClient.requestCancel()
        activeSendJob?.cancel()
        activeSendJob = null
        syncForegroundService()
    }

    fun dismissSendSessionCard() {
        val status = _activeSendSession.value?.status
        if (status == SessionStatus.COMPLETED ||
            status == SessionStatus.CANCELLED ||
            status == SessionStatus.FAILED ||
            status == SessionStatus.PAUSED
        ) {
            _activeSendSession.value = null
            syncForegroundService()
        }
    }

    // --- Receive Controls ---

    fun acceptIncomingRequest(sessionId: String) {
        server.respondToPendingRequest(sessionId, accepted = true)
    }

    fun declineIncomingRequest(sessionId: String) {
        server.respondToPendingRequest(sessionId, accepted = false)
    }

    fun cancelActiveReceive(sessionId: String) {
        server.cancelActiveReceive(sessionId)
        syncForegroundService()
    }

    fun dismissReceiveSessionCard() {
        val status = _activeReceiveSession.value?.status
        if (status == SessionStatus.COMPLETED ||
            status == SessionStatus.CANCELLED ||
            status == SessionStatus.FAILED ||
            status == SessionStatus.PAUSED
        ) {
            _activeReceiveSession.value = null
            syncForegroundService()
        }
    }

    // --- Resumable Queue & History Management ---

    fun discardResumableSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            storage.removeResumableSession(sessionId)
            refreshPersistedState()
        }
        emitMessage("Removed resumable checkpoint")
    }

    fun discardStagedPartial(stagingKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            storage.discardPartial(stagingKey)
            refreshPersistedState()
        }
        emitMessage("Discarded partial staging file")
    }

    fun clearAllStagedPartials() {
        viewModelScope.launch(Dispatchers.IO) {
            val removed = storage.clearAllPartials()
            refreshPersistedState()
            emitMessage("Cleared $removed staged partial file(s)")
        }
    }

    fun clearHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            storage.clearHistory()
            refreshPersistedState()
        }
        emitMessage("Transfer history cleared")
    }

    fun openSavedFile(record: CompletedTransferRecord) {
        val loc = record.savedUriOrPath
        if (loc.isNullOrBlank()) {
            emitMessage("File location unavailable")
            return
        }
        runCatching {
            val uri = if (loc.startsWith("content://") || loc.startsWith("file://")) {
                Uri.parse(loc)
            } else {
                FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    File(loc)
                )
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, record.mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }.onFailure {
            emitMessage("No app found to open ${record.fileName}")
        }
    }

    // --- Settings Actions ---

    fun updateAlias(alias: String) = viewModelScope.launch {
        settingsStore.updateAlias(alias)
        discoveryManager.triggerImmediateScan()
    }

    fun randomizeAlias() = viewModelScope.launch {
        val next = settingsStore.randomizeAlias()
        discoveryManager.triggerImmediateScan()
        emitMessage("Alias changed to $next")
    }

    fun updatePort(port: Int) = viewModelScope.launch {
        settingsStore.updatePort(port)
    }

    fun updateQuickSave(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateQuickSave(enabled)
    }

    fun updatePin(pin: String) = viewModelScope.launch {
        settingsStore.updatePin(pin)
    }

    fun updateSaveTreeUri(treeUri: Uri?) = viewModelScope.launch(Dispatchers.IO) {
        if (treeUri == null) {
            settingsStore.updateSaveFolder(null, "Downloads/LocalPulse")
            emitMessage("Reset save folder to Downloads/LocalPulse")
        } else {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val name = fileResolver.resolveTreeDisplayName(treeUri)
            settingsStore.updateSaveFolder(treeUri.toString(), name)
            emitMessage("Save folder set to $name")
        }
    }

    fun updateVerifySha256(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateVerifySha256(enabled)
    }

    fun updateAutoRetry(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateAutoRetry(enabled)
    }

    fun updateThemeMode(mode: ThemeMode) = viewModelScope.launch {
        settingsStore.updateThemeMode(mode)
    }

    private fun syncForegroundService() {
        val send = _activeSendSession.value
        val recv = _activeReceiveSession.value

        val running = listOfNotNull(send, recv).firstOrNull {
            it.status == SessionStatus.ACTIVE ||
                it.status == SessionStatus.PREPARING ||
                it.status == SessionStatus.RETRYING ||
                it.status == SessionStatus.WAITING_APPROVAL
        }

        if (running != null) {
            val pct = (running.progressFraction * 100f).toInt().coerceIn(0, 100)
            val isSend = running.direction == com.example.model.TransferDirection.SEND
            val dirLabel = if (isSend) "Sending to" else "Receiving from"
            val title = "$dirLabel ${running.peerAlias}"
            val subtitle = running.statusBanner ?: "${running.completedCount}/${running.files.size} files • ${NetworkUtils.formatSpeed(running.bytesPerSecond)}"
            val statusChanged = running.status != lastForegroundStatus
            lastForegroundStatus = running.status
            TransferForegroundService.startOrUpdate(
                context = appContext,
                title = title,
                subtitle = subtitle,
                progressPercent = pct,
                canPause = isSend,
                forceUpdate = statusChanged
            )
        } else {
            lastForegroundStatus = null
            TransferForegroundService.stop(appContext)
        }
    }

    private fun emitMessage(message: String) {
        _snackbarMessage.tryEmit(message)
    }

    override fun onCleared() {
        TransferForegroundService.onPauseRequested = null
        TransferForegroundService.onCancelRequested = null
        TransferForegroundService.onServiceTimeout = null
        TransferForegroundService.stop(appContext)
        discoveryManager.stop()
        server.stop()
        super.onCleared()
    }
}

package com.example.viewmodel

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ActiveJobBanner
import com.example.data.ActiveJobTargetTab
import com.example.data.DeviceHealthMonitor
import com.example.data.DeviceHealthSnapshot
import com.example.data.DiagnosticLogEntry
import com.example.data.ExcludePatternMatcher
import com.example.data.ExternalCopyJobConfig
import com.example.data.ExternalCopyState
import com.example.data.ExternalCopyStatus
import com.example.data.ExternalDriveTurboEngine
import com.example.data.ExternalVolumeInfo
import com.example.data.FileResolver
import com.example.data.KeystoreSensitiveAppWarning
import com.example.data.PartialStorageManager
import com.example.data.PersonalBackupBundleStatus
import com.example.data.PersonalDataDeviceCounts
import com.example.data.PersonalDataMigrationEngine
import com.example.data.PersonalMigrationOptions
import com.example.data.PersonalMigrationResult
import com.example.data.PrivilegedBridgeManager
import com.example.data.PrivilegedBridgeState
import com.example.data.SystemMigrationResult
import com.example.data.SystemStateMigrationManager
import com.example.data.SystemStateSummary
import com.example.data.ThermalLevel
import com.example.data.TransferDiagnosticLog
import com.example.data.SendableApkAppItem
import com.example.data.SettingsStore
import com.example.data.StorageAnalyzerEngine
import com.example.data.StorageXRayState
import com.example.data.SyncDiffPreview
import com.example.data.SyncProfile
import com.example.data.SyncProfileStore
import com.example.data.SyncedFileStamp
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.model.ColorPalettePreset
import com.example.model.CompletedTransferRecord
import com.example.model.ConflictPolicy
import com.example.model.DiscoveredDevice
import com.example.model.PartialStagingMeta
import com.example.model.PendingIncomingRequest
import com.example.model.PersistedSessionRecord
import com.example.model.RemoteBrowseResponseDto
import com.example.model.RemoteFileEntryDto
import com.example.model.SaveLocationMode
import com.example.model.SelectedTransferItem
import com.example.model.SessionStatus
import com.example.model.ThemeMode
import com.example.network.LanDiscoveryManager
import com.example.network.LinkBenchmarkEngine
import com.example.network.LinkBenchmarkProgress
import com.example.network.LinkBenchmarkResult
import com.example.network.LocalHotspotManager
import com.example.network.LocalHotspotState
import com.example.network.LocalSendServer
import com.example.network.NetworkReconnectMonitor
import com.example.network.NetworkUtils
import com.example.network.RemoteBrowseClient
import com.example.network.ResumableUploadClient
import com.example.network.TlsCertManager
import com.example.network.UsbAoaBulkTransport
import com.example.network.UsbAoaLinkState
import com.example.network.WifiDirectManager
import com.example.network.WifiDirectState
import com.example.root.AppRestoreHealthItem
import com.example.root.AppSsaidBackupOptions
import com.example.root.AppSsaidBackupRecord
import com.example.root.AppSsaidJobState
import com.example.root.AppSsaidRestoreOptions
import com.example.root.AutoLinkMode
import com.example.root.CloneSizeBreakdown
import com.example.root.CloneVerificationReport
import com.example.root.DeltaDryRunReport
import com.example.root.DirectAppStreamEngine
import com.example.root.DirectAppStreamState
import com.example.root.ExternalBackupSnapshot
import com.example.root.ExternalUsbBackupEngine
import com.example.root.ExternalUsbCloneOptions
import com.example.root.ExternalUsbDrive
import com.example.root.ExternalUsbRestoreSelection
import com.example.root.ExternalUsbTransferState
import com.example.root.InstalledAppItem
import com.example.root.InstalledAppSsaidInfo
import com.example.root.LocalPulseFolderStatus
import com.example.root.RemoteAppBackupEntry
import com.example.root.RemoteRootDirListing
import com.example.root.RootAppSsaidBackupManager
import com.example.root.RootAutoConnectState
import com.example.root.RootCloneCheckpoint
import com.example.root.RootCloneOptions
import com.example.root.RootDirEntry
import com.example.root.RootEnvironmentStatus
import com.example.root.RootTurboManager
import com.example.root.RootTurboStreamEngine
import com.example.root.RootTurboTransferState
import com.example.root.StorageCleanupScanResult
import com.example.service.TransferForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

data class SwitchWizardState(
    val isExporting: Boolean = false,
    val isRestoring: Boolean = false,
    val isSending: Boolean = false,
    val statusMessage: String? = null,
    val lastPersonalResult: PersonalMigrationResult? = null,
    val lastSystemResult: SystemMigrationResult? = null,
    val keystoreWarnings: List<KeystoreSensitiveAppWarning> = emptyList(),
    val lastError: String? = null
)

class TransferViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsStore = SettingsStore(appContext)
    private val rootTurboManager = RootTurboManager(appContext)
    private val storage = PartialStorageManager(
        context = appContext,
        rootManager = rootTurboManager,
        useRootWriteProvider = { _settings.value.useRootInNormalMode }
    )
    private val fileResolver = FileResolver(appContext, rootTurboManager)
    private val reconnectMonitor = NetworkReconnectMonitor(appContext)
    private val rootTurboEngine = RootTurboStreamEngine(appContext, viewModelScope, rootTurboManager)
    private val appSsaidBackupManager = RootAppSsaidBackupManager(appContext, viewModelScope, rootTurboManager)
    private val directAppStreamEngine = DirectAppStreamEngine(appContext, viewModelScope, rootTurboManager, appSsaidBackupManager)
    private val externalUsbBackupEngine = ExternalUsbBackupEngine(appContext, viewModelScope, rootTurboManager, appSsaidBackupManager)
    private val personalDataEngine = PersonalDataMigrationEngine(appContext, rootTurboManager)
    private val systemStateManager = SystemStateMigrationManager(appContext, rootTurboManager)
    private val privilegedBridgeManager = PrivilegedBridgeManager(appContext, rootTurboManager)
    private val localHotspotManager = LocalHotspotManager(appContext, viewModelScope)

    val personalDeviceCounts: StateFlow<PersonalDataDeviceCounts> = personalDataEngine.deviceCounts
    val personalBundleStatus: StateFlow<PersonalBackupBundleStatus> = personalDataEngine.bundleStatus
    val systemStateSummary: StateFlow<SystemStateSummary> = systemStateManager.summary
    val privilegedBridgeState: StateFlow<PrivilegedBridgeState> = privilegedBridgeManager.state
    val localHotspotState: StateFlow<LocalHotspotState> = localHotspotManager.state

    private val _switchWizardState = MutableStateFlow(SwitchWizardState())
    val switchWizardState: StateFlow<SwitchWizardState> = _switchWizardState.asStateFlow()

    private val uploadClient = ResumableUploadClient(
        context = appContext,
        storage = storage,
        settingsProvider = { _settings.value },
        reconnectEvents = reconnectMonitor.reconnectEvents,
        rootManager = rootTurboManager
    )
    private val linkBenchmarkEngine = LinkBenchmarkEngine(appContext)
    private val remoteBrowseClient = RemoteBrowseClient(
        storage = storage,
        settingsProvider = { _settings.value }
    )
    private val wifiDirectManager = WifiDirectManager(appContext) { groupOwnerIp, isGroupOwner ->
        viewModelScope.launch {
            refreshNetworkInterfaces()
            discoveryManager.triggerImmediateScan()
            if (!isGroupOwner && !groupOwnerIp.isNullOrBlank()) {
                delay(500)
                connectManualPeer(groupOwnerIp, _settings.value.port) { ok, msg ->
                    if (ok) emitMessage("Wi-Fi Direct linked: $msg")
                }
            } else if (isGroupOwner) {
                emitMessage("Wi-Fi Direct Group ready — peer can connect directly")
            }
        }
    }

    val wifiDirectState: StateFlow<WifiDirectState> = wifiDirectManager.state

    private val usbAoaTransport = UsbAoaBulkTransport(
        context = appContext,
        scope = viewModelScope,
        localServerPortProvider = { server.boundPort.value },
        onPeerReady = { bridgePort, peerLabel ->
            viewModelScope.launch {
                delay(300)
                connectManualPeer("127.0.0.1", bridgePort) { ok, msg ->
                    emitMessage(if (ok) "USB-C Direct Bulk ready: $peerLabel" else "USB-C Direct bridge active ($msg)")
                }
            }
        }
    )

    val usbAoaState: StateFlow<UsbAoaLinkState> = usbAoaTransport.state

    private val _benchmarkProgress = MutableStateFlow(LinkBenchmarkProgress())
    val benchmarkProgress: StateFlow<LinkBenchmarkProgress> = _benchmarkProgress.asStateFlow()

    private val _benchmarkResult = MutableStateFlow<LinkBenchmarkResult?>(null)
    val benchmarkResult: StateFlow<LinkBenchmarkResult?> = _benchmarkResult.asStateFlow()

    private val syncProfileStore = SyncProfileStore(appContext)
    private val externalDriveEngine = ExternalDriveTurboEngine(appContext, rootTurboManager)
    private val storageAnalyzerEngine = StorageAnalyzerEngine(appContext)
    private val deviceHealthMonitor = DeviceHealthMonitor(appContext, viewModelScope)

    val deviceHealth: StateFlow<DeviceHealthSnapshot> = deviceHealthMonitor.health

    private val _thermalPausedBanner = MutableStateFlow<String?>(null)
    val thermalPausedBanner: StateFlow<String?> = _thermalPausedBanner.asStateFlow()

    private val _activeJobBanner = MutableStateFlow<ActiveJobBanner?>(null)
    val activeJobBanner: StateFlow<ActiveJobBanner?> = _activeJobBanner.asStateFlow()

    private val _sharedFromExternalCount = MutableStateFlow(0)
    val sharedFromExternalCount: StateFlow<Int> = _sharedFromExternalCount.asStateFlow()

    private val _syncProfiles = MutableStateFlow<List<SyncProfile>>(emptyList())
    val syncProfiles: StateFlow<List<SyncProfile>> = _syncProfiles.asStateFlow()

    private val _syncDiffPreviews = MutableStateFlow<Map<String, SyncDiffPreview>>(emptyMap())
    val syncDiffPreviews: StateFlow<Map<String, SyncDiffPreview>> = _syncDiffPreviews.asStateFlow()

    private val _externalVolumes = MutableStateFlow<List<ExternalVolumeInfo>>(emptyList())
    val externalVolumes: StateFlow<List<ExternalVolumeInfo>> = _externalVolumes.asStateFlow()

    val externalCopyState: StateFlow<ExternalCopyState> = externalDriveEngine.state
    val storageXRayState: StateFlow<StorageXRayState> = storageAnalyzerEngine.state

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

    val diagnosticLogs: StateFlow<List<DiagnosticLogEntry>> = TransferDiagnosticLog.entries

    private val _snackbarMessage = Channel<String>(Channel.BUFFERED)
    val snackbarMessage: Flow<String> = _snackbarMessage.receiveAsFlow()

    private val _navigateToSendTab = MutableStateFlow(false)
    val navigateToSendTab: StateFlow<Boolean> = _navigateToSendTab.asStateFlow()

    fun consumeNavigateToSendTab() {
        _navigateToSendTab.value = false
    }

    private val _isResolvingSelection = MutableStateFlow(false)
    val isResolvingSelection: StateFlow<Boolean> = _isResolvingSelection.asStateFlow()

    private val _rootStatus = MutableStateFlow(RootEnvironmentStatus())
    val rootStatus: StateFlow<RootEnvironmentStatus> = _rootStatus.asStateFlow()

    private val _isCheckingRoot = MutableStateFlow(false)
    val isCheckingRoot: StateFlow<Boolean> = _isCheckingRoot.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppItem>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppItem>> = _installedApps.asStateFlow()

    private val _isLoadingInstalledApps = MutableStateFlow(false)
    val isLoadingInstalledApps: StateFlow<Boolean> = _isLoadingInstalledApps.asStateFlow()

    private val _sendableApkApps = MutableStateFlow<List<SendableApkAppItem>>(emptyList())
    val sendableApkApps: StateFlow<List<SendableApkAppItem>> = _sendableApkApps.asStateFlow()

    private val _isLoadingSendableApks = MutableStateFlow(false)
    val isLoadingSendableApks: StateFlow<Boolean> = _isLoadingSendableApks.asStateFlow()

    private val _usbCablePlugged = MutableStateFlow(false)
    val usbCablePlugged: StateFlow<Boolean> = _usbCablePlugged.asStateFlow()

    private val _cloneSizeBreakdown = MutableStateFlow<CloneSizeBreakdown?>(null)
    val cloneSizeBreakdown: StateFlow<CloneSizeBreakdown?> = _cloneSizeBreakdown.asStateFlow()

    private val _isCalculatingCloneSize = MutableStateFlow(false)
    val isCalculatingCloneSize: StateFlow<Boolean> = _isCalculatingCloneSize.asStateFlow()

    private val _deltaDryRunReport = MutableStateFlow<DeltaDryRunReport?>(null)
    val deltaDryRunReport: StateFlow<DeltaDryRunReport?> = _deltaDryRunReport.asStateFlow()

    private val _isRunningDeltaDryRun = MutableStateFlow(false)
    val isRunningDeltaDryRun: StateFlow<Boolean> = _isRunningDeltaDryRun.asStateFlow()

    private val _deltaDryRunError = MutableStateFlow<String?>(null)
    val deltaDryRunError: StateFlow<String?> = _deltaDryRunError.asStateFlow()

    private val _appRestoreHealthItems = MutableStateFlow<List<AppRestoreHealthItem>>(emptyList())
    val appRestoreHealthItems: StateFlow<List<AppRestoreHealthItem>> = _appRestoreHealthItems.asStateFlow()

    private val _isRunningAppHealthCheck = MutableStateFlow(false)
    val isRunningAppHealthCheck: StateFlow<Boolean> = _isRunningAppHealthCheck.asStateFlow()

    private val _localPulseRestoreStatus = MutableStateFlow(LocalPulseFolderStatus())
    val localPulseRestoreStatus: StateFlow<LocalPulseFolderStatus> = _localPulseRestoreStatus.asStateFlow()

    private val _isRestoringLocalPulse = MutableStateFlow(false)
    val isRestoringLocalPulse: StateFlow<Boolean> = _isRestoringLocalPulse.asStateFlow()

    private val _isRepairingStoragePermissions = MutableStateFlow(false)
    val isRepairingStoragePermissions: StateFlow<Boolean> = _isRepairingStoragePermissions.asStateFlow()

    private val _cloneVerificationReport = MutableStateFlow<CloneVerificationReport?>(null)
    val cloneVerificationReport: StateFlow<CloneVerificationReport?> = _cloneVerificationReport.asStateFlow()

    private val _isVerifyingClone = MutableStateFlow(false)
    val isVerifyingClone: StateFlow<Boolean> = _isVerifyingClone.asStateFlow()

    private val _storageCleanupScanResult = MutableStateFlow<StorageCleanupScanResult?>(null)
    val storageCleanupScanResult: StateFlow<StorageCleanupScanResult?> = _storageCleanupScanResult.asStateFlow()

    private val _isScanningStorageCleanup = MutableStateFlow(false)
    val isScanningStorageCleanup: StateFlow<Boolean> = _isScanningStorageCleanup.asStateFlow()

    private val _isCleaningStorage = MutableStateFlow(false)
    val isCleaningStorage: StateFlow<Boolean> = _isCleaningStorage.asStateFlow()

    private val _ssaidInstalledApps = MutableStateFlow<List<InstalledAppSsaidInfo>>(emptyList())
    val ssaidInstalledApps: StateFlow<List<InstalledAppSsaidInfo>> = _ssaidInstalledApps.asStateFlow()

    private val _isLoadingSsaidApps = MutableStateFlow(false)
    val isLoadingSsaidApps: StateFlow<Boolean> = _isLoadingSsaidApps.asStateFlow()

    private val _ssaidBackups = MutableStateFlow<List<AppSsaidBackupRecord>>(emptyList())
    val ssaidBackups: StateFlow<List<AppSsaidBackupRecord>> = _ssaidBackups.asStateFlow()

    private val _isLoadingSsaidBackups = MutableStateFlow(false)
    val isLoadingSsaidBackups: StateFlow<Boolean> = _isLoadingSsaidBackups.asStateFlow()

    val appSsaidJobState: StateFlow<AppSsaidJobState> = appSsaidBackupManager.state
    val directAppStreamState: StateFlow<DirectAppStreamState> = directAppStreamEngine.state
    val usbBackupTransferState: StateFlow<ExternalUsbTransferState> = externalUsbBackupEngine.state

    private val _usbBackupDrives = MutableStateFlow<List<ExternalUsbDrive>>(emptyList())
    val usbBackupDrives: StateFlow<List<ExternalUsbDrive>> = _usbBackupDrives.asStateFlow()

    private val _selectedUsbBackupDrive = MutableStateFlow<ExternalUsbDrive?>(null)
    val selectedUsbBackupDrive: StateFlow<ExternalUsbDrive?> = _selectedUsbBackupDrive.asStateFlow()

    private val _isScanningUsbDrives = MutableStateFlow(false)
    val isScanningUsbDrives: StateFlow<Boolean> = _isScanningUsbDrives.asStateFlow()

    private val _usbBackupSnapshots = MutableStateFlow<List<ExternalBackupSnapshot>>(emptyList())
    val usbBackupSnapshots: StateFlow<List<ExternalBackupSnapshot>> = _usbBackupSnapshots.asStateFlow()

    private val _isScanningUsbSnapshots = MutableStateFlow(false)
    val isScanningUsbSnapshots: StateFlow<Boolean> = _isScanningUsbSnapshots.asStateFlow()

    private val _remotePeerBackups = MutableStateFlow<List<RemoteAppBackupEntry>>(emptyList())
    val remotePeerBackups: StateFlow<List<RemoteAppBackupEntry>> = _remotePeerBackups.asStateFlow()

    private val _isLoadingRemotePeerBackups = MutableStateFlow(false)
    val isLoadingRemotePeerBackups: StateFlow<Boolean> = _isLoadingRemotePeerBackups.asStateFlow()

    private val _remotePeerBackupsSourceIp = MutableStateFlow<String?>(null)
    val remotePeerBackupsSourceIp: StateFlow<String?> = _remotePeerBackupsSourceIp.asStateFlow()

    val rootTurboTransferState: StateFlow<RootTurboTransferState> = rootTurboEngine.state
    val pendingRootCloneCheckpoint: StateFlow<RootCloneCheckpoint?> = rootTurboEngine.pendingCheckpoint

    private val _rootAutoConnectState = MutableStateFlow(RootAutoConnectState())
    val rootAutoConnectState: StateFlow<RootAutoConnectState> = _rootAutoConnectState.asStateFlow()

    private val _usbPeerReachable = MutableStateFlow(false)
    private val _selectedAutoPeerFingerprint = MutableStateFlow<String?>(null)
    private val _isAutoConfiguringRoot = MutableStateFlow(false)

    private val discoveryManager = LanDiscoveryManager(
        context = appContext,
        scope = viewModelScope,
        settingsProvider = { _settings.value },
        healthProvider = { deviceHealthMonitor.health.value }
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
            maybeIngestReceivedSwitchArtifact(record.savedUriOrPath.orEmpty(), record.fileName)
            refreshPersistedState()
        },
        onPartialsChanged = {
            refreshPersistedState()
        },
        healthProvider = { deviceHealthMonitor.health.value }
    )

    val isServerRunning: StateFlow<Boolean> = server.isRunning
    val serverBoundPort: StateFlow<Int> = server.boundPort
    val isHttpsActive: StateFlow<Boolean> = server.isHttpsActive
    val serverError: StateFlow<String?> = server.serverError
    val pendingIncomingRequest: StateFlow<PendingIncomingRequest?> = server.pendingRequest
    val foregroundServiceState = TransferForegroundService.serviceState

    private var activeSendJob: Job? = null
    private var benchmarkJob: Job? = null
    private var remotePullJob: Job? = null
    private var externalCopyJob: Job? = null
    private var storageScanJob: Job? = null
    private var syncPreviewJob: Job? = null
    private var usbAutoRetryJob: Job? = null
    private var usbDebounceJob: Job? = null
    private val rootAutoSetupMutex = Mutex()
    @Volatile private var userDisabledDirectUsbManually: Boolean = false
    @Volatile private var userStoppedReceiverManually: Boolean = false
    private var usbLinkBroadcastReceiver: BroadcastReceiver? = null
    private var lastBoundPort: Int = -1
    private var lastHttpsMode: Boolean? = null
    private var lastForegroundStatus: SessionStatus? = null
    private var userManuallyPausedSend: Boolean = false

    private var lastThermalWarnElapsedMs: Long = 0L

    init {
        TransferDiagnosticLog.init(appContext)
        TlsCertManager.init(appContext)
        deviceHealthMonitor.start()
        usbAoaTransport.register()
        registerUsbAutoConnectReceiver()
        observeRootAutoConnectState()
        observeAllEnginesAndThermalGuard()
        privilegedBridgeManager.registerListeners()
        refreshSwitchReadiness()

        TransferForegroundService.onPauseRequested = {
            pauseActiveForegroundJob()
        }
        TransferForegroundService.onResumeRequested = {
            resumeActiveForegroundJob()
        }
        TransferForegroundService.onCancelRequested = {
            cancelActiveForegroundJob()
        }
        TransferForegroundService.onServiceTimeout = {
            val checkpointSaved = pauseActiveForegroundJob()
            emitMessage(
                if (checkpointSaved) {
                    "System background sync limit reached — transfer checkpoint saved"
                } else {
                    "System background sync limit reached — active job stopped"
                }
            )
        }

        // Start instant Wi-Fi/Hotspot reconnect monitor
        reconnectMonitor.start()
        viewModelScope.launch {
            reconnectMonitor.reconnectEvents.collect {
                delay(450) // allow IP/routing table to settle
                refreshNetworkInterfaces()
                discoveryManager.triggerImmediateScan()

                // Auto-resume network-dropped paused send session (only if NOT manually paused by user)
                val send = _activeSendSession.value
                if (!userManuallyPausedSend &&
                    send != null &&
                    send.status == SessionStatus.PAUSED &&
                    _settings.value.autoRetryBackoff
                ) {
                    emitMessage("Wi-Fi reconnected — auto-resuming transfer...")
                    resumeActiveSend()
                }
                // Refresh Root Auto-Connect when Wi-Fi changes if root is already active
                if (_rootStatus.value.isRootGranted) {
                    autoConnectRootEnvironment(userTriggered = false)
                }
            }
        }

        viewModelScope.launch {
            val initial = settingsStore.ensureInitialized()
            _settings.value = initial
            deviceHealthMonitor.updateThermalThreshold(initial.thermalPauseTempC)
            TlsCertManager.rootTurboEnabled = initial.rootTurboEnabled
            refreshNetworkInterfaces()
            refreshPersistedState()
            _syncProfiles.value = syncProfileStore.loadProfiles()
            SyncProfileStore.syncWorkSchedule(appContext, _syncProfiles.value)
            refreshExternalVolumes()
            lastBoundPort = initial.port
            lastHttpsMode = initial.httpsEnabled
            server.start(initial.port, initial.httpsEnabled)
            discoveryManager.start()
            if (initial.useRootInNormalMode || initial.rootTurboEnabled) {
                autoConnectRootEnvironment(userTriggered = false)
            }

            settingsStore.settingsFlow.collectLatest { updated ->
                val portChanged = lastBoundPort != -1 && updated.port != lastBoundPort
                val tlsChanged = lastHttpsMode != null && updated.httpsEnabled != lastHttpsMode
                _settings.value = updated
                deviceHealthMonitor.updateThermalThreshold(updated.thermalPauseTempC)
                TlsCertManager.rootTurboEnabled = updated.rootTurboEnabled
                if ((portChanged || tlsChanged) && server.isRunning.value) {
                    lastBoundPort = updated.port
                    lastHttpsMode = updated.httpsEnabled
                    server.start(updated.port, updated.httpsEnabled)
                    discoveryManager.triggerImmediateScan()
                }
            }
        }
    }

    fun showMessage(message: String) {
        emitMessage(message)
    }

    fun refreshNetworkInterfaces() {
        viewModelScope.launch(Dispatchers.IO) {
            _localIps.value = NetworkUtils.getLocalIpv4Addresses()
            val usbActive = NetworkUtils.getActiveLanInterfaces().any { it.isUsbTether }
            val plugged = usbActive || rootTurboManager.detectAndroidUsbPlugged() || _rootStatus.value.usbCablePlugged
            _usbCablePlugged.value = plugged
            deviceHealthMonitor.updateUsbLinkInfo(
                usbPlugged = plugged,
                negotiatedLabel = _rootStatus.value.usbNegotiatedSpeedLabel,
                isSuperSpeed = _rootStatus.value.usbIsSuperSpeed,
                hasUsbTetherIp = usbActive || !_rootStatus.value.usbTetherIp.isNullOrBlank()
            )
            deviceHealthMonitor.refreshNow()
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
            val s = _settings.value
            lastBoundPort = s.port
            lastHttpsMode = s.httpsEnabled
            server.start(s.port, s.httpsEnabled)
            discoveryManager.triggerImmediateScan()
            val proto = if (s.httpsEnabled) "HTTPS" else "HTTP"
            emitMessage("Receiver listening on $proto port ${s.port}")
        }
    }

    fun scanForDevices() {
        refreshNetworkInterfaces()
        discoveryManager.triggerImmediateScan()
        emitMessage("Scanning local network & hotspot...")
    }

    /**
     * Supports plain IPv4 (`192.168.1.42`), `http://192.168.1.42:53317`, `https://...`,
     * or a QR Quick Pair URI (`localpulse://connect?ip=...&port=...&proto=...&pin=...`).
     */
    fun connectManualPeer(rawInput: String, fallbackPort: Int, onResult: (Boolean, String) -> Unit) {
        val trimmed = rawInput.trim()
        val hotspotQr = localHotspotManager.parseHotspotQr(trimmed)
        if (hotspotQr != null) {
            emitMessage("Joining 5 GHz Hotspot ${hotspotQr.ssid}...")
            localHotspotManager.joinHotspotAndConnect(
                parsed = hotspotQr,
                onConnectedToAp = { connectUri ->
                    connectManualPeer(connectUri, hotspotQr.port, onResult)
                },
                onFailed = { err ->
                    onResult(false, err)
                    emitMessage(err)
                }
            )
            return
        }

        var targetIp = trimmed
        var targetPort = fallbackPort
        var preferredProtocol: String? = null

        if (trimmed.startsWith("localpulse://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            runCatching {
                val uri = Uri.parse(trimmed)
                if (uri.scheme.equals("localpulse", ignoreCase = true)) {
                    uri.getQueryParameter("ip")?.takeIf { it.isNotBlank() }?.let { targetIp = it }
                    uri.getQueryParameter("port")?.toIntOrNull()?.let { targetPort = it }
                    preferredProtocol = uri.getQueryParameter("proto")
                } else {
                    uri.host?.takeIf { it.isNotBlank() }?.let { targetIp = it }
                    if (uri.port in 1024..65535) targetPort = uri.port
                    preferredProtocol = uri.scheme
                }
            }
        } else if (trimmed.contains(':')) {
            val hostPart = trimmed.substringBefore(':')
            val portPart = trimmed.substringAfter(':').toIntOrNull()
            if (hostPart.isNotBlank()) targetIp = hostPart
            if (portPart != null && portPart in 1024..65535) targetPort = portPart
        }

        viewModelScope.launch {
            val res = discoveryManager.probeManualPeer(targetIp, targetPort, preferredProtocol)
            res.fold(
                onSuccess = { peer ->
                    onResult(true, "Connected to ${peer.alias} (${peer.ip}:${peer.port})")
                    emitMessage("Found ${peer.alias} (${peer.protocol.uppercase()})")
                },
                onFailure = { err ->
                    onResult(false, err.message ?: "Could not reach $targetIp:$targetPort")
                }
            )
        }
    }

    // --- .pulseignore Exclude Pattern Filter ---

    private fun applyExcludeRules(items: List<SelectedTransferItem>): Pair<List<SelectedTransferItem>, String?> {
        val currentSettings = _settings.value
        val result = ExcludePatternMatcher.filterItems(
            items = items,
            enabled = currentSettings.excludeRulesEnabled,
            rawPatterns = currentSettings.excludePatterns
        )
        if (result.excludedCount <= 0) return result.kept to null
        val savedLabel = NetworkUtils.formatBytes(result.excludedBytes)
        TransferDiagnosticLog.log(
            category = "FILTER",
            message = "Excluded ${result.excludedCount} file(s) ($savedLabel) via .pulseignore rules"
        )
        return result.kept to " • skipped ${result.excludedCount} excluded ($savedLabel)"
    }

    // --- Android Share Sheet Integration (ACTION_SEND / ACTION_SEND_MULTIPLE) ---

    fun handleSharedContent(uris: List<Uri>, sharedText: String?) {
        val hasUris = uris.isNotEmpty()
        val cleanText = sharedText?.trim().takeIf { !it.isNullOrBlank() }
        if (!hasUris && cleanText == null) return

        _navigateToSendTab.value = true
        discoveryManager.triggerImmediateScan()
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val items = mutableListOf<SelectedTransferItem>()
            if (hasUris) {
                uris.forEach { uri ->
                    items.addAll(fileResolver.resolveSharedUri(uri, maxFiles = 10_000))
                }
            }
            if (items.isEmpty() && cleanText != null) {
                items.add(fileResolver.createTextItem(cleanText))
            }
            val shouldFilter = items.size > 1 || items.any { !it.relativePath.isNullOrBlank() }
            val (filteredItems, skippedSuffix) = if (shouldFilter) applyExcludeRules(items) else items to null
            if (filteredItems.isNotEmpty()) {
                appendSelection(filteredItems)
                _sharedFromExternalCount.value = _selectedItems.value.size
                _navigateToSendTab.value = true
                emitMessage("Ready to send ${filteredItems.size} shared item(s)${skippedSuffix.orEmpty()} — tap a device below")
            } else if (items.isNotEmpty()) {
                emitMessage("All ${items.size} shared item(s) matched .pulseignore exclude rules")
            } else {
                emitMessage("Could not read shared item(s) — check file permissions or use Send picker")
            }
            _isResolvingSelection.value = false
        }
    }

    fun dismissSharedQueueBanner() {
        _sharedFromExternalCount.value = 0
    }

    // --- Selection tray actions (Zero-permission Photo Picker, SAF Files, SAF Folder Tree, Text) ---

    fun addPickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val resolved = uris.flatMap { fileResolver.resolveSharedUri(it) }
            if (resolved.isNotEmpty()) {
                appendSelection(resolved)
            } else {
                emitMessage("Could not read selected file(s)")
            }
            _isResolvingSelection.value = false
        }
    }

    fun addPickedFolderTree(treeUri: Uri?) {
        if (treeUri == null) return
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val rawItems = fileResolver.resolveFolderTree(treeUri)
            if (rawItems.isEmpty()) {
                emitMessage("Selected folder is empty")
            } else {
                val (items, skippedSuffix) = applyExcludeRules(rawItems)
                if (items.isEmpty()) {
                    emitMessage("All ${rawItems.size} files matched .pulseignore exclude rules")
                } else {
                    appendSelection(items)
                    emitMessage("Added ${items.size} files with folder paths${skippedSuffix.orEmpty()}")
                }
            }
            _isResolvingSelection.value = false
        }
    }

    fun hasAllFilesAccess(): Boolean = fileResolver.hasAllFilesAccess()

    fun getDownloadsDirectory(): File = fileResolver.getDownloadsDirectory()

    fun getStorageRootDirectory(): File = fileResolver.getStorageRootDirectory()

    fun addLocalFolder(directory: File) {
        addLocalEntries(listOf(directory))
    }

    suspend fun listRootDirectory(path: String): List<RootDirEntry> =
        rootTurboManager.listRootDirectory(path)

    fun addLocalEntries(entries: List<File>) {
        if (entries.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val requiresRootRead = entries.any { entry ->
                val abs = entry.absolutePath
                !entry.exists() ||
                    !entry.canRead() ||
                    abs.startsWith("/data/") ||
                    abs.contains("/Android/data") ||
                    abs.contains("/Android/obb")
            }
            val rawItems = fileResolver.resolveLocalEntries(
                entries = entries,
                maxFiles = 10_000,
                useRootFallback = _settings.value.useRootInNormalMode || requiresRootRead
            )
            if (rawItems.isEmpty()) {
                emitMessage("Selected folder(s)/file(s) are empty or unreadable")
            } else {
                val shouldFilter = entries.any { it.isDirectory } || rawItems.size > 1
                val (items, skippedSuffix) = if (shouldFilter) applyExcludeRules(rawItems) else rawItems to null
                if (items.isEmpty()) {
                    emitMessage("All ${rawItems.size} file(s) matched .pulseignore exclude rules")
                } else {
                    appendSelection(items)
                    val label = if (entries.size == 1) {
                        entries.first().name.ifBlank { "Selection" }
                    } else {
                        "${entries.size} selected item(s)"
                    }
                    emitMessage("Added ${items.size} file(s) from $label${skippedSuffix.orEmpty()}")
                }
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

    fun loadSendableInstalledApks(forceRefresh: Boolean = false) {
        if (_isLoadingSendableApks.value) return
        if (!forceRefresh && _sendableApkApps.value.isNotEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingSendableApks.value = true
            _sendableApkApps.value = fileResolver.listSendableInstalledApks()
            _isLoadingSendableApks.value = false
        }
    }

    fun addSelectedApkApps(apps: List<SendableApkAppItem>) {
        if (apps.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val resolved = fileResolver.resolveApkAppItems(apps)
            if (resolved.isNotEmpty()) {
                appendSelection(resolved)
                emitMessage("Added ${resolved.size} app APK(s) to selection tray")
            } else {
                emitMessage("Could not read selected APK installer(s)")
            }
            _isResolvingSelection.value = false
        }
    }

    fun removeSelectedItem(id: String) {
        _selectedItems.value = _selectedItems.value.filterNot { it.id == id }
    }

    fun clearSelection() {
        _selectedItems.value = emptyList()
        _sharedFromExternalCount.value = 0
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
        _sharedFromExternalCount.value = 0
        userManuallyPausedSend = false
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

        userManuallyPausedSend = false
        val livePeer = discoveredDevices.value.firstOrNull { it.fingerprint == record.peerFingerprint }
        val target = livePeer ?: DiscoveredDevice(
            alias = record.peerAlias,
            ip = record.peerIp,
            port = record.peerPort,
            fingerprint = record.peerFingerprint,
            deviceModel = null,
            deviceType = "mobile",
            protocol = record.peerProtocol,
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
        val isUsbIp: (String) -> Boolean = { ip ->
            ip.startsWith("192.168.42.") || ip.startsWith("192.168.47.") ||
                ip.startsWith("192.168.48.") || ip.startsWith("192.168.50.")
        }
        val samePeerEntries = if (device.fingerprint.isNotBlank()) {
            discoveredDevices.value.filter { it.fingerprint == device.fingerprint }
        } else {
            listOf(device)
        }
        val dualPathEnabled = _settings.value.dualPathMultipathEnabled
        val preferredPrimary = if (dualPathEnabled && samePeerEntries.size >= 2) {
            samePeerEntries.firstOrNull { isUsbIp(it.ip) } ?: device
        } else {
            device
        }
        val secondaryIp = if (dualPathEnabled && samePeerEntries.size >= 2) {
            samePeerEntries.firstOrNull { it.ip != preferredPrimary.ip }?.ip
        } else {
            null
        }

        activeSendJob?.cancel()
        activeSendJob = viewModelScope.launch {
            uploadClient.sendItems(
                target = preferredPrimary,
                items = items,
                pin = pin,
                existingSessionId = existingSessionId,
                secondaryTargetIp = secondaryIp,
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
        userManuallyPausedSend = true
        uploadClient.requestPause()
    }

    fun resumeActiveSend() {
        val current = _activeSendSession.value ?: return
        userManuallyPausedSend = false
        val persisted = _resumableSessions.value.firstOrNull { it.sessionId == current.sessionId }
        if (persisted != null) {
            resumePersistedSession(persisted)
        } else {
            val target = discoveredDevices.value.firstOrNull { it.fingerprint == current.peerFingerprint }
                ?: DiscoveredDevice(
                    alias = current.peerAlias,
                    ip = current.peerIp,
                    port = current.peerPort,
                    fingerprint = current.peerFingerprint,
                    deviceModel = null,
                    deviceType = "mobile",
                    protocol = current.peerProtocol
                )
            if (_selectedItems.value.isNotEmpty()) {
                startUploadJob(target, _selectedItems.value, pin = null, existingSessionId = current.sessionId)
            }
        }
    }

    fun cancelActiveSend() {
        userManuallyPausedSend = false
        uploadClient.requestCancel()
        activeSendJob?.cancel()
        activeSendJob = null
        syncForegroundService()
    }

    fun cancelSingleSendFile(fileId: String) {
        uploadClient.cancelFile(fileId)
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
        remoteBrowseClient.cancelActivePull()
        remotePullJob?.cancel()
        remotePullJob = null
        syncForegroundService()
    }

    fun cancelSingleReceiveFile(sessionId: String, fileId: String) {
        server.cancelSingleReceiveFile(sessionId, fileId)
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

    fun clearDiagnosticLogs() {
        TransferDiagnosticLog.clear()
        emitMessage("Diagnostic logs cleared")
    }

    fun buildDiagnosticLogShareText(): String {
        val s = _settings.value
        val h = deviceHealth.value
        val header = buildString {
            appendLine("Alias: ${s.alias} | Port: ${s.port} | HTTPS: ${s.httpsEnabled}")
            appendLine("Streams: ${s.maxParallelStreams} | Dual-Path: ${s.dualPathMultipathEnabled} | Root LAN I/O: ${s.useRootInNormalMode}")
            appendLine("Link: ${h.wifiSummary} | USB: ${h.usbLinkLabel} | Battery: ${String.format(java.util.Locale.US, "%.1f°C", h.batteryTempC)}")
        }
        return TransferDiagnosticLog.buildExportText(header)
    }

    fun exportDiagnosticLogToDownloads() {
        viewModelScope.launch(Dispatchers.IO) {
            val header = buildString {
                val s = _settings.value
                val h = deviceHealth.value
                appendLine("Alias: ${s.alias} | Port: ${s.port} | Dual-Path: ${s.dualPathMultipathEnabled} | Root LAN: ${s.useRootInNormalMode}")
                appendLine("Wi-Fi: ${h.wifiSummary} | USB: ${h.usbLinkLabel} | Temp: ${String.format(java.util.Locale.US, "%.1f°C", h.batteryTempC)}")
            }
            val (savedPath, _) = TransferDiagnosticLog.exportToDownloads(appContext, header)
            if (!savedPath.isNullOrBlank()) {
                emitMessage("Saved diagnostic log → $savedPath")
            } else {
                emitMessage("Could not save diagnostic log to Downloads")
            }
        }
    }

    fun retryFailedHistoryRecord(record: CompletedTransferRecord) {
        retryFailedRecordsInternal(listOf(record))
    }

    fun retryAllFailedHistoryRecords() {
        val failed = _history.value.filter { it.failed }
        if (failed.isEmpty()) {
            emitMessage("No failed transfers in history")
            return
        }
        retryFailedRecordsInternal(failed)
    }

    private fun retryFailedRecordsInternal(records: List<CompletedTransferRecord>) {
        val items = records.mapNotNull { rec ->
            val src = rec.savedUriOrPath?.trim().takeIf { !it.isNullOrBlank() } ?: return@mapNotNull null
            val uriString = if (src.startsWith("content://") || src.startsWith("file://")) {
                src
            } else {
                Uri.fromFile(File(src)).toString()
            }
            SelectedTransferItem(
                id = "retry_${rec.id}_${System.nanoTime()}",
                fileName = rec.fileName,
                relativePath = rec.relativePath,
                size = rec.size,
                mimeType = rec.mimeType.ifBlank { "application/octet-stream" },
                uriString = uriString
            )
        }

        if (items.isEmpty()) {
            emitMessage("Original source file path is unavailable for retry")
            return
        }

        TransferDiagnosticLog.log(
            "RETRY",
            "1-Tap Retry queued ${items.size} failed item(s) (${items.first().fileName}${if (items.size > 1) " +${items.size - 1} more" else ""})"
        )

        val firstPeerRecord = records.firstOrNull { !it.peerIp.isNullOrBlank() || !it.peerFingerprint.isNullOrBlank() }
        val livePeer = discoveredDevices.value.firstOrNull { dev ->
            (!firstPeerRecord?.peerFingerprint.isNullOrBlank() && dev.fingerprint == firstPeerRecord.peerFingerprint) ||
                (!firstPeerRecord?.peerIp.isNullOrBlank() && dev.ip == firstPeerRecord.peerIp)
        }
        val targetDevice = livePeer ?: firstPeerRecord?.peerIp?.takeIf { it.isNotBlank() }?.let { ip ->
            DiscoveredDevice(
                alias = firstPeerRecord.peerAlias.ifBlank { ip },
                ip = ip,
                port = firstPeerRecord.peerPort ?: _settings.value.port,
                fingerprint = firstPeerRecord.peerFingerprint ?: "retry-$ip",
                deviceModel = null,
                deviceType = "mobile",
                protocol = firstPeerRecord.peerProtocol ?: if (_settings.value.httpsEnabled) "https" else "http",
                supportsResume = true,
                isManual = true
            )
        }

        _navigateToSendTab.value = true
        if (targetDevice != null) {
            userManuallyPausedSend = false
            startUploadJob(
                device = targetDevice,
                items = items,
                pin = null,
                existingSessionId = null
            )
            emitMessage("Retrying ${items.size} failed item(s) → ${targetDevice.alias}")
        } else {
            appendSelection(items)
            emitMessage("Loaded ${items.size} failed item(s) into Send tray — tap a device to retry")
        }
    }

    fun openSavedFile(record: CompletedTransferRecord) {
        if (record.failed) {
            retryFailedHistoryRecord(record)
            return
        }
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

    fun updateSaveLocationMode(mode: SaveLocationMode) = viewModelScope.launch(Dispatchers.IO) {
        settingsStore.updateSaveLocationMode(mode)
        val label = when (mode) {
            SaveLocationMode.DOWNLOADS_ROOT -> "Downloads"
            SaveLocationMode.DOWNLOADS_LOCALPULSE -> "Downloads/LocalPulse"
            SaveLocationMode.CUSTOM_SAF -> _settings.value.saveFolderDisplayName
        }
        emitMessage("Save destination set to $label")
    }

    fun updateSaveTreeUri(treeUri: Uri?) = viewModelScope.launch(Dispatchers.IO) {
        if (treeUri == null) {
            settingsStore.updateSaveLocationMode(SaveLocationMode.DOWNLOADS_LOCALPULSE)
            emitMessage("Reset save folder to Downloads/LocalPulse")
        } else {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val name = fileResolver.resolveTreeDisplayName(treeUri)
            settingsStore.updateSaveLocationMode(SaveLocationMode.CUSTOM_SAF, treeUri.toString(), name)
            emitMessage("Save folder set to $name")
        }
    }

    fun updateVerifySha256(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateVerifySha256(enabled)
    }

    fun updateAutoRetry(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateAutoRetry(enabled)
    }

    fun updateHttpsEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateHttpsEnabled(enabled)
        emitMessage(if (enabled) "HTTPS / TLS mode enabled" else "HTTP fast LAN mode enabled")
    }

    fun updateMaxParallelStreams(streams: Int) = viewModelScope.launch {
        val clamped = streams.coerceIn(1, 6)
        settingsStore.updateMaxParallelStreams(clamped)
        emitMessage("Parallel streams set to $clamped×")
    }

    fun updateConflictPolicy(policy: ConflictPolicy) = viewModelScope.launch {
        settingsStore.updateConflictPolicy(policy)
        val label = when (policy) {
            ConflictPolicy.SKIP_IDENTICAL -> "Skip identical"
            ConflictPolicy.OVERWRITE_IF_NEWER -> "Overwrite if newer"
            ConflictPolicy.KEEP_BOTH -> "Keep both"
        }
        emitMessage("Folder sync policy: $label")
    }

    fun updateChunkedLargeFiles(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateChunkedLargeFiles(enabled)
        emitMessage(
            if (enabled) "Multi-stream chunking (>50 MB) enabled"
            else "Single-stream large file uploads active"
        )
    }

    fun updateSmallFileBatch(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateSmallFileBatch(enabled)
        emitMessage(
            if (enabled) "Small-file turbo batch streaming (<2 MB) enabled"
            else "Individual HTTP small-file uploads active"
        )
    }

    fun updateDualPathMultipath(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateDualPathMultipath(enabled)
        emitMessage(
            if (enabled) "Dual-Path Multipath (USB + Wi-Fi) enabled"
            else "Single-link transfer mode active"
        )
    }

    fun updateAllowRemoteBrowse(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateAllowRemoteBrowse(enabled)
        emitMessage(
            if (enabled) "Two-Way Remote Browse enabled for LAN peers"
            else "Remote file browsing disabled"
        )
    }

    // --- True Wi-Fi Direct (P2P) ---

    fun discoverWifiDirectPeers() {
        wifiDirectManager.discoverPeers()
    }

    fun createWifiDirectGroup() {
        wifiDirectManager.createDirectGroup()
    }

    fun connectWifiDirectPeer(deviceAddress: String, deviceName: String) {
        wifiDirectManager.connectToPeer(deviceAddress, deviceName)
    }

    fun disconnectWifiDirect() {
        wifiDirectManager.disconnect()
        refreshNetworkInterfaces()
    }

    // --- 5-Second Link Benchmark & Bottleneck Detector ---

    fun runLinkBenchmark(target: DiscoveredDevice) {
        benchmarkJob?.cancel()
        _benchmarkResult.value = null
        benchmarkJob = viewModelScope.launch {
            val secondaryPeerIp = discoveredDevices.value
                .firstOrNull {
                    it.ip != target.ip &&
                        target.fingerprint.isNotBlank() &&
                        it.fingerprint.equals(target.fingerprint, ignoreCase = true)
                }?.ip
                ?: _rootAutoConnectState.value.let { auto ->
                    when {
                        auto.primaryIp == target.ip && auto.secondaryIp.isNotBlank() && auto.secondaryIp != target.ip -> auto.secondaryIp
                        auto.secondaryIp == target.ip && auto.primaryIp.isNotBlank() && auto.primaryIp != target.ip -> auto.primaryIp
                        else -> null
                    }
                }
            val res = linkBenchmarkEngine.runBenchmark(target, secondaryPeerIp) { progress ->
                _benchmarkProgress.value = progress
            }
            res.fold(
                onSuccess = { result ->
                    _benchmarkResult.value = result
                    _benchmarkProgress.value = LinkBenchmarkProgress(
                        isRunning = false,
                        stageTitle = "Completed",
                        fraction = 1f,
                        liveBytesPerSecond = maxOf(
                            result.uploadBytesPerSec,
                            result.downloadBytesPerSec,
                            result.dualPathUploadBytesPerSec
                        )
                    )
                },
                onFailure = { err ->
                    _benchmarkProgress.value = LinkBenchmarkProgress(
                        isRunning = false,
                        stageTitle = "Failed",
                        fraction = 0f,
                        error = err.message ?: "Benchmark failed — make sure both phones run the latest LocalPulse"
                    )
                }
            )
        }
    }

    fun applyBenchmarkRecommendation(result: LinkBenchmarkResult) = viewModelScope.launch {
        settingsStore.updateMaxParallelStreams(result.recommendedStreams)
        settingsStore.updateHttpsEnabled(result.recommendedHttps)
        settingsStore.updateChunkedLargeFiles(result.recommendedChunking)
        val proto = if (result.recommendedHttps) "HTTPS" else "HTTP"
        emitMessage("Auto-tuned: ${result.recommendedStreams}× streams, $proto, chunking ${if (result.recommendedChunking) "ON" else "OFF"}")
    }

    // --- Two-Way Remote File Browser (Pull & Stream) ---

    suspend fun listRemoteDirectory(
        device: DiscoveredDevice,
        relativePath: String,
        pin: String?
    ): Result<RemoteBrowseResponseDto> = remoteBrowseClient.listDirectory(device, relativePath, pin)

    fun pullRemoteEntries(
        device: DiscoveredDevice,
        entries: List<RemoteFileEntryDto>,
        pin: String?
    ) {
        if (entries.isEmpty()) return
        remotePullJob?.cancel()
        remotePullJob = viewModelScope.launch {
            remoteBrowseClient.pullEntries(
                device = device,
                selectedEntries = entries,
                pin = pin,
                onSessionUpdate = { session ->
                    _activeReceiveSession.value = session
                    syncForegroundService()
                    if (session.status == SessionStatus.COMPLETED ||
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
        emitMessage("Pulling ${entries.size} item(s) from ${device.alias}...")
    }

    fun streamRemoteEntry(
        device: DiscoveredDevice,
        entry: RemoteFileEntryDto,
        pin: String?
    ) {
        val url = remoteBrowseClient.buildStreamUrl(device, entry.relativePath, pin)
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(url), entry.mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }.onFailure {
            emitMessage("No media player found to stream ${entry.name}")
        }
    }

    // --- One-Tap Saved Folder Sync Profiles (Incremental Presets + WorkManager) ---

    fun takePersistableTreePermissionAndLabel(uri: Uri): String {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        return fileResolver.resolveTreeDisplayName(uri)
    }

    fun saveSyncProfile(profile: SyncProfile) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = syncProfileStore.saveProfile(profile)
            _syncProfiles.value = updated
            refreshSyncDiffPreviews()
            emitMessage("Saved sync preset \"${profile.name}\"")
        }
    }

    fun toggleSyncProfileAutoSync(profile: SyncProfile, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = syncProfileStore.saveProfile(profile.copy(autoSyncChargingWifi = enabled))
            _syncProfiles.value = updated
            emitMessage(
                if (enabled) "Auto-sync enabled for \"${profile.name}\" (charging + Wi-Fi)"
                else "Auto-sync disabled for \"${profile.name}\""
            )
        }
    }

    fun deleteSyncProfile(profileId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _syncProfiles.value = syncProfileStore.deleteProfile(profileId)
            _syncDiffPreviews.value = _syncDiffPreviews.value - profileId
            emitMessage("Deleted sync preset")
        }
    }

    fun refreshSyncDiffPreviews() {
        syncPreviewJob?.cancel()
        syncPreviewJob = viewModelScope.launch(Dispatchers.IO) {
            val profiles = _syncProfiles.value
            val live = discoveredDevices.value
            val useRoot = _settings.value.useRootInNormalMode
            val initialScanning = profiles.associate {
                it.id to SyncDiffPreview(profileId = it.id, isScanning = true)
            }
            _syncDiffPreviews.value = initialScanning

            val computed = LinkedHashMap<String, SyncDiffPreview>()
            for (p in profiles) {
                computed[p.id] = syncProfileStore.computeDiffPreview(
                    profile = p,
                    fileResolver = fileResolver,
                    liveDevices = live,
                    useRootFallback = useRoot
                )
                _syncDiffPreviews.value = _syncDiffPreviews.value + (p.id to computed[p.id]!!)
            }
        }
    }

    fun runSyncProfile(profile: SyncProfile) {
        viewModelScope.launch(Dispatchers.IO) {
            val allItems = syncProfileStore.resolveProfileSourceItems(
                profile = profile,
                fileResolver = fileResolver,
                useRootFallback = _settings.value.useRootInNormalMode
            )
            val (pendingItems, skippedCount) = syncProfileStore.filterPendingItems(allItems, profile)
            if (pendingItems.isEmpty()) {
                emitMessage("\"${profile.name}\" is already up to date ($skippedCount file(s) identical)")
                refreshSyncDiffPreviews()
                return@launch
            }

            if (_settings.value.conflictPolicy != profile.conflictPolicy) {
                settingsStore.updateConflictPolicy(profile.conflictPolicy)
            }

            val livePeer = discoveredDevices.value.firstOrNull {
                (profile.targetFingerprint.isNotBlank() && it.fingerprint == profile.targetFingerprint) ||
                    it.ip == profile.targetIp
            }
            val target = livePeer ?: DiscoveredDevice(
                alias = profile.targetAlias,
                ip = profile.targetIp,
                port = profile.targetPort,
                fingerprint = profile.targetFingerprint,
                deviceModel = null,
                deviceType = "mobile",
                protocol = profile.targetProtocol,
                supportsResume = true,
                isManual = true
            )

            userManuallyPausedSend = false
            activeSendJob?.cancel()
            activeSendJob = viewModelScope.launch {
                val manifestAfter = profile.syncedManifest.toMutableMap()
                var sentCount = 0
                var sentBytes = 0L
                val completedKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

                val isUsbIp: (String) -> Boolean = { ip ->
                    ip.startsWith("192.168.42.") || ip.startsWith("192.168.47.") ||
                        ip.startsWith("192.168.48.") || ip.startsWith("192.168.50.")
                }
                val samePeerEntries = if (target.fingerprint.isNotBlank()) {
                    discoveredDevices.value.filter { it.fingerprint == target.fingerprint }
                } else listOf(target)
                val dualPathEnabled = _settings.value.dualPathMultipathEnabled
                val primaryTarget = if (dualPathEnabled && samePeerEntries.size >= 2) {
                    samePeerEntries.firstOrNull { isUsbIp(it.ip) } ?: target
                } else target
                val secondaryIp = if (dualPathEnabled && samePeerEntries.size >= 2) {
                    samePeerEntries.firstOrNull { it.ip != primaryTarget.ip }?.ip
                } else null

                uploadClient.sendItems(
                    target = primaryTarget,
                    items = pendingItems,
                    pin = profile.pin,
                    existingSessionId = null,
                    secondaryTargetIp = secondaryIp,
                    onSessionUpdate = { session ->
                        _activeSendSession.value = session
                        syncForegroundService()
                        if (session.status == SessionStatus.COMPLETED) {
                            val sessionCompletedKeys = session.files
                                .filter { it.status == com.example.model.FileTransferStatus.COMPLETED }
                                .mapNotNull { f -> f.relativePath?.takeIf { it.isNotBlank() } ?: f.fileName }
                                .toSet()
                            pendingItems.forEach { item ->
                                val key = item.relativePath?.takeIf { it.isNotBlank() } ?: item.fileName
                                if (completedKeys.contains(key) || sessionCompletedKeys.contains(key)) {
                                    manifestAfter[key] = SyncedFileStamp(item.size, item.lastModified ?: 0L)
                                }
                            }
                            viewModelScope.launch(Dispatchers.IO) {
                                _syncProfiles.value = syncProfileStore.recordSyncResult(
                                    profileId = profile.id,
                                    sentFileCount = sentCount,
                                    sentBytes = sentBytes,
                                    mergedManifest = manifestAfter,
                                    resolvedIp = primaryTarget.ip
                                )
                                refreshPersistedState()
                                refreshSyncDiffPreviews()
                            }
                        } else if (session.status == SessionStatus.PAUSED ||
                            session.status == SessionStatus.FAILED ||
                            session.status == SessionStatus.CANCELLED
                        ) {
                            refreshPersistedState()
                        }
                    },
                    onFileCompleted = { record ->
                        sentCount++
                        sentBytes += record.size
                        val key = record.relativePath?.takeIf { it.isNotBlank() } ?: record.fileName
                        completedKeys.add(key)
                        storage.appendHistory(record)
                        refreshPersistedState()
                    }
                )
            }
            emitMessage("Syncing ${pendingItems.size} new/changed file(s) for \"${profile.name}\"...")
        }
    }

    // --- Direct USB-C SSD / Flash Drive / SD Card Turbo Copy ---

    fun refreshExternalVolumes() {
        viewModelScope.launch(Dispatchers.IO) {
            _externalVolumes.value = externalDriveEngine.detectRemovableVolumes()
        }
    }

    fun startExternalDriveCopy(config: ExternalCopyJobConfig) {
        externalCopyJob?.cancel()
        externalCopyJob = viewModelScope.launch {
            externalDriveEngine.runCopyJob(config)
            refreshExternalVolumes()
        }
    }

    fun pauseExternalDriveCopy() {
        externalDriveEngine.requestPause()
    }

    fun cancelExternalDriveCopy() {
        externalDriveEngine.requestCancel()
        externalCopyJob?.cancel()
        externalCopyJob = null
    }

    fun resetExternalDriveCopy() {
        externalDriveEngine.resetState()
    }

    // --- Non-Root Storage X-Ray & 3-Stage Exact Duplicate Cleaner ---

    fun runStorageXRayScan() {
        storageScanJob?.cancel()
        storageScanJob = viewModelScope.launch {
            storageAnalyzerEngine.runFullScan()
        }
    }

    fun deleteStorageXRayDuplicates(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            val (deletedCount, freedBytes) = storageAnalyzerEngine.deleteFiles(paths)
            emitMessage("Deleted $deletedCount duplicate(s) — freed ${NetworkUtils.formatBytes(freedBytes)}")
        }
    }

    fun queuePathToSend(path: String) {
        val file = File(path)
        if (!file.exists()) {
            emitMessage("Path no longer exists")
            return
        }
        addLocalEntries(listOf(file))
        _navigateToSendTab.value = true
    }

    fun updateRootTurboEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateRootTurboEnabled(enabled)
        TlsCertManager.rootTurboEnabled = enabled
        if (enabled) {
            refreshRootDiagnostics()
            emitMessage("Root Turbo 8 MB socket buffers enabled")
        } else {
            emitMessage("Standard 2 MB socket buffers active")
        }
    }

    fun connectDirectUsbAoa() {
        usbAoaTransport.autoConnectDirectUsb()
    }

    fun disconnectDirectUsbAoa() {
        usbAoaTransport.disconnect()
        emitMessage("Direct USB-C Bulk link disconnected")
    }

    fun refreshDirectUsbAoaProbe() {
        usbAoaTransport.refreshHardwareProbe()
    }

    private fun registerUsbAutoConnectReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                usbDebounceJob?.cancel()
                usbDebounceJob = viewModelScope.launch {
                    delay(650)
                    refreshNetworkInterfaces()
                    if (_rootStatus.value.isRootGranted) {
                        val isDetach = action == Intent.ACTION_POWER_DISCONNECTED ||
                            action == "android.hardware.usb.action.USB_DEVICE_DETACHED"
                        if (isDetach) {
                            userDisabledDirectUsbManually = false
                        }
                        autoConnectRootEnvironment(userTriggered = false)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction("android.hardware.usb.action.USB_DEVICE_ATTACHED")
            addAction("android.hardware.usb.action.USB_DEVICE_DETACHED")
            addAction("android.hardware.usb.action.USB_STATE")
        }
        runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            usbLinkBroadcastReceiver = receiver
        }
    }

    private fun observeRootAutoConnectState() {
        viewModelScope.launch {
            combine(
                _rootStatus,
                discoveredDevices,
                rootTurboEngine.state,
                directAppStreamEngine.state,
                _usbPeerReachable
            ) { status, devices, cloneState, appStreamState, usbReachable ->
                val isConfig = _isAutoConfiguringRoot.value
                val preferredFp = _selectedAutoPeerFingerprint.value
                buildAutoConnectState(
                    status = status,
                    devices = devices,
                    cloneArmed = cloneState.isReceiverArmed,
                    appStreamArmed = appStreamState.isReceiverArmed,
                    usbPeerReachable = usbReachable,
                    isConfiguring = isConfig,
                    preferredFingerprint = preferredFp
                )
            }.collect { computed ->
                _rootAutoConnectState.value = computed
            }
        }
        viewModelScope.launch {
            combine(_isAutoConfiguringRoot, _selectedAutoPeerFingerprint) { isConfig, preferredFp ->
                isConfig to preferredFp
            }.collect { (isConfig, preferredFp) ->
                _rootAutoConnectState.value = buildAutoConnectState(
                    status = _rootStatus.value,
                    devices = discoveredDevices.value,
                    cloneArmed = rootTurboEngine.state.value.isReceiverArmed,
                    appStreamArmed = directAppStreamEngine.state.value.isReceiverArmed,
                    usbPeerReachable = _usbPeerReachable.value,
                    isConfiguring = isConfig,
                    preferredFingerprint = preferredFp
                )
            }
        }
    }

    private fun buildAutoConnectState(
        status: RootEnvironmentStatus,
        devices: List<DiscoveredDevice>,
        cloneArmed: Boolean,
        appStreamArmed: Boolean,
        usbPeerReachable: Boolean,
        isConfiguring: Boolean,
        preferredFingerprint: String?
    ): RootAutoConnectState {
        if (status.checked && !status.isRootGranted) {
            return RootAutoConnectState(
                isConfiguring = isConfiguring,
                mode = AutoLinkMode.NO_ROOT,
                statusHeadline = "Root Access Needed",
                statusDetail = "Grant root permission in Magisk, KernelSU, or APatch to enable automatic cloning",
                kernelTurboReady = false,
                receiversArmed = false
            )
        }

        val usbIp = status.usbTetherIp
        val wifiPrefix = status.wifiIp?.substringBeforeLast('.')
        val usbPrefix = usbIp?.substringBeforeLast('.')
        val directNcmPeerIp = when (usbIp) {
            "192.168.77.1" -> "192.168.77.2"
            "192.168.77.2" -> "192.168.77.1"
            else -> null
        }

        val usbDiscoveredPeer = if (usbPrefix != null) {
            devices.firstOrNull { it.ip.startsWith("$usbPrefix.") }
        } else null
        val wifiCandidates = devices.filter { dev ->
            val isOnUsb = usbPrefix != null && dev.ip.startsWith("$usbPrefix.")
            val isDirectNcm = dev.ip.startsWith("192.168.77.")
            !isOnUsb && !isDirectNcm && (wifiPrefix == null || dev.ip.startsWith("$wifiPrefix.") || dev.ip.isNotBlank())
        }
        val selectedWifiPeer = if (preferredFingerprint != null) {
            wifiCandidates.firstOrNull { it.fingerprint == preferredFingerprint } ?: wifiCandidates.firstOrNull()
        } else {
            wifiCandidates.firstOrNull()
        }

        val resolvedUsbPeerIp = usbDiscoveredPeer?.ip ?: directNcmPeerIp
        val usbLinkReady = resolvedUsbPeerIp != null && (usbDiscoveredPeer != null || usbPeerReachable || status.usbLinkModeLabel?.contains("Link UP") == true)
        val wifiLinkReady = selectedWifiPeer != null
        val peerName = usbDiscoveredPeer?.alias
            ?: selectedWifiPeer?.alias
            ?: if (usbLinkReady) "USB Connected Device" else ""
        val usbSpeedBadge = status.usbNegotiatedSpeedLabel?.substringBefore(" (")?.trim()

        val receiversArmed = cloneArmed && appStreamArmed
        val kernelReady = status.kernelTurboApplied

        return when {
            usbLinkReady && wifiLinkReady -> RootAutoConnectState(
                isConfiguring = isConfiguring,
                mode = AutoLinkMode.DUAL_PATH,
                statusHeadline = "Connected • USB + Wi-Fi Dual-Path",
                statusDetail = "$peerName • Fastest automatic 6-stream Dual-Path active",
                primaryIp = resolvedUsbPeerIp,
                secondaryIp = selectedWifiPeer.ip,
                peerName = peerName,
                recommendedStreams = 6,
                usbReady = true,
                usbPeerReachable = true,
                wifiReady = true,
                receiversArmed = receiversArmed,
                kernelTurboReady = kernelReady,
                usbSpeedBadge = usbSpeedBadge
            )

            usbLinkReady -> RootAutoConnectState(
                isConfiguring = isConfiguring,
                mode = AutoLinkMode.USB_DIRECT,
                statusHeadline = "Connected • Direct USB Cable",
                statusDetail = "$peerName • ${status.usbNegotiatedSpeedLabel ?: "Direct USB Link"} ready",
                primaryIp = resolvedUsbPeerIp,
                secondaryIp = "",
                peerName = peerName,
                recommendedStreams = 4,
                usbReady = true,
                usbPeerReachable = true,
                wifiReady = false,
                receiversArmed = receiversArmed,
                kernelTurboReady = kernelReady,
                usbSpeedBadge = usbSpeedBadge
            )

            wifiLinkReady -> RootAutoConnectState(
                isConfiguring = isConfiguring,
                mode = AutoLinkMode.WIFI_ONLY,
                statusHeadline = "Connected • Wi-Fi",
                statusDetail = if (status.usbCablePlugged) {
                    "$peerName • Wi-Fi ready (configuring USB cable for Dual-Path...)"
                } else {
                    "$peerName • Ready to clone (plug a USB-C cable anytime for Dual-Path speed)"
                },
                primaryIp = selectedWifiPeer.ip,
                secondaryIp = "",
                peerName = peerName,
                recommendedStreams = 4,
                usbReady = false,
                usbPeerReachable = false,
                wifiReady = true,
                receiversArmed = receiversArmed,
                kernelTurboReady = kernelReady,
                usbSpeedBadge = usbSpeedBadge
            )

            else -> RootAutoConnectState(
                isConfiguring = isConfiguring,
                mode = AutoLinkMode.SEARCHING,
                statusHeadline = if (isConfiguring) "Setting up automatic connection..." else "Waiting for 2nd Phone...",
                statusDetail = when {
                    status.usbDirectNcmActive && status.usbCablePlugged ->
                        "Direct USB is active on this phone — open LocalPulse on the 2nd phone to auto-pair"
                    status.usbCablePlugged ->
                        "USB cable detected — open LocalPulse on the 2nd phone to connect automatically"
                    else ->
                        "Open LocalPulse on both phones and connect the same Wi-Fi or a USB-C cable"
                },
                primaryIp = resolvedUsbPeerIp.orEmpty(),
                secondaryIp = "",
                peerName = "",
                recommendedStreams = 4,
                usbReady = status.usbDirectNcmActive,
                usbPeerReachable = false,
                wifiReady = false,
                receiversArmed = receiversArmed,
                kernelTurboReady = kernelReady,
                usbSpeedBadge = usbSpeedBadge
            )
        }
    }

    fun selectAutoConnectPeer(device: DiscoveredDevice) {
        _selectedAutoPeerFingerprint.value = device.fingerprint
        emitMessage("Selected ${device.alias} for cloning")
    }

    /**
     * Zero-Touch Auto-Setup for normal rooted users:
     * 1) Verifies root access
     * 2) Automatically applies Kernel Turbo (16 MB TCP window + 8 MB socket buffers)
     * 3) Silently arms both Clone (53318) & App Backup (53320) receivers
     * 4) Automatically negotiates Direct USB NCM/RNDIS (.1 on Device role, .2 on Host role with retry)
     *    and restores MTP cleanly when the USB cable is unplugged
     * 5) Pairs USB + Wi-Fi into automatic Dual-Path Multipath with zero IP typing
     */
    fun autoConnectRootEnvironment(userTriggered: Boolean = false) {
        if (userTriggered) {
            userDisabledDirectUsbManually = false
            userStoppedReceiverManually = false
        }
        viewModelScope.launch {
            if (!rootAutoSetupMutex.tryLock()) return@launch
            try {
                _isAutoConfiguringRoot.value = true
                _isCheckingRoot.value = true
                _localIps.value = NetworkUtils.getLocalIpv4Addresses()
                usbAoaTransport.refreshHardwareProbe()

                var status = rootTurboManager.inspectEnvironment()
                _rootStatus.value = status
                _usbCablePlugged.value = status.usbCablePlugged || rootTurboManager.detectAndroidUsbPlugged()

                if (!status.isRootGranted) {
                    if (userTriggered) {
                        emitMessage("Root permission was not granted")
                    }
                    return@launch
                }

                // 1) Auto-apply Kernel Turbo & 8 MB socket buffers once
                if (!status.kernelTurboApplied) {
                    val (turboOk, _) = rootTurboManager.applyKernelTurbo()
                    if (turboOk) {
                        settingsStore.updateRootTurboEnabled(true)
                        TlsCertManager.rootTurboEnabled = true
                    }
                } else if (!_settings.value.rootTurboEnabled) {
                    settingsStore.updateRootTurboEnabled(true)
                    TlsCertManager.rootTurboEnabled = true
                }

                // 2) Auto-arm both background receivers silently (no "I'm a Turbo Receiver" tap needed)
                if (!userStoppedReceiverManually) {
                    if (!rootTurboEngine.state.value.isReceiverArmed) {
                        rootTurboEngine.startReceiver()
                    }
                    ensureDirectAppStreamReceiverArmed()
                }

                // 3) Refresh local LocalPulse restore folder status
                _localPulseRestoreStatus.value = rootTurboManager.inspectLocalPulseRestoreFolder(
                    previousSummary = _localPulseRestoreStatus.value.lastRestoreSummary
                )

                val transferBusy = rootTurboEngine.state.value.isRunning || directAppStreamEngine.state.value.isRunning

                // 4) Zero-Touch USB-C Role Auto-Handshake
                if (!transferBusy) {
                    if (!status.usbCablePlugged && status.usbDirectNcmActive) {
                        // Cable was unplugged — cleanly restore MTP mode
                        usbAutoRetryJob?.cancel()
                        rootTurboManager.disableDirectUsbNcmLink()
                        _usbPeerReachable.value = false
                        userDisabledDirectUsbManually = false
                    } else if (status.usbCablePlugged && !userDisabledDirectUsbManually && !status.usbDirectNcmActive) {
                        when (status.usbDataRole) {
                            "device" -> {
                                usbAutoRetryJob?.cancel()
                                rootTurboManager.enableDirectUsbNcmLink(isPrimaryEndpoint = true)
                            }
                            "host" -> {
                                val (ok, _) = rootTurboManager.enableDirectUsbNcmLink(isPrimaryEndpoint = false)
                                if (!ok) {
                                    scheduleHostUsbAutoRetry()
                                }
                            }
                            else -> {
                                // Unknown role (older kernel without Type-C sysfs): try Device .1 safely
                                rootTurboManager.enableDirectUsbNcmLink(isPrimaryEndpoint = true)
                            }
                        }
                    }
                }

                // 5) Re-inspect interfaces & probe peer over both Wi-Fi and Direct USB
                _localIps.value = NetworkUtils.getLocalIpv4Addresses()
                status = rootTurboManager.inspectEnvironment()
                _rootStatus.value = status
                _usbCablePlugged.value = status.usbCablePlugged || rootTurboManager.detectAndroidUsbPlugged()

                discoveryManager.triggerImmediateScan()

                val directPeerIp = when (status.usbTetherIp) {
                    "192.168.77.1" -> "192.168.77.2"
                    "192.168.77.2" -> "192.168.77.1"
                    else -> null
                }
                if (directPeerIp != null) {
                    connectManualPeer(directPeerIp, _settings.value.port) { _, _ -> }
                    val reachable = rootTurboEngine.queryReceiverFreeSpaceBytes(directPeerIp) != null
                    _usbPeerReachable.value = reachable
                    if (!reachable && status.usbCablePlugged && !transferBusy) {
                        // Peer may still be opening the app or binding its USB side — schedule a gentle probe
                        scheduleUsbPeerProbe(directPeerIp)
                    }
                } else {
                    _usbPeerReachable.value = false
                }

                if (userTriggered) {
                    val mode = _rootAutoConnectState.value.mode
                    val msg = when (mode) {
                        AutoLinkMode.DUAL_PATH -> "Auto-connected: USB + Wi-Fi Dual-Path ready!"
                        AutoLinkMode.USB_DIRECT -> "Auto-connected: Direct USB Cable ready!"
                        AutoLinkMode.WIFI_ONLY -> "Auto-connected: Wi-Fi ready!"
                        AutoLinkMode.SEARCHING -> "Ready — open LocalPulse on the 2nd phone to auto-pair"
                        AutoLinkMode.NO_ROOT -> "Root permission needed"
                    }
                    emitMessage(msg)
                }
            } finally {
                _isCheckingRoot.value = false
                _isAutoConfiguringRoot.value = false
                rootAutoSetupMutex.unlock()
            }
        }
    }

    private fun scheduleHostUsbAutoRetry() {
        usbAutoRetryJob?.cancel()
        usbAutoRetryJob = viewModelScope.launch {
            repeat(4) {
                delay(2500)
                if (userDisabledDirectUsbManually || rootTurboEngine.state.value.isRunning) return@launch
                val current = rootTurboManager.inspectEnvironment()
                if (!current.usbCablePlugged) return@launch
                if (current.usbDirectNcmActive) {
                    _rootStatus.value = current
                    return@launch
                }
                val (ok, _) = rootTurboManager.enableDirectUsbNcmLink(isPrimaryEndpoint = false)
                if (ok) {
                    _localIps.value = NetworkUtils.getLocalIpv4Addresses()
                    val refreshed = rootTurboManager.inspectEnvironment()
                    _rootStatus.value = refreshed
                    discoveryManager.triggerImmediateScan()
                    connectManualPeer("192.168.77.1", _settings.value.port) { _, _ -> }
                    _usbPeerReachable.value = rootTurboEngine.queryReceiverFreeSpaceBytes("192.168.77.1") != null
                    return@launch
                }
            }
        }
    }

    private fun scheduleUsbPeerProbe(peerIp: String) {
        usbAutoRetryJob?.cancel()
        usbAutoRetryJob = viewModelScope.launch {
            repeat(5) {
                delay(2500)
                if (rootTurboEngine.state.value.isRunning) return@launch
                if (!_rootStatus.value.usbDirectNcmActive) return@launch
                connectManualPeer(peerIp, _settings.value.port) { _, _ -> }
                val reachable = rootTurboEngine.queryReceiverFreeSpaceBytes(peerIp) != null
                if (reachable) {
                    _usbPeerReachable.value = true
                    discoveryManager.triggerImmediateScan()
                    return@launch
                }
            }
        }
    }

    fun toggleDirectUsbNcm(enable: Boolean, isPrimaryEndpoint: Boolean = true) {
        viewModelScope.launch {
            userDisabledDirectUsbManually = !enable
            usbAutoRetryJob?.cancel()
            _isCheckingRoot.value = true
            val (ok, msg) = if (enable) {
                rootTurboManager.enableDirectUsbNcmLink(isPrimaryEndpoint)
            } else {
                _usbPeerReachable.value = false
                rootTurboManager.disableDirectUsbNcmLink()
            }
            _localIps.value = NetworkUtils.getLocalIpv4Addresses()
            if (ok && enable) {
                discoveryManager.triggerImmediateScan()
                val peerIp = if (isPrimaryEndpoint) "192.168.77.2" else "192.168.77.1"
                delay(350)
                connectManualPeer(peerIp, _settings.value.port) { _, _ -> }
                _usbPeerReachable.value = rootTurboEngine.queryReceiverFreeSpaceBytes(peerIp) != null
            }
            val status = rootTurboManager.inspectEnvironment()
            _rootStatus.value = status
            _usbCablePlugged.value = status.usbCablePlugged || rootTurboManager.detectAndroidUsbPlugged()
            _isCheckingRoot.value = false
            emitMessage(msg)
        }
    }

    fun refreshRootDiagnostics() {
        autoConnectRootEnvironment(userTriggered = false)
    }

    fun toggleUsbTethering(enable: Boolean) {
        viewModelScope.launch {
            _isCheckingRoot.value = true
            val (ok, msg) = rootTurboManager.setUsbTetheringEnabled(enable)
            _localIps.value = NetworkUtils.getLocalIpv4Addresses()
            if (ok) {
                discoveryManager.triggerImmediateScan()
            }
            val status = rootTurboManager.inspectEnvironment()
            _rootStatus.value = status
            _usbCablePlugged.value = status.usbCablePlugged || rootTurboManager.detectAndroidUsbPlugged()
            _isCheckingRoot.value = false
            emitMessage(msg)
        }
    }

    fun estimatePreCloneSizeAndSpace(targetIp: String, options: RootCloneOptions) {
        viewModelScope.launch {
            _isCalculatingCloneSize.value = true
            val receiverFree = if (targetIp.isNotBlank()) {
                rootTurboEngine.queryReceiverFreeSpaceBytes(targetIp)
            } else null
            val breakdown = rootTurboManager.estimateCloneSizeBreakdown(
                options = options,
                receiverFreeSpaceBytes = receiverFree,
                receiverIpChecked = targetIp.trim().takeIf { it.isNotEmpty() }
            )
            _cloneSizeBreakdown.value = breakdown
            _isCalculatingCloneSize.value = false
            val totalStr = NetworkUtils.formatBytes(breakdown.totalSelectedBytes)
            val spaceMsg = if (receiverFree != null) {
                " • Receiver Free: ${NetworkUtils.formatBytes(receiverFree)}"
            } else ""
            emitMessage("Estimated Clone Size: $totalStr$spaceMsg")
        }
    }

    fun refreshLocalPulseRestoreStatus() {
        viewModelScope.launch {
            if (_rootStatus.value.isRootGranted) {
                _localPulseRestoreStatus.value = rootTurboManager.inspectLocalPulseRestoreFolder(
                    previousSummary = _localPulseRestoreStatus.value.lastRestoreSummary
                )
            }
        }
    }

    fun restoreFromLocalPulseFolder(
        restoreAndroidDataAndObb: Boolean = true,
        restoreWhatsAppMedia: Boolean = true,
        restoreUserFoldersToRoot: Boolean = true,
        installBackedUpApks: Boolean = true
    ) {
        viewModelScope.launch {
            _isRestoringLocalPulse.value = true
            val (ok, msg) = rootTurboManager.restoreFromLocalPulseFolder(
                restoreAndroidDataAndObb = restoreAndroidDataAndObb,
                restoreWhatsAppMedia = restoreWhatsAppMedia,
                restoreUserFoldersToRoot = restoreUserFoldersToRoot,
                installBackedUpApks = installBackedUpApks
            )
            _localPulseRestoreStatus.value = rootTurboManager.inspectLocalPulseRestoreFolder(
                previousSummary = msg
            )
            _isRestoringLocalPulse.value = false
            emitMessage(if (ok) msg else "Restore warning: $msg")
        }
    }

    fun repairRestoredStoragePermissions() {
        if (_isRepairingStoragePermissions.value) return
        viewModelScope.launch {
            _isRepairingStoragePermissions.value = true
            emitMessage("Repairing storage FUSE permissions (2770/0660), app UIDs & SELinux...")
            val (ok, msg) = rootTurboManager.repairInternalStoragePermissions(
                relativePaths = emptyList(),
                baseRoot = "/data/media/0"
            )
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                rootTurboManager.scanRestoredPathsWithMediaStore(
                    listOf(
                        "/storage/emulated/0/SwiftBackup",
                        "/storage/emulated/0/Android/media/com.whatsapp",
                        "/storage/emulated/0/Android/media/com.whatsapp.w4b",
                        "/storage/emulated/0/WhatsApp",
                        "/storage/emulated/0/WhatsApp Business",
                        "/storage/emulated/0/LocalPulse",
                        "/storage/emulated/0/Download/LocalPulse"
                    )
                )
            }
            _isRepairingStoragePermissions.value = false
            emitMessage(if (ok) msg else "Permission repair error: $msg")
        }
    }

    fun verifyCloneIntegrityReport() {
        viewModelScope.launch {
            _isVerifyingClone.value = true
            val st = rootTurboEngine.state.value
            val report = rootTurboManager.verifyLocalPulseCloneIntegrity(
                expectedFiles = st.totalFilesToTransfer,
                streamedBytes = st.bytesTransferred,
                completedApps = st.completedAppsCount,
                expectedApps = st.totalAppsCount
            )
            _cloneVerificationReport.value = report
            _isVerifyingClone.value = false
            emitMessage(report.statusSummary)
        }
    }

    fun scanStorageCleanupBeforeClone() {
        viewModelScope.launch {
            _isScanningStorageCleanup.value = true
            val res = rootTurboManager.scanStorageCleanupCandidates()
            _storageCleanupScanResult.value = res
            _isScanningStorageCleanup.value = false
            emitMessage(
                if (res.items.isEmpty()) {
                    "Storage looks clean — no large junk, caches, or duplicate files found"
                } else {
                    "Found ${res.items.size} cleanable item(s) (${NetworkUtils.formatBytes(res.totalReclaimableBytes)})"
                }
            )
        }
    }

    fun deleteSelectedCleanupItems(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            _isCleaningStorage.value = true
            val (deletedCount, freedBytes) = rootTurboManager.deleteStorageCleanupItems(paths)
            val updated = rootTurboManager.scanStorageCleanupCandidates()
            _storageCleanupScanResult.value = updated
            _isCleaningStorage.value = false
            emitMessage("Cleaned $deletedCount item(s) — freed ${NetworkUtils.formatBytes(freedBytes)}")
        }
    }

    fun applyKernelTurbo() {
        viewModelScope.launch {
            _isCheckingRoot.value = true
            val (ok, msg) = rootTurboManager.applyKernelTurbo()
            if (ok) {
                settingsStore.updateRootTurboEnabled(true)
                TlsCertManager.rootTurboEnabled = true
            }
            _localIps.value = NetworkUtils.getLocalIpv4Addresses()
            _rootStatus.value = rootTurboManager.inspectEnvironment()
            _isCheckingRoot.value = false
            emitMessage(msg)
        }
    }

    fun toggleRootReceiver() {
        if (rootTurboEngine.state.value.isReceiverArmed) {
            userStoppedReceiverManually = true
            rootTurboEngine.stopReceiver()
            emitMessage("Root Turbo receiver stopped")
        } else {
            userStoppedReceiverManually = false
            rootTurboEngine.startReceiver()
            emitMessage("Root Turbo receiver armed on TCP port ${RootTurboStreamEngine.ROOT_TURBO_PORT}")
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch {
            _isLoadingInstalledApps.value = true
            _installedApps.value = rootTurboManager.listInstalledUserApps()
            _isLoadingInstalledApps.value = false
        }
    }

    fun updateUseRootInNormalMode(enabled: Boolean) = viewModelScope.launch {
        if (enabled) {
            _isCheckingRoot.value = true
            val status = rootTurboManager.inspectEnvironment()
            _rootStatus.value = status
            _isCheckingRoot.value = false
            if (!status.isRootGranted) {
                settingsStore.updateUseRootInNormalMode(false)
                emitMessage("Root access (su) was not granted — Normal Mode uses standard Android APIs")
                return@launch
            }
            settingsStore.updateUseRootInNormalMode(true)
            emitMessage("Root method active in Normal Mode (zero-FUSE read/write + protected folders)")
        } else {
            settingsStore.updateUseRootInNormalMode(false)
            emitMessage("Normal Mode switched back to standard Android APIs")
        }
    }

    fun startRootCloneSend(targetIp: String, options: RootCloneOptions) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty()) {
            emitMessage("No 2nd phone detected yet — open LocalPulse on both phones and connect Wi-Fi or a USB-C cable")
            return
        }
        if (!options.hasAnythingSelected) {
            emitMessage("Select at least one data category, folder/file, or app to clone")
            return
        }
        rootTurboEngine.startCloneSend(
            targetIp = cleanIp,
            senderAlias = _settings.value.alias,
            options = options
        )
    }

    suspend fun listRemoteRootDirectory(
        peerIp: String,
        dirPath: String = "__AUTO__"
    ): Result<RemoteRootDirListing> =
        rootTurboEngine.listRemoteRootDirectory(peerIp, dirPath)

    fun startSelectivePullFromPeer(
        sourceIp: String,
        sourceAlias: String,
        selectedPaths: List<String>,
        restoreToLiveStorage: Boolean,
        skipExistingFiles: Boolean,
        compressData: Boolean
    ) {
        if (!_rootStatus.value.isRootGranted) {
            emitMessage("Root access (su) is required on this primary phone for Root Selective Restore")
            return
        }
        val cleanIp = sourceIp.trim()
        if (cleanIp.isEmpty()) {
            emitMessage("No 2nd phone detected yet — open LocalPulse on both phones first")
            return
        }
        if (selectedPaths.isEmpty()) {
            emitMessage("Select at least one folder or file from the 2nd phone to restore")
            return
        }
        rootTurboEngine.startSelectivePullFromPeer(
            sourceIp = cleanIp,
            sourceAlias = sourceAlias.ifBlank { "2nd Phone" },
            selectedPaths = selectedPaths,
            restoreToLiveStorage = restoreToLiveStorage,
            skipExistingFiles = skipExistingFiles,
            compressData = compressData
        )
        emitMessage("Pulling & restoring ${selectedPaths.size} item(s) from ${sourceAlias.ifBlank { cleanIp }}...")
    }

    fun resumeRootCloneCheckpoint(cp: RootCloneCheckpoint) {
        rootTurboEngine.startCloneSend(
            targetIp = cp.targetIp,
            senderAlias = _settings.value.alias,
            options = RootCloneOptions(
                includeInternalStorage = cp.includeInternalStorage,
                includeAndroidDataAndObb = cp.includeAndroidDataAndObb,
                includeWhatsAppFull = cp.includeWhatsAppFull,
                selectedAppPackages = cp.selectedAppPackages,
                selectedPaths = cp.selectedPaths,
                skipExistingFiles = true,
                compressAppData = cp.compressAppData,
                parallelStreams = cp.parallelStreams,
                secondaryTargetIp = cp.secondaryTargetIp
            )
        )
        emitMessage("Resuming interrupted clone (skipping existing files)...")
    }

    fun discardRootCloneCheckpoint() {
        rootTurboEngine.clearCheckpoint()
        emitMessage("Cleared interrupted clone checkpoint")
    }

    fun cancelRootTurboTransfer() {
        rootTurboEngine.cancelActiveTransfer()
        emitMessage("Root Turbo transfer cancelled")
    }

    fun pauseRootTurboTransfer() {
        rootTurboEngine.pauseActiveTransfer()
        emitMessage("Root Turbo Clone paused")
    }

    fun resumeRootTurboTransfer() {
        rootTurboEngine.resumeActiveTransfer()
        emitMessage("Resuming Root Turbo Clone...")
    }

    fun runDeltaDryRunPreview(targetIp: String, options: RootCloneOptions) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty()) {
            _deltaDryRunError.value = "No 2nd phone detected yet — connect Wi-Fi or USB cable first"
            emitMessage("No 2nd phone detected yet — open LocalPulse on both phones first")
            return
        }
        if (!options.hasAnythingSelected) {
            _deltaDryRunError.value = "Select at least one folder or category first"
            return
        }
        viewModelScope.launch {
            _isRunningDeltaDryRun.value = true
            _deltaDryRunError.value = null
            val res = rootTurboEngine.runDeltaDryRunPreview(
                targetIp = cleanIp,
                senderAlias = _settings.value.alias,
                options = options
            )
            res.fold(
                onSuccess = { report ->
                    _deltaDryRunReport.value = report
                    _deltaDryRunError.value = null
                },
                onFailure = { err ->
                    _deltaDryRunError.value = err.message ?: "Could not query index from $cleanIp — ensure Root Receiver is ready on 2nd phone"
                }
            )
            _isRunningDeltaDryRun.value = false
        }
    }

    fun clearDeltaDryRunReport() {
        _deltaDryRunReport.value = null
        _deltaDryRunError.value = null
    }

    fun runPostRestoreAppHealthCheck(
        packages: List<Pair<String, String>>,
        autoFix: Boolean = false
    ) {
        viewModelScope.launch {
            _isRunningAppHealthCheck.value = true
            val resolvedPackages = if (packages.isNotEmpty()) {
                packages
            } else {
                val fromBackups = _ssaidBackups.value.ifEmpty {
                    runCatching { appSsaidBackupManager.listAvailableBackups() }.getOrDefault(emptyList())
                }.map { it.packageName to it.label }
                if (fromBackups.isNotEmpty()) {
                    fromBackups
                } else {
                    _ssaidInstalledApps.value.ifEmpty {
                        runCatching { appSsaidBackupManager.listInstalledAppsWithSsaid() }.getOrDefault(emptyList())
                    }.map { it.packageName to it.label }
                }
            }
            if (resolvedPackages.isEmpty()) {
                _isRunningAppHealthCheck.value = false
                emitMessage("No restored or installed apps found to verify")
                return@launch
            }
            val items = runCatching {
                appSsaidBackupManager.runPostRestoreHealthCheck(resolvedPackages, autoFix = autoFix)
            }.getOrDefault(emptyList())
            _appRestoreHealthItems.value = items
            _isRunningAppHealthCheck.value = false
            if (autoFix) {
                val fixed = items.count { it.status == com.example.root.AppHealthStatus.FIXED }
                val healthy = items.count { it.status == com.example.root.AppHealthStatus.HEALTHY }
                emitMessage("Health check complete: $healthy healthy, $fixed repaired")
            }
        }
    }

    // --- Separate Root App Backup & Restore (Same SSAID) ---

    fun loadSsaidInstalledApps() {
        viewModelScope.launch {
            _isLoadingSsaidApps.value = true
            _ssaidInstalledApps.value = appSsaidBackupManager.listInstalledAppsWithSsaid()
            _isLoadingSsaidApps.value = false
        }
    }

    fun loadSsaidBackups() {
        viewModelScope.launch {
            _isLoadingSsaidBackups.value = true
            _ssaidBackups.value = appSsaidBackupManager.listAvailableBackups()
            _isLoadingSsaidBackups.value = false
        }
    }

    fun ensureDirectAppStreamReceiverArmed() {
        if (!directAppStreamState.value.isReceiverArmed) {
            directAppStreamEngine.startReceiver { receivedPackages, autoRestore, deleteAfterRestore, senderAlias ->
                viewModelScope.launch {
                    val freshBackups = appSsaidBackupManager.listAvailableBackups()
                    _ssaidBackups.value = freshBackups
                    emitMessage(
                        if (autoRestore) {
                            "Received ${receivedPackages.size} app(s) from $senderAlias — auto-restoring..."
                        } else {
                            "Received ${receivedPackages.size} app backup(s) from $senderAlias in Restore tab"
                        }
                    )
                    if (autoRestore && receivedPackages.isNotEmpty()) {
                        val pkgSet = receivedPackages.toSet()
                        val toRestore = freshBackups.filter { pkgSet.contains(it.packageName) }
                        if (toRestore.isNotEmpty()) {
                            startAppSsaidRestore(
                                backups = toRestore,
                                options = AppSsaidRestoreOptions(
                                    restoreApk = true,
                                    restoreUserData = true,
                                    restoreExternalDataAndObb = true,
                                    restoreSsaid = true
                                ),
                                deleteLocalCopyAfterRestore = deleteAfterRestore
                            )
                        }
                    }
                }
            }
        }
    }

    fun toggleDirectAppStreamReceiver() {
        if (directAppStreamState.value.isReceiverArmed) {
            directAppStreamEngine.stopReceiver()
            emitMessage("Direct App Stream receiver stopped")
        } else {
            ensureDirectAppStreamReceiverArmed()
            emitMessage("Direct App Stream receiver listening on Port ${DirectAppStreamEngine.DIRECT_APP_STREAM_PORT}")
        }
    }

    fun startZeroTempDirectAppStream(
        targetIp: String,
        peerLabel: String,
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions,
        autoRestoreOnReceiver: Boolean
    ) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty()) {
            emitMessage("Select your 2nd phone or enter its IP first")
            return
        }
        if (apps.isEmpty()) return
        val autoSecIp = _rootAutoConnectState.value.secondaryIp
            .takeIf { it.isNotBlank() && it != cleanIp }
            .orEmpty()
        directAppStreamEngine.startDirectStreamSend(
            targetIp = cleanIp,
            peerLabel = peerLabel.ifBlank { cleanIp },
            senderAlias = _settings.value.alias,
            apps = apps,
            options = options,
            autoRestoreOnReceiver = autoRestoreOnReceiver,
            secondaryIp = autoSecIp
        ) { _, summary ->
            emitMessage(summary)
        }
    }

    fun fetchRemoteAppBackupsFromPeer(peerIp: String) {
        val cleanIp = peerIp.trim()
        if (cleanIp.isEmpty()) {
            emitMessage("Enter your 2nd phone's IP or select a peer first")
            return
        }
        viewModelScope.launch {
            _isLoadingRemotePeerBackups.value = true
            val result = directAppStreamEngine.fetchRemoteBackups(cleanIp)
            _isLoadingRemotePeerBackups.value = false
            result.onSuccess { list ->
                _remotePeerBackups.value = list
                _remotePeerBackupsSourceIp.value = cleanIp
                if (list.isEmpty()) {
                    emitMessage("Connected to $cleanIp — no app backups found in its /LocalPulse/AppBackups folder")
                } else {
                    emitMessage("Loaded ${list.size} app backup(s) from $cleanIp")
                }
            }.onFailure { err ->
                emitMessage("Could not load backups from $cleanIp: ${err.message ?: "ensure LocalPulse is open with Root on 2nd phone"}")
            }
        }
    }

    fun pullAndRestoreRemoteAppBackups(
        peerIp: String,
        peerLabel: String,
        selectedEntries: List<RemoteAppBackupEntry>,
        restoreOptions: AppSsaidRestoreOptions,
        deleteLocalCopyAfterRestore: Boolean
    ) {
        val cleanIp = peerIp.trim()
        if (cleanIp.isEmpty() || selectedEntries.isEmpty()) return
        val pkgNames = selectedEntries.map { it.packageName }
        val expectedBytes = selectedEntries.sumOf { it.totalBytes.coerceAtLeast(0L) }
        directAppStreamEngine.startPullBackupsFromPeer(
            peerIp = cleanIp,
            peerLabel = peerLabel.ifBlank { cleanIp },
            localAlias = _settings.value.alias,
            packageNames = pkgNames,
            expectedTotalBytes = expectedBytes,
            onPulledReady = { receivedPkgs ->
                viewModelScope.launch {
                    val freshBackups = appSsaidBackupManager.listAvailableBackups()
                    _ssaidBackups.value = freshBackups
                    val pkgSet = receivedPkgs.toSet()
                    val toRestore = freshBackups.filter { pkgSet.contains(it.packageName) }
                    if (toRestore.isNotEmpty()) {
                        startAppSsaidRestore(
                            backups = toRestore,
                            options = restoreOptions,
                            deleteLocalCopyAfterRestore = deleteLocalCopyAfterRestore
                        )
                    }
                }
            },
            onFinished = { ok, summary ->
                if (!ok) emitMessage(summary)
            }
        )
    }

    fun pushSavedBackupsAndRestoreOnPeer(
        targetIp: String,
        peerLabel: String,
        backups: List<AppSsaidBackupRecord>,
        autoRestoreOnReceiver: Boolean,
        deleteAfterRestoreOnReceiver: Boolean
    ) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty()) {
            emitMessage("Enter Main Phone's IP or select a peer first")
            return
        }
        if (backups.isEmpty()) return
        directAppStreamEngine.startPushSavedBackupsToPeer(
            targetIp = cleanIp,
            peerLabel = peerLabel.ifBlank { cleanIp },
            senderAlias = _settings.value.alias,
            backups = backups,
            autoRestoreOnReceiver = autoRestoreOnReceiver,
            deleteAfterRestoreOnReceiver = deleteAfterRestoreOnReceiver
        ) { _, summary ->
            emitMessage(summary)
        }
    }

    fun cancelDirectAppStream() {
        directAppStreamEngine.cancelActiveStream()
        emitMessage("Direct app stream cancelled")
    }

    fun pauseDirectAppStream() {
        directAppStreamEngine.pauseActiveStream()
        emitMessage("Direct app stream paused")
    }

    fun resumeDirectAppStream() {
        directAppStreamEngine.resumeActiveStream()
        emitMessage("Resuming direct app stream...")
    }

    fun startAppSsaidBackup(
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions
    ) {
        if (apps.isEmpty()) return
        appSsaidBackupManager.startBackup(apps, options) { _, summary ->
            emitMessage(summary)
            loadSsaidBackups()
            loadSsaidInstalledApps()
        }
    }

    /**
     * Backs up selected apps (APKs + /data/data + Android/data + Android/obb + Android/media + SSAID)
     * and immediately streams those selective app backup packages straight to the chosen 2nd phone
     * (preserving `AppBackups/<packageName>/...` so the 2nd phone's App Backup tab detects them automatically).
     */
    fun startAppSsaidBackupAndSend(
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions,
        targetDevice: DiscoveredDevice?
    ) {
        if (apps.isEmpty()) return
        appSsaidBackupManager.startBackup(apps, options) { ok, summary ->
            loadSsaidBackups()
            loadSsaidInstalledApps()
            val dirs = apps.map { appSsaidBackupManager.getAppBackupDirectoryForPackage(it.packageName) }
            if (targetDevice != null) {
                sendAppBackupDirectoriesToDevice(dirs, targetDevice, summary)
            } else {
                queueAppBackupDirectoriesForSend(dirs, if (ok) "$summary — pick your 2nd phone to send" else summary)
            }
        }
    }

    fun sendSelectedSsaidBackupsToDevice(
        backups: List<AppSsaidBackupRecord>,
        targetDevice: DiscoveredDevice?
    ) {
        val dirs = if (backups.isNotEmpty()) {
            backups.map { File(rootTurboManager.toEmulatedStoragePath(it.backupDirPath)) }
        } else {
            listOf(appSsaidBackupManager.getAppBackupsDirectory())
        }
        if (targetDevice != null) {
            sendAppBackupDirectoriesToDevice(
                dirs = dirs,
                targetDevice = targetDevice,
                prefixMessage = "Sending ${if (backups.isNotEmpty()) "${backups.size} app backup(s)" else "AppBackups"} to ${targetDevice.alias}..."
            )
        } else {
            queueAppBackupDirectoriesForSend(dirs, "Queued app backup(s) — pick your 2nd phone to send")
        }
    }

    private suspend fun resolveAppBackupItems(dirs: List<File>): List<SelectedTransferItem> {
        val rawItems = fileResolver.resolveLocalEntries(
            entries = dirs,
            maxFiles = 10_000,
            useRootFallback = true
        )
        return rawItems.map { item ->
            val rel = item.relativePath?.trimStart('/').orEmpty()
            val normalizedRel = when {
                rel.startsWith("AppBackups/", ignoreCase = true) -> rel
                rel.isNotBlank() -> "AppBackups/$rel"
                else -> "AppBackups/${item.fileName}"
            }
            item.copy(relativePath = normalizedRel)
        }
    }

    private fun sendAppBackupDirectoriesToDevice(
        dirs: List<File>,
        targetDevice: DiscoveredDevice,
        prefixMessage: String
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val items = resolveAppBackupItems(dirs)
            _isResolvingSelection.value = false
            if (items.isEmpty()) {
                emitMessage("No backup files found to send to ${targetDevice.alias}")
                return@launch
            }
            _selectedItems.value = items
            _navigateToSendTab.value = true
            emitMessage("$prefixMessage (${items.size} file(s) → ${targetDevice.alias})")
            startUploadJob(targetDevice, items, pin = null, existingSessionId = null)
        }
    }

    private fun queueAppBackupDirectoriesForSend(
        dirs: List<File>,
        message: String
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _isResolvingSelection.value = true
            val items = resolveAppBackupItems(dirs)
            _isResolvingSelection.value = false
            if (items.isEmpty()) {
                emitMessage("No backup files found in /LocalPulse/AppBackups")
                return@launch
            }
            _selectedItems.value = items
            _navigateToSendTab.value = true
            emitMessage(message)
        }
    }

    fun startAppSsaidRestore(
        backups: List<AppSsaidBackupRecord>,
        options: AppSsaidRestoreOptions,
        deleteLocalCopyAfterRestore: Boolean = false
    ) {
        if (backups.isEmpty()) return
        var succeededPackages: List<String> = emptyList()
        appSsaidBackupManager.startRestore(
            backups = backups,
            options = options,
            onSucceededPackages = { succeededPackages = it }
        ) { ok, summary ->
            if (deleteLocalCopyAfterRestore && succeededPackages.isNotEmpty()) {
                val toDelete = succeededPackages
                viewModelScope.launch {
                    toDelete.forEach { pkg -> runCatching { appSsaidBackupManager.deleteBackup(pkg) } }
                    loadSsaidBackups()
                    loadSsaidInstalledApps()
                    val note = if (ok) {
                        "$summary (cleaned up temp backup on this phone)"
                    } else {
                        "$summary (kept failed app backup(s) for retry)"
                    }
                    emitMessage(note)
                }
            } else {
                emitMessage(summary)
                loadSsaidInstalledApps()
            }
        }
    }

    fun cancelAppSsaidJob() {
        appSsaidBackupManager.cancelActiveJob()
        emitMessage("App backup/restore cancelled")
    }

    fun deleteAppSsaidBackup(packageName: String) {
        viewModelScope.launch {
            val ok = appSsaidBackupManager.deleteBackup(packageName)
            if (ok) {
                loadSsaidBackups()
                loadSsaidInstalledApps()
                emitMessage("Deleted backup for $packageName")
            } else {
                emitMessage("Could not delete backup for $packageName")
            }
        }
    }

    fun queueSsaidBackupsToSend() {
        queueAppBackupDirectoriesForSend(
            dirs = listOf(appSsaidBackupManager.getAppBackupsDirectory()),
            message = "Queued AppBackups folder — pick your 2nd phone to send"
        )
    }

    fun rebootDeviceForSsaid() {
        viewModelScope.launch {
            emitMessage("Rebooting device to apply restored SSAIDs...")
            appSsaidBackupManager.rebootDevice()
        }
    }

    // --- External USB SSD / Pendrive Zero-FUSE Backup & Selective Restore ---

    fun refreshUsbBackupDrives() {
        viewModelScope.launch {
            _isScanningUsbDrives.value = true
            val drives = externalUsbBackupEngine.detectConnectedUsbDrives()
            _usbBackupDrives.value = drives
            val currentSel = _selectedUsbBackupDrive.value
            val nextSel = drives.firstOrNull { it.id == currentSel?.id } ?: drives.firstOrNull()
            _selectedUsbBackupDrive.value = nextSel
            _isScanningUsbDrives.value = false
            if (nextSel != null) {
                scanUsbSnapshotsForDrive(nextSel)
            } else {
                _usbBackupSnapshots.value = emptyList()
            }
        }
    }

    fun selectUsbBackupDrive(drive: ExternalUsbDrive) {
        _selectedUsbBackupDrive.value = drive
        scanUsbSnapshotsForDrive(drive)
    }

    fun scanSnapshotsOnSelectedUsbDrive() {
        val drive = _selectedUsbBackupDrive.value ?: return
        scanUsbSnapshotsForDrive(drive)
    }

    private fun scanUsbSnapshotsForDrive(drive: ExternalUsbDrive) {
        viewModelScope.launch {
            _isScanningUsbSnapshots.value = true
            _usbBackupSnapshots.value = externalUsbBackupEngine.scanSnapshotsOnDrive(drive)
            _isScanningUsbSnapshots.value = false
        }
    }

    fun ejectUsbBackupDrive(drive: ExternalUsbDrive) {
        viewModelScope.launch {
            val (ok, msg) = externalUsbBackupEngine.safeEjectDrive(drive)
            emitMessage(msg)
            if (ok) {
                refreshUsbBackupDrives()
            }
        }
    }

    fun startExternalUsbBackup(drive: ExternalUsbDrive, options: ExternalUsbCloneOptions) {
        externalUsbBackupEngine.startBackupToUsb(
            drive = drive,
            deviceName = _settings.value.alias.ifBlank { NetworkUtils.getDeviceModel() },
            options = options
        ) { _, summary ->
            emitMessage(summary)
            refreshUsbBackupDrives()
        }
    }

    fun startExternalUsbSelectiveRestore(drive: ExternalUsbDrive, selection: ExternalUsbRestoreSelection) {
        externalUsbBackupEngine.startSelectiveRestoreFromUsb(
            drive = drive,
            selection = selection
        ) { _, summary ->
            emitMessage(summary)
            loadSsaidInstalledApps()
        }
    }

    fun cancelExternalUsbTransfer() {
        externalUsbBackupEngine.cancelActiveTransfer()
        emitMessage("USB SSD transfer cancelled")
    }

    fun startAppSsaidBackupToUsbDrive(
        drive: ExternalUsbDrive,
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions
    ) {
        if (apps.isEmpty()) return
        val safeDevice = NetworkUtils.getDeviceModel().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "Phone" }
        val usbAppsDir = "${drive.mountPath.trimEnd('/')}/${ExternalUsbBackupEngine.BACKUPS_FOLDER_NAME}/$safeDevice/apps"
        appSsaidBackupManager.startBackup(
            apps = apps,
            options = options,
            customBackupRoot = usbAppsDir
        ) { _, summary ->
            emitMessage(summary)
            scanUsbSnapshotsForDrive(drive)
        }
    }

    fun updateThemeMode(mode: ThemeMode) = viewModelScope.launch {
        settingsStore.updateThemeMode(mode)
    }

    fun updateColorPalette(preset: ColorPalettePreset) = viewModelScope.launch {
        settingsStore.updateColorPalette(preset)
        emitMessage("Switched palette to ${preset.displayName}")
    }

    fun updateExcludeRulesEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateExcludeRulesEnabled(enabled)
        emitMessage(
            if (enabled) ".pulseignore exclude rules enabled"
            else ".pulseignore exclude rules paused — all folder files will be included"
        )
    }

    fun updateExcludePatterns(patterns: String) = viewModelScope.launch {
        val cleaned = ExcludePatternMatcher.formatPatterns(ExcludePatternMatcher.parsePatterns(patterns))
        settingsStore.updateExcludePatterns(cleaned)
        val count = ExcludePatternMatcher.parsePatterns(cleaned).size
        emitMessage("Saved $count .pulseignore exclude rule(s)")
    }

    fun toggleTrustedPeer(fingerprint: String, alias: String) = viewModelScope.launch {
        val trusted = settingsStore.toggleTrustedFingerprint(fingerprint)
        emitMessage(
            if (trusted) "Pinned $alias as Trusted — auto-accept enabled"
            else "Removed $alias from Trusted Devices"
        )
    }

    fun clearTrustedPeers() = viewModelScope.launch {
        settingsStore.clearTrustedFingerprints()
        emitMessage("Cleared all Trusted Devices")
    }

    fun updateThermalGuardEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.updateThermalGuardEnabled(enabled)
        if (!enabled) _thermalPausedBanner.value = null
        emitMessage(
            if (enabled) "Thermal Guard ON (auto-pauses at ${_settings.value.thermalPauseTempC}°C)"
            else "Thermal Guard disabled"
        )
    }

    fun updateThermalPauseTempC(tempC: Int) = viewModelScope.launch {
        settingsStore.updateThermalPauseTempC(tempC)
        deviceHealthMonitor.updateThermalThreshold(tempC)
    }

    fun dismissThermalBanner() {
        _thermalPausedBanner.value = null
    }

    fun pauseActiveForegroundJob(): Boolean {
        val send = _activeSendSession.value
        val sendActive = send != null && (send.status == SessionStatus.ACTIVE || send.status == SessionStatus.RETRYING)
        val rt = rootTurboTransferState.value
        val rtActive = rt.isRunning && rt.isSending && !rt.isPaused
        val appStream = directAppStreamState.value
        val appActive = appStream.isRunning && !appStream.isPaused
        val extStatus = externalCopyState.value.status
        val extActive = extStatus == ExternalCopyStatus.COPYING || extStatus == ExternalCopyStatus.SCANNING || extStatus == ExternalCopyStatus.VERIFYING
        return when {
            sendActive -> {
                pauseActiveSend()
                emitMessage("Transfer paused from notification — checkpoint saved")
                true
            }
            rtActive -> {
                pauseRootTurboTransfer()
                true
            }
            appActive -> {
                pauseDirectAppStream()
                true
            }
            extActive -> {
                pauseExternalDriveCopy()
                emitMessage("USB drive copy paused — checkpoint saved")
                true
            }
            else -> {
                cancelActiveForegroundJob()
                false
            }
        }
    }

    fun resumeActiveForegroundJob() {
        val send = _activeSendSession.value
        if (send != null && send.status == SessionStatus.PAUSED) {
            resumeActiveSend()
            emitMessage("Resuming paused transfer from notification...")
            return
        }
        val rt = rootTurboTransferState.value
        if (rt.isRunning && rt.isPaused) {
            resumeRootTurboTransfer()
            return
        }
        val appStream = directAppStreamState.value
        if (appStream.isRunning && appStream.isPaused) {
            resumeDirectAppStream()
            return
        }
        val cp = pendingRootCloneCheckpoint.value
        if (cp != null && !rt.isRunning) {
            resumeRootCloneCheckpoint(cp)
            return
        }
        val extStatus = externalCopyState.value.status
        if (extStatus == ExternalCopyStatus.PAUSED) {
            val vol = externalVolumes.value.firstOrNull()
            if (vol != null) {
                emitMessage("Open USB Copy panel to resume external drive transfer")
            }
        }
    }

    fun cancelActiveForegroundJob() {
        val send = _activeSendSession.value
        if (send != null && (send.status == SessionStatus.ACTIVE || send.status == SessionStatus.PREPARING || send.status == SessionStatus.WAITING_APPROVAL || send.status == SessionStatus.RETRYING || send.status == SessionStatus.PAUSED)) {
            cancelActiveSend()
        }
        _activeReceiveSession.value?.let { recv ->
            if (recv.status == SessionStatus.ACTIVE || recv.status == SessionStatus.PREPARING || recv.status == SessionStatus.WAITING_APPROVAL) {
                cancelActiveReceive(recv.sessionId)
            }
        }
        if (rootTurboTransferState.value.isRunning) cancelRootTurboTransfer()
        if (directAppStreamState.value.isRunning) cancelDirectAppStream()
        if (appSsaidJobState.value.isRunning) cancelAppSsaidJob()
        if (usbBackupTransferState.value.isRunning) cancelExternalUsbTransfer()
        val extStatus = externalCopyState.value.status
        if (extStatus == ExternalCopyStatus.SCANNING || extStatus == ExternalCopyStatus.COPYING || extStatus == ExternalCopyStatus.VERIFYING) {
            cancelExternalDriveCopy()
        }
    }

    private fun observeAllEnginesAndThermalGuard() {
        // Sync USB speed into DeviceHealthMonitor whenever rootStatus or usbCablePlugged changes
        viewModelScope.launch {
            combine(_rootStatus, _usbCablePlugged) { rs, plugged -> rs to plugged }.collect { (rs, plugged) ->
                privilegedBridgeManager.updateRootFlag(rs.isRootGranted)
                deviceHealthMonitor.updateUsbLinkInfo(
                    usbPlugged = plugged || rs.usbCablePlugged,
                    negotiatedLabel = rs.usbNegotiatedSpeedLabel,
                    isSuperSpeed = rs.usbIsSuperSpeed,
                    hasUsbTetherIp = !rs.usbTetherIp.isNullOrBlank()
                )
            }
        }

        // Keep unified ActiveJobBanner & Foreground Service synced for ALL background engines
        viewModelScope.launch {
            rootTurboTransferState.collect { st ->
                syncForegroundService()
                if (!st.isRunning && st.phase == com.example.root.RootClonePhase.COMPLETED) {
                    refreshSwitchReadiness()
                }
            }
        }
        viewModelScope.launch {
            directAppStreamState.collect { syncForegroundService() }
        }
        viewModelScope.launch {
            appSsaidJobState.collect { syncForegroundService() }
        }
        viewModelScope.launch {
            usbBackupTransferState.collect { syncForegroundService() }
        }
        viewModelScope.launch {
            externalCopyState.collect { syncForegroundService() }
        }

        // Thermal Guard: auto-pause pausable jobs or alert if battery temp hits configured threshold
        viewModelScope.launch {
            deviceHealth.collect { h ->
                val s = _settings.value
                val banner = _activeJobBanner.value
                if (!s.thermalGuardEnabled || h.batteryTempC <= 0f) return@collect

                if (h.batteryTempC >= s.thermalPauseTempC.toFloat() && banner != null) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastThermalWarnElapsedMs >= 20_000L) {
                        lastThermalWarnElapsedMs = now
                        val tempStr = String.format(java.util.Locale.US, "%.1f°C", h.batteryTempC)
                        if (banner.canPause) {
                            pauseActiveForegroundJob()
                            val msg = "Thermal Guard paused transfer at $tempStr (limit ${s.thermalPauseTempC}°C) — tap Resume when cool"
                            _thermalPausedBanner.value = msg
                            TransferDiagnosticLog.log("THERMAL", msg, isError = true)
                            emitMessage(msg)
                        } else {
                            val msg = "High battery temperature ($tempStr) during ${banner.title} — consider letting device cool"
                            _thermalPausedBanner.value = msg
                            TransferDiagnosticLog.log("THERMAL", msg)
                            emitMessage(msg)
                        }
                    }
                } else if (_thermalPausedBanner.value != null && h.batteryTempC <= (s.thermalPauseTempC - 3).toFloat()) {
                    _thermalPausedBanner.value = null
                    emitMessage("Device cooled to ${String.format(java.util.Locale.US, "%.1f°C", h.batteryTempC)} — safe to resume")
                }
            }
        }
    }

    private fun buildActiveJobBanner(): ActiveJobBanner? {
        val send = _activeSendSession.value
        val recv = _activeReceiveSession.value
        val runningLan = listOfNotNull(send, recv).firstOrNull {
            it.status == SessionStatus.ACTIVE ||
                it.status == SessionStatus.PREPARING ||
                it.status == SessionStatus.RETRYING ||
                it.status == SessionStatus.WAITING_APPROVAL ||
                it.status == SessionStatus.PAUSED
        }
        if (runningLan != null) {
            val isSend = runningLan.direction == com.example.model.TransferDirection.SEND
            val isPaused = runningLan.status == SessionStatus.PAUSED
            val activeFiles = runningLan.files.filter {
                it.status == com.example.model.FileTransferStatus.TRANSFERRING ||
                    it.status == com.example.model.FileTransferStatus.FINALIZING ||
                    it.status == com.example.model.FileTransferStatus.HASHING ||
                    it.status == com.example.model.FileTransferStatus.RETRYING
            }
            val activeLabel = when {
                activeFiles.size > 1 -> "${activeFiles.size} files (${activeFiles.first().fileName}…)"
                activeFiles.size == 1 -> activeFiles.first().relativePath ?: activeFiles.first().fileName
                else -> null
            }
            val linkLabel = TlsCertManager.classifyPeerLinkLabel(runningLan.peerIp)
            return ActiveJobBanner(
                title = "${if (isSend) (if (isPaused) "Paused Send to" else "Sending to") else "Receiving from"} ${runningLan.peerAlias}",
                detail = runningLan.statusBanner,
                currentFileName = activeLabel,
                progressFraction = runningLan.progressFraction,
                transferredBytes = runningLan.transferredBytes,
                totalBytes = runningLan.totalBytes,
                bytesPerSecond = if (isPaused) 0L else runningLan.bytesPerSecond,
                completedItems = runningLan.completedCount,
                totalItems = runningLan.files.size,
                isSending = isSend,
                canPause = isSend && !isPaused,
                canResume = isSend && isPaused,
                isPaused = isPaused,
                activeLinkLabel = linkLabel,
                indeterminate = runningLan.status == SessionStatus.PREPARING || runningLan.status == SessionStatus.WAITING_APPROVAL,
                targetTab = if (isSend) ActiveJobTargetTab.SEND else ActiveJobTargetTab.RECEIVE
            )
        }

        val rt = rootTurboTransferState.value
        if (rt.isRunning) {
            val frac = when {
                rt.totalBytesToTransfer > 0L -> (rt.bytesTransferred.toDouble() / rt.totalBytesToTransfer.toDouble()).toFloat().coerceIn(0f, 1f)
                rt.totalFilesToTransfer > 0 -> (rt.completedFilesCount.toFloat() / rt.totalFilesToTransfer.toFloat()).coerceIn(0f, 1f)
                else -> 0f
            }
            val linkLabel = rt.multipathSummary.ifBlank {
                rt.primaryLinkLabel.takeIf { it.isNotBlank() }
            }
            return ActiveJobBanner(
                title = when {
                    rt.isPaused -> "Paused Root Turbo Clone"
                    rt.isSending -> "Root Turbo Clone"
                    else -> "Receiving Root Clone"
                },
                detail = if (rt.isPaused) "Paused by user — tap Resume" else rt.currentSectionLabel.ifBlank { rt.phase.name },
                currentFileName = rt.currentSectionLabel.takeIf { it.isNotBlank() },
                progressFraction = frac,
                transferredBytes = rt.bytesTransferred,
                totalBytes = rt.totalBytesToTransfer,
                bytesPerSecond = if (rt.isPaused) 0L else rt.bytesPerSecond,
                completedItems = rt.completedFilesCount,
                totalItems = rt.totalFilesToTransfer,
                isSending = rt.isSending,
                canPause = rt.isSending && !rt.isPaused,
                canResume = rt.isSending && rt.isPaused,
                isPaused = rt.isPaused,
                activeLinkLabel = linkLabel,
                indeterminate = rt.totalBytesToTransfer <= 0L && rt.totalFilesToTransfer <= 0,
                targetTab = ActiveJobTargetTab.ROOT
            )
        }

        val appStream = directAppStreamState.value
        if (appStream.isRunning) {
            return ActiveJobBanner(
                title = when {
                    appStream.isPaused -> "Paused App Stream"
                    appStream.isSending -> "Streaming Apps to ${appStream.peerLabel.ifBlank { "Peer" }}"
                    else -> "Receiving Apps + SSAID"
                },
                detail = if (appStream.isPaused) "Paused — tap Resume" else appStream.currentStage.ifBlank { appStream.currentAppName },
                currentFileName = appStream.currentAppName.takeIf { it.isNotBlank() },
                progressFraction = appStream.progressFraction,
                transferredBytes = appStream.bytesTransferred,
                totalBytes = appStream.expectedTotalBytes,
                bytesPerSecond = if (appStream.isPaused) 0L else appStream.bytesPerSecond,
                completedItems = appStream.completedApps,
                totalItems = appStream.totalApps,
                isSending = appStream.isSending,
                canPause = !appStream.isPaused,
                canResume = appStream.isPaused,
                isPaused = appStream.isPaused,
                activeLinkLabel = appStream.activePathsSummary.ifBlank { "${appStream.activeStreamsCount}× Direct Stream" },
                indeterminate = appStream.expectedTotalBytes <= 0L && appStream.totalApps <= 0,
                targetTab = ActiveJobTargetTab.ROOT
            )
        }

        val usbBackup = usbBackupTransferState.value
        if (usbBackup.isRunning) {
            return ActiveJobBanner(
                title = if (usbBackup.isRestoring) "USB SSD Restore" else "USB SSD Backup",
                detail = usbBackup.phaseLabel.ifBlank { usbBackup.currentItemLabel },
                currentFileName = usbBackup.currentItemLabel.takeIf { it.isNotBlank() },
                progressFraction = usbBackup.progressFraction,
                transferredBytes = usbBackup.bytesTransferred,
                totalBytes = usbBackup.totalBytes,
                bytesPerSecond = usbBackup.bytesPerSecond,
                completedItems = usbBackup.completedItems,
                totalItems = usbBackup.totalItems,
                isSending = !usbBackup.isRestoring,
                canPause = false,
                activeLinkLabel = "USB-C SSD Storage",
                indeterminate = usbBackup.totalBytes <= 0L && usbBackup.totalItems <= 0,
                targetTab = ActiveJobTargetTab.ROOT
            )
        }

        val appJob = appSsaidJobState.value
        if (appJob.isRunning) {
            return ActiveJobBanner(
                title = "App + SSAID ${appJob.operation.name.lowercase().replaceFirstChar { it.uppercase() }}",
                detail = appJob.statusMessage.ifBlank { appJob.currentAppName },
                currentFileName = appJob.currentAppName.takeIf { it.isNotBlank() },
                progressFraction = appJob.progressFraction,
                transferredBytes = appJob.bytesProcessed,
                totalBytes = appJob.expectedTotalBytes,
                bytesPerSecond = appJob.bytesPerSecond,
                completedItems = appJob.completedCount,
                totalItems = appJob.totalCount,
                isSending = appJob.operation == com.example.root.AppSsaidJobOperation.BACKUP,
                canPause = false,
                activeLinkLabel = "Local UFS Direct I/O",
                indeterminate = appJob.totalCount <= 0 && appJob.expectedTotalBytes <= 0L,
                targetTab = ActiveJobTargetTab.ROOT
            )
        }

        val ext = externalCopyState.value
        if (ext.status == ExternalCopyStatus.SCANNING ||
            ext.status == ExternalCopyStatus.COPYING ||
            ext.status == ExternalCopyStatus.VERIFYING
        ) {
            return ActiveJobBanner(
                title = "USB Copy • ${ext.driveLabel.ifBlank { "External Drive" }}",
                detail = ext.statusBanner,
                currentFileName = ext.currentFileName.takeIf { it.isNotBlank() },
                progressFraction = ext.progressFraction,
                transferredBytes = ext.transferredBytes,
                totalBytes = ext.totalBytes,
                bytesPerSecond = ext.bytesPerSecond,
                completedItems = ext.completedFiles,
                totalItems = ext.totalFiles,
                isSending = ext.direction == com.example.data.ExternalCopyDirection.PHONE_TO_DRIVE,
                canPause = true,
                activeLinkLabel = "External USB Drive",
                indeterminate = ext.status == ExternalCopyStatus.SCANNING,
                targetTab = ActiveJobTargetTab.TRANSFERS
            )
        }

        return null
    }

    private fun syncForegroundService() {
        val banner = buildActiveJobBanner()
        _activeJobBanner.value = banner

        if (banner != null) {
            val health = deviceHealth.value
            val tempSuffix = if (health.batteryTempC >= 39f) {
                " • ${String.format(java.util.Locale.US, "%.1f°C", health.batteryTempC)}"
            } else ""
            val detailWithTemp = listOfNotNull(
                banner.detail?.takeIf { it.isNotBlank() },
                tempSuffix.takeIf { it.isNotBlank() }?.removePrefix(" • ")?.let { "Battery $it" }
            ).joinToString(" • ").ifBlank { null }

            TransferForegroundService.startOrUpdate(
                context = appContext,
                progress = com.example.service.TransferNotificationProgress(
                    title = banner.title,
                    currentFileName = banner.currentFileName,
                    statusDetail = detailWithTemp,
                    transferredBytes = banner.transferredBytes,
                    totalBytes = banner.totalBytes,
                    bytesPerSecond = banner.bytesPerSecond,
                    completedFiles = banner.completedItems,
                    totalFiles = banner.totalItems,
                    isSending = banner.isSending,
                    canPause = banner.canPause,
                    canResume = banner.canResume,
                    activeLinkLabel = banner.activeLinkLabel,
                    indeterminate = banner.indeterminate,
                    targetTab = banner.targetTab.name
                ),
                forceUpdate = false
            )
        } else {
            lastForegroundStatus = null
            TransferForegroundService.stop(appContext)
        }
    }

    // --- Guided Phone Switch Wizard, 5 GHz Hotspot QR, Shizuku & Personal/System Migration ---

    fun refreshSwitchReadiness() {
        viewModelScope.launch(Dispatchers.IO) {
            privilegedBridgeManager.updateRootFlag(_rootStatus.value.isRootGranted)
            privilegedBridgeManager.refreshState()
            personalDataEngine.refreshCountsAndBundleStatus()
            systemStateManager.refreshStatus()
        }
    }

    fun grantPersonalPermissionsViaRoot() {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = personalDataEngine.tryGrantPersonalPermissionsViaRoot()
            val (counts, _) = personalDataEngine.refreshCountsAndBundleStatus()
            privilegedBridgeManager.refreshState()
            val allGranted = counts.hasContactsPermission &&
                counts.hasSmsPermission &&
                counts.hasCallLogPermission &&
                counts.hasCalendarPermission
            if (allGranted) {
                emitMessage("All Contacts, SMS, Call Logs & Calendar permissions granted via Root")
            } else if (ok) {
                emitMessage("Root applied appops — if SMS stays blocked, open App Info -> Allow restricted settings")
            } else {
                emitMessage("Root access not available — open App Info -> Allow restricted settings")
            }
        }
    }

    fun requestShizukuPermission() {
        val requested = privilegedBridgeManager.requestShizukuPermission()
        if (!requested) {
            emitMessage("Open the Shizuku app and start the service first")
        }
    }

    fun startLocalHotspot() {
        localHotspotManager.startLocalHotspot()
    }

    fun stopLocalHotspot() {
        localHotspotManager.stopLocalHotspot()
    }

    fun getHotspotQrUri(): String {
        return localHotspotManager.buildHotspotQrUri(
            port = server.boundPort.value,
            httpsEnabled = server.isHttpsActive.value,
            pin = _settings.value.pin
        )
    }

    fun createBatteryOptimizationIntent(): Intent =
        systemStateManager.createRequestIgnoreBatteryOptimizationsIntent()

    fun createDefaultSmsRoleIntent(): Intent? =
        personalDataEngine.createRequestDefaultSmsIntent()

    fun getKeystoreWarningsForSelectedApps(packages: List<Pair<String, String>>): List<KeystoreSensitiveAppWarning> =
        systemStateManager.classifyKeystoreSensitiveApps(packages)

    private fun maybeIngestReceivedSwitchArtifact(savedLocation: String, fileName: String) {
        val personalNames = setOf(
            PersonalDataMigrationEngine.CONTACTS_JSON,
            PersonalDataMigrationEngine.CONTACTS_VCF,
            PersonalDataMigrationEngine.SMS_JSON,
            PersonalDataMigrationEngine.CALL_LOGS_JSON,
            PersonalDataMigrationEngine.CALENDAR_JSON,
            PersonalDataMigrationEngine.META_JSON
        )
        val systemNames = setOf(
            SystemStateMigrationManager.WIFI_CONFIG_XML,
            SystemStateMigrationManager.WIFI_SUMMARY_JSON,
            SystemStateMigrationManager.SYSTEM_PREFS_JSON,
            SystemStateMigrationManager.WALLPAPER_HOME_PNG,
            SystemStateMigrationManager.WALLPAPER_LOCK_PNG,
            SystemStateMigrationManager.LAUNCHER_BACKUP_TAR
        )
        if (fileName !in personalNames && fileName !in systemNames) return

        viewModelScope.launch(Dispatchers.IO) {
            val destDir = if (fileName in personalNames) {
                personalDataEngine.getBackupDir()
            } else {
                systemStateManager.getSystemBackupDir()
            }
            destDir.mkdirs()
            val destFile = File(destDir, fileName)
            runCatching {
                val srcFile = File(savedLocation)
                if (srcFile.exists() && srcFile.isFile && srcFile.absolutePath != destFile.absolutePath) {
                    srcFile.copyTo(destFile, overwrite = true)
                    if (destFile.exists() && destFile.length() == srcFile.length()) {
                        srcFile.delete()
                        // Remove redundant Downloads/LocalPulse/PersonalBackup or Downloads/PersonalBackup folder
                        val parentDir = srcFile.parentFile
                        if (parentDir != null &&
                            (parentDir.name == "PersonalBackup" || parentDir.name == "SystemBackup") &&
                            parentDir.listFiles().isNullOrEmpty()
                        ) {
                            val grandParent = parentDir.parentFile
                            parentDir.delete()
                            if (grandParent != null &&
                                grandParent.name == "LocalPulse" &&
                                grandParent.listFiles().isNullOrEmpty()
                            ) {
                                grandParent.delete()
                            }
                        }
                    }
                } else if (savedLocation.startsWith("content://")) {
                    val uri = Uri.parse(savedLocation)
                    appContext.contentResolver.openInputStream(uri)?.use { inp ->
                        destFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                    if (destFile.exists() && destFile.length() > 0L) {
                        runCatching { appContext.contentResolver.delete(uri, null, null) }
                    }
                }
            }
            refreshSwitchReadiness()
        }
    }

    fun exportAndStartPhoneSwitchSend(
        peer: DiscoveredDevice,
        includeContacts: Boolean,
        includeSms: Boolean,
        includeCallLogs: Boolean,
        includeCalendar: Boolean,
        includeWallpaper: Boolean,
        includeWifi: Boolean,
        includeSystemPrefs: Boolean,
        includeLauncher: Boolean,
        includeMediaFolders: Boolean,
        includeApps: Boolean,
        selectedApkApps: List<SendableApkAppItem> = emptyList()
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _switchWizardState.value = _switchWizardState.value.copy(
                isExporting = true,
                isSending = false,
                statusMessage = "Preparing contacts, messages, call logs & system snapshot...",
                lastError = null
            )

            val wantPersonal = includeContacts || includeSms || includeCallLogs || includeCalendar
            val personalRes = if (wantPersonal) {
                personalDataEngine.exportPersonalData(
                    PersonalMigrationOptions(
                        includeContacts = includeContacts,
                        includeSms = includeSms,
                        includeCallLogs = includeCallLogs,
                        includeCalendar = includeCalendar
                    )
                )
            } else {
                PersonalMigrationResult()
            }

            val wantSystem = includeWallpaper || includeWifi || includeSystemPrefs || includeLauncher
            val sysRes = if (wantSystem) {
                systemStateManager.exportSystemState(
                    includeWifi = includeWifi,
                    includeWallpaper = includeWallpaper,
                    includeSystemPrefs = includeSystemPrefs,
                    includeLauncher = includeLauncher
                )
            } else {
                SystemMigrationResult()
            }

            val appPairs = if (selectedApkApps.isNotEmpty()) {
                selectedApkApps.map { it.packageName to it.label }
            } else {
                _installedApps.value.map { it.packageName to it.label }
            }
            val keystoreWarnings = systemStateManager.classifyKeystoreSensitiveApps(appPairs)

            val personalFiles = if (wantPersonal) {
                personalDataEngine.getAllExportedFiles().map { file ->
                    SelectedTransferItem(
                        id = NetworkUtils.deterministicId("switch_personal", file.name, file.length().toString()),
                        fileName = file.name,
                        relativePath = "PersonalBackup/${file.name}",
                        size = file.length(),
                        mimeType = if (file.name.endsWith(".vcf")) "text/vcard" else "application/json",
                        uriString = Uri.fromFile(file).toString(),
                        lastModified = file.lastModified()
                    )
                }
            } else {
                emptyList()
            }
            val systemFiles = if (wantSystem) {
                systemStateManager.getAllExportedFiles().map { file ->
                    SelectedTransferItem(
                        id = NetworkUtils.deterministicId("switch_system", file.name, file.length().toString()),
                        fileName = file.name,
                        relativePath = "SystemBackup/${file.name}",
                        size = file.length(),
                        mimeType = if (file.name.endsWith(".png")) "image/png" else "application/octet-stream",
                        uriString = Uri.fromFile(file).toString(),
                        lastModified = file.lastModified()
                    )
                }
            } else {
                emptyList()
            }

            val apkItems = if (includeApps && selectedApkApps.isNotEmpty()) {
                fileResolver.resolveApkAppItems(selectedApkApps)
            } else {
                emptyList()
            }

            val mediaItems = if (includeMediaFolders && !_rootStatus.value.isRootGranted) {
                val rootDir = getStorageRootDirectory()
                val commonFolders = listOf("DCIM", "Pictures", "Movies", "Download", "Documents")
                    .map { File(rootDir, it) }
                    .filter { it.exists() && it.isDirectory }
                if (commonFolders.isNotEmpty()) {
                    fileResolver.resolveLocalEntries(commonFolders, maxFiles = 5_000, useRootFallback = false)
                } else emptyList()
            } else {
                emptyList()
            }

            val bundleItems = personalFiles + systemFiles + apkItems + mediaItems
            refreshSwitchReadiness()

            val rootGranted = _rootStatus.value.isRootGranted
            val autoPrimaryIp = _rootAutoConnectState.value.primaryIp.ifBlank { peer.ip }

            if (rootGranted && (includeMediaFolders || includeApps)) {
                val rootAppPackages = if (includeApps) {
                    if (selectedApkApps.isNotEmpty()) {
                        selectedApkApps.map { it.packageName }.distinct()
                    } else {
                        _installedApps.value.ifEmpty { rootTurboManager.listInstalledUserApps() }
                            .map { it.packageName }
                            .distinct()
                    }
                } else {
                    emptyList()
                }
                // Fast Root Turbo engine + include personal/system backup folders if requested
                val switchFolders = listOfNotNull(
                    personalDataEngine.getBackupDir().takeIf { wantPersonal && it.exists() }?.absolutePath,
                    systemStateManager.getSystemBackupDir().takeIf { wantSystem && it.exists() }?.absolutePath
                )
                _switchWizardState.value = _switchWizardState.value.copy(
                    isExporting = false,
                    isSending = true,
                    statusMessage = "Streaming full clone via Root Turbo Engine...",
                    lastPersonalResult = personalRes,
                    lastSystemResult = sysRes,
                    keystoreWarnings = keystoreWarnings
                )
                rootTurboEngine.startCloneSend(
                    targetIp = autoPrimaryIp,
                    senderAlias = _settings.value.alias,
                    options = RootCloneOptions(
                        includeInternalStorage = includeMediaFolders,
                        includeAndroidDataAndObb = false,
                        includeWhatsAppFull = includeMediaFolders,
                        selectedAppPackages = rootAppPackages,
                        selectedPaths = switchFolders,
                        skipExistingFiles = true,
                        compressAppData = true,
                        parallelStreams = _rootAutoConnectState.value.recommendedStreams.coerceAtLeast(2),
                        secondaryTargetIp = _rootAutoConnectState.value.secondaryIp
                    )
                )
                emitMessage("Phone Switch started via Root Turbo -> ${peer.alias}")
            } else if (bundleItems.isNotEmpty()) {
                _switchWizardState.value = _switchWizardState.value.copy(
                    isExporting = false,
                    isSending = true,
                    statusMessage = "Sending ${bundleItems.size} item(s) to ${peer.alias}...",
                    lastPersonalResult = personalRes,
                    lastSystemResult = sysRes,
                    keystoreWarnings = keystoreWarnings
                )
                _selectedItems.value = (_selectedItems.value + bundleItems).distinctBy { it.id }
                userManuallyPausedSend = false
                startUploadJob(device = peer, items = bundleItems, pin = null, existingSessionId = null)
                emitMessage("Phone Switch sending ${bundleItems.size} file(s) to ${peer.alias}")
            } else {
                _switchWizardState.value = _switchWizardState.value.copy(
                    isExporting = false,
                    isSending = false,
                    statusMessage = "Nothing selected or readable to send",
                    lastPersonalResult = personalRes,
                    lastSystemResult = sysRes,
                    keystoreWarnings = keystoreWarnings
                )
            }
        }
    }

    fun restoreReceivedPersonalAndSystem(
        includeContacts: Boolean,
        includeSms: Boolean,
        includeCallLogs: Boolean,
        includeCalendar: Boolean,
        restoreWallpaper: Boolean,
        restoreWifi: Boolean,
        restoreSystemPrefs: Boolean,
        restoreLauncher: Boolean
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _switchWizardState.value = _switchWizardState.value.copy(
                isRestoring = true,
                statusMessage = "Restoring received personal & system data...",
                lastError = null
            )
            val personalRes = personalDataEngine.restorePersonalData(
                PersonalMigrationOptions(
                    includeContacts = includeContacts,
                    includeSms = includeSms,
                    includeCallLogs = includeCallLogs,
                    includeCalendar = includeCalendar
                )
            )
            val sysRes = systemStateManager.restoreSystemState(
                restoreWifi = restoreWifi,
                restoreWallpaper = restoreWallpaper,
                restoreSystemPrefs = restoreSystemPrefs,
                restoreLauncher = restoreLauncher
            )
            refreshSwitchReadiness()
            val summary = buildString {
                append("Restored: ")
                val parts = mutableListOf<String>()
                if (personalRes.contactsCount > 0) parts.add("${personalRes.contactsCount} contacts")
                if (personalRes.smsCount > 0) parts.add("${personalRes.smsCount} SMS")
                if (personalRes.callLogsCount > 0) parts.add("${personalRes.callLogsCount} calls")
                if (personalRes.calendarCount > 0) parts.add("${personalRes.calendarCount} events")
                if (sysRes.wifiNetworksCount > 0) parts.add("${sysRes.wifiNetworksCount} Wi-Fi")
                if (sysRes.wallpaperRestored) parts.add("wallpaper")
                if (sysRes.settingsRestoredCount > 0) parts.add("${sysRes.settingsRestoredCount} settings")
                append(if (parts.isEmpty()) "0 new items (already up to date or permission needed)" else parts.joinToString(", "))
            }
            _switchWizardState.value = _switchWizardState.value.copy(
                isRestoring = false,
                statusMessage = summary,
                lastPersonalResult = personalRes,
                lastSystemResult = sysRes
            )
            emitMessage(summary)
        }
    }

    fun installReceivedApkWithBestBridge(apkFiles: List<File>, packageNameHint: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = privilegedBridgeManager.installApkBundleBestAvailable(apkFiles, packageNameHint)
            emitMessage(
                if (ok) "Installed ${packageNameHint ?: apkFiles.firstOrNull()?.name.orEmpty()}"
                else "Opened system installer or failed to install APK"
            )
        }
    }

    private fun emitMessage(message: String) {
        _snackbarMessage.trySend(message)
    }

    override fun onCleared() {
        privilegedBridgeManager.unregisterListeners()
        localHotspotManager.release()
        deviceHealthMonitor.stop()
        usbAutoRetryJob?.cancel()
        usbDebounceJob?.cancel()
        usbLinkBroadcastReceiver?.let { r -> runCatching { appContext.unregisterReceiver(r) } }
        usbLinkBroadcastReceiver = null
        benchmarkJob?.cancel()
        remoteBrowseClient.cancelActivePull()
        remotePullJob?.cancel()
        externalDriveEngine.requestCancel()
        externalCopyJob?.cancel()
        storageScanJob?.cancel()
        syncPreviewJob?.cancel()
        wifiDirectManager.release()
        usbAoaTransport.unregister()
        externalUsbBackupEngine.cancelActiveTransfer()
        directAppStreamEngine.cancelActiveStream()
        directAppStreamEngine.stopReceiver()
        rootTurboEngine.stopReceiver()
        reconnectMonitor.stop()
        TransferForegroundService.onPauseRequested = null
        TransferForegroundService.onResumeRequested = null
        TransferForegroundService.onCancelRequested = null
        TransferForegroundService.onServiceTimeout = null
        TransferForegroundService.stop(appContext)
        discoveryManager.stop()
        server.stop()
        super.onCleared()
    }
}

package com.example.root

import android.content.Context
import android.media.MediaScannerConnection
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import com.example.network.NetworkUtils
import com.example.network.TlsCertManager
import com.squareup.moshi.JsonClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

enum class RootClonePhase {
    IDLE,
    LISTENING,
    CONNECTING,
    INDEXING,
    STREAMING_STORAGE,
    STREAMING_ANDROID_DATA,
    STREAMING_SELECTED,
    CLONING_WHATSAPP,
    CLONING_APPS,
    RESTORING_PERMISSIONS,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class RootCloneOptions(
    val includeInternalStorage: Boolean = true,
    val includeAndroidDataAndObb: Boolean = true,
    val includeWhatsAppFull: Boolean = true,
    val selectedAppPackages: List<String> = emptyList(),
    val selectedPaths: List<String> = emptyList(),
    val skipExistingFiles: Boolean = true,
    val compressAppData: Boolean = true,
    val parallelStreams: Int = 2,
    val secondaryTargetIp: String = ""
) {
    val hasAnythingSelected: Boolean
        get() = includeInternalStorage ||
            includeAndroidDataAndObb ||
            includeWhatsAppFull ||
            selectedAppPackages.isNotEmpty() ||
            selectedPaths.isNotEmpty()
}

@JsonClass(generateAdapter = true)
data class RootCloneCheckpoint(
    val targetIp: String,
    val secondaryTargetIp: String = "",
    val includeInternalStorage: Boolean = true,
    val includeAndroidDataAndObb: Boolean = true,
    val includeWhatsAppFull: Boolean = true,
    val selectedAppPackages: List<String> = emptyList(),
    val selectedPaths: List<String> = emptyList(),
    val compressAppData: Boolean = true,
    val parallelStreams: Int = 2,
    val startedAtMs: Long = 0L
)

data class RemoteRootDirListing(
    val resolvedPath: String,
    val localPulseExists: Boolean,
    val entries: List<RootDirEntry>
)

data class RootTurboTransferState(
    val isRunning: Boolean = false,
    val isReceiverArmed: Boolean = false,
    val isSending: Boolean = false,
    val isPaused: Boolean = false,
    val phase: RootClonePhase = RootClonePhase.IDLE,
    val peerAddress: String? = null,
    val currentSectionLabel: String = "",
    val bytesTransferred: Long = 0L,
    val totalBytesToTransfer: Long = 0L,
    val totalFilesToTransfer: Int = 0,
    val completedFilesCount: Int = 0,
    val bytesPerSecond: Long = 0L,
    val primaryLinkSpeedBps: Long = 0L,
    val secondaryLinkSpeedBps: Long = 0L,
    val primaryLinkLabel: String = "",
    val secondaryLinkLabel: String = "",
    val zeroForkDirectActive: Boolean = false,
    val startedAtMs: Long = 0L,
    val completedAppsCount: Int = 0,
    val totalAppsCount: Int = 0,
    val skippedFilesCount: Int = 0,
    val skippedBytesSaved: Long = 0L,
    val compressionSavedBytes: Long = 0L,
    val activeStreamsCount: Int = 1,
    val isMultipathActive: Boolean = false,
    val multipathSummary: String = "",
    val boostActive: Boolean = false,
    val errorMessage: String? = null,
    val recentLogs: List<String> = emptyList()
) {
    val progressFraction: Float
        get() = when {
            phase == RootClonePhase.COMPLETED -> 1f
            totalBytesToTransfer > 0L -> (bytesTransferred.toDouble() / totalBytesToTransfer.toDouble()).toFloat().coerceIn(0f, 1f)
            else -> 0f
        }

    val remainingBytes: Long
        get() = if (phase == RootClonePhase.COMPLETED) 0L else (totalBytesToTransfer - bytesTransferred).coerceAtLeast(0L)
}

@JsonClass(generateAdapter = true)
data class RootTurboHandshakeDto(
    val sessionId: String = "",
    val senderAlias: String,
    val includeInternalStorage: Boolean,
    val includeAndroidDataAndObb: Boolean,
    val includeWhatsAppFull: Boolean,
    val totalAppPackages: Int,
    val parallelStreams: Int = 1,
    val skipExistingFiles: Boolean = true,
    val compressAppData: Boolean = true,
    val supportsDirectBinary: Boolean = true,
    val isDryRun: Boolean = false
)

enum class DeltaDryRunFileStatus {
    NEW,
    MODIFIED
}

data class DeltaDryRunFileItem(
    val relativePath: String,
    val sectionName: String,
    val sizeBytes: Long,
    val status: DeltaDryRunFileStatus
)

data class DeltaDryRunSection(
    val sectionName: String,
    val totalFiles: Int,
    val skippedFiles: Int,
    val skippedBytes: Long,
    val toSendFiles: Int,
    val toSendBytes: Long,
    val newFiles: Int,
    val modifiedFiles: Int
)

data class DeltaDryRunReport(
    val targetIp: String,
    val scannedAtMs: Long,
    val durationMs: Long,
    val totalScannedFiles: Int,
    val totalScannedBytes: Long,
    val skippedFilesCount: Int,
    val skippedBytes: Long,
    val toSendFilesCount: Int,
    val toSendBytes: Long,
    val newFilesCount: Int,
    val modifiedFilesCount: Int,
    val receiverFreeBytes: Long?,
    val sections: List<DeltaDryRunSection>,
    val sampleChangedFiles: List<DeltaDryRunFileItem>,
    val optionsSnapshot: RootCloneOptions
) {
    val receiverFreeAfterSyncBytes: Long?
        get() = receiverFreeBytes?.let { (it - toSendBytes) }

    val hasEnoughSpace: Boolean
        get() = receiverFreeBytes == null || receiverFreeBytes >= toSendBytes + (256L * 1024L * 1024L)
}

private data class IndexedFileEntry(
    val relativePath: String,
    val size: Long,
    val mtimeSec: Long
)

private sealed class CloneWorkTask {
    data class DirectFileBatch(
        val sectionType: Byte,
        val baseDir: String,
        val phase: RootClonePhase,
        val label: String,
        val entries: List<IndexedFileEntry>,
        val allowCompression: Boolean
    ) : CloneWorkTask()

    data class FileChunk(
        val baseDir: String,
        val relativePath: String,
        val totalFileSize: Long,
        val mtimeSec: Long,
        val chunkOffset: Long,
        val chunkLen: Long,
        val phase: RootClonePhase,
        val label: String,
        val isLastChunkOfFile: Boolean
    ) : CloneWorkTask()

    data class TarBatch(
        val sectionType: Byte,
        val baseDir: String,
        val phase: RootClonePhase,
        val label: String,
        val relativePaths: List<String>,
        val allowCompression: Boolean,
        val fileCount: Int = 0
    ) : CloneWorkTask()

    data class AppApkOnly(
        val packageName: String
    ) : CloneWorkTask()

    data class AppDataDeltaBatch(
        val packageName: String,
        val relativePaths: List<String>,
        val allowCompression: Boolean,
        val fileCount: Int,
        val batchIndex: Int,
        val totalBatches: Int
    ) : CloneWorkTask()

    data class AppBundle(
        val packageName: String,
        val allowCompression: Boolean
    ) : CloneWorkTask()
}

/**
 * Raw-TCP Zero-FUSE Root Turbo Stream Engine (Port 53318):
 * - Dumps all cloned files & folders cleanly into `/data/media/0/LocalPulse` on the receiver
 * - Crash-safe 2 MB sockets / 1 MB chunk buffers / serialized `pm install` + dirty-page flush
 * - Persistent reboot checkpoint so interrupted clones auto-offer Incremental Resume
 * - Supports Whole Storage, Android/data & OBB, custom selected Files & Folders, Installed Apps & WhatsApp
 */
class RootTurboStreamEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootManager: RootTurboManager
) {
    companion object {
        const val ROOT_TURBO_PORT = 53318
        const val RECEIVER_CLONE_ROOT = "/data/media/0/LocalPulse"
        private const val SENDER_STORAGE_ROOT = "/data/media/0"

        private const val PROTOCOL_MAGIC_V1 = 0x4C505431 // "LPT1"
        private const val PROTOCOL_MAGIC_V2 = 0x4C505432 // "LPT2" control
        private const val PROTOCOL_WORKER_V2 = 0x4C505732 // "LPW2" parallel worker
        private const val PROTOCOL_PROBE_SPACE = 0x4C505350 // "LPSP" free space probe
        private const val PROTOCOL_LIST_DIR = 0x4C504C44 // "LPLD" list peer root directory
        private const val PROTOCOL_PULL_PATHS = 0x4C50504C // "LPPL" pull selective folders/files
        private const val PULL_FRAME_TAR: Byte = 1
        private const val PULL_FRAME_FILE: Byte = 2
        private const val PULL_FRAME_END: Byte = 99

        // 8 MB socket buffers + 2 MB stream buffers align with the 16 MB kernel TCP window
        private const val SOCKET_BUF_BYTES = 8 * 1024 * 1024 // 8 MB
        private const val CHUNK_BUF_BYTES = 2 * 1024 * 1024  // 2 MB
        private const val DIRECT_BATCH_MAX_FILES = 120
        private const val DIRECT_BATCH_MAX_BYTES = 32L * 1024L * 1024L
        private const val DIRECT_COMPRESS_MAX_FILE_BYTES = 4L * 1024L * 1024L
        // Small files (<512 KB, e.g. 40k+ WhatsApp images/stickers/voice notes) stream ~20x faster via
        // parallel Zero-FUSE tar batches directly under /data/media/0 instead of per-file FUSE open/close.
        private const val SMALL_FILE_TAR_THRESHOLD_BYTES = 512L * 1024L
        private const val SMALL_TAR_BATCH_MAX_FILES = 400
        private const val SMALL_TAR_BATCH_MAX_BYTES = 64L * 1024L * 1024L
        // Large files (>= 32 MB) are striped in 16 MB parallel byte-range chunks across USB + Wi-Fi workers
        private const val LARGE_FILE_STRIPE_THRESHOLD_BYTES = 32L * 1024L * 1024L
        private const val LARGE_FILE_STRIPE_CHUNK_BYTES = 16L * 1024L * 1024L
        // Split /data/data/<pkg> delta files into parallel batches so USB + Wi-Fi run simultaneously
        private const val APP_DATA_DELTA_BATCH_MAX_FILES = 250
        private const val APP_DATA_DELTA_BATCH_MAX_BYTES = 16L * 1024L * 1024L

        private const val SECTION_INTERNAL_STORAGE: Byte = 1
        private const val SECTION_ANDROID_DATA: Byte = 2
        private const val SECTION_WHATSAPP_MEDIA: Byte = 3
        private const val SECTION_APP_APKS: Byte = 4
        private const val SECTION_APP_DATA: Byte = 5
        private const val SECTION_SELECTED_ENTRIES: Byte = 6
        private const val SECTION_DIRECT_FILES: Byte = 7
        private const val SECTION_APP_DATA_DELTA: Byte = 8
        private const val SECTION_FILE_CHUNK: Byte = 9
        private const val CMD_QUERY_INDEX: Byte = 10
        private const val CMD_FINALIZE_MEDIA: Byte = 11
        private const val CMD_UPDATE_PLAN: Byte = 12
        private const val CMD_QUERY_APP_STATE: Byte = 13
        private const val CMD_FINALIZE_APP_DATA: Byte = 14
        private const val CMD_REGISTER_PENDING_APK: Byte = 15
        private const val SECTION_END: Byte = 99

        private const val CHUNK_FLAG_RAW: Byte = 0
        private const val CHUNK_FLAG_DEFLATE: Byte = 1

        private const val SCOPE_INTERNAL_STORAGE: Byte = 1
        private const val SCOPE_ANDROID_DATA: Byte = 2
        private const val SCOPE_WHATSAPP_MEDIA: Byte = 3
        private const val SCOPE_SELECTED_ENTRIES: Byte = 4

        private val PRECOMPRESSED_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "avif",
            "mp4", "mkv", "mov", "webm", "m4v", "avi", "3gp", "ts",
            "mp3", "aac", "m4a", "ogg", "opus", "flac", "wma",
            "zip", "7z", "rar", "gz", "tgz", "bz2", "xz", "zst", "lz4",
            "apk", "apks", "xapk", "aab", "obb", "jar", "pdf", "iso", "dmg",
            "crypt12", "crypt14", "crypt15", "enc"
        )

        internal fun isPreCompressedFile(path: String): Boolean {
            val dot = path.lastIndexOf('.')
            if (dot < 0 || dot == path.length - 1) return false
            val ext = path.substring(dot + 1).lowercase(java.util.Locale.US)
            return PRECOMPRESSED_EXTENSIONS.contains(ext)
        }
    }

    private val handshakeAdapter = NetworkUtils.moshi.adapter(RootTurboHandshakeDto::class.java)
    private val checkpointAdapter = NetworkUtils.moshi.adapter(RootCloneCheckpoint::class.java)
    private val checkpointFile = File(context.filesDir, "root_clone_checkpoint.json")

    private val _state = MutableStateFlow(RootTurboTransferState())
    val state: StateFlow<RootTurboTransferState> = _state.asStateFlow()

    private var receiverJob: Job? = null
    private var senderJob: Job? = null
    private var activeServerSocket: ServerSocket? = null
    private val activeSockets = CopyOnWriteArrayList<Socket>()
    private val activeProcesses = CopyOnWriteArrayList<Process>()
    private val senderCancelFlag = AtomicBoolean(false)
    private val senderPausedFlag = AtomicBoolean(false)
    private val receiverStopFlag = AtomicBoolean(false)

    private val receiveSessions = ConcurrentHashMap<String, ReceiveCloneContext>()

    private val _pendingCheckpoint = MutableStateFlow<RootCloneCheckpoint?>(loadCheckpointFromDisk())
    val pendingCheckpoint: StateFlow<RootCloneCheckpoint?> = _pendingCheckpoint.asStateFlow()

    private class StripedFileState(
        val relPath: String,
        val totalSize: Long,
        val mtimeSec: Long,
        val partFile: File,
        val destFile: File,
        val bytesWritten: AtomicLong = AtomicLong(0L),
        val finalized: AtomicBoolean = AtomicBoolean(false),
        val initMutex: Mutex = Mutex()
    )

    private class ReceiveCloneContext(
        val sessionId: String,
        val handshake: RootTurboHandshakeDto,
        val startedAtMs: Long,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val totalReceivedBytes: AtomicLong = AtomicLong(0L),
        val totalPlannedBytes: AtomicLong = AtomicLong(0L),
        val totalPlannedFiles: AtomicInteger = AtomicInteger(0),
        val windowBytes: AtomicLong = AtomicLong(0L),
        val windowStartMs: AtomicLong = AtomicLong(System.currentTimeMillis()),
        val lastUiEmitMs: AtomicLong = AtomicLong(0L),
        val completedApps: AtomicInteger = AtomicInteger(0),
        val touchedMediaRoot: AtomicBoolean = AtomicBoolean(false),
        val touchedRootRelPaths: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap()),
        val compressionSavedBytes: AtomicLong = AtomicLong(0L),
        val apkInstallMutex: Mutex = Mutex(),
        val completedSectionCount: AtomicInteger = AtomicInteger(0),
        val pendingApkSignals: ConcurrentHashMap<String, CompletableDeferred<Unit>> = ConcurrentHashMap(),
        val forceStoppedApps: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap()),
        val stripedFiles: ConcurrentHashMap<String, StripedFileState> = ConcurrentHashMap()
    )

    private fun loadCheckpointFromDisk(): RootCloneCheckpoint? {
        if (!checkpointFile.exists()) return null
        return runCatching { checkpointAdapter.fromJson(checkpointFile.readText()) }.getOrNull()
    }

    private fun saveCheckpointToDisk(cp: RootCloneCheckpoint) {
        runCatching {
            val tmp = File(checkpointFile.parentFile, "${checkpointFile.name}.tmp")
            tmp.writeText(checkpointAdapter.toJson(cp))
            if (!tmp.renameTo(checkpointFile)) {
                checkpointFile.writeText(tmp.readText())
                tmp.delete()
            }
            _pendingCheckpoint.value = cp
        }
    }

    fun clearCheckpoint() {
        runCatching { checkpointFile.delete() }
        _pendingCheckpoint.value = null
    }

    private fun appendLog(msg: String) = synchronized(this) {
        val current = _state.value
        val updated = (current.recentLogs + msg).takeLast(14)
        _state.value = current.copy(recentLogs = updated)
    }

    private fun trackSocket(socket: Socket) {
        activeSockets.add(socket)
    }

    private fun untrackSocket(socket: Socket) {
        activeSockets.remove(socket)
    }

    private fun trackProcess(proc: Process) {
        activeProcesses.add(proc)
    }

    private fun untrackProcess(proc: Process) {
        activeProcesses.remove(proc)
    }

    private fun acquireHardwareLocks(): Pair<PowerManager.WakeLock?, WifiManager.WifiLock?> {
        val wakeLock = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalPulse:RootTurbo").apply {
                setReferenceCounted(false)
                acquire(6L * 60L * 60L * 1000L)
            }
        }.getOrNull()

        val wifiLock = runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wm.createWifiLock(mode, "LocalPulse:RootTurboWifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        return wakeLock to wifiLock
    }

    private fun releaseHardwareLocks(locks: Pair<PowerManager.WakeLock?, WifiManager.WifiLock?>) {
        runCatching {
            if (locks.first?.isHeld == true) locks.first?.release()
        }
        runCatching {
            if (locks.second?.isHeld == true) locks.second?.release()
        }
    }

    fun startReceiver() {
        if (receiverJob?.isActive == true) return
        receiverStopFlag.set(false)
        receiverJob = scope.launch(Dispatchers.IO) {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    runCatching { receiveBufferSize = SOCKET_BUF_BYTES }
                    bind(InetSocketAddress("0.0.0.0", ROOT_TURBO_PORT))
                }
                activeServerSocket = server
                _state.value = RootTurboTransferState(
                    isRunning = false,
                    isReceiverArmed = true,
                    isSending = false,
                    phase = RootClonePhase.LISTENING,
                    currentSectionLabel = "Waiting for sender on port $ROOT_TURBO_PORT (saves to Internal Storage/LocalPulse)...",
                    recentLogs = listOf("Root Turbo V2 receiver armed on TCP port $ROOT_TURBO_PORT (2 MB crash-safe buffers, dumps to LocalPulse/)")
                )

                while (isActive && !server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch(Dispatchers.IO) {
                        dispatchAcceptedSocket(client)
                    }
                }
            } catch (e: Exception) {
                if (!receiverStopFlag.get()) {
                    _state.value = _state.value.copy(
                        isRunning = false,
                        isReceiverArmed = false,
                        phase = RootClonePhase.FAILED,
                        errorMessage = e.message ?: "Failed to start Root Turbo receiver"
                    )
                }
            } finally {
                runCatching { activeServerSocket?.close() }
                activeServerSocket = null
                if (!receiverStopFlag.get() && _state.value.phase == RootClonePhase.LISTENING) {
                    _state.value = _state.value.copy(isReceiverArmed = false, phase = RootClonePhase.IDLE)
                }
            }
        }
    }

    fun stopReceiver() {
        receiverStopFlag.set(true)
        receiveSessions.values.forEach { it.cancelled.set(true) }
        activeProcesses.forEach { runCatching { it.destroyForcibly() } }
        activeProcesses.clear()
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        receiveSessions.clear()
        runCatching { activeServerSocket?.close() }
        receiverJob?.cancel()
        receiverJob = null
        activeServerSocket = null
        _state.value = RootTurboTransferState(
            isRunning = false,
            isReceiverArmed = false,
            phase = RootClonePhase.IDLE,
            recentLogs = listOf("Root Turbo receiver stopped")
        )
    }

    fun pauseActiveTransfer() {
        if (!_state.value.isRunning || !_state.value.isSending) return
        senderPausedFlag.set(true)
        _state.value = _state.value.copy(
            isPaused = true,
            bytesPerSecond = 0L,
            primaryLinkSpeedBps = 0L,
            secondaryLinkSpeedBps = 0L,
            currentSectionLabel = "Paused — tap Resume to continue cloning"
        )
        appendLog("Clone paused by user/Thermal Guard — sockets kept warm")
    }

    fun resumeActiveTransfer() {
        if (!senderPausedFlag.getAndSet(false)) return
        _state.value = _state.value.copy(
            isPaused = false,
            currentSectionLabel = "Resuming Turbo Clone..."
        )
        appendLog("Resuming clone stream...")
    }

    fun cancelActiveTransfer() {
        senderCancelFlag.set(true)
        senderPausedFlag.set(false)
        // Cancel any active receive session WITHOUT poisoning future incoming sessions on an armed receiver,
        // and KEEP the saved checkpoint on disk so the user can resume via Delta Sync immediately.
        receiveSessions.values.forEach { it.cancelled.set(true) }
        activeProcesses.forEach { runCatching { it.destroyForcibly() } }
        activeProcesses.clear()
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        senderJob?.cancel()
        senderJob = null
        _state.value = _state.value.copy(
            isRunning = false,
            isSending = false,
            isPaused = false,
            boostActive = false,
            phase = if (_state.value.isReceiverArmed) RootClonePhase.LISTENING else RootClonePhase.CANCELLED,
            bytesPerSecond = 0L,
            currentSectionLabel = if (_state.value.isReceiverArmed) {
                "Transfer cancelled — receiver still armed for Delta Sync resume"
            } else {
                "Transfer cancelled — tap Resume or Start Clone (Delta Sync) to continue where you left off"
            }
        )
    }

    fun startCloneSend(
        targetIp: String,
        senderAlias: String,
        options: RootCloneOptions
    ) {
        if (senderJob?.isActive == true) return
        if (!options.hasAnythingSelected) return
        senderCancelFlag.set(false)
        senderPausedFlag.set(false)

        val primaryIp = targetIp.trim()
        val secondaryIp = options.secondaryTargetIp.trim().takeIf { it.isNotEmpty() && it != primaryIp }
        val maxStreams = if (secondaryIp != null) 6 else 4
        val streamCount = options.parallelStreams.coerceIn(1, maxStreams)

        saveCheckpointToDisk(
            RootCloneCheckpoint(
                targetIp = primaryIp,
                secondaryTargetIp = secondaryIp.orEmpty(),
                includeInternalStorage = options.includeInternalStorage,
                includeAndroidDataAndObb = options.includeAndroidDataAndObb,
                includeWhatsAppFull = options.includeWhatsAppFull,
                selectedAppPackages = options.selectedAppPackages,
                selectedPaths = options.selectedPaths,
                compressAppData = options.compressAppData,
                parallelStreams = streamCount,
                startedAtMs = System.currentTimeMillis()
            )
        )

        senderJob = scope.launch(Dispatchers.IO) {
            val startedAt = System.currentTimeMillis()
            val sessionId = UUID.randomUUID().toString()
            val allPackages = buildList {
                if (options.includeWhatsAppFull) add("com.whatsapp")
                options.selectedAppPackages.forEach { pkg ->
                    if (pkg != "com.whatsapp") add(pkg)
                }
            }.distinct()

            val linkLabel = if (secondaryIp != null) {
                "$primaryIp + $secondaryIp (Dual-Path Multipath)"
            } else {
                "$primaryIp:$ROOT_TURBO_PORT"
            }

            val primaryLinkLabel = TlsCertManager.classifyPeerLinkLabel(primaryIp)
            val secondaryLinkLabel = secondaryIp?.let { TlsCertManager.classifyPeerLinkLabel(it) }.orEmpty()

            // Build multipath worker allocation (4x USB/Primary + 2x Wi-Fi/Secondary) with dynamic work-stealing
            val workerEndpoints = buildList {
                if (secondaryIp != null && streamCount >= 2) {
                    for (i in 0 until streamCount) {
                        val useSecondary = if (streamCount == 2) (i == 1) else (i % 3 == 2)
                        add(if (useSecondary) secondaryIp else primaryIp)
                    }
                } else {
                    repeat(streamCount) { add(primaryIp) }
                }
            }
            val primaryStreams = workerEndpoints.count { it == primaryIp }
            val secondaryStreams = workerEndpoints.count { it == secondaryIp }
            val multipathActive = secondaryIp != null && secondaryStreams > 0
            val multipathDesc = if (multipathActive) {
                "${primaryStreams}x $primaryLinkLabel + ${secondaryStreams}x $secondaryLinkLabel"
            } else {
                "${streamCount}x $primaryLinkLabel"
            }

            _state.value = RootTurboTransferState(
                isRunning = true,
                isReceiverArmed = _state.value.isReceiverArmed,
                isSending = true,
                phase = RootClonePhase.CONNECTING,
                peerAddress = linkLabel,
                currentSectionLabel = "Connecting $streamCount stream(s) to $linkLabel...",
                primaryLinkLabel = primaryLinkLabel,
                secondaryLinkLabel = secondaryLinkLabel,
                zeroForkDirectActive = true,
                startedAtMs = startedAt,
                totalAppsCount = allPackages.size,
                activeStreamsCount = streamCount,
                isMultipathActive = multipathActive,
                multipathSummary = multipathDesc,
                recentLogs = listOf(
                    "Connecting $streamCount stream(s) ($multipathDesc) • Zero-Fork Direct Binary Engine" +
                        if (options.skipExistingFiles) " • Delta Sync ON" else " • Full Overwrite Mode"
                )
            )

            // Enforce per-interface Linux policy routing (table 177 USB / table 178 Wi-Fi) so Android netd never collides
            if (multipathActive) {
                runCatching { rootManager.applyDualPathPolicyRouting(primaryIp, secondaryIp) }
            }

            val locks = acquireHardwareLocks()
            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
            if (boostSession?.applied == true) {
                _state.value = _state.value.copy(boostActive = true)
                appendLog("Gentle I/O & scheduler priority active (thermal-safe)")
            }

            val totalSentBytes = AtomicLong(0L)
            val totalPlannedBytes = AtomicLong(0L)
            val totalPlannedFiles = AtomicInteger(0)
            val completedFilesCount = AtomicInteger(0)
            val windowBytes = AtomicLong(0L)
            val primaryWinBytes = AtomicLong(0L)
            val secondaryWinBytes = AtomicLong(0L)
            val windowStart = AtomicLong(System.currentTimeMillis())
            val lastUiEmit = AtomicLong(0L)
            val skippedFilesCount = AtomicInteger(0)
            val skippedBytesSaved = AtomicLong(0L)
            val compressionSavedBytes = AtomicLong(0L)
            val completedAppsCount = AtomicInteger(0)

            fun reportLinkProgress(
                deltaBytes: Long,
                isSecondaryLink: Boolean,
                phase: RootClonePhase,
                label: String,
                force: Boolean = false
            ) {
                val totalNow = totalSentBytes.addAndGet(deltaBytes)
                val winNow = windowBytes.addAndGet(deltaBytes)
                if (deltaBytes > 0L) {
                    if (isSecondaryLink) secondaryWinBytes.addAndGet(deltaBytes)
                    else primaryWinBytes.addAndGet(deltaBytes)
                }
                val now = System.currentTimeMillis()
                val prevEmit = lastUiEmit.get()
                if (force || now - prevEmit >= 200L) {
                    if (force || lastUiEmit.compareAndSet(prevEmit, now)) {
                        val winStartVal = windowStart.get()
                        val elapsed = (now - winStartVal).coerceAtLeast(1L)
                        val speed = (winNow * 1000L) / elapsed
                        val pSpeed = (primaryWinBytes.get() * 1000L) / elapsed
                        val sSpeed = (secondaryWinBytes.get() * 1000L) / elapsed
                        if (elapsed >= 1200L && windowStart.compareAndSet(winStartVal, now)) {
                            windowBytes.set(0L)
                            primaryWinBytes.set(0L)
                            secondaryWinBytes.set(0L)
                        }
                        val planned = totalPlannedBytes.get()
                        _state.value = _state.value.copy(
                            phase = phase,
                            currentSectionLabel = label,
                            bytesTransferred = totalNow,
                            totalBytesToTransfer = if (planned > 0L) maxOf(planned, totalNow) else 0L,
                            totalFilesToTransfer = totalPlannedFiles.get(),
                            completedFilesCount = completedFilesCount.get(),
                            bytesPerSecond = speed,
                            primaryLinkSpeedBps = pSpeed,
                            secondaryLinkSpeedBps = sSpeed,
                            skippedFilesCount = skippedFilesCount.get(),
                            skippedBytesSaved = skippedBytesSaved.get(),
                            compressionSavedBytes = compressionSavedBytes.get(),
                            completedAppsCount = completedAppsCount.get()
                        )
                    }
                }
            }

            fun reportProgress(
                deltaBytes: Long,
                phase: RootClonePhase,
                label: String,
                force: Boolean = false
            ) = reportLinkProgress(deltaBytes, false, phase, label, force)

            val workerSockets = mutableListOf<Pair<Socket, Boolean>>()
            var controlSocket: Socket? = null

            try {
                // 1) Connect primary control socket (LPT2)
                controlSocket = openTurboSocket(primaryIp).also { trackSocket(it) }
                val ctrlOut = DataOutputStream(BufferedOutputStream(controlSocket.getOutputStream(), CHUNK_BUF_BYTES))
                val ctrlInp = DataInputStream(BufferedInputStream(controlSocket.getInputStream(), 256 * 1024))

                val handshake = RootTurboHandshakeDto(
                    sessionId = sessionId,
                    senderAlias = senderAlias,
                    includeInternalStorage = options.includeInternalStorage,
                    includeAndroidDataAndObb = options.includeAndroidDataAndObb,
                    includeWhatsAppFull = options.includeWhatsAppFull,
                    totalAppPackages = allPackages.size,
                    parallelStreams = streamCount,
                    skipExistingFiles = options.skipExistingFiles,
                    compressAppData = options.compressAppData,
                    supportsDirectBinary = true
                )
                val handshakeBytes = handshakeAdapter.toJson(handshake).toByteArray(Charsets.UTF_8)
                ctrlOut.writeInt(PROTOCOL_MAGIC_V2)
                ctrlOut.writeInt(handshakeBytes.size)
                ctrlOut.write(handshakeBytes)
                ctrlOut.flush()

                val ackMagic = ctrlInp.readInt()
                if (ackMagic != PROTOCOL_MAGIC_V2) {
                    throw IllegalStateException("Receiver declined Root Turbo V2 handshake")
                }

                // 2) Open worker connections (spread across primaryIp and optional secondaryIp with auto-failover)
                val sessionIdBytes = sessionId.toByteArray(Charsets.UTF_8)
                for (i in 0 until streamCount) {
                    val requestedEp = workerEndpoints[i]
                    var isSecondary = requestedEp != primaryIp
                    val ws = try {
                        openTurboSocket(requestedEp)
                    } catch (e: Exception) {
                        if (isSecondary) {
                            appendLog("2nd link ($requestedEp) unreachable for worker #${i + 1}, falling back to $primaryIp")
                            isSecondary = false
                            openTurboSocket(primaryIp)
                        } else {
                            throw e
                        }
                    }.also { trackSocket(it) }
                    val wOut = DataOutputStream(BufferedOutputStream(ws.getOutputStream(), CHUNK_BUF_BYTES))
                    wOut.writeInt(PROTOCOL_WORKER_V2)
                    wOut.writeInt(sessionIdBytes.size)
                    wOut.write(sessionIdBytes)
                    wOut.flush()
                    workerSockets.add(ws to isSecondary)
                }
                appendLog("Established 1 control + $streamCount zero-fork stream(s) ($multipathDesc • 8 MB buffers)")

                // 3) Plan work tasks (using incremental index comparison if enabled)
                // Dual-queue Dual-Path scheduling:
                // - primaryQueue: APK installs & giant indivisible /data/data DBs (USB 3.2 preferred!)
                // - sharedQueue: 16 MB striped chunks, direct file batches, /data/data delta batches & small-file tar batches
                val primaryQueue = java.util.concurrent.ConcurrentLinkedQueue<CloneWorkTask>()
                val sharedQueue = java.util.concurrent.ConcurrentLinkedQueue<CloneWorkTask>()
                val touchedAppDataPackages = mutableListOf<String>()
                // Deduplicate relative paths across overlapping sections (e.g. Internal Storage + Selected Folders)
                // so two parallel workers never race on the exact same destination/.lp_part file.
                val plannedRelPaths = HashSet<String>(4096)
                val enableLargeFileStriping = streamCount >= 2

                if (options.includeInternalStorage) {
                    enqueueDirectoryWork(
                        scopeId = SCOPE_INTERNAL_STORAGE,
                        sectionType = SECTION_INTERNAL_STORAGE,
                        baseDir = "/data/media/0",
                        phase = RootClonePhase.STREAMING_STORAGE,
                        displayName = "Internal Storage",
                        skipExisting = options.skipExistingFiles,
                        allowCompression = false,
                        enableLargeFileStriping = enableLargeFileStriping,
                        plannedRelPaths = plannedRelPaths,
                        ctrlOut = ctrlOut,
                        ctrlInp = ctrlInp,
                        sharedQueue = sharedQueue,
                        totalPlannedBytes = totalPlannedBytes,
                        totalPlannedFiles = totalPlannedFiles,
                        skippedFilesCount = skippedFilesCount,
                        skippedBytesSaved = skippedBytesSaved,
                        reportProgress = ::reportProgress
                    )
                }

                if (options.includeAndroidDataAndObb) {
                    enqueueDirectoryWork(
                        scopeId = SCOPE_ANDROID_DATA,
                        sectionType = SECTION_ANDROID_DATA,
                        baseDir = "/data/media/0",
                        phase = RootClonePhase.STREAMING_ANDROID_DATA,
                        displayName = "Android/data & Android/obb",
                        skipExisting = options.skipExistingFiles,
                        allowCompression = options.compressAppData,
                        enableLargeFileStriping = false,
                        plannedRelPaths = plannedRelPaths,
                        ctrlOut = ctrlOut,
                        ctrlInp = ctrlInp,
                        sharedQueue = sharedQueue,
                        totalPlannedBytes = totalPlannedBytes,
                        totalPlannedFiles = totalPlannedFiles,
                        skippedFilesCount = skippedFilesCount,
                        skippedBytesSaved = skippedBytesSaved,
                        reportProgress = ::reportProgress
                    )
                }

                // Plan App & WhatsApp Delta Sync BEFORE bulk media so APKs + parallel /data/data delta batches
                // stream concurrently across BOTH USB + Wi-Fi workers and repeat runs skip unchanged data!
                if (allPackages.isNotEmpty()) {
                    enqueuePackagesDeltaWork(
                        packages = allPackages,
                        skipExisting = options.skipExistingFiles,
                        allowCompression = options.compressAppData,
                        ctrlOut = ctrlOut,
                        ctrlInp = ctrlInp,
                        primaryQueue = primaryQueue,
                        sharedQueue = sharedQueue,
                        touchedAppDataPackages = touchedAppDataPackages,
                        totalPlannedBytes = totalPlannedBytes,
                        totalPlannedFiles = totalPlannedFiles,
                        skippedFilesCount = skippedFilesCount,
                        skippedBytesSaved = skippedBytesSaved,
                        completedAppsCount = completedAppsCount,
                        reportProgress = ::reportProgress
                    )
                }

                if (options.includeWhatsAppFull) {
                    enqueueDirectoryWork(
                        scopeId = SCOPE_WHATSAPP_MEDIA,
                        sectionType = SECTION_WHATSAPP_MEDIA,
                        baseDir = "/data/media/0",
                        phase = RootClonePhase.CLONING_WHATSAPP,
                        displayName = "WhatsApp Backups & Media",
                        skipExisting = options.skipExistingFiles,
                        // WhatsApp photos/videos/voice notes/crypt14-15 backups are already compressed/encrypted
                        allowCompression = false,
                        enableLargeFileStriping = enableLargeFileStriping,
                        plannedRelPaths = plannedRelPaths,
                        ctrlOut = ctrlOut,
                        ctrlInp = ctrlInp,
                        sharedQueue = sharedQueue,
                        totalPlannedBytes = totalPlannedBytes,
                        totalPlannedFiles = totalPlannedFiles,
                        skippedFilesCount = skippedFilesCount,
                        skippedBytesSaved = skippedBytesSaved,
                        reportProgress = ::reportProgress
                    )
                }

                if (options.selectedPaths.isNotEmpty()) {
                    enqueueSelectedPathsWork(
                        selectedPaths = options.selectedPaths,
                        skipExisting = options.skipExistingFiles,
                        allowCompression = options.compressAppData,
                        enableLargeFileStriping = enableLargeFileStriping,
                        plannedRelPaths = plannedRelPaths,
                        ctrlOut = ctrlOut,
                        ctrlInp = ctrlInp,
                        sharedQueue = sharedQueue,
                        totalPlannedBytes = totalPlannedBytes,
                        totalPlannedFiles = totalPlannedFiles,
                        skippedFilesCount = skippedFilesCount,
                        skippedBytesSaved = skippedBytesSaved,
                        reportProgress = ::reportProgress
                    )
                }

                // Broadcast exact total planned data & file count to receiver over control channel
                val finalPlannedBytes = totalPlannedBytes.get()
                val finalPlannedFiles = totalPlannedFiles.get()
                ctrlOut.writeByte(CMD_UPDATE_PLAN.toInt())
                ctrlOut.writeLong(finalPlannedBytes)
                ctrlOut.writeInt(finalPlannedFiles)
                ctrlOut.flush()

                _state.value = _state.value.copy(
                    totalBytesToTransfer = finalPlannedBytes,
                    totalFilesToTransfer = finalPlannedFiles,
                    completedAppsCount = completedAppsCount.get()
                )
                if (finalPlannedBytes > 0L) {
                    appendLog("Total to transfer: ${NetworkUtils.formatBytes(finalPlannedBytes)} ($finalPlannedFiles items)")
                } else {
                    appendLog("Delta Sync: all files & app data already up-to-date on receiver!")
                }

                // 4) Run parallel Dual-Path work-stealing workers with automatic self-healing socket reconnect
                //    (so a transient Broken pipe / Wi-Fi hop never aborts a 90+ GB clone!)
                coroutineScope {
                    workerSockets.mapIndexed { workerIdx, (initialWs, initialIsSecondary) ->
                        async(Dispatchers.IO) {
                            var ws = initialWs
                            var isSecondary = initialIsSecondary
                            var wOut = DataOutputStream(BufferedOutputStream(ws.getOutputStream(), CHUNK_BUF_BYTES))
                            val deflater = Deflater(Deflater.BEST_SPEED, true)
                            val readBuf = ByteArray(CHUNK_BUF_BYTES)
                            var consecutiveReconnects = 0
                            try {
                                while (true) {
                                    ensureActiveTransfer()
                                    val task = if (!isSecondary) {
                                        primaryQueue.poll() ?: sharedQueue.poll()
                                    } else {
                                        sharedQueue.poll() ?: primaryQueue.poll()
                                    } ?: break

                                    try {
                                        when (task) {
                                            is CloneWorkTask.DirectFileBatch -> {
                                                streamDirectFileBatchTask(
                                                    out = wOut,
                                                    task = task,
                                                    readBuf = readBuf,
                                                    deflater = deflater,
                                                    compressionSavedBytes = compressionSavedBytes,
                                                    onBytes = { reportLinkProgress(it, isSecondary, task.phase, task.label) },
                                                    onFileDone = {
                                                        completedFilesCount.incrementAndGet()
                                                    }
                                                )
                                                reportLinkProgress(0L, isSecondary, task.phase, task.label, true)
                                            }
                                            is CloneWorkTask.FileChunk -> {
                                                streamFileChunkTask(
                                                    out = wOut,
                                                    task = task,
                                                    readBuf = readBuf,
                                                    onBytes = { reportLinkProgress(it, isSecondary, task.phase, task.label) }
                                                )
                                                if (task.isLastChunkOfFile) {
                                                    completedFilesCount.incrementAndGet()
                                                }
                                                reportLinkProgress(0L, isSecondary, task.phase, task.label, true)
                                            }
                                            is CloneWorkTask.TarBatch -> {
                                                streamTarBatchTask(
                                                    workerIdx = workerIdx,
                                                    out = wOut,
                                                    task = task,
                                                    deflater = deflater,
                                                    compressionSavedBytes = compressionSavedBytes,
                                                    onBytes = { reportLinkProgress(it, isSecondary, task.phase, task.label) }
                                                )
                                                if (task.fileCount > 0) {
                                                    completedFilesCount.addAndGet(task.fileCount)
                                                    reportLinkProgress(0L, isSecondary, task.phase, task.label, true)
                                                }
                                            }
                                            is CloneWorkTask.AppApkOnly -> {
                                                streamAppApkOnlyTask(
                                                    out = wOut,
                                                    pkg = task.packageName,
                                                    deflater = deflater,
                                                    totalApps = allPackages.size,
                                                    compressionSavedBytes = compressionSavedBytes,
                                                    reportProgress = { d, ph, lbl, f -> reportLinkProgress(d, isSecondary, ph, lbl, f) }
                                                )
                                                completedFilesCount.incrementAndGet()
                                                if (!touchedAppDataPackages.contains(task.packageName)) {
                                                    completedAppsCount.incrementAndGet()
                                                }
                                            }
                                            is CloneWorkTask.AppDataDeltaBatch -> {
                                                streamAppDataDeltaBatchTask(
                                                    workerIdx = workerIdx,
                                                    out = wOut,
                                                    task = task,
                                                    deflater = deflater,
                                                    compressionSavedBytes = compressionSavedBytes,
                                                    reportProgress = { d, ph, lbl, f -> reportLinkProgress(d, isSecondary, ph, lbl, f) }
                                                )
                                                if (task.fileCount > 0) {
                                                    completedFilesCount.addAndGet(task.fileCount)
                                                }
                                            }
                                            is CloneWorkTask.AppBundle -> {
                                                streamAppBundleTask(
                                                    out = wOut,
                                                    pkg = task.packageName,
                                                    allowCompression = task.allowCompression,
                                                    deflater = deflater,
                                                    totalApps = allPackages.size,
                                                    completedAppsCount = completedAppsCount,
                                                    compressionSavedBytes = compressionSavedBytes,
                                                    reportProgress = { d, ph, lbl, f -> reportLinkProgress(d, isSecondary, ph, lbl, f) }
                                                )
                                                completedFilesCount.incrementAndGet()
                                            }
                                        }
                                        consecutiveReconnects = 0
                                    } catch (ioe: java.io.IOException) {
                                        if (senderCancelFlag.get()) throw ioe
                                        // Re-queue interrupted task so it gets retried cleanly over a fresh socket
                                        if (task is CloneWorkTask.AppApkOnly || task is CloneWorkTask.AppBundle) {
                                            primaryQueue.offer(task)
                                        } else {
                                            sharedQueue.offer(task)
                                        }
                                        consecutiveReconnects++
                                        if (consecutiveReconnects > 5) throw ioe
                                        appendLog("Stream #${workerIdx + 1} hit ${ioe.message ?: "link drop"} — auto-reconnecting ($consecutiveReconnects/5)...")
                                        untrackSocket(ws)
                                        runCatching { ws.close() }
                                        delay(1200L * consecutiveReconnects)
                                        ensureActiveTransfer()

                                        val ep = if (isSecondary && consecutiveReconnects <= 2 && secondaryIp != null) {
                                            secondaryIp
                                        } else {
                                            isSecondary = false
                                            primaryIp
                                        }
                                        val newWs = openTurboSocket(ep).also { trackSocket(it) }
                                        val newOut = DataOutputStream(BufferedOutputStream(newWs.getOutputStream(), CHUNK_BUF_BYTES))
                                        newOut.writeInt(PROTOCOL_WORKER_V2)
                                        newOut.writeInt(sessionIdBytes.size)
                                        newOut.write(sessionIdBytes)
                                        newOut.flush()
                                        ws = newWs
                                        wOut = newOut
                                        appendLog("Stream #${workerIdx + 1} reconnected to $ep — resuming seamlessly")
                                    }
                                }
                                wOut.writeByte(SECTION_END.toInt())
                                wOut.flush()
                            } finally {
                                runCatching { deflater.end() }
                                untrackSocket(ws)
                                runCatching { ws.close() }
                            }
                        }
                    }.awaitAll()
                }

                // 4.5) Finalize ownership & SELinux contexts for every app whose /data/data received delta batches
                if (touchedAppDataPackages.isNotEmpty()) {
                    _state.value = _state.value.copy(
                        phase = RootClonePhase.RESTORING_PERMISSIONS,
                        currentSectionLabel = "Restoring UID ownership & SELinux for ${touchedAppDataPackages.size} app(s)...",
                        bytesPerSecond = 0L
                    )
                    for (pkg in touchedAppDataPackages) {
                        val pkgBytes = pkg.toByteArray(Charsets.UTF_8)
                        ctrlOut.writeByte(CMD_FINALIZE_APP_DATA.toInt())
                        ctrlOut.writeInt(pkgBytes.size)
                        ctrlOut.write(pkgBytes)
                        ctrlOut.flush()
                        runCatching { ctrlInp.readByte() }
                        completedAppsCount.incrementAndGet()
                        _state.value = _state.value.copy(completedAppsCount = completedAppsCount.get())
                    }
                }

                // 5) Notify receiver on control socket that all workers finished
                ctrlOut.writeByte(CMD_FINALIZE_MEDIA.toInt())
                ctrlOut.flush()

                appendLog("Waiting for receiver to finish restoring permissions & SELinux...")
                _state.value = _state.value.copy(
                    phase = RootClonePhase.RESTORING_PERMISSIONS,
                    currentSectionLabel = "Receiver finalizing ownership & SELinux contexts...",
                    bytesPerSecond = 0L
                )

                val ackOk = runCatching { ctrlInp.readInt() == PROTOCOL_MAGIC_V2 }.getOrDefault(true)
                if (ackOk) {
                    clearCheckpoint()
                }
                val doneBytes = totalSentBytes.get()
                _state.value = _state.value.copy(
                    isRunning = false,
                    isSending = false,
                    boostActive = false,
                    phase = if (ackOk) RootClonePhase.COMPLETED else RootClonePhase.FAILED,
                    bytesTransferred = doneBytes,
                    totalBytesToTransfer = if (ackOk) doneBytes else maxOf(totalPlannedBytes.get(), doneBytes),
                    totalFilesToTransfer = totalPlannedFiles.get(),
                    completedFilesCount = totalPlannedFiles.get(),
                    bytesPerSecond = 0L,
                    primaryLinkSpeedBps = 0L,
                    secondaryLinkSpeedBps = 0L,
                    skippedFilesCount = skippedFilesCount.get(),
                    skippedBytesSaved = skippedBytesSaved.get(),
                    compressionSavedBytes = compressionSavedBytes.get(),
                    completedAppsCount = if (ackOk) allPackages.size else completedAppsCount.get(),
                    currentSectionLabel = if (ackOk) "Cloned to receiver LocalPulse folder!" else "Receiver reported finalize error",
                    errorMessage = if (ackOk) null else "Receiver failed during finalization"
                )
                appendLog(
                    buildString {
                        append(if (ackOk) "Clone completed into /LocalPulse!" else "Finalization warning")
                        if (skippedFilesCount.get() > 0) {
                            append(" Skipped ${skippedFilesCount.get()} unchanged (${NetworkUtils.formatBytes(skippedBytesSaved.get())}).")
                        }
                        if (compressionSavedBytes.get() > 0L) {
                            append(" Compression saved ${NetworkUtils.formatBytes(compressionSavedBytes.get())}.")
                        }
                    }
                )
            } catch (_: CancellationException) {
                _state.value = _state.value.copy(
                    isRunning = false,
                    isSending = false,
                    boostActive = false,
                    phase = RootClonePhase.CANCELLED,
                    bytesPerSecond = 0L,
                    currentSectionLabel = "Clone cancelled"
                )
            } catch (e: Exception) {
                val msg = e.message ?: "Root Turbo connection failed"
                _state.value = _state.value.copy(
                    isRunning = false,
                    isSending = false,
                    boostActive = false,
                    phase = if (senderCancelFlag.get()) RootClonePhase.CANCELLED else RootClonePhase.FAILED,
                    bytesPerSecond = 0L,
                    errorMessage = if (senderCancelFlag.get()) null else msg,
                    currentSectionLabel = if (senderCancelFlag.get()) "Clone cancelled" else "Failed: $msg"
                )
                appendLog("Error: $msg")
            } finally {
                activeProcesses.forEach { runCatching { it.destroyForcibly() } }
                activeProcesses.clear()
                workerSockets.forEach { (ws, _) ->
                    untrackSocket(ws)
                    runCatching { ws.close() }
                }
                controlSocket?.let {
                    untrackSocket(it)
                    runCatching { it.close() }
                }
                releaseHardwareLocks(locks)
                runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
            }
        }
    }

    private fun openTurboSocket(ip: String): Socket {
        return Socket().apply {
            runCatching { sendBufferSize = SOCKET_BUF_BYTES }
            runCatching { receiveBufferSize = SOCKET_BUF_BYTES }
            runCatching { tcpNoDelay = true }
            runCatching { keepAlive = true }
            // True dual-path pinning: bind via ConnectivityManager Network.bindSocket() AND local subnet IP
            runCatching {
                TlsCertManager.bindSocketToBestNetwork(this, ip)
                val localAddr = TlsCertManager.resolveBestLocalAddressForPeer(ip)
                if (localAddr != null && !isBound) {
                    bind(InetSocketAddress(localAddr, 0))
                }
            }
            connect(InetSocketAddress(ip, ROOT_TURBO_PORT), 10_000)
        }
    }

    /**
     * Queries the receiver's available free disk space in bytes on `/data/media/0` over TCP port 53318.
     * Returns null if the receiver is not armed or unreachable.
     */
    suspend fun queryReceiverFreeSpaceBytes(targetIp: String): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isBlank()) return@withContext null
        runCatching {
            val sock = Socket().apply {
                soTimeout = 4000
                runCatching {
                    val localAddr = TlsCertManager.resolveBestLocalAddressForPeer(cleanIp)
                    if (localAddr != null) bind(InetSocketAddress(localAddr, 0))
                }
                connect(InetSocketAddress(cleanIp, ROOT_TURBO_PORT), 3500)
            }
            sock.use { s ->
                val out = DataOutputStream(s.getOutputStream())
                val inp = DataInputStream(s.getInputStream())
                out.writeInt(PROTOCOL_PROBE_SPACE)
                out.flush()
                val ack = inp.readInt()
                if (ack == PROTOCOL_PROBE_SPACE) inp.readLong().takeIf { it > 0L } else null
            }
        }.getOrNull()
    }

    /**
     * Lists a directory on a connected 2nd phone running Root Turbo (Port 53318) using `su -mm`,
     * revealing `/LocalPulse`, `DCIM`, `WhatsApp`, `Android/data`, `Android/obb`, etc.
     * Pass `dirPath = "__AUTO__"` to open `/data/media/0/LocalPulse` automatically when populated,
     * otherwise `/data/media/0`.
     */
    suspend fun listRemoteRootDirectory(
        peerIp: String,
        dirPath: String = "__AUTO__"
    ): Result<RemoteRootDirListing> = withContext(Dispatchers.IO) {
        val cleanIp = peerIp.trim()
        if (cleanIp.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("2nd phone IP is empty"))
        }
        runCatching {
            openTurboSocket(cleanIp).apply { soTimeout = 15_000 }.use { sock ->
                val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 64 * 1024))
                val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
                out.writeInt(PROTOCOL_LIST_DIR)
                writeUtfString(out, dirPath)
                out.flush()

                val magic = inp.readInt()
                if (magic != PROTOCOL_LIST_DIR) {
                    throw IllegalStateException("2nd phone rejected directory browse (ensure LocalPulse Root receiver is active)")
                }
                val resolvedPath = readUtfString(inp, 4096)
                val localPulseExists = inp.readBoolean()
                val count = inp.readInt().coerceIn(0, 50_000)
                val list = ArrayList<RootDirEntry>(count)
                repeat(count) {
                    val path = readUtfString(inp, 4096)
                    val name = readUtfString(inp, 1024)
                    val isDir = inp.readBoolean()
                    val size = inp.readLong().coerceAtLeast(0L)
                    val mtime = inp.readLong().coerceAtLeast(0L)
                    list.add(
                        RootDirEntry(
                            path = path,
                            name = name,
                            isDirectory = isDir,
                            size = size,
                            lastModifiedMs = mtime
                        )
                    )
                }
                RemoteRootDirListing(
                    resolvedPath = resolvedPath,
                    localPulseExists = localPulseExists,
                    entries = list
                )
            }
        }
    }

    /**
     * Pulls and restores specific folders & files from the 2nd phone straight onto this (primary) phone
     * via Zero-FUSE Root Turbo (`su -mm` + Delta Sync skip-existing + UID/SELinux/MediaStore fix).
     */
    fun startSelectivePullFromPeer(
        sourceIp: String,
        sourceAlias: String,
        selectedPaths: List<String>,
        restoreToLiveStorage: Boolean = true,
        skipExistingFiles: Boolean = true,
        compressData: Boolean = true
    ) {
        val cleanIp = sourceIp.trim()
        val distinctPaths = selectedPaths.map { rootManager.toRootStoragePath(it).trimEnd('/') }
            .filter { it.isNotBlank() }
            .distinct()
        if (cleanIp.isEmpty() || distinctPaths.isEmpty()) return

        senderJob?.cancel()
        senderCancelFlag.set(false)
        senderPausedFlag.set(false)

        val destRoot = if (restoreToLiveStorage) SENDER_STORAGE_ROOT else RECEIVER_CLONE_ROOT
        val emulatedDestRoot = File(rootManager.toEmulatedStoragePath(destRoot))
        runCatching { emulatedDestRoot.mkdirs() }

        senderJob = scope.launch(Dispatchers.IO) {
            val locks = acquireHardwareLocks()
            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
            val startedMs = System.currentTimeMillis()
            val bytesReceived = AtomicLong(0L)
            val completedFiles = AtomicInteger(0)
            val compSaved = AtomicLong(0L)
            val ioBuf = ByteArray(CHUNK_BUF_BYTES)
            val outBuf = ByteArray(CHUNK_BUF_BYTES)
            val inflater = Inflater(true)
            val pendingMtimeFixes = ArrayList<Pair<String, Long>>(DIRECT_BATCH_MAX_FILES)
            val touchedNormalPaths = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
            val touchedRootPaths = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
            var sock: Socket? = null
            var lastSpeedUpdateMs = startedMs
            var lastSpeedBytes = 0L

            fun reportPullProgress(delta: Long, phase: RootClonePhase, label: String, force: Boolean = false) {
                val totalNow = bytesReceived.addAndGet(delta)
                val now = System.currentTimeMillis()
                val elapsed = now - lastSpeedUpdateMs
                if (force || elapsed >= 350L) {
                    val speed = if (elapsed > 0L) ((totalNow - lastSpeedBytes) * 1000L) / elapsed else _state.value.bytesPerSecond
                    lastSpeedUpdateMs = now
                    lastSpeedBytes = totalNow
                    _state.value = _state.value.copy(
                        isRunning = true,
                        isSending = false,
                        phase = phase,
                        bytesTransferred = totalNow,
                        completedFilesCount = completedFiles.get(),
                        bytesPerSecond = speed.coerceAtLeast(0L),
                        compressionSavedBytes = compSaved.get(),
                        currentSectionLabel = label
                    )
                }
            }

            try {
                _state.value = RootTurboTransferState(
                    isRunning = true,
                    isReceiverArmed = _state.value.isReceiverArmed,
                    isSending = false,
                    phase = RootClonePhase.CONNECTING,
                    peerAddress = "$sourceAlias ($cleanIp)",
                    startedAtMs = startedMs,
                    zeroForkDirectActive = true,
                    boostActive = boostSession?.applied == true,
                    currentSectionLabel = "Connecting to $sourceAlias for selective restore...",
                    recentLogs = listOf("Connecting to $sourceAlias ($cleanIp:$ROOT_TURBO_PORT) for selective restore...")
                )

                val s = openTurboSocket(cleanIp).apply { soTimeout = 120_000 }
                sock = s
                trackSocket(s)

                val out = DataOutputStream(BufferedOutputStream(s.getOutputStream(), CHUNK_BUF_BYTES))
                val inp = DataInputStream(BufferedInputStream(s.getInputStream(), CHUNK_BUF_BYTES))

                out.writeInt(PROTOCOL_PULL_PATHS)
                writeUtfString(out, Build.MODEL ?: "Primary Phone")
                out.writeInt(distinctPaths.size)
                distinctPaths.forEach { writeUtfString(out, it) }
                out.writeBoolean(compressData)
                out.flush()

                _state.value = _state.value.copy(
                    phase = RootClonePhase.INDEXING,
                    currentSectionLabel = "Scanning ${distinctPaths.size} selected item(s) on $sourceAlias..."
                )

                val remoteLen = inp.readInt().coerceAtLeast(0)
                val remoteCompressed = ByteArray(remoteLen)
                if (remoteLen > 0) inp.readFully(remoteCompressed)
                val remoteEntries = parsePullIndex(remoteCompressed)

                if (remoteEntries.isEmpty()) {
                    out.writeInt(-1)
                    out.flush()
                    _state.value = _state.value.copy(
                        isRunning = false,
                        boostActive = false,
                        phase = RootClonePhase.COMPLETED,
                        bytesPerSecond = 0L,
                        currentSectionLabel = "No files found inside the selected folders on $sourceAlias."
                    )
                    appendLog("Selective restore: no files matched inside selection on $sourceAlias.")
                    return@launch
                }

                // Compute local file map for Delta Sync skip-existing (normal Java walk for normal folders, root only if protected)
                val localMap = if (skipExistingFiles) {
                    val topTargets = remoteEntries.map { it.relativePath.substringBefore('/') }
                        .filter { it.isNotBlank() && it != "." }
                        .distinct()
                    if (topTargets.isEmpty()) {
                        emptyMap()
                    } else if (distinctPaths.none { needsRootSpecialPermission(it) } &&
                        topTargets.none { needsRootSpecialPermission(it) } &&
                        emulatedDestRoot.canRead()
                    ) {
                        val scanned = HashMap<String, Pair<Long, Long>>(remoteEntries.size)
                        val baseNorm = emulatedDestRoot.absolutePath.trimEnd('/')
                        for (top in topTargets) {
                            val topEntry = File(emulatedDestRoot, top)
                            if (!topEntry.exists()) continue
                            for (f in topEntry.walkTopDown().onEnter { d ->
                                d.name != ".trashed" && d.name != ".thumbnails" && d.canRead()
                            }) {
                                if (!f.isFile || f.name.endsWith(".lp_part")) continue
                                val rel = f.absolutePath.removePrefix("$baseNorm/").trimStart('/')
                                if (rel.isNotEmpty()) {
                                    scanned[rel] = f.length() to (f.lastModified() / 1000L)
                                }
                            }
                        }
                        scanned
                    } else {
                        val quoted = topTargets.joinToString(" ") { rootManager.shellQuote(it) }
                        val localCmd = """
                            cd ${rootManager.shellQuote(destRoot)} 2>/dev/null || exit 0
                            find $quoted -type f ! -name '*.lp_part' ! -path '*/.trashed*' ! -path '*/.thumbnails*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                        """.trimIndent()
                        parseRawIndexLines(rootManager.runRootCommand(localCmd, timeoutSeconds = 180).stdout)
                            .associate { it.relativePath to (it.size to it.mtimeSec) }
                    }
                } else {
                    emptyMap()
                }
                val localLowerMap = HashMap<String, Pair<Long, Long>>(localMap.size).apply {
                    for ((k, v) in localMap) putIfAbsent(k.lowercase(java.util.Locale.ROOT), v)
                }

                val needed = ArrayList<PullIndexedCandidate>(remoteEntries.size)
                var skippedCount = 0
                var skippedBytes = 0L
                for (cand in remoteEntries) {
                    val localMeta = if (skipExistingFiles) {
                        localMap[cand.relativePath] ?: localLowerMap[cand.relativePath.lowercase(java.util.Locale.ROOT)]
                    } else null
                    val remoteAsIndexed = IndexedFileEntry(cand.relativePath, cand.size, cand.mtimeSec)
                    if (skipExistingFiles && isRemoteFileUnchanged(remoteAsIndexed, localMeta)) {
                        skippedCount++
                        skippedBytes += cand.size
                    } else {
                        needed.add(cand)
                    }
                }

                val plannedBytes = needed.sumOf { it.size }
                _state.value = _state.value.copy(
                    phase = RootClonePhase.STREAMING_STORAGE,
                    totalBytesToTransfer = plannedBytes,
                    totalFilesToTransfer = needed.size,
                    skippedFilesCount = skippedCount,
                    skippedBytesSaved = skippedBytes,
                    currentSectionLabel = if (needed.isEmpty()) {
                        "All ${remoteEntries.size} selected file(s) already up-to-date!"
                    } else {
                        "Pulling ${needed.size} file(s) (${NetworkUtils.formatBytes(plannedBytes)}) from $sourceAlias..."
                    }
                )

                out.writeInt(needed.size)
                needed.forEach { out.writeInt(it.index) }
                out.flush()

                if (needed.isEmpty()) {
                    val rootVerifyPaths = distinctPaths.filter { needsRootSpecialPermission(it) }.toSet()
                    val normalVerifyPaths = distinctPaths.filterNot { needsRootSpecialPermission(it) }.toSet()
                    if (rootVerifyPaths.isNotEmpty()) {
                        reportPullProgress(0L, RootClonePhase.RESTORING_PERMISSIONS, "Verifying protected folder permissions & ownership...", true)
                    }
                    finalizePulledPathsOwnership(destRoot, restoreToLiveStorage, normalVerifyPaths, rootVerifyPaths)
                    _state.value = _state.value.copy(
                        isRunning = false,
                        boostActive = false,
                        phase = RootClonePhase.COMPLETED,
                        bytesPerSecond = 0L,
                        currentSectionLabel = "Delta Sync: all ${remoteEntries.size} selected file(s) already identical!"
                    )
                    appendLog("Selective restore: skipped $skippedCount identical file(s).")
                    return@launch
                }

                appendLog("Pulling ${needed.size} file(s) (${NetworkUtils.formatBytes(plannedBytes)}) -> ${if (restoreToLiveStorage) "Internal Storage" else "LocalPulse/"}")

                while (coroutineContext.isActive && !senderCancelFlag.get()) {
                    val frameType = try {
                        inp.readByte()
                    } catch (_: EOFException) {
                        break
                    }
                    if (frameType == PULL_FRAME_END) break

                    when (frameType) {
                        PULL_FRAME_TAR -> {
                            val batchCount = inp.readInt().coerceAtLeast(0)
                            val label = "Restoring small-file batch ($batchCount items)..."
                            extractChunkedTarNormalFirst(
                                inp = inp,
                                destRoot = destRoot,
                                emulatedDestRoot = emulatedDestRoot,
                                isV2Chunked = true,
                                inflater = inflater,
                                compressionSavedBytes = compSaved,
                                sessionCancelled = senderCancelFlag,
                                touchedNormalPaths = touchedNormalPaths,
                                touchedRootPaths = touchedRootPaths,
                                onBytes = { d -> reportPullProgress(d, RootClonePhase.STREAMING_STORAGE, label, false) }
                            )
                            completedFiles.addAndGet(batchCount)
                            reportPullProgress(0L, RootClonePhase.STREAMING_STORAGE, label, true)
                        }
                        PULL_FRAME_FILE -> {
                            val relPath = readUtfString(inp, 8192).trimStart('/')
                            val mtimeSec = inp.readLong()
                            val originalSize = inp.readLong().coerceAtLeast(0L)
                            val flags = inp.readByte()
                            val payloadSize = inp.readLong().coerceAtLeast(0L)

                            if (relPath.isEmpty() || relPath.contains("..")) {
                                skipDataInput(inp, payloadSize, ioBuf)
                                continue
                            }

                            val fileLabel = "Restoring ${relPath.substringAfterLast('/')}..."
                            val forceRootForPath = needsRootSpecialPermission(relPath)
                            val destFile = File(emulatedDestRoot, relPath)
                            val partSuffix = ".pull.${android.os.Process.myPid()}.lp_part"
                            val partFile = File(destFile.parentFile, "${destFile.name}$partSuffix")
                            val directOut = if (!forceRootForPath) {
                                runCatching {
                                    destFile.parentFile?.mkdirs()
                                    val rawFos = java.io.FileOutputStream(partFile)
                                    if (originalSize <= CHUNK_BUF_BYTES.toLong()) rawFos else BufferedOutputStream(rawFos, 256 * 1024)
                                }.getOrNull()
                            } else {
                                null
                            }

                            if (directOut != null) {
                                var writeOk = false
                                try {
                                    directOut.use { sink ->
                                        writeOk = writeIncomingDirectPayload(
                                            inp = inp,
                                            sink = sink,
                                            flags = flags,
                                            payloadSize = payloadSize,
                                            inflater = inflater,
                                            ioBuf = ioBuf,
                                            outBuf = outBuf,
                                            compressionSavedBytes = compSaved,
                                            onBytes = { d -> reportPullProgress(d, RootClonePhase.STREAMING_STORAGE, fileLabel, false) }
                                        )
                                        if (writeOk) runCatching { sink.flush() }
                                    }
                                } finally {
                                    if (!writeOk) runCatching { partFile.delete() }
                                }
                                if (writeOk) {
                                    if (destFile.exists()) runCatching { destFile.delete() }
                                    val renamed = runCatching { partFile.renameTo(destFile) }.getOrDefault(false)
                                    var commitOk = renamed
                                    if (!renamed) {
                                        val qPart = rootManager.shellQuote("$destRoot/${relPath}$partSuffix")
                                        val qDest = rootManager.shellQuote("$destRoot/$relPath")
                                        val mvRes = rootManager.runRootCommand("mv -f $qPart $qDest >/dev/null 2>&1", timeoutSeconds = 10)
                                        commitOk = mvRes.exitCode == 0
                                        if (commitOk) {
                                            touchedRootPaths.add(relPath)
                                        } else {
                                            rootManager.runRootCommand("rm -f $qPart >/dev/null 2>&1 || true", timeoutSeconds = 5)
                                            throw java.io.IOException("Failed to move staged file into destination: $relPath")
                                        }
                                    } else {
                                        touchedNormalPaths.add(relPath)
                                    }
                                    if (commitOk && mtimeSec > 0L) {
                                        val applied = runCatching { destFile.setLastModified(mtimeSec * 1000L) }.getOrDefault(false)
                                        if (!applied) pendingMtimeFixes.add(relPath to mtimeSec)
                                    }
                                }
                            } else {
                                touchedRootPaths.add(relPath)
                                val rootDest = "$destRoot/$relPath"
                                val rootPart = "$rootDest$partSuffix"
                                val qParent = rootManager.shellQuote(rootDest.substringBeforeLast('/'))
                                val qPart = rootManager.shellQuote(rootPart)
                                val qDest = rootManager.shellQuote(rootDest)
                                val proc = rootManager.buildRootProcess("umask 0007; mkdir -p $qParent && cat > $qPart").start()
                                trackProcess(proc)
                                var rootOk = false
                                var commitOk = false
                                try {
                                    var wOk = false
                                    BufferedOutputStream(proc.outputStream, CHUNK_BUF_BYTES).use { sink ->
                                        wOk = writeIncomingDirectPayload(
                                            inp = inp,
                                            sink = sink,
                                            flags = flags,
                                            payloadSize = payloadSize,
                                            inflater = inflater,
                                            ioBuf = ioBuf,
                                            outBuf = outBuf,
                                            compressionSavedBytes = compSaved,
                                            onBytes = { d -> reportPullProgress(d, RootClonePhase.STREAMING_STORAGE, fileLabel, false) }
                                        )
                                        if (wOk) runCatching { sink.flush() }
                                    }
                                    val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                                    rootOk = wOk && (exit == 0)
                                } finally {
                                    untrackProcess(proc)
                                    runCatching { proc.destroyForcibly() }
                                    if (rootOk) {
                                        val mvRes = rootManager.runRootCommand("mv -f $qPart $qDest >/dev/null 2>&1", timeoutSeconds = 10)
                                        commitOk = mvRes.exitCode == 0
                                        if (commitOk && mtimeSec > 0L) {
                                            pendingMtimeFixes.add(relPath to mtimeSec)
                                        } else if (!commitOk) {
                                            rootManager.runRootCommand("rm -f $qPart >/dev/null 2>&1 || true", timeoutSeconds = 5)
                                        }
                                    } else {
                                        rootManager.runRootCommand("rm -f $qPart >/dev/null 2>&1 || true", timeoutSeconds = 5)
                                    }
                                }
                                if (!commitOk) {
                                    throw java.io.IOException("Failed to write or commit protected destination file: $relPath")
                                }
                            }

                            completedFiles.incrementAndGet()
                            if (pendingMtimeFixes.size >= 150) {
                                applyBatchedRootMtimes(pendingMtimeFixes.toList(), baseRoot = destRoot)
                                pendingMtimeFixes.clear()
                            }
                            reportPullProgress(0L, RootClonePhase.STREAMING_STORAGE, fileLabel, true)
                        }
                        else -> break
                    }
                }

                if (pendingMtimeFixes.isNotEmpty()) {
                    withContext(NonCancellable) {
                        applyBatchedRootMtimes(pendingMtimeFixes, baseRoot = destRoot)
                    }
                }

                if (touchedRootPaths.isNotEmpty()) {
                    reportPullProgress(0L, RootClonePhase.RESTORING_PERMISSIONS, "Fixing permissions, UID & SELinux contexts for protected folders...", true)
                }
                finalizePulledPathsOwnership(destRoot, restoreToLiveStorage, touchedNormalPaths, touchedRootPaths)

                val doneBytes = bytesReceived.get()
                val targetDesc = if (restoreToLiveStorage) "Internal Storage" else "LocalPulse/"
                _state.value = _state.value.copy(
                    isRunning = false,
                    isSending = false,
                    boostActive = false,
                    phase = RootClonePhase.COMPLETED,
                    bytesTransferred = doneBytes,
                    totalBytesToTransfer = maxOf(plannedBytes, doneBytes),
                    totalFilesToTransfer = needed.size,
                    completedFilesCount = completedFiles.get(),
                    bytesPerSecond = 0L,
                    compressionSavedBytes = compSaved.get(),
                    currentSectionLabel = "Restored ${completedFiles.get()} file(s) from $sourceAlias into $targetDesc!"
                )
                appendLog("Restored ${completedFiles.get()} file(s) (${NetworkUtils.formatBytes(doneBytes)}) from $sourceAlias into $targetDesc!")
            } catch (ce: CancellationException) {
                if (pendingMtimeFixes.isNotEmpty()) {
                    withContext(NonCancellable) {
                        applyBatchedRootMtimes(pendingMtimeFixes, baseRoot = destRoot)
                    }
                }
                _state.value = _state.value.copy(
                    isRunning = false,
                    isSending = false,
                    boostActive = false,
                    phase = RootClonePhase.CANCELLED,
                    bytesPerSecond = 0L,
                    currentSectionLabel = "Selective restore cancelled — completed files preserved for resume"
                )
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Selective restore failed"
                _state.value = _state.value.copy(
                    isRunning = false,
                    isSending = false,
                    boostActive = false,
                    phase = RootClonePhase.FAILED,
                    bytesPerSecond = 0L,
                    errorMessage = msg,
                    currentSectionLabel = "Selective restore failed: $msg"
                )
                appendLog("Selective restore failed: $msg")
            } finally {
                runCatching { inflater.end() }
                if (sock != null) {
                    untrackSocket(sock)
                    runCatching { sock.close() }
                }
                runCatching { boostSession?.let { rootManager.restoreTransferProcessPriority(it) } }
                releaseHardwareLocks(locks)
            }
        }
    }

    private suspend fun finalizePulledPathsOwnership(
        destRoot: String,
        restoreToLiveStorage: Boolean,
        touchedNormalPaths: Set<String>,
        touchedRootPaths: Set<String>
    ) {
        if (!restoreToLiveStorage) {
            if (touchedRootPaths.isNotEmpty()) {
                rootManager.repairInternalStoragePermissions(
                    relativePaths = touchedRootPaths,
                    baseRoot = RECEIVER_CLONE_ROOT
                )
            }
            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT)),
                    null,
                    null
                )
            }
            return
        }

        if (touchedRootPaths.isNotEmpty()) {
            rootManager.repairInternalStoragePermissions(
                relativePaths = touchedRootPaths,
                baseRoot = destRoot
            )
        }

        val allTouched = LinkedHashSet<String>(touchedNormalPaths.size + touchedRootPaths.size).apply {
            addAll(touchedNormalPaths)
            addAll(touchedRootPaths)
        }
        val scanTargets = allTouched
            .map { rel ->
                val clean = rel.trimStart('/')
                when {
                    clean.startsWith("Android/media/") -> {
                        val pkg = clean.removePrefix("Android/media/").substringBefore('/')
                        if (pkg.isNotBlank()) "Android/media/$pkg" else clean.substringBefore('/')
                    }
                    else -> clean.substringBefore('/')
                }
            }
            .filter { it.isNotBlank() && it != "." && it != "Android" }
            .distinct()
            .map { rootManager.toEmulatedStoragePath("$destRoot/$it") }
            .toTypedArray()
        if (scanTargets.isNotEmpty()) {
            runCatching { MediaScannerConnection.scanFile(context, scanTargets, null, null) }
        }
    }

    /**
     * Pre-Clone Delta Dry-Run & Diff Preview:
     * Connects over a lightweight V2 control channel (0 worker sockets, `isDryRun = true`),
     * queries the receiver's existing index for every enabled section + free disk space,
     * and computes the exact unchanged vs new/modified diff without transferring a single file byte.
     */
    suspend fun runDeltaDryRunPreview(
        targetIp: String,
        senderAlias: String,
        options: RootCloneOptions
    ): Result<DeltaDryRunReport> = withContext(Dispatchers.IO) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Target phone IP is empty"))
        }
        if (!options.hasAnythingSelected) {
            return@withContext Result.failure(IllegalArgumentException("Select at least one item to preview"))
        }

        runCatching<DeltaDryRunReport> {
            val startedMs = System.currentTimeMillis()
            val freeBytesDeferred = async { queryReceiverFreeSpaceBytes(cleanIp) }

            val allPackages = buildList {
                if (options.includeWhatsAppFull) add("com.whatsapp")
                options.selectedAppPackages.forEach { pkg ->
                    if (pkg != "com.whatsapp") add(pkg)
                }
            }.distinct()

            val ctrlSocket = openTurboSocket(cleanIp)
            try {
                ctrlSocket.soTimeout = 90_000
                val ctrlOut = DataOutputStream(BufferedOutputStream(ctrlSocket.getOutputStream(), 64 * 1024))
                val ctrlInp = DataInputStream(BufferedInputStream(ctrlSocket.getInputStream(), 64 * 1024))

                val handshake = RootTurboHandshakeDto(
                    sessionId = "dryrun-${UUID.randomUUID()}",
                    senderAlias = senderAlias,
                    includeInternalStorage = options.includeInternalStorage,
                    includeAndroidDataAndObb = options.includeAndroidDataAndObb,
                    includeWhatsAppFull = options.includeWhatsAppFull,
                    totalAppPackages = allPackages.size,
                    parallelStreams = 0,
                    skipExistingFiles = options.skipExistingFiles,
                    compressAppData = options.compressAppData,
                    supportsDirectBinary = true,
                    isDryRun = true
                )
                val handshakeBytes = handshakeAdapter.toJson(handshake).toByteArray(Charsets.UTF_8)
                ctrlOut.writeInt(PROTOCOL_MAGIC_V2)
                ctrlOut.writeInt(handshakeBytes.size)
                ctrlOut.write(handshakeBytes)
                ctrlOut.flush()

                val magicAck = ctrlInp.readInt()
                if (magicAck != PROTOCOL_MAGIC_V2) {
                    throw IllegalStateException("Receiver rejected Delta Dry-Run handshake")
                }

                val sections = mutableListOf<DeltaDryRunSection>()
                val changedCandidates = ArrayList<DeltaDryRunFileItem>(512)
                val plannedRelPaths = HashSet<String>(4096)

                suspend fun diffScope(scopeId: Byte, sectionName: String) {
                    val localEntries = scanLocalIndexForScope(scopeId)
                    val remoteMap = if (options.skipExistingFiles) {
                        ctrlOut.writeByte(CMD_QUERY_INDEX.toInt())
                        ctrlOut.writeByte(scopeId.toInt())
                        ctrlOut.flush()
                        val remoteLen = ctrlInp.readInt().coerceAtLeast(0)
                        val remoteCompressed = ByteArray(remoteLen)
                        if (remoteLen > 0) ctrlInp.readFully(remoteCompressed)
                        parseCompressedIndex(remoteCompressed)
                    } else {
                        emptyMap()
                    }
                    val remoteLowerMap = HashMap<String, Pair<Long, Long>>(remoteMap.size)
                    for ((k, v) in remoteMap) {
                        remoteLowerMap.putIfAbsent(k.lowercase(java.util.Locale.ROOT), v)
                    }

                    var skippedCount = 0
                    var skippedBytes = 0L
                    var toSendCount = 0
                    var toSendBytes = 0L
                    var newCount = 0
                    var modCount = 0

                    for (entry in localEntries) {
                        val lowerKey = entry.relativePath.lowercase(java.util.Locale.ROOT)
                        if (!plannedRelPaths.add(lowerKey)) continue
                        val remote = if (options.skipExistingFiles) {
                            remoteMap[entry.relativePath] ?: remoteLowerMap[lowerKey]
                        } else {
                            null
                        }
                        if (options.skipExistingFiles && isRemoteFileUnchanged(entry, remote)) {
                            skippedCount++
                            skippedBytes += entry.size
                        } else {
                            toSendCount++
                            toSendBytes += entry.size
                            val status = if (remote == null) DeltaDryRunFileStatus.NEW else DeltaDryRunFileStatus.MODIFIED
                            if (status == DeltaDryRunFileStatus.NEW) newCount++ else modCount++
                            changedCandidates.add(
                                DeltaDryRunFileItem(
                                    relativePath = entry.relativePath,
                                    sectionName = sectionName,
                                    sizeBytes = entry.size,
                                    status = status
                                )
                            )
                        }
                    }

                    sections.add(
                        DeltaDryRunSection(
                            sectionName = sectionName,
                            totalFiles = skippedCount + toSendCount,
                            skippedFiles = skippedCount,
                            skippedBytes = skippedBytes,
                            toSendFiles = toSendCount,
                            toSendBytes = toSendBytes,
                            newFiles = newCount,
                            modifiedFiles = modCount
                        )
                    )
                }

                if (options.includeInternalStorage) {
                    diffScope(SCOPE_INTERNAL_STORAGE, "Internal Storage")
                }
                if (options.includeAndroidDataAndObb) {
                    diffScope(SCOPE_ANDROID_DATA, "Android/data & OBB")
                }
                if (options.includeWhatsAppFull) {
                    diffScope(SCOPE_WHATSAPP_MEDIA, "WhatsApp Media")
                }

                // Diff custom selected paths
                if (options.selectedPaths.isNotEmpty()) {
                    val distinctPaths = options.selectedPaths
                        .map { rootManager.toRootStoragePath(it).trimEnd('/') }
                        .filter { it.isNotBlank() }
                        .distinct()
                    val remoteMap = if (options.skipExistingFiles && distinctPaths.isNotEmpty()) {
                        ctrlOut.writeByte(CMD_QUERY_INDEX.toInt())
                        ctrlOut.writeByte(SCOPE_SELECTED_ENTRIES.toInt())
                        ctrlOut.flush()
                        val remoteLen = ctrlInp.readInt().coerceAtLeast(0)
                        val remoteCompressed = ByteArray(remoteLen)
                        if (remoteLen > 0) ctrlInp.readFully(remoteCompressed)
                        parseCompressedIndex(remoteCompressed)
                    } else {
                        emptyMap()
                    }
                    val remoteLowerMap = HashMap<String, Pair<Long, Long>>(remoteMap.size)
                    for ((k, v) in remoteMap) {
                        remoteLowerMap.putIfAbsent(k.lowercase(java.util.Locale.ROOT), v)
                    }

                    val groupedByBase = LinkedHashMap<String, MutableList<String>>()
                    for (raw in distinctPaths) {
                        val (baseDir, relArg) = when {
                            raw == SENDER_STORAGE_ROOT -> SENDER_STORAGE_ROOT to "."
                            raw.startsWith("$SENDER_STORAGE_ROOT/") -> SENDER_STORAGE_ROOT to raw.removePrefix("$SENDER_STORAGE_ROOT/")
                            else -> {
                                val f = File(raw)
                                (f.parentFile?.absolutePath ?: "/") to f.name.ifBlank { "." }
                            }
                        }
                        groupedByBase.getOrPut(baseDir) { mutableListOf() }.add(relArg)
                    }

                    var skippedCount = 0
                    var skippedBytes = 0L
                    var toSendCount = 0
                    var toSendBytes = 0L
                    var newCount = 0
                    var modCount = 0

                    for ((baseDir, targets) in groupedByBase) {
                        val quotedTargets = targets.joinToString(" ") { rootManager.shellQuote(it) }
                        val scanCmd = """
                            cd ${rootManager.shellQuote(baseDir)} 2>/dev/null || exit 0
                            find $quotedTargets -type f ! -name '*.lp_part' ! -path '*/.trashed*' ! -path '*/.thumbnails*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                        """.trimIndent()
                        val entries = parseRawIndexLines(rootManager.runRootCommand(scanCmd, timeoutSeconds = 300).stdout)
                        for (entry in entries) {
                            val lowerKey = entry.relativePath.lowercase(java.util.Locale.ROOT)
                            if (!plannedRelPaths.add(lowerKey)) continue
                            val remote = if (options.skipExistingFiles) {
                                remoteMap[entry.relativePath] ?: remoteLowerMap[lowerKey]
                            } else {
                                null
                            }
                            if (options.skipExistingFiles && isRemoteFileUnchanged(entry, remote)) {
                                skippedCount++
                                skippedBytes += entry.size
                            } else {
                                toSendCount++
                                toSendBytes += entry.size
                                val status = if (remote == null) DeltaDryRunFileStatus.NEW else DeltaDryRunFileStatus.MODIFIED
                                if (status == DeltaDryRunFileStatus.NEW) newCount++ else modCount++
                                changedCandidates.add(
                                    DeltaDryRunFileItem(
                                        relativePath = entry.relativePath,
                                        sectionName = "Selected Folders",
                                        sizeBytes = entry.size,
                                        status = status
                                    )
                                )
                            }
                        }
                    }

                    sections.add(
                        DeltaDryRunSection(
                            sectionName = "Selected Folders",
                            totalFiles = skippedCount + toSendCount,
                            skippedFiles = skippedCount,
                            skippedBytes = skippedBytes,
                            toSendFiles = toSendCount,
                            toSendBytes = toSendBytes,
                            newFiles = newCount,
                            modifiedFiles = modCount
                        )
                    )
                }

                // Diff selected app packages (APKs + /data/data)
                if (allPackages.isNotEmpty()) {
                    var appSkippedFiles = 0
                    var appSkippedBytes = 0L
                    var appSendFiles = 0
                    var appSendBytes = 0L
                    var appNewFiles = 0
                    var appModFiles = 0

                    for (pkg in allPackages) {
                        val safePkg = sanitizePackageName(pkg)
                        val localScript = """
                            VC=${'$'}(dumpsys package ${rootManager.shellQuote(safePkg)} 2>/dev/null | grep -m1 'versionCode=' | sed 's/.*versionCode=\([0-9]*\).*/\1/')
                            APK_B=0
                            for ap in ${'$'}(pm path ${rootManager.shellQuote(safePkg)} 2>/dev/null | sed 's/^package://'); do
                                [ -f "${'$'}ap" ] || continue
                                SZ=${'$'}(stat -c '%s' "${'$'}ap" 2>/dev/null || wc -c < "${'$'}ap")
                                APK_B=${'$'}((APK_B + ${'$'}{SZ:-0}))
                            done
                            echo "META|${'$'}{VC:-0}|${'$'}{APK_B:-0}"
                            DATA_DIR="/data/user/0/$safePkg"
                            [ -d "${'$'}DATA_DIR" ] || DATA_DIR="/data/data/$safePkg"
                            if [ -d "${'$'}DATA_DIR" ]; then
                                cd "${'$'}DATA_DIR" && find . -type f ! -path './cache/*' ! -path './code_cache/*' ! -path './lib/*' ! -path './no_backup/*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                            fi
                        """.trimIndent()
                        val localRes = rootManager.runRootCommand(localScript, timeoutSeconds = 45)
                        var localVc = 0L
                        var localApkB = 0L
                        val dataSb = StringBuilder()
                        localRes.stdout.lineSequence().forEach { line ->
                            if (line.startsWith("META|")) {
                                val p = line.split('|')
                                localVc = p.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                                localApkB = p.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L
                            } else if (line.contains('|')) {
                                dataSb.append(line).append('\n')
                            }
                        }
                        val localDataEntries = parseRawIndexLines(dataSb.toString())

                        var remoteInstalled = false
                        var remoteVc = 0L
                        var remoteDataMap: Map<String, Pair<Long, Long>> = emptyMap()
                        if (options.skipExistingFiles) {
                            val pkgBytes = safePkg.toByteArray(Charsets.UTF_8)
                            ctrlOut.writeByte(CMD_QUERY_APP_STATE.toInt())
                            ctrlOut.writeInt(pkgBytes.size)
                            ctrlOut.write(pkgBytes)
                            ctrlOut.flush()
                            remoteInstalled = ctrlInp.readBoolean()
                            remoteVc = ctrlInp.readLong()
                            val rLen = ctrlInp.readInt().coerceAtLeast(0)
                            val rComp = ByteArray(rLen)
                            if (rLen > 0) ctrlInp.readFully(rComp)
                            remoteDataMap = parseCompressedIndex(rComp)
                        }

                        if (localApkB > 0L) {
                            if (options.skipExistingFiles && remoteInstalled && remoteVc == localVc && localVc > 0L) {
                                appSkippedFiles++
                                appSkippedBytes += localApkB
                            } else {
                                appSendFiles++
                                appSendBytes += localApkB
                                val status = if (remoteInstalled) DeltaDryRunFileStatus.MODIFIED else DeltaDryRunFileStatus.NEW
                                if (status == DeltaDryRunFileStatus.NEW) appNewFiles++ else appModFiles++
                                changedCandidates.add(
                                    DeltaDryRunFileItem(
                                        relativePath = "$safePkg (APK bundle)",
                                        sectionName = "Apps & Data",
                                        sizeBytes = localApkB,
                                        status = status
                                    )
                                )
                            }
                        }

                        val remoteLower = HashMap<String, Pair<Long, Long>>(remoteDataMap.size)
                        for ((k, v) in remoteDataMap) remoteLower.putIfAbsent(k.lowercase(java.util.Locale.ROOT), v)

                        for (entry in localDataEntries) {
                            val remote = if (options.skipExistingFiles) {
                                remoteDataMap[entry.relativePath] ?: remoteLower[entry.relativePath.lowercase(java.util.Locale.ROOT)]
                            } else {
                                null
                            }
                            if (options.skipExistingFiles && isRemoteFileUnchanged(entry, remote)) {
                                appSkippedFiles++
                                appSkippedBytes += entry.size
                            } else {
                                appSendFiles++
                                appSendBytes += entry.size
                                val status = if (remote == null) DeltaDryRunFileStatus.NEW else DeltaDryRunFileStatus.MODIFIED
                                if (status == DeltaDryRunFileStatus.NEW) appNewFiles++ else appModFiles++
                                changedCandidates.add(
                                    DeltaDryRunFileItem(
                                        relativePath = "$safePkg/${entry.relativePath}",
                                        sectionName = "Apps & Data",
                                        sizeBytes = entry.size,
                                        status = status
                                    )
                                )
                            }
                        }
                    }

                    sections.add(
                        DeltaDryRunSection(
                            sectionName = "Apps & Data (${allPackages.size})",
                            totalFiles = appSkippedFiles + appSendFiles,
                            skippedFiles = appSkippedFiles,
                            skippedBytes = appSkippedBytes,
                            toSendFiles = appSendFiles,
                            toSendBytes = appSendBytes,
                            newFiles = appNewFiles,
                            modifiedFiles = appModFiles
                        )
                    )
                }

                val skippedFilesTotal = sections.sumOf { it.skippedFiles }
                val skippedBytesTotal = sections.sumOf { it.skippedBytes }
                val toSendFilesTotal = sections.sumOf { it.toSendFiles }
                val toSendBytesTotal = sections.sumOf { it.toSendBytes }
                val newFilesTotal = sections.sumOf { it.newFiles }
                val modifiedFilesTotal = sections.sumOf { it.modifiedFiles }
                val topChanged = changedCandidates
                    .sortedByDescending { it.sizeBytes }
                    .take(150)

                DeltaDryRunReport(
                    targetIp = cleanIp,
                    scannedAtMs = System.currentTimeMillis(),
                    durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                    totalScannedFiles = skippedFilesTotal + toSendFilesTotal,
                    totalScannedBytes = skippedBytesTotal + toSendBytesTotal,
                    skippedFilesCount = skippedFilesTotal,
                    skippedBytes = skippedBytesTotal,
                    toSendFilesCount = toSendFilesTotal,
                    toSendBytes = toSendBytesTotal,
                    newFilesCount = newFilesTotal,
                    modifiedFilesCount = modifiedFilesTotal,
                    receiverFreeBytes = freeBytesDeferred.await(),
                    sections = sections,
                    sampleChangedFiles = topChanged,
                    optionsSnapshot = options
                )
            } finally {
                runCatching { ctrlSocket.close() }
            }
        }
    }

    private suspend fun estimateSelectedPackagesBytes(packages: List<String>): Long {
        if (packages.isEmpty()) return 0L
        val quoted = packages.joinToString(" ") { rootManager.shellQuote(it) }
        val script = """
            TOTAL_B=0
            for pkg in $quoted; do
                for ap in ${'$'}(pm path "${'$'}pkg" 2>/dev/null | sed 's/^package://'); do
                    [ -f "${'$'}ap" ] || continue
                    SZ=${'$'}(stat -c '%s' "${'$'}ap" 2>/dev/null || wc -c < "${'$'}ap")
                    TOTAL_B=${'$'}((TOTAL_B + ${'$'}{SZ:-0}))
                done
                DATA_DIR="/data/user/0/${'$'}pkg"
                [ -d "${'$'}DATA_DIR" ] || DATA_DIR="/data/data/${'$'}pkg"
                if [ -d "${'$'}DATA_DIR" ]; then
                    DB=${'$'}(cd "${'$'}DATA_DIR" && find . -type f ! -path './cache/*' ! -path './code_cache/*' ! -path './lib/*' ! -path './no_backup/*' -exec stat -c '%s' {} + 2>/dev/null | awk '{s+=$1} END{printf "%.0f\n", s}')
                    TOTAL_B=${'$'}((TOTAL_B + ${'$'}{DB:-0}))
                fi
            done
            echo "${'$'}TOTAL_B"
        """.trimIndent()
        val res = rootManager.runRootCommand(script, timeoutSeconds = 25)
        return res.stdout.lines().lastOrNull { it.trim().all(Char::isDigit) && it.trim().isNotEmpty() }?.trim()?.toLongOrNull() ?: 0L
    }

    /**
     * Plans incremental Delta Sync for selected apps (including `com.whatsapp`):
     * - Queries receiver's installed versionCode + `/data/data/<pkg>` file index via `CMD_QUERY_APP_STATE`.
     * - Skips APK transfer if the exact same `versionCode` is already installed on the receiver.
     * - Diffs every file under `/data/data/<pkg>` (excluding `cache`, `code_cache`, `lib`, `no_backup`)
     *   against the receiver's index so repeat backups ONLY send new/modified files.
     * - Splits changed `/data/data/<pkg>` files into parallel 16 MB batches across BOTH USB + Wi-Fi
     *   (routing giant single files >= 32 MB like `msgstore.db` to `primaryQueue` so USB 3.2 grabs them first!).
     * - Computes EXACT byte counts so the progress bar tracks accurately to 100% (fixes the 85% bug).
     */
    private suspend fun enqueuePackagesDeltaWork(
        packages: List<String>,
        skipExisting: Boolean,
        allowCompression: Boolean,
        ctrlOut: DataOutputStream,
        ctrlInp: DataInputStream,
        primaryQueue: java.util.concurrent.ConcurrentLinkedQueue<CloneWorkTask>,
        sharedQueue: java.util.concurrent.ConcurrentLinkedQueue<CloneWorkTask>,
        touchedAppDataPackages: MutableList<String>,
        totalPlannedBytes: AtomicLong,
        totalPlannedFiles: AtomicInteger,
        skippedFilesCount: AtomicInteger,
        skippedBytesSaved: AtomicLong,
        completedAppsCount: AtomicInteger,
        reportProgress: (Long, RootClonePhase, String, Boolean) -> Unit
    ) {
        for (pkg in packages) {
            ensureActiveTransfer()
            val safePkg = sanitizePackageName(pkg)
            val label = if (safePkg == "com.whatsapp") "WhatsApp" else safePkg
            reportProgress(0L, RootClonePhase.INDEXING, "Indexing $label (APKs & /data/data) for Delta Sync...", true)

            // 1) Inspect sender's local versionCode, exact .apk size, and /data/data file index in ONE root call
            val localScript = """
                am force-stop ${rootManager.shellQuote(safePkg)} >/dev/null 2>&1 || true
                VC=${'$'}(dumpsys package ${rootManager.shellQuote(safePkg)} 2>/dev/null | grep -m1 'versionCode=' | sed 's/.*versionCode=\([0-9]*\).*/\1/')
                APK_B=0
                for ap in ${'$'}(pm path ${rootManager.shellQuote(safePkg)} 2>/dev/null | sed 's/^package://'); do
                    [ -f "${'$'}ap" ] || continue
                    SZ=${'$'}(stat -c '%s' "${'$'}ap" 2>/dev/null || wc -c < "${'$'}ap")
                    APK_B=${'$'}((APK_B + ${'$'}{SZ:-0}))
                done
                echo "META|${'$'}{VC:-0}|${'$'}{APK_B:-0}"
                DATA_DIR="/data/user/0/$safePkg"
                [ -d "${'$'}DATA_DIR" ] || DATA_DIR="/data/data/$safePkg"
                if [ -d "${'$'}DATA_DIR" ]; then
                    cd "${'$'}DATA_DIR" && find . -type f ! -path './cache/*' ! -path './code_cache/*' ! -path './lib/*' ! -path './no_backup/*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                fi
            """.trimIndent()
            val localRes = rootManager.runRootCommand(localScript, timeoutSeconds = 60)
            var localVersionCode = 0L
            var localApkBytes = 0L
            val dataLines = StringBuilder()
            localRes.stdout.lineSequence().forEach { line ->
                if (line.startsWith("META|")) {
                    val p = line.split('|')
                    localVersionCode = p.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                    localApkBytes = p.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L
                } else if (line.contains('|')) {
                    dataLines.append(line).append('\n')
                }
            }
            val localDataEntries = parseRawIndexLines(dataLines.toString())

            // 2) Query receiver's installed state + /data/data index when Delta Sync is enabled
            var remoteInstalled = false
            var remoteVersionCode = 0L
            var remoteDataMap: HashMap<String, Pair<Long, Long>> = HashMap()
            if (skipExisting) {
                val pkgBytes = safePkg.toByteArray(Charsets.UTF_8)
                ctrlOut.writeByte(CMD_QUERY_APP_STATE.toInt())
                ctrlOut.writeInt(pkgBytes.size)
                ctrlOut.write(pkgBytes)
                ctrlOut.flush()

                remoteInstalled = ctrlInp.readBoolean()
                remoteVersionCode = ctrlInp.readLong()
                val idxLen = ctrlInp.readInt().coerceAtLeast(0)
                val idxCompressed = ByteArray(idxLen)
                if (idxLen > 0) ctrlInp.readFully(idxCompressed)
                remoteDataMap = parseCompressedIndex(idxCompressed)
            }

            // 3) Decide whether APKs need to be sent
            val needApk = localApkBytes > 0L && (
                !skipExisting ||
                    !remoteInstalled ||
                    (localVersionCode > 0L && remoteVersionCode != localVersionCode)
                )
            if (needApk) {
                val pkgBytes = safePkg.toByteArray(Charsets.UTF_8)
                ctrlOut.writeByte(CMD_REGISTER_PENDING_APK.toInt())
                ctrlOut.writeInt(pkgBytes.size)
                ctrlOut.write(pkgBytes)
                ctrlOut.flush()

                primaryQueue.offer(CloneWorkTask.AppApkOnly(safePkg))
                totalPlannedBytes.addAndGet(localApkBytes)
                totalPlannedFiles.incrementAndGet()
            } else if (localApkBytes > 0L) {
                skippedFilesCount.incrementAndGet()
                skippedBytesSaved.addAndGet(localApkBytes)
            }

            // 4) Diff /data/data/<pkg> files against receiver index
            val toSendData = mutableListOf<IndexedFileEntry>()
            var appSkippedFiles = 0
            var appSkippedBytes = 0L
            for (entry in localDataEntries) {
                if (entry.relativePath.contains('\n') || entry.relativePath.contains('\r')) continue
                val remote = remoteDataMap[entry.relativePath]
                if (skipExisting && isRemoteFileUnchanged(entry, remote)) {
                    appSkippedFiles++
                    appSkippedBytes += entry.size
                } else {
                    toSendData.add(entry)
                }
            }

            if (appSkippedFiles > 0) {
                skippedFilesCount.addAndGet(appSkippedFiles)
                skippedBytesSaved.addAndGet(appSkippedBytes)
            }

            val toSendDataBytes = toSendData.sumOf { it.size }
            if (toSendData.isNotEmpty()) {
                totalPlannedBytes.addAndGet(toSendDataBytes)
                totalPlannedFiles.addAndGet(toSendData.size)
                touchedAppDataPackages.add(safePkg)

                // Sort largest-first: huge DBs (>= 32 MB like msgstore.db) go to primaryQueue (USB 3.2),
                // while all other delta files split into parallel 16 MB batches across USB + Wi-Fi!
                val sorted = toSendData.sortedByDescending { it.size }
                val heavySingleFiles = mutableListOf<IndexedFileEntry>()
                val regularFiles = mutableListOf<IndexedFileEntry>()
                for (e in sorted) {
                    if (e.size >= LARGE_FILE_STRIPE_THRESHOLD_BYTES) {
                        heavySingleFiles.add(e)
                    } else {
                        regularFiles.add(e)
                    }
                }

                val regularBatches = mutableListOf<List<String>>()
                var curPaths = mutableListOf<String>()
                var curBytes = 0L
                for (e in regularFiles) {
                    curPaths.add(e.relativePath)
                    curBytes += e.size
                    if (curPaths.size >= APP_DATA_DELTA_BATCH_MAX_FILES || curBytes >= APP_DATA_DELTA_BATCH_MAX_BYTES) {
                        regularBatches.add(curPaths)
                        curPaths = mutableListOf()
                        curBytes = 0L
                    }
                }
                if (curPaths.isNotEmpty()) regularBatches.add(curPaths)

                val totalBatches = heavySingleFiles.size + regularBatches.size
                var idx = 1
                for (heavy in heavySingleFiles) {
                    primaryQueue.offer(
                        CloneWorkTask.AppDataDeltaBatch(
                            packageName = safePkg,
                            relativePaths = listOf(heavy.relativePath),
                            allowCompression = allowCompression && !isPreCompressedFile(heavy.relativePath),
                            fileCount = 1,
                            batchIndex = idx++,
                            totalBatches = totalBatches
                        )
                    )
                }
                for (batchPaths in regularBatches) {
                    sharedQueue.offer(
                        CloneWorkTask.AppDataDeltaBatch(
                            packageName = safePkg,
                            relativePaths = batchPaths,
                            allowCompression = allowCompression,
                            fileCount = batchPaths.size,
                            batchIndex = idx++,
                            totalBatches = totalBatches
                        )
                    )
                }
                appendLog(
                    "$label App Data: sending ${toSendData.size} changed file(s) (${NetworkUtils.formatBytes(toSendDataBytes)}) in $totalBatches parallel batch(es)" +
                        (if (appSkippedFiles > 0) " • skipped $appSkippedFiles unchanged (${NetworkUtils.formatBytes(appSkippedBytes)})" else "") +
                        (if (!needApk && localApkBytes > 0L) " • APK up-to-date" else "")
                )
            } else {
                if (!needApk) {
                    completedAppsCount.incrementAndGet()
                    appendLog("$label: 100% up-to-date on receiver (Delta Sync skipped APK + $appSkippedFiles data file(s), saved ${NetworkUtils.formatBytes(localApkBytes + appSkippedBytes)})")
                } else {
                    appendLog("$label: queuing APK (${NetworkUtils.formatBytes(localApkBytes)}), /data/data up-to-date")
                }
            }
        }
    }

    private suspend fun enqueueDirectoryWork(
        scopeId: Byte,
        sectionType: Byte,
        baseDir: String,
        phase: RootClonePhase,
        displayName: String,
        skipExisting: Boolean,
        allowCompression: Boolean,
        enableLargeFileStriping: Boolean,
        plannedRelPaths: MutableSet<String>,
        ctrlOut: DataOutputStream,
        ctrlInp: DataInputStream,
        sharedQueue: java.util.concurrent.ConcurrentLinkedQueue<CloneWorkTask>,
        totalPlannedBytes: AtomicLong,
        totalPlannedFiles: AtomicInteger,
        skippedFilesCount: AtomicInteger,
        skippedBytesSaved: AtomicLong,
        reportProgress: (Long, RootClonePhase, String, Boolean) -> Unit
    ) {
        ensureActiveTransfer()
        if (!skipExisting) {
            reportProgress(0L, RootClonePhase.INDEXING, "Indexing $displayName for zero-fork streaming...", true)
            val localEntries = scanLocalIndexForScope(scopeId).filter { entry ->
                plannedRelPaths.add(entry.relativePath.lowercase(java.util.Locale.ROOT))
            }
            val scopeBytes = localEntries.sumOf { it.size }
            val scopeFiles = localEntries.size
            totalPlannedBytes.addAndGet(scopeBytes)
            totalPlannedFiles.addAndGet(scopeFiles)
            enqueueDirectFileBatches(
                entries = localEntries,
                sectionType = sectionType,
                baseDir = baseDir,
                phase = phase,
                displayName = displayName,
                allowCompression = allowCompression,
                enableLargeFileStriping = enableLargeFileStriping,
                sharedQueue = sharedQueue
            )
            return
        }

        reportProgress(0L, RootClonePhase.INDEXING, "Indexing $displayName for incremental resume...", true)
        appendLog("Comparing $displayName index with receiver...")

        // Ask receiver for its existing file index on this scope
        ctrlOut.writeByte(CMD_QUERY_INDEX.toInt())
        ctrlOut.writeByte(scopeId.toInt())
        ctrlOut.flush()

        val remoteLen = ctrlInp.readInt().coerceAtLeast(0)
        val remoteCompressed = ByteArray(remoteLen)
        if (remoteLen > 0) ctrlInp.readFully(remoteCompressed)
        val remoteMap = parseCompressedIndex(remoteCompressed)
        val remoteLowerMap = HashMap<String, Pair<Long, Long>>(remoteMap.size)
        for ((k, v) in remoteMap) {
            remoteLowerMap.putIfAbsent(k.lowercase(java.util.Locale.ROOT), v)
        }

        val localEntries = scanLocalIndexForScope(scopeId)
        val toTransfer = mutableListOf<IndexedFileEntry>()
        var localSkipped = 0
        var localSavedBytes = 0L

        for (entry in localEntries) {
            val lowerKey = entry.relativePath.lowercase(java.util.Locale.ROOT)
            if (!plannedRelPaths.add(lowerKey)) continue
            val remote = remoteMap[entry.relativePath] ?: remoteLowerMap[lowerKey]
            if (isRemoteFileUnchanged(entry, remote)) {
                localSkipped++
                localSavedBytes += entry.size
            } else {
                toTransfer.add(entry)
            }
        }

        val plannedScopeBytes = toTransfer.sumOf { it.size }
        totalPlannedBytes.addAndGet(plannedScopeBytes)
        totalPlannedFiles.addAndGet(toTransfer.size)

        if (localSkipped > 0) {
            skippedFilesCount.addAndGet(localSkipped)
            skippedBytesSaved.addAndGet(localSavedBytes)
            reportProgress(0L, RootClonePhase.INDEXING, "Delta Sync skipped $localSkipped unchanged files in $displayName", true)
            appendLog("$displayName: receiver has ${remoteMap.size} file(s) • skipping $localSkipped identical (${NetworkUtils.formatBytes(localSavedBytes)}), sending ${toTransfer.size} remaining (${NetworkUtils.formatBytes(plannedScopeBytes)})")
        } else {
            appendLog("$displayName: receiver has ${remoteMap.size} file(s) • queuing ${toTransfer.size} file(s) (${NetworkUtils.formatBytes(plannedScopeBytes)}) for zero-fork direct streaming")
            if (remoteMap.isNotEmpty() && toTransfer.isNotEmpty()) {
                val sample = toTransfer.first()
                val sampleRemote = remoteMap[sample.relativePath] ?: remoteLowerMap[sample.relativePath.lowercase(java.util.Locale.ROOT)]
                if (sampleRemote != null) {
                    appendLog("Delta diff sample: ${sample.relativePath} local=(${sample.size}B, t=${sample.mtimeSec}) vs remote=(${sampleRemote.first}B, t=${sampleRemote.second})")
                } else {
                    appendLog("Delta path sample: local='${sample.relativePath}' not in receiver (sample remote='${remoteMap.keys.first()}')")
                }
            }
        }

        if (toTransfer.isEmpty()) return

        enqueueDirectFileBatches(
            entries = toTransfer,
            sectionType = sectionType,
            baseDir = baseDir,
            phase = phase,
            displayName = displayName,
            allowCompression = allowCompression,
            enableLargeFileStriping = enableLargeFileStriping,
            sharedQueue = sharedQueue
        )
    }

    private fun enqueueDirectFileBatches(
        entries: List<IndexedFileEntry>,
        sectionType: Byte,
        baseDir: String,
        phase: RootClonePhase,
        displayName: String,
        allowCompression: Boolean,
        enableLargeFileStriping: Boolean,
        sharedQueue: java.util.concurrent.ConcurrentLinkedQueue<CloneWorkTask>
    ) {
        val cleanEntries = entries.filter { !it.relativePath.contains('\n') && !it.relativePath.contains('\r') }
        // Hybrid Turbo Split:
        // - Huge direct-readable files (>= 32 MB) with >= 2 streams -> 16 MB parallel FileChunk stripes
        //   so BOTH USB and Wi-Fi stream the exact same large file simultaneously!
        // - Medium/large files (512 KB..32 MB) -> Zero-Fork Direct Binary (largest first)
        // - Small files (< 512 KB, e.g. tens of thousands of WhatsApp stickers/images/voice notes) OR protected
        //   Android/data paths -> Parallel Zero-FUSE TarBatch directly under /data/media/0.
        val useZeroFuseTarForAll = sectionType == SECTION_ANDROID_DATA
        val largeDirectEntries = mutableListOf<IndexedFileEntry>()
        val smallZeroFuseEntries = mutableListOf<IndexedFileEntry>()
        for (entry in cleanEntries) {
            if (!useZeroFuseTarForAll && entry.size >= SMALL_FILE_TAR_THRESHOLD_BYTES) {
                largeDirectEntries.add(entry)
            } else {
                smallZeroFuseEntries.add(entry)
            }
        }

        // 1) Enqueue large files largest-first (striping >= 32 MB files into 16 MB Dual-Path chunks!)
        val sortedLarge = largeDirectEntries.sortedByDescending { it.size }
        var currentBatch = mutableListOf<IndexedFileEntry>()
        var currentBytes = 0L
        var batchIdx = 1
        for (entry in sortedLarge) {
            val cleanRel = entry.relativePath.trimStart('/')
            val rootFullPath = "${baseDir.trimEnd('/')}/$cleanRel"
            val directFile = File(rootManager.toEmulatedStoragePath(rootFullPath))
            val canStripeDirect = enableLargeFileStriping &&
                entry.size >= LARGE_FILE_STRIPE_THRESHOLD_BYTES &&
                cleanRel.isNotEmpty() &&
                !cleanRel.contains("..") &&
                directFile.isFile &&
                directFile.canRead() &&
                directFile.length() == entry.size

            if (canStripeDirect) {
                var offset = 0L
                val totalLen = entry.size
                val totalParts = ((totalLen + LARGE_FILE_STRIPE_CHUNK_BYTES - 1L) / LARGE_FILE_STRIPE_CHUNK_BYTES).toInt()
                var partNum = 1
                while (offset < totalLen) {
                    val len = minOf(LARGE_FILE_STRIPE_CHUNK_BYTES, totalLen - offset)
                    val isLast = (offset + len) >= totalLen
                    sharedQueue.offer(
                        CloneWorkTask.FileChunk(
                            baseDir = baseDir,
                            relativePath = cleanRel,
                            totalFileSize = totalLen,
                            mtimeSec = entry.mtimeSec,
                            chunkOffset = offset,
                            chunkLen = len,
                            phase = phase,
                            label = "Dual-Path striping ${directFile.name} ($partNum/$totalParts)...",
                            isLastChunkOfFile = isLast
                        )
                    )
                    offset += len
                    partNum++
                }
                continue
            }

            currentBatch.add(entry)
            currentBytes += entry.size
            if (currentBatch.size >= DIRECT_BATCH_MAX_FILES || currentBytes >= DIRECT_BATCH_MAX_BYTES) {
                sharedQueue.offer(
                    CloneWorkTask.DirectFileBatch(
                        sectionType = sectionType,
                        baseDir = baseDir,
                        phase = phase,
                        label = "Direct streaming $displayName (batch #$batchIdx)...",
                        entries = currentBatch,
                        allowCompression = allowCompression
                    )
                )
                batchIdx++
                currentBatch = mutableListOf()
                currentBytes = 0L
            }
        }
        if (currentBatch.isNotEmpty()) {
            sharedQueue.offer(
                CloneWorkTask.DirectFileBatch(
                    sectionType = sectionType,
                    baseDir = baseDir,
                    phase = phase,
                    label = "Direct streaming $displayName (batch #$batchIdx)...",
                    entries = currentBatch,
                    allowCompression = allowCompression
                )
            )
        }

        // 2) Enqueue small files & restricted Android/data files in parallel Zero-FUSE tar batches
        //    (raw uncompressed for WhatsApp media so CPU never bottlenecks on already-compressed media)
        if (smallZeroFuseEntries.isNotEmpty()) {
            val tarAllowCompress = allowCompression && sectionType != SECTION_WHATSAPP_MEDIA
            var tarPaths = mutableListOf<String>()
            var tarBytes = 0L
            var tarBatchIdx = 1
            for (entry in smallZeroFuseEntries) {
                tarPaths.add(entry.relativePath)
                tarBytes += entry.size
                if (tarPaths.size >= SMALL_TAR_BATCH_MAX_FILES || tarBytes >= SMALL_TAR_BATCH_MAX_BYTES) {
                    sharedQueue.offer(
                        CloneWorkTask.TarBatch(
                            sectionType = sectionType,
                            baseDir = baseDir,
                            phase = phase,
                            label = "Zero-FUSE turbo batch $displayName (#$tarBatchIdx • ${tarPaths.size} files)...",
                            relativePaths = tarPaths,
                            allowCompression = tarAllowCompress,
                            fileCount = tarPaths.size
                        )
                    )
                    tarBatchIdx++
                    tarPaths = mutableListOf()
                    tarBytes = 0L
                }
            }
            if (tarPaths.isNotEmpty()) {
                sharedQueue.offer(
                    CloneWorkTask.TarBatch(
                        sectionType = sectionType,
                        baseDir = baseDir,
                        phase = phase,
                        label = "Zero-FUSE turbo batch $displayName (#$tarBatchIdx • ${tarPaths.size} files)...",
                        relativePaths = tarPaths,
                        allowCompression = tarAllowCompress,
                        fileCount = tarPaths.size
                    )
                )
            }
        }
    }

    private suspend fun enqueueSelectedPathsWork(
        selectedPaths: List<String>,
        skipExisting: Boolean,
        allowCompression: Boolean,
        enableLargeFileStriping: Boolean,
        plannedRelPaths: MutableSet<String>,
        ctrlOut: DataOutputStream,
        ctrlInp: DataInputStream,
        sharedQueue: java.util.concurrent.ConcurrentLinkedQueue<CloneWorkTask>,
        totalPlannedBytes: AtomicLong,
        totalPlannedFiles: AtomicInteger,
        skippedFilesCount: AtomicInteger,
        skippedBytesSaved: AtomicLong,
        reportProgress: (Long, RootClonePhase, String, Boolean) -> Unit
    ) {
        ensureActiveTransfer()
        val distinctPaths = selectedPaths.map { rootManager.toRootStoragePath(it).trimEnd('/') }
            .filter { it.isNotBlank() }
            .distinct()
        if (distinctPaths.isEmpty()) return

        // Group entries by baseDir so paths under /data/media/0 keep their relative subpath inside LocalPulse
        // without creating a nested LocalPulse/LocalPulse/... folder when source paths live in LocalPulse/.
        val groupedByBase = LinkedHashMap<String, MutableList<String>>()
        for (raw in distinctPaths) {
            val (baseDir, relArg) = when {
                raw == RECEIVER_CLONE_ROOT -> RECEIVER_CLONE_ROOT to "."
                raw.startsWith("$RECEIVER_CLONE_ROOT/") -> RECEIVER_CLONE_ROOT to raw.removePrefix("$RECEIVER_CLONE_ROOT/")
                raw == SENDER_STORAGE_ROOT -> SENDER_STORAGE_ROOT to "."
                raw.startsWith("$SENDER_STORAGE_ROOT/") -> SENDER_STORAGE_ROOT to raw.removePrefix("$SENDER_STORAGE_ROOT/")
                else -> {
                    val f = File(raw)
                    val parent = f.parentFile?.absolutePath ?: "/"
                    parent to f.name.ifBlank { "." }
                }
            }
            groupedByBase.getOrPut(baseDir) { mutableListOf() }.add(relArg)
        }

        if (!skipExisting) {
            reportProgress(0L, RootClonePhase.INDEXING, "Calculating size of selected files/folders...", true)
            for ((baseDir, targets) in groupedByBase) {
                val quotedTargets = targets.joinToString(" ") { rootManager.shellQuote(it) }
                val scanCmd = """
                    cd ${rootManager.shellQuote(baseDir)} 2>/dev/null || exit 0
                    find $quotedTargets -type f ! -name '*.lp_part' ! -path '*/.trashed*' ! -path '*/.thumbnails*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                """.trimIndent()
                val entries = parseRawIndexLines(rootManager.runRootCommand(scanCmd, timeoutSeconds = 600).stdout)
                    .filter { plannedRelPaths.add(it.relativePath.lowercase(java.util.Locale.ROOT)) }
                totalPlannedBytes.addAndGet(entries.sumOf { it.size })
                totalPlannedFiles.addAndGet(entries.size)
                enqueueDirectFileBatches(
                    entries = entries,
                    sectionType = SECTION_SELECTED_ENTRIES,
                    baseDir = baseDir,
                    phase = RootClonePhase.STREAMING_SELECTED,
                    displayName = "selected files/folders",
                    allowCompression = allowCompression,
                    enableLargeFileStriping = enableLargeFileStriping,
                    sharedQueue = sharedQueue
                )
            }
            return
        }

        reportProgress(0L, RootClonePhase.INDEXING, "Indexing selected files/folders for incremental resume...", true)
        appendLog("Comparing selected files/folders against receiver LocalPulse...")

        ctrlOut.writeByte(CMD_QUERY_INDEX.toInt())
        ctrlOut.writeByte(SCOPE_SELECTED_ENTRIES.toInt())
        ctrlOut.flush()

        val remoteLen = ctrlInp.readInt().coerceAtLeast(0)
        val remoteCompressed = ByteArray(remoteLen)
        if (remoteLen > 0) ctrlInp.readFully(remoteCompressed)
        val remoteMap = parseCompressedIndex(remoteCompressed)
        val remoteLowerMap = HashMap<String, Pair<Long, Long>>(remoteMap.size)
        for ((k, v) in remoteMap) {
            remoteLowerMap.putIfAbsent(k.lowercase(java.util.Locale.ROOT), v)
        }

        var totalSkipped = 0
        var totalSaved = 0L
        var totalQueued = 0
        var totalQueuedBytes = 0L

        for ((baseDir, targets) in groupedByBase) {
            val quotedTargets = targets.joinToString(" ") { rootManager.shellQuote(it) }
            val scanCmd = """
                cd ${rootManager.shellQuote(baseDir)} 2>/dev/null || exit 0
                find $quotedTargets -type f ! -name '*.lp_part' ! -path '*/.trashed*' ! -path '*/.thumbnails*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
            """.trimIndent()
            val scanRes = rootManager.runRootCommand(scanCmd, timeoutSeconds = 600)
            val entries = parseRawIndexLines(scanRes.stdout)
            val toTransfer = mutableListOf<IndexedFileEntry>()
            for (entry in entries) {
                val lowerKey = entry.relativePath.lowercase(java.util.Locale.ROOT)
                if (!plannedRelPaths.add(lowerKey)) continue
                val remote = remoteMap[entry.relativePath] ?: remoteLowerMap[lowerKey]
                if (isRemoteFileUnchanged(entry, remote)) {
                    totalSkipped++
                    totalSaved += entry.size
                } else {
                    toTransfer.add(entry)
                }
            }
            val queuedBytesHere = toTransfer.sumOf { it.size }
            totalQueued += toTransfer.size
            totalQueuedBytes += queuedBytesHere
            totalPlannedBytes.addAndGet(queuedBytesHere)
            totalPlannedFiles.addAndGet(toTransfer.size)
            if (toTransfer.isNotEmpty()) {
                enqueueDirectFileBatches(
                    entries = toTransfer,
                    sectionType = SECTION_SELECTED_ENTRIES,
                    baseDir = baseDir,
                    phase = RootClonePhase.STREAMING_SELECTED,
                    displayName = "selected files/folders",
                    allowCompression = allowCompression,
                    enableLargeFileStriping = enableLargeFileStriping,
                    sharedQueue = sharedQueue
                )
            }
        }

        if (totalSkipped > 0) {
            skippedFilesCount.addAndGet(totalSkipped)
            skippedBytesSaved.addAndGet(totalSaved)
            appendLog("Selected entries: skipping $totalSkipped identical (${NetworkUtils.formatBytes(totalSaved)}), sending $totalQueued remaining (${NetworkUtils.formatBytes(totalQueuedBytes)})")
        } else if (totalQueued > 0) {
            appendLog("Selected entries: receiver has ${remoteMap.size} file(s) • queuing $totalQueued new/changed (${NetworkUtils.formatBytes(totalQueuedBytes)})")
        }
    }

    /**
     * Determines whether an existing file on the receiver matches the sender's file for Delta Sync.
     * - Primary check: identical byte size and mtime within 2 seconds (or 0-byte marker file).
     * - Android FUSE fallback: Android 11+ FUSE blocks non-root `File.setLastModified()`, so files
     *   written by earlier runs may carry the transfer timestamp (`remoteMtime >= senderMtime - 2s`)
     *   while having the exact final byte size.
     * - Timezone-offset rescue: older runs used `TZ=UTC touch -t`, which Android Toybox/Bionic
     *   could parse in local time (e.g. IST UTC+5:30 = -19,800s). Matching an identical byte size
     *   whose mtime differs by an exact valid UTC timezone offset (multiple of 15 min up to ±14h)
     *   avoids re-cloning gigabytes of already-cloned files.
     */
    private fun isRemoteFileUnchanged(
        entry: IndexedFileEntry,
        remote: Pair<Long, Long>?
    ): Boolean {
        if (remote == null) return false
        val (remoteSize, remoteMtime) = remote
        if (remoteSize != entry.size) return false
        if (entry.size == 0L) return true
        val diff = abs(remoteMtime - entry.mtimeSec)
        if (diff <= 2L) return true
        if (entry.mtimeSec > 0L && remoteMtime >= entry.mtimeSec - 2L) {
            return true
        }
        if (entry.mtimeSec > 0L && diff <= 50_402L) {
            val rem = diff % 900L
            if (rem <= 2L || rem >= 898L) return true
        }
        return false
    }

    private suspend fun scanLocalIndexForScope(scopeId: Byte): List<IndexedFileEntry> {
        val cmd = buildIndexShellCommand(scopeId, rootBaseDir = SENDER_STORAGE_ROOT)
        val res = rootManager.runRootCommand(cmd, timeoutSeconds = 600)
        if (!res.isSuccess && res.stdout.isBlank()) return emptyList()
        return parseRawIndexLines(res.stdout)
    }

    private fun buildIndexShellCommand(scopeId: Byte, rootBaseDir: String): String {
        val qBase = rootManager.shellQuote(rootBaseDir)
        val receiverExtraExclude = if (rootBaseDir == RECEIVER_CLONE_ROOT) " ! -path './AppBackups/*'" else ""
        return when (scopeId) {
            SCOPE_INTERNAL_STORAGE -> """
                cd $qBase 2>/dev/null || exit 0
                find . -type f ! -name '*.lp_part' ! -path './LocalPulse/*'$receiverExtraExclude ! -path './Android/data/*' ! -path './Android/obb/*' ! -path './Android/media/com.whatsapp/*' ! -path './Android/media/com.whatsapp.w4b/*' ! -path './WhatsApp/*' ! -path './WhatsApp Business/*' ! -path './.trashed*' ! -path './.thumbnails/*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
            """.trimIndent()

            SCOPE_ANDROID_DATA -> """
                cd $qBase 2>/dev/null || exit 0
                TARGETS=""
                [ -d "Android/data" ] && TARGETS="${'$'}TARGETS Android/data"
                [ -d "Android/obb" ] && TARGETS="${'$'}TARGETS Android/obb"
                if [ -n "${'$'}TARGETS" ]; then
                    find ${'$'}TARGETS -type f ! -name '*.lp_part' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                fi
            """.trimIndent()

            SCOPE_SELECTED_ENTRIES -> """
                cd $qBase 2>/dev/null || exit 0
                find . -type f ! -name '*.lp_part' ! -path './.trashed*' ! -path './.thumbnails/*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
            """.trimIndent()

            else -> """
                cd $qBase 2>/dev/null || exit 0
                TARGETS=""
                [ -d "Android/media/com.whatsapp" ] && TARGETS="${'$'}TARGETS Android/media/com.whatsapp"
                [ -d "Android/media/com.whatsapp.w4b" ] && TARGETS="${'$'}TARGETS Android/media/com.whatsapp.w4b"
                [ -d "WhatsApp" ] && TARGETS="${'$'}TARGETS WhatsApp"
                [ -d "WhatsApp Business" ] && TARGETS="${'$'}TARGETS \"WhatsApp Business\""
                if [ -n "${'$'}TARGETS" ]; then
                    eval find ${'$'}TARGETS -type f ! -name '*.lp_part' -exec stat -c "'%s|%Y|%n'" {} + 2>/dev/null || true
                fi
            """.trimIndent()
        }
    }

    private fun parseRawIndexLines(rawText: String): List<IndexedFileEntry> {
        val list = ArrayList<IndexedFileEntry>(1024)
        rawText.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val firstSep = line.indexOf('|')
            if (firstSep <= 0) return@forEach
            val secondSep = line.indexOf('|', firstSep + 1)
            if (secondSep <= firstSep + 1) return@forEach
            val size = line.substring(0, firstSep).toLongOrNull() ?: return@forEach
            val mtime = line.substring(firstSep + 1, secondSep).toLongOrNull() ?: return@forEach
            val rawPath = line.substring(secondSep + 1)
                .trim()
                .removePrefix("./")
                .trimStart('/')
                .replace("//", "/")
            if (rawPath.isNotBlank()) {
                list.add(IndexedFileEntry(relativePath = rawPath, size = size, mtimeSec = mtime))
            }
        }
        return list
    }

    private fun compressIndexBytes(rawStdout: String): ByteArray {
        val raw = rawStdout.toByteArray(Charsets.UTF_8)
        if (raw.isEmpty()) return ByteArray(0)
        val deflater = Deflater(Deflater.BEST_SPEED, false)
        return try {
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream(minOf(raw.size, 512 * 1024))
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun parseCompressedIndex(compressed: ByteArray): HashMap<String, Pair<Long, Long>> {
        val map = HashMap<String, Pair<Long, Long>>()
        if (compressed.isEmpty()) return map
        val inflater = Inflater(false)
        val rawText = try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 3)
            val buf = ByteArray(32 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        } finally {
            inflater.end()
        }
        parseRawIndexLines(rawText).forEach { entry ->
            map[entry.relativePath] = entry.size to entry.mtimeSec
        }
        return map
    }

    /**
     * Zero-Fork Persistent Direct Binary File Batch Streamer:
     * Streams files straight from local FileChannel/FileInputStream (or direct root fallback for
     * protected Android/data files) with ZERO `tar` process spawning and automatic media compression bypass.
     */
    private suspend fun streamDirectFileBatchTask(
        out: DataOutputStream,
        task: CloneWorkTask.DirectFileBatch,
        readBuf: ByteArray,
        deflater: Deflater,
        compressionSavedBytes: AtomicLong,
        onBytes: (Long) -> Unit,
        onFileDone: () -> Unit
    ) {
        val labelBytes = task.label.toByteArray(Charsets.UTF_8)
        out.writeByte(SECTION_DIRECT_FILES.toInt())
        out.writeInt(labelBytes.size)
        if (labelBytes.isNotEmpty()) out.write(labelBytes)

        for (entry in task.entries) {
            ensureActiveTransfer()
            val cleanRel = entry.relativePath.trimStart('/')
            if (cleanRel.isEmpty() || cleanRel.contains("..")) {
                onFileDone()
                continue
            }

            val rootFullPath = "${task.baseDir.trimEnd('/')}/$cleanRel"
            val emulatedPath = rootManager.toEmulatedStoragePath(rootFullPath)
            val directFile = File(emulatedPath)
            val canReadDirect = directFile.isFile && directFile.canRead()
            val actualSize = if (canReadDirect) directFile.length() else entry.size.coerceAtLeast(0L)

            val relBytes = cleanRel.toByteArray(Charsets.UTF_8)

            // Try fast compression ONLY on small compressible files (skip JPEGs/MP4s/APKs/ZIPs completely!)
            val shouldTryCompress = task.allowCompression &&
                actualSize in 512L..DIRECT_COMPRESS_MAX_FILE_BYTES &&
                !isPreCompressedFile(cleanRel) &&
                canReadDirect

            if (shouldTryCompress) {
                val rawData = runCatching { directFile.readBytes() }.getOrNull()
                if (rawData != null) {
                    val compBuf = ByteArray(rawData.size + 4096)
                    deflater.reset()
                    deflater.setInput(rawData)
                    deflater.finish()
                    var compLen = 0
                    while (!deflater.finished() && compLen < compBuf.size) {
                        val n = deflater.deflate(compBuf, compLen, compBuf.size - compLen)
                        if (n <= 0) break
                        compLen += n
                    }
                    if (deflater.finished() && compLen > 0 && compLen < (rawData.size * 90) / 100) {
                        out.writeInt(relBytes.size)
                        out.write(relBytes)
                        out.writeLong(entry.mtimeSec)
                        out.writeLong(rawData.size.toLong())
                        out.writeByte(CHUNK_FLAG_DEFLATE.toInt())
                        out.writeLong(compLen.toLong())
                        out.write(compBuf, 0, compLen)
                        compressionSavedBytes.addAndGet((rawData.size - compLen).toLong())
                        onBytes(rawData.size.toLong())
                        onFileDone()
                        continue
                    }
                }
            }

            // Raw zero-copy-style streaming path (Zero tar, zero base64, zero compression waste)
            if (canReadDirect) {
                out.writeInt(relBytes.size)
                out.write(relBytes)
                out.writeLong(entry.mtimeSec)
                out.writeLong(actualSize)
                out.writeByte(CHUNK_FLAG_RAW.toInt())
                out.writeLong(actualSize)

                if (actualSize > 0L) {
                    java.io.FileInputStream(directFile).use { fis ->
                        var remaining = actualSize
                        while (remaining > 0L) {
                            ensureActiveTransfer()
                            val toRead = minOf(remaining, readBuf.size.toLong()).toInt()
                            val n = fis.read(readBuf, 0, toRead)
                            if (n <= 0) break
                            out.write(readBuf, 0, n)
                            remaining -= n
                            onBytes(n.toLong())
                        }
                        if (remaining > 0L) {
                            throw java.io.IOException("Source file truncated mid-stream: $cleanRel ($remaining bytes missing)")
                        }
                    }
                }
                onFileDone()
            } else {
                // Protected root path (e.g. /data/media/0/Android/data/...): stream raw bytes via cat without tar overhead
                val rootStream = rootManager.openRootReadStream(rootFullPath)
                out.writeInt(relBytes.size)
                out.write(relBytes)
                out.writeLong(entry.mtimeSec)
                out.writeLong(actualSize)
                out.writeByte(CHUNK_FLAG_RAW.toInt())
                out.writeLong(actualSize)
                rootStream.use { ris ->
                    var remaining = actualSize
                    while (remaining > 0L) {
                        ensureActiveTransfer()
                        val toRead = minOf(remaining, readBuf.size.toLong()).toInt()
                        val n = ris.read(readBuf, 0, toRead)
                        if (n <= 0) break
                        out.write(readBuf, 0, n)
                        remaining -= n
                        onBytes(n.toLong())
                    }
                    if (remaining > 0L) {
                        throw java.io.IOException("Protected source file truncated mid-stream: $cleanRel ($remaining bytes missing)")
                    }
                }
                onFileDone()
            }
        }

        // End of direct batch sentinel
        out.writeInt(0)
        out.flush()
    }

    /**
     * Dual-Path Large File Striping Sender (`SECTION_FILE_CHUNK`):
     * Streams a 16 MB byte-range slice `[chunkOffset, chunkOffset + chunkLen)` straight from
     * `RandomAccessFile` so USB and Wi-Fi workers stream the SAME giant file simultaneously!
     */
    private suspend fun streamFileChunkTask(
        out: DataOutputStream,
        task: CloneWorkTask.FileChunk,
        readBuf: ByteArray,
        onBytes: (Long) -> Unit
    ) {
        ensureActiveTransfer()
        val rootFullPath = "${task.baseDir.trimEnd('/')}/${task.relativePath}"
        val directFile = File(rootManager.toEmulatedStoragePath(rootFullPath))
        val canReadDirect = !needsRootSpecialPermission(rootFullPath) && directFile.isFile && directFile.canRead()

        val relBytes = task.relativePath.toByteArray(Charsets.UTF_8)
        var remaining = task.chunkLen
        if (canReadDirect) {
            RandomAccessFile(directFile, "r").use { raf ->
                if (raf.length() < task.chunkOffset + task.chunkLen) {
                    throw java.io.IOException("Source file shorter than chunk range for ${task.relativePath}")
                }
                raf.seek(task.chunkOffset)
                out.writeByte(SECTION_FILE_CHUNK.toInt())
                out.writeInt(relBytes.size)
                out.write(relBytes)
                out.writeLong(task.totalFileSize)
                out.writeLong(task.mtimeSec)
                out.writeLong(task.chunkOffset)
                out.writeLong(task.chunkLen)
                while (remaining > 0L) {
                    ensureActiveTransfer()
                    val toRead = minOf(remaining, readBuf.size.toLong()).toInt()
                    val n = raf.read(readBuf, 0, toRead)
                    if (n <= 0) break
                    out.write(readBuf, 0, n)
                    remaining -= n
                    onBytes(n.toLong())
                }
            }
        } else {
            val qPath = rootManager.shellQuote(rootFullPath)
            val skipCmd = if (task.chunkOffset > 0L) {
                "dd if=$qPath bs=1 skip=${task.chunkOffset} count=${task.chunkLen} status=none 2>/dev/null || tail -c +${task.chunkOffset + 1} $qPath | head -c ${task.chunkLen}"
            } else {
                "head -c ${task.chunkLen} $qPath"
            }
            val proc = rootManager.buildRootProcess("if [ -f $qPath ]; then $skipCmd; else exit 2; fi").start()
            trackProcess(proc)
            try {
                out.writeByte(SECTION_FILE_CHUNK.toInt())
                out.writeInt(relBytes.size)
                out.write(relBytes)
                out.writeLong(task.totalFileSize)
                out.writeLong(task.mtimeSec)
                out.writeLong(task.chunkOffset)
                out.writeLong(task.chunkLen)
                proc.inputStream.use { ris ->
                    while (remaining > 0L) {
                        ensureActiveTransfer()
                        val toRead = minOf(remaining, readBuf.size.toLong()).toInt()
                        val n = ris.read(readBuf, 0, toRead)
                        if (n <= 0) break
                        out.write(readBuf, 0, n)
                        remaining -= n
                        onBytes(n.toLong())
                    }
                }
            } finally {
                untrackProcess(proc)
                runCatching { proc.destroyForcibly() }
            }
        }
        if (remaining > 0L) {
            throw java.io.IOException("Short read while streaming chunk [${task.chunkOffset}..+${task.chunkLen}) of ${task.relativePath} ($remaining bytes missing)")
        }
        out.flush()
    }

    private fun writeTempPathListFile(paths: List<String>, prefix: String): File {
        val file = File(context.cacheDir, "${prefix}_${android.os.Process.myPid()}_${System.nanoTime()}.txt")
        file.bufferedWriter(Charsets.UTF_8).use { writer ->
            for (p in paths) {
                writer.write(p)
                writer.newLine()
            }
        }
        return file
    }

    private suspend fun streamAppApkOnlyTask(
        out: DataOutputStream,
        pkg: String,
        deflater: Deflater,
        totalApps: Int,
        compressionSavedBytes: AtomicLong,
        reportProgress: (Long, RootClonePhase, String, Boolean) -> Unit
    ) {
        ensureActiveTransfer()
        val isWa = pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b"
        val phase = if (isWa) RootClonePhase.CLONING_WHATSAPP else RootClonePhase.CLONING_APPS
        val prefix = if (isWa) "Cloning WhatsApp" else "Cloning App ($totalApps total): $pkg"
        reportProgress(0L, phase, "$prefix — APKs...", true)
        appendLog("Streaming APKs for $pkg...")

        val qPkg = rootManager.shellQuote(pkg)
        val apkCmd = """
            PATHS=${'$'}(pm path $qPkg 2>/dev/null | sed 's/^package://')
            if [ -n "${'$'}PATHS" ]; then
                FIRST=${'$'}(printf '%s\n' "${'$'}PATHS" | head -n 1)
                DIR=${'$'}(dirname "${'$'}FIRST")
                cd "${'$'}DIR" && printf '%s\n' "${'$'}PATHS" | while IFS= read -r p; do [ -n "${'$'}p" ] && basename "${'$'}p"; done | tar -cf - -T -
            fi
        """.trimIndent()

        streamRootCommandSectionV2(
            out = out,
            sectionType = SECTION_APP_APKS,
            sectionName = pkg,
            rootCommand = apkCmd,
            allowCompression = false,
            deflater = deflater,
            compressionSavedBytes = compressionSavedBytes,
            onBytes = { reportProgress(it, phase, "$prefix — APKs...", false) }
        )
    }

    private suspend fun streamAppDataDeltaBatchTask(
        workerIdx: Int,
        out: DataOutputStream,
        task: CloneWorkTask.AppDataDeltaBatch,
        deflater: Deflater,
        compressionSavedBytes: AtomicLong,
        reportProgress: (Long, RootClonePhase, String, Boolean) -> Unit
    ) {
        ensureActiveTransfer()
        val safePkg = sanitizePackageName(task.packageName)
        val isWa = safePkg == "com.whatsapp" || safePkg == "com.whatsapp.w4b"
        val phase = if (isWa) RootClonePhase.CLONING_WHATSAPP else RootClonePhase.CLONING_APPS
        val prefix = if (isWa) "Cloning WhatsApp" else "Cloning $safePkg"
        val label = "$prefix — App Data batch ${task.batchIndex}/${task.totalBatches}..."
        reportProgress(0L, phase, label, true)

        val listFile = writeTempPathListFile(task.relativePaths, "lp_appdata_${workerIdx}")
        val qList = rootManager.shellQuote(listFile.absolutePath)
        val cmd = """
            DATA_SRC="/data/user/0/$safePkg"
            [ -d "${'$'}DATA_SRC" ] || DATA_SRC="/data/data/$safePkg"
            if [ -d "${'$'}DATA_SRC" ]; then
                cd "${'$'}DATA_SRC" && tar -cf - -T $qList
            fi
        """.trimIndent()

        try {
            streamRootCommandSectionV2(
                out = out,
                sectionType = SECTION_APP_DATA_DELTA,
                sectionName = safePkg,
                rootCommand = cmd,
                allowCompression = task.allowCompression,
                deflater = deflater,
                compressionSavedBytes = compressionSavedBytes,
                onBytes = { reportProgress(it, phase, label, false) }
            )
        } finally {
            runCatching { listFile.delete() }
        }
    }

    private suspend fun streamTarBatchTask(
        workerIdx: Int,
        out: DataOutputStream,
        task: CloneWorkTask.TarBatch,
        deflater: Deflater,
        compressionSavedBytes: AtomicLong,
        onBytes: (Long) -> Unit
    ) {
        val isSentinelFull = task.relativePaths.size == 1 && task.relativePaths[0].startsWith("__FULL_")
        var tempListFile: File? = null
        val cmd = if (isSentinelFull) {
            when (task.relativePaths[0]) {
                "__FULL_INTERNAL__" ->
                    "cd /data/media/0 && tar -cf - --exclude='./LocalPulse' --exclude='./Android/data' --exclude='./Android/obb' --exclude='./Android/media/com.whatsapp' --exclude='./Android/media/com.whatsapp.w4b' --exclude='./WhatsApp' --exclude='./WhatsApp Business' --exclude='.trashed' --exclude='.thumbnails' ."
                else -> """
                    cd /data/media/0 && {
                        for item in "Android/media/com.whatsapp" "Android/media/com.whatsapp.w4b" "WhatsApp" "WhatsApp Business"; do
                            [ -d "${'$'}item" ] && printf '%s\n' "${'$'}item"
                        done
                    } | tar -cf - -T -
                """.trimIndent()
            }
        } else if (task.relativePaths == listOf("Android/data", "Android/obb")) {
            "cd /data/media/0 && tar -cf - Android/data Android/obb"
        } else {
            val listFile = writeTempPathListFile(task.relativePaths, "lp_batch_${workerIdx}")
            tempListFile = listFile
            val qList = rootManager.shellQuote(listFile.absolutePath)
            "cd ${rootManager.shellQuote(task.baseDir)} && tar -cf - -T $qList"
        }

        try {
            streamRootCommandSectionV2(
                out = out,
                sectionType = task.sectionType,
                sectionName = "batch",
                rootCommand = cmd,
                allowCompression = task.allowCompression,
                deflater = deflater,
                compressionSavedBytes = compressionSavedBytes,
                onBytes = onBytes
            )
        } finally {
            runCatching { tempListFile?.delete() }
        }
    }

    private suspend fun streamAppBundleTask(
        out: DataOutputStream,
        pkg: String,
        allowCompression: Boolean,
        deflater: Deflater,
        totalApps: Int,
        completedAppsCount: AtomicInteger,
        compressionSavedBytes: AtomicLong,
        reportProgress: (Long, RootClonePhase, String, Boolean) -> Unit
    ) {
        ensureActiveTransfer()
        val isWa = pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b"
        val phase = if (isWa) RootClonePhase.CLONING_WHATSAPP else RootClonePhase.CLONING_APPS
        val prefix = if (isWa) "Cloning WhatsApp" else "Cloning App ($totalApps total): $pkg"
        reportProgress(0L, phase, "$prefix — APKs...", true)
        appendLog("Packaging APKs for $pkg...")

        val qPkg = rootManager.shellQuote(pkg)
        val apkCmd = """
            PATHS=${'$'}(pm path $qPkg 2>/dev/null | sed 's/^package://')
            if [ -n "${'$'}PATHS" ]; then
                FIRST=${'$'}(printf '%s\n' "${'$'}PATHS" | head -n 1)
                DIR=${'$'}(dirname "${'$'}FIRST")
                cd "${'$'}DIR" && printf '%s\n' "${'$'}PATHS" | while IFS= read -r p; do [ -n "${'$'}p" ] && basename "${'$'}p"; done | tar -cf - -T -
            fi
        """.trimIndent()

        streamRootCommandSectionV2(
            out = out,
            sectionType = SECTION_APP_APKS,
            sectionName = pkg,
            rootCommand = apkCmd,
            allowCompression = false, // APKs are already ZIP-compressed
            deflater = deflater,
            compressionSavedBytes = compressionSavedBytes,
            onBytes = { reportProgress(it, phase, "$prefix — APKs...", false) }
        )

        ensureActiveTransfer()
        reportProgress(0L, phase, "$prefix — App Data (/data/data)...", true)
        val dataCmd = """
            DATA_SRC="/data/user/0/$pkg"
            [ -d "${'$'}DATA_SRC" ] || DATA_SRC="/data/data/$pkg"
            if [ -d "${'$'}DATA_SRC" ]; then
                cd "${'$'}DATA_SRC" && tar -cf - --exclude='./cache' --exclude='./code_cache' --exclude='./lib' --exclude='./no_backup' .
            fi
        """.trimIndent()

        streamRootCommandSectionV2(
            out = out,
            sectionType = SECTION_APP_DATA,
            sectionName = pkg,
            rootCommand = dataCmd,
            allowCompression = allowCompression,
            deflater = deflater,
            compressionSavedBytes = compressionSavedBytes,
            onBytes = { reportProgress(it, phase, "$prefix — App Data...", false) }
        )

        val done = completedAppsCount.incrementAndGet()
        reportProgress(0L, phase, "Cloned $pkg ($done/$totalApps)", true)
        appendLog("Sent $pkg (APKs + /data/data)")
    }

    private suspend fun dispatchAcceptedSocket(client: Socket) {
        trackSocket(client)
        try {
            runCatching { client.receiveBufferSize = SOCKET_BUF_BYTES }
            runCatching { client.sendBufferSize = SOCKET_BUF_BYTES }
            runCatching { client.tcpNoDelay = true }

            val inp = DataInputStream(BufferedInputStream(client.getInputStream(), CHUNK_BUF_BYTES))
            val out = DataOutputStream(BufferedOutputStream(client.getOutputStream(), CHUNK_BUF_BYTES))

            val magic = inp.readInt()
            when (magic) {
                PROTOCOL_MAGIC_V2 -> handleControlV2(client, inp, out)
                PROTOCOL_WORKER_V2 -> handleWorkerV2(inp)
                PROTOCOL_MAGIC_V1 -> handleLegacyV1(client, inp, out)
                PROTOCOL_PROBE_SPACE -> {
                    val res = rootManager.runRootCommand("df -Pk /data/media/0 2>/dev/null | tail -n 1 | awk '{print \$4}'", timeoutSeconds = 6)
                    val freeKb = res.stdout.lines().lastOrNull { it.trim().all(Char::isDigit) && it.trim().isNotEmpty() }?.trim()?.toLongOrNull() ?: 0L
                    out.writeInt(PROTOCOL_PROBE_SPACE)
                    out.writeLong(freeKb * 1024L)
                    out.flush()
                }
                PROTOCOL_LIST_DIR -> handleRemoteListDir(inp, out)
                PROTOCOL_PULL_PATHS -> handleRemotePullPaths(client, inp, out)
                else -> throw IllegalStateException("Unsupported Root Turbo protocol magic")
            }
        } catch (e: Exception) {
            val isExpectedDisconnect = receiverStopFlag.get() ||
                e is EOFException ||
                e is CancellationException
            if (!isExpectedDisconnect) {
                val msg = e.message ?: "Root Turbo receive interrupted"
                _state.value = _state.value.copy(
                    isRunning = false,
                    boostActive = false,
                    phase = if (_state.value.isReceiverArmed) RootClonePhase.LISTENING else RootClonePhase.FAILED,
                    bytesPerSecond = 0L,
                    errorMessage = msg,
                    currentSectionLabel = "Receive interrupted ($msg) — receiver ready for Delta Sync resume"
                )
                appendLog("Receive interrupted: $msg")
            }
        } finally {
            untrackSocket(client)
            runCatching { client.close() }
        }
    }

    private suspend fun handleControlV2(
        client: Socket,
        inp: DataInputStream,
        out: DataOutputStream
    ) {
        val jsonLen = inp.readInt().coerceIn(1, 256 * 1024)
        val jsonBytes = ByteArray(jsonLen)
        inp.readFully(jsonBytes)
        val handshake = handshakeAdapter.fromJson(String(jsonBytes, Charsets.UTF_8))
            ?: throw IllegalStateException("Malformed Root Turbo V2 handshake")

        val sessionId = handshake.sessionId.ifBlank { UUID.randomUUID().toString() }
        val isDryRun = handshake.isDryRun
        val ctx = ReceiveCloneContext(
            sessionId = sessionId,
            handshake = handshake,
            startedAtMs = System.currentTimeMillis()
        )
        if (!isDryRun) {
            receiveSessions[sessionId] = ctx
        }

        val locks = if (!isDryRun) acquireHardwareLocks() else (null to null)
        val boostSession = if (!isDryRun) runCatching { rootManager.boostTransferProcessPriority() }.getOrNull() else null

        val remoteIp = client.inetAddress?.hostAddress ?: "Peer"
        if (!isDryRun) {
            _state.value = _state.value.copy(
                isRunning = true,
                isSending = false,
                phase = RootClonePhase.STREAMING_STORAGE,
                peerAddress = "${handshake.senderAlias} ($remoteIp)",
                startedAtMs = ctx.startedAtMs,
                bytesTransferred = 0L,
                bytesPerSecond = 0L,
                completedAppsCount = 0,
                totalAppsCount = handshake.totalAppPackages,
                activeStreamsCount = handshake.parallelStreams.coerceIn(1, 6),
                compressionSavedBytes = 0L,
                boostActive = boostSession?.applied == true,
                errorMessage = null,
                currentSectionLabel = "Receiving Root Turbo V2 (${handshake.parallelStreams} streams) from ${handshake.senderAlias}..."
            )
            appendLog("Accepted V2 stream (${handshake.parallelStreams}x) from ${handshake.senderAlias} ($remoteIp)")

            // Ensure receiver-side symmetric Dual-Path routing + rp_filter=0 so simultaneous USB + Wi-Fi ACKs never collide
            if (handshake.parallelStreams >= 2) {
                runCatching { rootManager.applyReceiverDualPathSymmetry() }
            }
        } else {
            appendLog("Delta Dry-Run index requested by ${handshake.senderAlias} ($remoteIp)")
        }

        // Send ready ACK
        out.writeInt(PROTOCOL_MAGIC_V2)
        out.flush()

        try {
            while (coroutineContext.isActive && !receiverStopFlag.get() && !ctx.cancelled.get()) {
                val cmd = try {
                    inp.readByte()
                } catch (_: EOFException) {
                    break
                }
                when (cmd) {
                    CMD_QUERY_INDEX -> {
                        val scopeId = inp.readByte()
                        if (!isDryRun) {
                            reportReceiveProgress(ctx, 0L, RootClonePhase.INDEXING, "Scanning LocalPulse index for incremental resume...", true)
                        }
                        val rawStdout = rootManager.runRootCommand(
                            buildIndexShellCommand(scopeId, rootBaseDir = RECEIVER_CLONE_ROOT),
                            timeoutSeconds = 600
                        ).stdout
                        val indexedCount = rawStdout.lineSequence().count { it.isNotBlank() }
                        if (!isDryRun) {
                            appendLog("Delta Sync index (scope $scopeId): found $indexedCount existing file(s) in LocalPulse/")
                        }
                        val compressed = compressIndexBytes(rawStdout)
                        out.writeInt(compressed.size)
                        if (compressed.isNotEmpty()) out.write(compressed)
                        out.flush()
                    }
                    CMD_QUERY_APP_STATE -> {
                        val pkgLen = inp.readInt().coerceIn(1, 512)
                        val pkgBytes = ByteArray(pkgLen)
                        inp.readFully(pkgBytes)
                        val safePkg = sanitizePackageName(String(pkgBytes, Charsets.UTF_8))
                        if (!isDryRun) {
                            reportReceiveProgress(ctx, 0L, RootClonePhase.INDEXING, "Scanning /data/data/$safePkg for Delta Sync...", true)
                        }
                        val probeScript = """
                            if pm path ${rootManager.shellQuote(safePkg)} >/dev/null 2>&1; then
                                VC=${'$'}(dumpsys package ${rootManager.shellQuote(safePkg)} 2>/dev/null | grep -m1 'versionCode=' | sed 's/.*versionCode=\([0-9]*\).*/\1/')
                                echo "STATE|1|${'$'}{VC:-0}"
                            else
                                echo "STATE|0|0"
                            fi
                            DATA_DIR="/data/user/0/$safePkg"
                            [ -d "${'$'}DATA_DIR" ] || DATA_DIR="/data/data/$safePkg"
                            if [ -d "${'$'}DATA_DIR" ]; then
                                cd "${'$'}DATA_DIR" && find . -type f ! -path './cache/*' ! -path './code_cache/*' ! -path './lib/*' ! -path './no_backup/*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                            fi
                        """.trimIndent()
                        val probeRes = rootManager.runRootCommand(probeScript, timeoutSeconds = 60)
                        var isInstalled = false
                        var versionCode = 0L
                        val dataIndexSb = StringBuilder()
                        probeRes.stdout.lineSequence().forEach { line ->
                            if (line.startsWith("STATE|")) {
                                val p = line.split('|')
                                isInstalled = p.getOrNull(1)?.trim() == "1"
                                versionCode = p.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L
                            } else if (line.contains('|')) {
                                dataIndexSb.append(line).append('\n')
                            }
                        }
                        val compressed = compressIndexBytes(dataIndexSb.toString())
                        out.writeBoolean(isInstalled)
                        out.writeLong(versionCode)
                        out.writeInt(compressed.size)
                        if (compressed.isNotEmpty()) out.write(compressed)
                        out.flush()
                    }
                    CMD_REGISTER_PENDING_APK -> {
                        val pkgLen = inp.readInt().coerceIn(1, 512)
                        val pkgBytes = ByteArray(pkgLen)
                        inp.readFully(pkgBytes)
                        val safePkg = sanitizePackageName(String(pkgBytes, Charsets.UTF_8))
                        ctx.pendingApkSignals.putIfAbsent(safePkg, CompletableDeferred())
                    }
                    CMD_FINALIZE_APP_DATA -> {
                        val pkgLen = inp.readInt().coerceIn(1, 512)
                        val pkgBytes = ByteArray(pkgLen)
                        inp.readFully(pkgBytes)
                        val safePkg = sanitizePackageName(String(pkgBytes, Charsets.UTF_8))
                        reportReceiveProgress(ctx, 0L, RootClonePhase.RESTORING_PERMISSIONS, "Restoring UID ownership & SELinux for $safePkg...", true)
                        val fixScript = """
                            am force-stop ${rootManager.shellQuote(safePkg)} >/dev/null 2>&1 || true
                            DATA_DIR="/data/user/0/$safePkg"
                            if [ ! -d "${'$'}DATA_DIR" ] && [ -d "/data/data/$safePkg" ]; then DATA_DIR="/data/data/$safePkg"; fi
                            UID_VAL=${'$'}(stat -L -c '%u' "/data/user/0/$safePkg" 2>/dev/null || stat -L -c '%u' "/data/data/$safePkg" 2>/dev/null || echo '')
                            if [ -z "${'$'}UID_VAL" ] || [ "${'$'}UID_VAL" = "0" ]; then
                                UID_VAL=${'$'}(dumpsys package ${rootManager.shellQuote(safePkg)} 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                            fi
                            if [ -n "${'$'}UID_VAL" ] && [ "${'$'}UID_VAL" -gt 0 ] 2>/dev/null && [ -d "${'$'}DATA_DIR" ]; then
                                CE_CTX=${'$'}(ls -Zd "${'$'}DATA_DIR" 2>/dev/null | awk '{print ${'$'}1}')
                                chown -hR "${'$'}UID_VAL:${'$'}UID_VAL" "${'$'}DATA_DIR" >/dev/null 2>&1 || chown -R "${'$'}UID_VAL:${'$'}UID_VAL" "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                                if [ -n "${'$'}CE_CTX" ] && [ "${'$'}CE_CTX" != "?" ] && echo "${'$'}CE_CTX" | grep -qE 'app_data_file|privapp_data_file'; then
                                    chcon -hR "${'$'}CE_CTX" "${'$'}DATA_DIR" >/dev/null 2>&1 || chcon -R "${'$'}CE_CTX" "${'$'}DATA_DIR" >/dev/null 2>&1 || restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                                else
                                    restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                                fi
                                for GMS_BASE in "${'$'}DATA_DIR" "/data/data/$safePkg" "/data/user_de/0/$safePkg"; do
                                    [ -d "${'$'}GMS_BASE" ] || continue
                                    rm -f "${'$'}GMS_BASE/databases/com.google.android.datatransport.events" \
                                          "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-journal" \
                                          "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-wal" \
                                          "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-shm" \
                                          "${'$'}GMS_BASE/no_backup/com.google.android.gms.appid-no-backup" \
                                          "${'$'}GMS_BASE/shared_prefs/com.google.android.gms.appid.xml" \
                                          "${'$'}GMS_BASE/shared_prefs/com.google.android.gms.measurement.prefs.xml" 2>/dev/null || true
                                done
                            fi
                            cmd package enable ${rootManager.shellQuote(safePkg)} >/dev/null 2>&1 || pm enable ${rootManager.shellQuote(safePkg)} >/dev/null 2>&1 || true
                            dumpsys deviceidle whitelist +${rootManager.shellQuote(safePkg)} >/dev/null 2>&1 || true
                        """.trimIndent()
                        rootManager.runRootCommand(fixScript, timeoutSeconds = 30)
                        val done = ctx.completedApps.incrementAndGet()
                        _state.value = _state.value.copy(completedAppsCount = done)
                        appendLog("Restored /data/data & UID permissions for $safePkg")
                        out.writeByte(1)
                        out.flush()
                    }
                    CMD_UPDATE_PLAN -> {
                        val plannedBytes = inp.readLong().coerceAtLeast(0L)
                        val plannedFiles = inp.readInt().coerceAtLeast(0)
                        ctx.totalPlannedBytes.set(plannedBytes)
                        ctx.totalPlannedFiles.set(plannedFiles)
                        _state.value = _state.value.copy(
                            totalBytesToTransfer = plannedBytes,
                            totalFilesToTransfer = plannedFiles
                        )
                        if (plannedBytes > 0L) {
                            appendLog("Incoming clone plan: ${NetworkUtils.formatBytes(plannedBytes)} ($plannedFiles items)")
                        }
                    }
                    CMD_FINALIZE_MEDIA -> {
                        if (ctx.touchedMediaRoot.get()) {
                            if (ctx.touchedRootRelPaths.isNotEmpty()) {
                                reportReceiveProgress(ctx, 0L, RootClonePhase.RESTORING_PERMISSIONS, "Restoring protected LocalPulse ownership, SELinux & syncing...", true)
                                appendLog("Finalizing protected entries in $RECEIVER_CLONE_ROOT...")
                                rootManager.repairInternalStoragePermissions(
                                    relativePaths = ctx.touchedRootRelPaths.toList(),
                                    baseRoot = RECEIVER_CLONE_ROOT
                                )
                            }
                            runCatching {
                                MediaScannerConnection.scanFile(
                                    context,
                                    arrayOf(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT)),
                                    null,
                                    null
                                )
                            }
                        }
                        out.writeInt(PROTOCOL_MAGIC_V2)
                        out.flush()
                        appendLog("Root Turbo V2 clone dumped to Internal Storage/LocalPulse!")
                        val receivedNow = ctx.totalReceivedBytes.get()
                        _state.value = _state.value.copy(
                            isRunning = false,
                            boostActive = false,
                            phase = RootClonePhase.COMPLETED,
                            bytesTransferred = receivedNow,
                            totalBytesToTransfer = receivedNow,
                            totalFilesToTransfer = ctx.totalPlannedFiles.get(),
                            completedFilesCount = ctx.totalPlannedFiles.get(),
                            bytesPerSecond = 0L,
                            compressionSavedBytes = ctx.compressionSavedBytes.get(),
                            completedAppsCount = ctx.completedApps.get(),
                            currentSectionLabel = "Clone saved in Internal Storage/LocalPulse! Ready."
                        )
                        break
                    }
                    else -> break
                }
            }
        } finally {
            ctx.pendingApkSignals.values.forEach { it.complete(Unit) }
            ctx.stripedFiles.values.forEach { st ->
                if (!st.finalized.get()) {
                    runCatching { st.partFile.delete() }
                }
            }
            ctx.stripedFiles.clear()
            receiveSessions.remove(sessionId)
            releaseHardwareLocks(locks)
            runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
        }
    }

    private suspend fun handleWorkerV2(inp: DataInputStream) {
        val len = inp.readInt().coerceIn(1, 256)
        val idBytes = ByteArray(len)
        inp.readFully(idBytes)
        val sessionId = String(idBytes, Charsets.UTF_8)
        val ctx = receiveSessions[sessionId]
            ?: throw IllegalStateException("Unknown Root Turbo worker session: $sessionId")

        val inflater = Inflater(true)
        try {
            while (coroutineContext.isActive && !receiverStopFlag.get() && !ctx.cancelled.get()) {
                val sectionType = try {
                    inp.readByte()
                } catch (_: EOFException) {
                    SECTION_END
                }
                if (sectionType == SECTION_END) break

                val nameLen = inp.readInt().coerceIn(0, 4096)
                val nameBytes = ByteArray(nameLen)
                if (nameLen > 0) inp.readFully(nameBytes)
                val sectionName = String(nameBytes, Charsets.UTF_8)

                handleIncomingSectionData(
                    ctx = ctx,
                    inp = inp,
                    sectionType = sectionType,
                    sectionName = sectionName,
                    isV2Chunked = true,
                    inflater = inflater
                )
            }
        } finally {
            runCatching { inflater.end() }
        }
    }

    private suspend fun handleLegacyV1(
        client: Socket,
        inp: DataInputStream,
        out: DataOutputStream
    ) {
        val jsonLen = inp.readInt().coerceIn(1, 256 * 1024)
        val jsonBytes = ByteArray(jsonLen)
        inp.readFully(jsonBytes)
        val handshake = handshakeAdapter.fromJson(String(jsonBytes, Charsets.UTF_8))
            ?: throw IllegalStateException("Malformed Root Turbo handshake")

        val ctx = ReceiveCloneContext(
            sessionId = UUID.randomUUID().toString(),
            handshake = handshake,
            startedAtMs = System.currentTimeMillis()
        )
        val remoteIp = client.inetAddress?.hostAddress ?: "Peer"
        _state.value = _state.value.copy(
            isRunning = true,
            isSending = false,
            phase = RootClonePhase.STREAMING_STORAGE,
            peerAddress = "${handshake.senderAlias} ($remoteIp)",
            startedAtMs = ctx.startedAtMs,
            bytesTransferred = 0L,
            bytesPerSecond = 0L,
            completedAppsCount = 0,
            totalAppsCount = handshake.totalAppPackages,
            errorMessage = null,
            currentSectionLabel = "Receiving Root Turbo stream from ${handshake.senderAlias}..."
        )
        appendLog("Accepted Root Turbo stream from ${handshake.senderAlias} ($remoteIp)")

        while (coroutineContext.isActive && !receiverStopFlag.get() && !ctx.cancelled.get()) {
            val sectionType = try {
                inp.readByte()
            } catch (_: EOFException) {
                SECTION_END
            }
            if (sectionType == SECTION_END) break

            val nameLen = inp.readInt().coerceIn(0, 4096)
            val nameBytes = ByteArray(nameLen)
            if (nameLen > 0) inp.readFully(nameBytes)
            val sectionName = String(nameBytes, Charsets.UTF_8)

            handleIncomingSectionData(
                ctx = ctx,
                inp = inp,
                sectionType = sectionType,
                sectionName = sectionName,
                isV2Chunked = false,
                inflater = null
            )
        }

        if (ctx.touchedMediaRoot.get()) {
            if (ctx.touchedRootRelPaths.isNotEmpty()) {
                reportReceiveProgress(ctx, 0L, RootClonePhase.RESTORING_PERMISSIONS, "Restoring protected LocalPulse ownership & SELinux contexts...", true)
                rootManager.repairInternalStoragePermissions(
                    relativePaths = ctx.touchedRootRelPaths.toList(),
                    baseRoot = RECEIVER_CLONE_ROOT
                )
            }
            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT)),
                    null,
                    null
                )
            }
        }

        out.writeInt(PROTOCOL_MAGIC_V1)
        out.flush()
        _state.value = _state.value.copy(
            isRunning = false,
            phase = RootClonePhase.COMPLETED,
            bytesTransferred = ctx.totalReceivedBytes.get(),
            bytesPerSecond = 0L,
            currentSectionLabel = "Clone saved in Internal Storage/LocalPulse! Ready."
        )
    }

    private suspend fun handleIncomingSectionData(
        ctx: ReceiveCloneContext,
        inp: DataInputStream,
        sectionType: Byte,
        sectionName: String,
        isV2Chunked: Boolean,
        inflater: Inflater?
    ) {
        when (sectionType) {
            SECTION_DIRECT_FILES -> {
                ctx.touchedMediaRoot.set(true)
                receiveDirectFilesSection(
                    ctx = ctx,
                    inp = inp,
                    inflater = inflater,
                    sectionLabel = sectionName.ifBlank { "Zero-Fork Direct Streaming → LocalPulse/..." }
                )
            }

            SECTION_FILE_CHUNK -> {
                ctx.touchedMediaRoot.set(true)
                receiveFileChunkSection(
                    ctx = ctx,
                    inp = inp,
                    relPathRaw = sectionName
                )
            }

            SECTION_INTERNAL_STORAGE -> {
                ctx.touchedMediaRoot.set(true)
                reportReceiveProgress(ctx, 0L, RootClonePhase.STREAMING_STORAGE, "Dumping Internal Storage → LocalPulse/...", true)
                val emulatedCloneRoot = File(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT))
                runCatching { emulatedCloneRoot.mkdirs() }
                extractChunkedTarNormalFirst(
                    inp = inp,
                    destRoot = RECEIVER_CLONE_ROOT,
                    emulatedDestRoot = emulatedCloneRoot,
                    isV2Chunked = isV2Chunked,
                    inflater = inflater,
                    compressionSavedBytes = ctx.compressionSavedBytes,
                    sessionCancelled = ctx.cancelled,
                    touchedNormalPaths = null,
                    touchedRootPaths = ctx.touchedRootRelPaths,
                    onBytes = { reportReceiveProgress(ctx, it, RootClonePhase.STREAMING_STORAGE, "Dumping Internal Storage → LocalPulse/...", false) }
                )
            }

            SECTION_ANDROID_DATA -> {
                ctx.touchedMediaRoot.set(true)
                ctx.touchedRootRelPaths.add("Android/data")
                ctx.touchedRootRelPaths.add("Android/obb")
                reportReceiveProgress(ctx, 0L, RootClonePhase.STREAMING_ANDROID_DATA, "Dumping Android/data & OBB → LocalPulse/...", true)
                pipeChunkedSectionIntoRootCommand(
                    inp = inp,
                    rootCommand = "mkdir -p $RECEIVER_CLONE_ROOT/Android/data $RECEIVER_CLONE_ROOT/Android/obb && tar -xf - -C $RECEIVER_CLONE_ROOT",
                    isV2Chunked = isV2Chunked,
                    inflater = inflater,
                    compressionSavedBytes = ctx.compressionSavedBytes,
                    sessionCancelled = ctx.cancelled,
                    onBytes = { reportReceiveProgress(ctx, it, RootClonePhase.STREAMING_ANDROID_DATA, "Dumping Android/data & OBB → LocalPulse/...", false) }
                )
            }

            SECTION_SELECTED_ENTRIES -> {
                ctx.touchedMediaRoot.set(true)
                reportReceiveProgress(ctx, 0L, RootClonePhase.STREAMING_SELECTED, "Dumping selected files & folders → LocalPulse/...", true)
                val emulatedCloneRoot = File(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT))
                runCatching { emulatedCloneRoot.mkdirs() }
                extractChunkedTarNormalFirst(
                    inp = inp,
                    destRoot = RECEIVER_CLONE_ROOT,
                    emulatedDestRoot = emulatedCloneRoot,
                    isV2Chunked = isV2Chunked,
                    inflater = inflater,
                    compressionSavedBytes = ctx.compressionSavedBytes,
                    sessionCancelled = ctx.cancelled,
                    touchedNormalPaths = null,
                    touchedRootPaths = ctx.touchedRootRelPaths,
                    onBytes = { reportReceiveProgress(ctx, it, RootClonePhase.STREAMING_SELECTED, "Dumping selected files & folders → LocalPulse/...", false) }
                )
            }

            SECTION_WHATSAPP_MEDIA -> {
                ctx.touchedMediaRoot.set(true)
                reportReceiveProgress(ctx, 0L, RootClonePhase.CLONING_WHATSAPP, "Dumping WhatsApp Media & Backups → LocalPulse/...", true)
                val emulatedCloneRoot = File(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT))
                runCatching { emulatedCloneRoot.mkdirs() }
                extractChunkedTarNormalFirst(
                    inp = inp,
                    destRoot = RECEIVER_CLONE_ROOT,
                    emulatedDestRoot = emulatedCloneRoot,
                    isV2Chunked = isV2Chunked,
                    inflater = inflater,
                    compressionSavedBytes = ctx.compressionSavedBytes,
                    sessionCancelled = ctx.cancelled,
                    touchedNormalPaths = null,
                    touchedRootPaths = ctx.touchedRootRelPaths,
                    onBytes = { reportReceiveProgress(ctx, it, RootClonePhase.CLONING_WHATSAPP, "Dumping WhatsApp Media & Backups → LocalPulse/...", false) }
                )
            }

            SECTION_APP_APKS -> {
                val safePkg = sanitizePackageName(sectionName)
                val isWa = safePkg == "com.whatsapp" || safePkg == "com.whatsapp.w4b"
                val phase = if (isWa) RootClonePhase.CLONING_WHATSAPP else RootClonePhase.CLONING_APPS
                val tmpDir = "/data/local/tmp/lp_clone/$safePkg"
                reportReceiveProgress(ctx, 0L, phase, "Receiving APKs: $safePkg...", true)
                appendLog("Receiving APKs for $safePkg...")

                try {
                    val receivedApkBytes = pipeChunkedSectionIntoRootCommand(
                        inp = inp,
                        rootCommand = "rm -rf $tmpDir && mkdir -p $tmpDir && tar -xf - -C $tmpDir",
                        isV2Chunked = isV2Chunked,
                        inflater = inflater,
                        compressionSavedBytes = ctx.compressionSavedBytes,
                        sessionCancelled = ctx.cancelled,
                        onBytes = { reportReceiveProgress(ctx, it, phase, "Receiving APKs: $safePkg...", false) }
                    )

                    if (receivedApkBytes > 0L) {
                        ctx.apkInstallMutex.withLock {
                            reportReceiveProgress(ctx, 0L, phase, "Installing $safePkg (base + split APKs)...", true)
                            val installScript = """
                                TOTAL=0; CNT=0
                                for f in "$tmpDir"/*.apk; do
                                    [ -f "${'$'}f" ] || continue
                                    SZ=${'$'}(stat -c '%s' "${'$'}f" 2>/dev/null || wc -c < "${'$'}f" | tr -d ' \t\r\n')
                                    if [ -n "${'$'}SZ" ] && [ "${'$'}SZ" -gt 0 ] 2>/dev/null; then
                                        TOTAL=${'$'}((TOTAL + SZ)); CNT=${'$'}((CNT + 1))
                                    fi
                                done
                                INST_OK=0; LAST_ERR=""
                                if [ "${'$'}CNT" -gt 0 ]; then
                                    mkdir -p "$RECEIVER_CLONE_ROOT/Apps/$safePkg" >/dev/null 2>&1 || true
                                    cp -f "$tmpDir"/*.apk "$RECEIVER_CLONE_ROOT/Apps/$safePkg/" >/dev/null 2>&1 || true
                                    for FLAGS in "-r -g -i com.android.vending --bypass-low-target-sdk-block" "-r -g -i com.android.vending" "-r -g --bypass-low-target-sdk-block" "-r -g" "-r" "-r -g --user 0" "-r --user 0" "-r -d -g" "-r -d"; do
                                        SID=${'$'}(pm install-create ${'$'}FLAGS -S "${'$'}TOTAL" 2>&1 | sed -n 's/.*\[\([0-9]*\)\].*/\1/p' | head -n 1)
                                        [ -n "${'$'}SID" ] || continue
                                        IDX=0; WOK=1
                                        if [ -f "$tmpDir/base.apk" ]; then
                                            SZ=${'$'}(stat -c '%s' "$tmpDir/base.apk" 2>/dev/null || wc -c < "$tmpDir/base.apk" | tr -d ' \t\r\n')
                                            WOUT=${'$'}(pm install-write -S "${'$'}SZ" "${'$'}SID" "base.apk" - < "$tmpDir/base.apk" 2>&1)
                                            if [ ${'$'}? -ne 0 ]; then LAST_ERR="${'$'}WOUT"; WOK=0; fi
                                            IDX=1
                                        fi
                                        if [ "${'$'}WOK" -eq 1 ]; then
                                            for f in "$tmpDir"/*.apk; do
                                                [ -f "${'$'}f" ] || continue
                                                BN=${'$'}(basename "${'$'}f")
                                                [ "${'$'}BN" = "base.apk" ] && continue
                                                SZ=${'$'}(stat -c '%s' "${'$'}f" 2>/dev/null || wc -c < "${'$'}f" | tr -d ' \t\r\n')
                                                WOUT=${'$'}(pm install-write -S "${'$'}SZ" "${'$'}SID" "split_${'$'}IDX.apk" - < "${'$'}f" 2>&1)
                                                if [ ${'$'}? -ne 0 ]; then LAST_ERR="${'$'}WOUT"; WOK=0; break; fi
                                                IDX=${'$'}((IDX + 1))
                                            done
                                        fi
                                        if [ "${'$'}WOK" -eq 1 ]; then
                                            COUT=${'$'}(pm install-commit "${'$'}SID" 2>&1)
                                            if printf '%s' "${'$'}COUT" | grep -q 'Success'; then INST_OK=1; break; else LAST_ERR="${'$'}COUT"; fi
                                        fi
                                        pm install-abandon "${'$'}SID" >/dev/null 2>&1 || true
                                    done
                                    if [ "${'$'}INST_OK" -eq 0 ]; then
                                        chmod 0777 "$tmpDir" "$tmpDir"/*.apk 2>/dev/null || true
                                        SID_SYS=${'$'}(su 1000 -c "cmd package install-create --user 0 -i com.android.vending --install-reason 4 -r -d -t --bypass-low-target-sdk-block 2>/dev/null" | tr -dc '0-9')
                                        if [ -z "${'$'}SID_SYS" ]; then
                                            SID_SYS=${'$'}(su 1000 -c "cmd package install-create --user 0 -i com.android.vending --install-reason 4 -r -d 2>/dev/null" | tr -dc '0-9')
                                        fi
                                        if [ -n "${'$'}SID_SYS" ]; then
                                            C_IDX=0; SYS_WOK=1
                                            for f in "$tmpDir"/*.apk; do
                                                [ -f "${'$'}f" ] || continue
                                                C_IDX=${'$'}((C_IDX + 1))
                                                if ! (su 1000 -c "cmd package install-write ${'$'}SID_SYS split_${'$'}C_IDX '${'$'}f' >/dev/null 2>&1" || cmd package install-write "${'$'}SID_SYS" "split_${'$'}C_IDX" "${'$'}f" >/dev/null 2>&1); then
                                                    SYS_WOK=0; break
                                                fi
                                            done
                                            if [ "${'$'}SYS_WOK" -eq 1 ]; then
                                                COUT=${'$'}(su 1000 -c "cmd package install-commit ${'$'}SID_SYS 2>&1" || cmd package install-commit "${'$'}SID_SYS" 2>&1)
                                                if printf '%s' "${'$'}COUT" | grep -iq 'Success'; then INST_OK=1; else LAST_ERR="${'$'}COUT"; fi
                                            else
                                                su 1000 -c "cmd package install-abandon ${'$'}SID_SYS >/dev/null 2>&1" || pm install-abandon "${'$'}SID_SYS" >/dev/null 2>&1 || true
                                            fi
                                        fi
                                    fi
                                fi
                                rm -rf "$tmpDir"
                                if [ "${'$'}INST_OK" -eq 1 ] && [ -n "${'$'}(pm path "$safePkg" 2>/dev/null)" ]; then
                                    dumpsys deviceidle whitelist +"$safePkg" >/dev/null 2>&1 || true
                                    echo "INSTALL_VERIFIED"
                                else
                                    echo "INSTALL_ERR:${'$'}(printf '%s' "${'$'}LAST_ERR" | tr '\n\r' '  ' | head -c 160)"
                                fi
                            """.trimIndent()
                            val instRes = rootManager.runRootCommand(installScript, timeoutSeconds = 120)
                            if (instRes.stdout.contains("INSTALL_VERIFIED")) {
                                appendLog("✓ Installed $safePkg (APKs backed up in LocalPulse/Apps/$safePkg)")
                            } else {
                                val err = instRes.stdout.lines().firstOrNull { it.startsWith("INSTALL_ERR:") }?.removePrefix("INSTALL_ERR:")?.trim().orEmpty()
                                appendLog("⚠ Could not install $safePkg (${err.ifBlank { "pm install failed" }}) — APKs saved in LocalPulse/Apps/$safePkg")
                            }
                        }
                        ctx.touchedMediaRoot.set(true)
                        ctx.touchedRootRelPaths.add("Apps/$safePkg")
                    }
                } finally {
                    ctx.pendingApkSignals[safePkg]?.complete(Unit)
                }
            }

            SECTION_APP_DATA_DELTA -> {
                val safePkg = sanitizePackageName(sectionName)
                val isWa = safePkg == "com.whatsapp" || safePkg == "com.whatsapp.w4b"
                val phase = if (isWa) RootClonePhase.CLONING_WHATSAPP else RootClonePhase.CLONING_APPS
                // Wait for APK installation if this package's APK is being installed in parallel on another stream
                ctx.pendingApkSignals[safePkg]?.await()
                if (ctx.forceStoppedApps.add(safePkg)) {
                    rootManager.runRootCommand("am force-stop ${rootManager.shellQuote(safePkg)} >/dev/null 2>&1 || true", timeoutSeconds = 6)
                }
                reportReceiveProgress(ctx, 0L, phase, "Restoring /data/data/$safePkg (Delta Sync)...", true)
                val deltaBytes = pipeChunkedSectionIntoRootCommand(
                    inp = inp,
                    rootCommand = "DATA_DIR='/data/user/0/$safePkg'; [ -d \"\$DATA_DIR\" ] || DATA_DIR='/data/data/$safePkg'; if [ -d \"\$DATA_DIR\" ]; then TAR_NSO=\"\"; if tar --help 2>&1 | grep -q -- 'no-same-owner'; then TAR_NSO=\"--no-same-owner\"; fi; tar \${TAR_NSO} --exclude='./lib' -xpf - -C \"\$DATA_DIR\"; else cat >/dev/null; fi",
                    isV2Chunked = isV2Chunked,
                    inflater = inflater,
                    compressionSavedBytes = ctx.compressionSavedBytes,
                    sessionCancelled = ctx.cancelled,
                    onBytes = { reportReceiveProgress(ctx, it, phase, "Restoring /data/data/$safePkg (Delta Sync)...", false) }
                )
                if (deltaBytes > 0L) {
                    val deltaFixScript = """
                        DATA_DIR="/data/user/0/$safePkg"
                        [ -d "${'$'}DATA_DIR" ] || DATA_DIR="/data/data/$safePkg"
                        UID_VAL=${'$'}(stat -L -c '%u' "/data/user/0/$safePkg" 2>/dev/null || stat -L -c '%u' "/data/data/$safePkg" 2>/dev/null || echo '')
                        if [ -z "${'$'}UID_VAL" ] || [ "${'$'}UID_VAL" = "0" ]; then
                            UID_VAL=${'$'}(dumpsys package ${rootManager.shellQuote(safePkg)} 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                        fi
                        if [ -n "${'$'}UID_VAL" ] && [ "${'$'}UID_VAL" -gt 0 ] 2>/dev/null && [ -d "${'$'}DATA_DIR" ]; then
                            CE_CTX=${'$'}(ls -Zd "${'$'}DATA_DIR" 2>/dev/null | awk '{print ${'$'}1}')
                            chown -hR "${'$'}UID_VAL:${'$'}UID_VAL" "${'$'}DATA_DIR" >/dev/null 2>&1 || chown -R "${'$'}UID_VAL:${'$'}UID_VAL" "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                            if [ -n "${'$'}CE_CTX" ] && [ "${'$'}CE_CTX" != "?" ] && echo "${'$'}CE_CTX" | grep -qE 'app_data_file|privapp_data_file'; then
                                chcon -hR "${'$'}CE_CTX" "${'$'}DATA_DIR" >/dev/null 2>&1 || chcon -R "${'$'}CE_CTX" "${'$'}DATA_DIR" >/dev/null 2>&1 || restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                            else
                                restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                            fi
                            for GMS_BASE in "${'$'}DATA_DIR" "/data/data/$safePkg" "/data/user_de/0/$safePkg"; do
                                [ -d "${'$'}GMS_BASE" ] || continue
                                rm -f "${'$'}GMS_BASE/databases/com.google.android.datatransport.events" \
                                      "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-journal" \
                                      "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-wal" \
                                      "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-shm" \
                                      "${'$'}GMS_BASE/no_backup/com.google.android.gms.appid-no-backup" \
                                      "${'$'}GMS_BASE/shared_prefs/com.google.android.gms.appid.xml" \
                                      "${'$'}GMS_BASE/shared_prefs/com.google.android.gms.measurement.prefs.xml" 2>/dev/null || true
                            done
                        fi
                    """.trimIndent()
                    rootManager.runRootCommand(deltaFixScript, timeoutSeconds = 20)
                }
            }

            SECTION_APP_DATA -> {
                val safePkg = sanitizePackageName(sectionName)
                val isWa = safePkg == "com.whatsapp" || safePkg == "com.whatsapp.w4b"
                val phase = if (isWa) RootClonePhase.CLONING_WHATSAPP else RootClonePhase.CLONING_APPS
                ctx.pendingApkSignals[safePkg]?.await()
                reportReceiveProgress(ctx, 0L, phase, "Restoring app data (/data/data/$safePkg)...", true)

                val uidProbe = rootManager.runRootCommand(
                    """
                        am force-stop $safePkg >/dev/null 2>&1 || true
                        UID_VAL=${'$'}(stat -L -c '%u' "/data/user/0/$safePkg" 2>/dev/null || stat -L -c '%u' "/data/data/$safePkg" 2>/dev/null || echo '')
                        if [ -z "${'$'}UID_VAL" ] || [ "${'$'}UID_VAL" = "0" ]; then
                            UID_VAL=${'$'}(dumpsys package "$safePkg" 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                        fi
                        echo "${'$'}UID_VAL"
                    """.trimIndent(),
                    timeoutSeconds = 10
                )
                val targetUid = uidProbe.stdout.lines().lastOrNull()?.trim()?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() && it != "0" }

                val restoredBytes = pipeChunkedSectionIntoRootCommand(
                    inp = inp,
                    rootCommand = """
                        DATA_DIR="/data/user/0/$safePkg"
                        [ -d "${'$'}DATA_DIR" ] || DATA_DIR="/data/data/$safePkg"
                        if [ -d "${'$'}DATA_DIR" ]; then
                            cmd package disable "$safePkg" >/dev/null 2>&1 || pm disable "$safePkg" >/dev/null 2>&1 || true
                            trap 'cmd package enable "$safePkg" >/dev/null 2>&1 || pm enable "$safePkg" >/dev/null 2>&1 || true' EXIT
                            am force-stop "$safePkg" >/dev/null 2>&1 || true
                            TAR_NSO=""
                            if tar --help 2>&1 | grep -q -- 'no-same-owner'; then TAR_NSO="--no-same-owner"; fi
                            STAGE="${'$'}{DATA_DIR}.lp_stage"
                            rm -rf "${'$'}STAGE" >/dev/null 2>&1 || true
                            mkdir -p "${'$'}STAGE"
                            if tar ${'$'}{TAR_NSO} --exclude='./lib' -xpf - -C "${'$'}STAGE"; then
                                find "${'$'}DATA_DIR" -mindepth 1 -maxdepth 1 ! -name 'lib' -exec rm -rf {} + 2>/dev/null || true
                                (cd "${'$'}STAGE" && for e in * .[!.]* ..?*; do [ -e "${'$'}e" ] || [ -L "${'$'}e" ] || continue; [ "${'$'}e" = "lib" ] && continue; mv -f "${'$'}e" "${'$'}DATA_DIR/"; done)
                                rm -rf "${'$'}STAGE" >/dev/null 2>&1 || true
                            else
                                rm -rf "${'$'}STAGE" >/dev/null 2>&1 || true
                                exit 1
                            fi
                        else
                            cat >/dev/null
                        fi
                    """.trimIndent(),
                    isV2Chunked = isV2Chunked,
                    inflater = inflater,
                    compressionSavedBytes = ctx.compressionSavedBytes,
                    onBytes = { reportReceiveProgress(ctx, it, phase, "Restoring /data/data/$safePkg...", false) }
                )

                if (restoredBytes > 0L && targetUid != null) {
                    val fixOwnershipScript = """
                        DATA_DIR="/data/user/0/$safePkg"
                        [ -d "${'$'}DATA_DIR" ] || DATA_DIR="/data/data/$safePkg"
                        if [ -d "${'$'}DATA_DIR" ]; then
                            CE_CTX=${'$'}(ls -Zd "${'$'}DATA_DIR" 2>/dev/null | awk '{print ${'$'}1}')
                            chown -hR "$targetUid:$targetUid" "${'$'}DATA_DIR" >/dev/null 2>&1 || chown -R "$targetUid:$targetUid" "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                            if [ -n "${'$'}CE_CTX" ] && [ "${'$'}CE_CTX" != "?" ] && echo "${'$'}CE_CTX" | grep -qE 'app_data_file|privapp_data_file'; then
                                chcon -hR "${'$'}CE_CTX" "${'$'}DATA_DIR" >/dev/null 2>&1 || chcon -R "${'$'}CE_CTX" "${'$'}DATA_DIR" >/dev/null 2>&1 || restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                            else
                                restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true
                            fi
                            for GMS_BASE in "${'$'}DATA_DIR" "/data/data/$safePkg" "/data/user_de/0/$safePkg"; do
                                [ -d "${'$'}GMS_BASE" ] || continue
                                rm -f "${'$'}GMS_BASE/databases/com.google.android.datatransport.events" \
                                      "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-journal" \
                                      "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-wal" \
                                      "${'$'}GMS_BASE/databases/com.google.android.datatransport.events-shm" \
                                      "${'$'}GMS_BASE/no_backup/com.google.android.gms.appid-no-backup" \
                                      "${'$'}GMS_BASE/shared_prefs/com.google.android.gms.appid.xml" \
                                      "${'$'}GMS_BASE/shared_prefs/com.google.android.gms.measurement.prefs.xml" 2>/dev/null || true
                            done
                        fi
                        cmd package enable "$safePkg" >/dev/null 2>&1 || pm enable "$safePkg" >/dev/null 2>&1 || true
                    """.trimIndent()
                    rootManager.runRootCommand(fixOwnershipScript, timeoutSeconds = 30)
                } else if (targetUid == null) {
                    appendLog("⚠ Skipped /data/data restore for $safePkg because app is not installed on this phone")
                }
                val done = ctx.completedApps.incrementAndGet()
                _state.value = _state.value.copy(completedAppsCount = done)
                appendLog("Restored data & UID permissions for $safePkg")
            }

            else -> drainChunkedSection(inp, isV2Chunked)
        }
    }

    /**
     * Dual-Path Parallel Byte-Range Receiver (`SECTION_FILE_CHUNK`):
     * Receives a 16 MB slice of a large file over any USB or Wi-Fi worker and writes it directly
     * at `chunkOffset` into a shared `${destFile}.lp_part` staging file via `RandomAccessFile`.
     * Once all slices for the file finish (`bytesWritten >= totalFileSize`), atomically renames
     * `.lp_part` -> final path and restores exact UTC modification timestamp for Delta Sync.
     */
    private suspend fun receiveFileChunkSection(
        ctx: ReceiveCloneContext,
        inp: DataInputStream,
        relPathRaw: String
    ) {
        val relPath = relPathRaw.trimStart('/')
        val totalFileSize = inp.readLong().coerceAtLeast(0L)
        val mtimeSec = inp.readLong()
        val chunkOffset = inp.readLong().coerceAtLeast(0L)
        val chunkLen = inp.readLong().coerceAtLeast(0L)
        val ioBuf = ByteArray(CHUNK_BUF_BYTES)

        if (relPath.isEmpty() || relPath.contains("..") || chunkLen <= 0L) {
            skipDataInput(inp, chunkLen, ioBuf)
            return
        }

        val emulatedCloneRoot = File(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT))
        val destFile = File(emulatedCloneRoot, relPath)
        val partFile = File(destFile.parentFile, "${destFile.name}.lp_part")
        val fileLabel = "Dual-Path striping ${destFile.name}..."

        val state = ctx.stripedFiles.computeIfAbsent(relPath) {
            StripedFileState(
                relPath = relPath,
                totalSize = totalFileSize,
                mtimeSec = mtimeSec,
                partFile = partFile,
                destFile = destFile
            )
        }

        val canWriteDirect = state.initMutex.withLock {
            runCatching {
                destFile.parentFile?.mkdirs()
                if (!partFile.exists() || partFile.length() != totalFileSize) {
                    RandomAccessFile(partFile, "rw").use { it.setLength(totalFileSize) }
                }
                partFile.canWrite()
            }.getOrDefault(false)
        }

        var writeFailed = false
        if (canWriteDirect) {
            var remaining = chunkLen
            try {
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.seek(chunkOffset)
                    while (remaining > 0L) {
                        if (receiverStopFlag.get() || ctx.cancelled.get() || !coroutineContext.isActive) {
                            throw CancellationException("Cancelled")
                        }
                        val toRead = minOf(remaining, ioBuf.size.toLong()).toInt()
                        inp.readFully(ioBuf, 0, toRead)
                        remaining -= toRead
                        if (!writeFailed) {
                            try {
                                raf.write(ioBuf, 0, toRead)
                            } catch (_: java.io.IOException) {
                                writeFailed = true
                            }
                        }
                        reportReceiveProgress(ctx, toRead.toLong(), RootClonePhase.STREAMING_STORAGE, fileLabel, false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: java.io.IOException) {
                writeFailed = true
                if (remaining > 0L) skipDataInput(inp, remaining, ioBuf)
            }
        } else {
            // Root fallback when receiver lacks MANAGE_EXTERNAL_STORAGE (write slice at exact offset via dd)
            val rootPart = "$RECEIVER_CLONE_ROOT/${relPath}.lp_part"
            val parentRoot = rootPart.substringBeforeLast('/')
            val blockSize = 65536L
            val canSeekAligned = (chunkOffset % blockSize) == 0L
            val qParent = rootManager.shellQuote(parentRoot)
            val qPart = rootManager.shellQuote(rootPart)
            val ddCmd = if (canSeekAligned) {
                "mkdir -p $qParent && dd of=$qPart bs=$blockSize seek=${chunkOffset / blockSize} conv=notrunc 2>/dev/null"
            } else {
                "mkdir -p $qParent && dd of=$qPart bs=1 seek=$chunkOffset conv=notrunc 2>/dev/null"
            }
            val proc = rootManager.buildRootProcess(ddCmd).start()
            trackProcess(proc)
            try {
                var sinkBroken = false
                BufferedOutputStream(proc.outputStream, CHUNK_BUF_BYTES).use { sink ->
                    var remaining = chunkLen
                    while (remaining > 0L) {
                        if (receiverStopFlag.get() || ctx.cancelled.get() || !coroutineContext.isActive) {
                            throw CancellationException("Cancelled")
                        }
                        val toRead = minOf(remaining, ioBuf.size.toLong()).toInt()
                        inp.readFully(ioBuf, 0, toRead)
                        remaining -= toRead
                        if (!sinkBroken) {
                            try {
                                sink.write(ioBuf, 0, toRead)
                            } catch (_: java.io.IOException) {
                                sinkBroken = true
                                writeFailed = true
                            }
                        }
                        reportReceiveProgress(ctx, toRead.toLong(), RootClonePhase.STREAMING_STORAGE, fileLabel, false)
                    }
                    if (!sinkBroken) runCatching { sink.flush() }
                }
                val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (exit != 0) writeFailed = true
            } finally {
                untrackProcess(proc)
                runCatching { proc.destroyForcibly() }
            }
        }

        if (writeFailed) {
            appendLog("⚠ Chunk write failed for $relPath at offset $chunkOffset")
            return
        }
        val writtenNow = state.bytesWritten.addAndGet(chunkLen)
        if (writtenNow >= totalFileSize && state.finalized.compareAndSet(false, true)) {
            ctx.stripedFiles.remove(relPath)
            withContext(NonCancellable) {
                if (destFile.exists()) runCatching { destFile.delete() }
                val renamed = runCatching { partFile.renameTo(destFile) }.getOrDefault(false)
                if (!renamed) {
                    val qPart = rootManager.shellQuote("$RECEIVER_CLONE_ROOT/${relPath}.lp_part")
                    val qDest = rootManager.shellQuote("$RECEIVER_CLONE_ROOT/$relPath")
                    rootManager.runRootCommand("mv -f $qPart $qDest >/dev/null 2>&1 || true", timeoutSeconds = 10)
                }
                if (mtimeSec > 0L) {
                    val applied = runCatching { destFile.setLastModified(mtimeSec * 1000L) }.getOrDefault(false)
                    if (!applied) {
                        applyBatchedRootMtimes(listOf(relPath to mtimeSec))
                    }
                }
            }
        }
    }

    /**
     * Zero-Fork Receiver for `SECTION_DIRECT_FILES`:
     * Writes incoming framed files atomically via `.lp_part` staging into `/storage/emulated/0/LocalPulse/...`
     * (so cancelling mid-file NEVER leaves a partial file at the final path), and batch-restores exact UTC
     * modification timestamps via root `touch -t` on `/data/media/0/LocalPulse` whenever Android FUSE blocks
     * `File.setLastModified()` so Delta Sync reliably skips already-transferred files after any cancel/resume.
     */
    private suspend fun receiveDirectFilesSection(
        ctx: ReceiveCloneContext,
        inp: DataInputStream,
        inflater: Inflater?,
        sectionLabel: String
    ) {
        val emulatedCloneRoot = File(rootManager.toEmulatedStoragePath(RECEIVER_CLONE_ROOT))
        runCatching { emulatedCloneRoot.mkdirs() }
        val ioBuf = ByteArray(CHUNK_BUF_BYTES)
        val outBuf = ByteArray(CHUNK_BUF_BYTES)
        val pendingMtimeFixes = ArrayList<Pair<String, Long>>(DIRECT_BATCH_MAX_FILES)

        reportReceiveProgress(ctx, 0L, RootClonePhase.STREAMING_STORAGE, sectionLabel, true)

        try {
            while (coroutineContext.isActive && !receiverStopFlag.get() && !ctx.cancelled.get()) {
                val relLen = inp.readInt()
                if (relLen <= 0) break
                val relBytes = ByteArray(relLen.coerceAtMost(8192))
                inp.readFully(relBytes)
                val relPath = String(relBytes, Charsets.UTF_8).trimStart('/')
                val mtimeSec = inp.readLong()
                val originalSize = inp.readLong().coerceAtLeast(0L)
                val flags = inp.readByte()
                val payloadSize = inp.readLong().coerceAtLeast(0L)

                if (relPath.isEmpty() || relPath.contains("..")) {
                    skipDataInput(inp, payloadSize, ioBuf)
                    continue
                }

                val destFile = File(emulatedCloneRoot, relPath)
                val partSuffix = ".${Thread.currentThread().id}.lp_part"
                val partFile = File(destFile.parentFile, "${destFile.name}$partSuffix")
                val directOut = runCatching {
                    destFile.parentFile?.mkdirs()
                    val rawFos = java.io.FileOutputStream(partFile)
                    // Avoid allocating a 2 MB BufferedOutputStream per small file (prevents GC thrashing!)
                    if (originalSize <= CHUNK_BUF_BYTES.toLong()) {
                        rawFos
                    } else {
                        BufferedOutputStream(rawFos, 256 * 1024)
                    }
                }.getOrNull()

                if (directOut != null) {
                    var writeCompleted = false
                    try {
                        directOut.use { sink ->
                            val writeOk = writeIncomingDirectPayload(
                                inp = inp,
                                sink = sink,
                                flags = flags,
                                payloadSize = payloadSize,
                                inflater = inflater,
                                ioBuf = ioBuf,
                                outBuf = outBuf,
                                compressionSavedBytes = ctx.compressionSavedBytes,
                                onBytes = { reportReceiveProgress(ctx, it, RootClonePhase.STREAMING_STORAGE, sectionLabel, false) }
                            )
                            if (writeOk) {
                                runCatching { sink.flush() }
                                writeCompleted = true
                            }
                        }
                    } finally {
                        if (!writeCompleted) {
                            runCatching { partFile.delete() }
                        }
                    }
                    if (writeCompleted) {
                        if (destFile.exists()) runCatching { destFile.delete() }
                        val renamed = runCatching { partFile.renameTo(destFile) }.getOrDefault(false)
                        if (!renamed) {
                            // Cross-dir or FUSE rename edge fallback via root mv
                            val qPart = rootManager.shellQuote("$RECEIVER_CLONE_ROOT/${relPath}$partSuffix")
                            val qDest = rootManager.shellQuote("$RECEIVER_CLONE_ROOT/$relPath")
                            rootManager.runRootCommand("mv -f $qPart $qDest >/dev/null 2>&1 || true", timeoutSeconds = 10)
                        }
                        if (mtimeSec > 0L) {
                            val applied = runCatching { destFile.setLastModified(mtimeSec * 1000L) }.getOrDefault(false)
                            if (!applied) {
                                pendingMtimeFixes.add(relPath to mtimeSec)
                            }
                        }
                    }
                } else {
                    // Root fallback when receiver lacks MANAGE_EXTERNAL_STORAGE (atomic .lp_part -> mv)
                    val rootDest = "$RECEIVER_CLONE_ROOT/$relPath"
                    val rootPart = "$rootDest$partSuffix"
                    val parentRoot = rootDest.substringBeforeLast('/')
                    val qParent = rootManager.shellQuote(parentRoot)
                    val qPart = rootManager.shellQuote(rootPart)
                    val qDest = rootManager.shellQuote(rootDest)
                    val cmd = "mkdir -p $qParent && cat > $qPart"
                    val proc = rootManager.buildRootProcess(cmd).start()
                    trackProcess(proc)
                    var rootWriteCompleted = false
                    try {
                        var writeOk = false
                        BufferedOutputStream(proc.outputStream, CHUNK_BUF_BYTES).use { sink ->
                            writeOk = writeIncomingDirectPayload(
                                inp = inp,
                                sink = sink,
                                flags = flags,
                                payloadSize = payloadSize,
                                inflater = inflater,
                                ioBuf = ioBuf,
                                outBuf = outBuf,
                                compressionSavedBytes = ctx.compressionSavedBytes,
                                onBytes = { reportReceiveProgress(ctx, it, RootClonePhase.STREAMING_STORAGE, sectionLabel, false) }
                            )
                            if (writeOk) runCatching { sink.flush() }
                        }
                        val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                        rootWriteCompleted = writeOk && (exit == 0)
                    } finally {
                        untrackProcess(proc)
                        runCatching { proc.destroyForcibly() }
                        if (rootWriteCompleted) {
                            rootManager.runRootCommand("mv -f $qPart $qDest >/dev/null 2>&1 || true", timeoutSeconds = 10)
                            if (mtimeSec > 0L) {
                                pendingMtimeFixes.add(relPath to mtimeSec)
                            }
                        } else {
                            rootManager.runRootCommand("rm -f $qPart >/dev/null 2>&1 || true", timeoutSeconds = 5)
                        }
                    }
                }
            }
        } finally {
            // Even if cancelled mid-batch, flush exact UTC mtimes for all files that ALREADY completed
            if (pendingMtimeFixes.isNotEmpty()) {
                withContext(NonCancellable) {
                    applyBatchedRootMtimes(pendingMtimeFixes)
                }
            }
        }
    }

    /**
     * Applies original sender epoch mtimes directly on `/data/media/0/LocalPulse/...` in a single batched
     * root call using timezone-independent `touch -d "@<epoch>"` so Android FUSE restrictions and local
     * device timezones (e.g. IST UTC+5:30) never skew Delta Sync timestamp matching.
     */
    private suspend fun applyBatchedRootMtimes(
        entries: List<Pair<String, Long>>,
        baseRoot: String = RECEIVER_CLONE_ROOT
    ) {
        if (entries.isEmpty()) return
        val cleanBase = baseRoot.trimEnd('/')
        val scriptFile = File(context.cacheDir, "lp_mtime_${android.os.Process.myPid()}_${System.nanoTime()}.sh")
        try {
            var count = 0
            scriptFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                for ((relPath, mtimeSec) in entries) {
                    if (mtimeSec <= 0L) continue
                    val qPath = rootManager.shellQuote("$cleanBase/$relPath")
                    writer.write("touch -d \"@$mtimeSec\" $qPath 2>/dev/null || true\n")
                    count++
                }
            }
            if (count > 0) {
                runCatching {
                    rootManager.runRootCommand("sh ${rootManager.shellQuote(scriptFile.absolutePath)}", timeoutSeconds = 60)
                }
            }
        } finally {
            runCatching { scriptFile.delete() }
        }
    }

    private fun writeIncomingDirectPayload(
        inp: DataInputStream,
        sink: OutputStream,
        flags: Byte,
        payloadSize: Long,
        inflater: Inflater?,
        ioBuf: ByteArray,
        outBuf: ByteArray,
        compressionSavedBytes: AtomicLong,
        onBytes: (Long) -> Unit
    ): Boolean {
        if (payloadSize <= 0L) return true
        if (flags == CHUNK_FLAG_DEFLATE && inflater != null && payloadSize <= DIRECT_COMPRESS_MAX_FILE_BYTES + 65536L) {
            val compBytes = ByteArray(payloadSize.toInt())
            inp.readFully(compBytes)
            inflater.reset()
            inflater.setInput(compBytes)
            var uncompressed = 0L
            var sinkOk = true
            while (!inflater.finished()) {
                val n = inflater.inflate(outBuf)
                if (n <= 0) break
                if (sinkOk) {
                    try {
                        sink.write(outBuf, 0, n)
                    } catch (_: java.io.IOException) {
                        sinkOk = false
                    }
                }
                uncompressed += n
            }
            if (uncompressed > payloadSize) {
                compressionSavedBytes.addAndGet(uncompressed - payloadSize)
            }
            onBytes(uncompressed)
            return sinkOk
        } else {
            var remaining = payloadSize
            var sinkOk = true
            while (remaining > 0L) {
                val toRead = minOf(remaining, ioBuf.size.toLong()).toInt()
                inp.readFully(ioBuf, 0, toRead)
                remaining -= toRead
                if (sinkOk) {
                    try {
                        sink.write(ioBuf, 0, toRead)
                    } catch (_: java.io.IOException) {
                        sinkOk = false
                    }
                }
                onBytes(toRead.toLong())
            }
            return sinkOk
        }
    }

    private fun skipDataInput(inp: DataInputStream, bytes: Long, scratch: ByteArray) {
        var remaining = bytes
        while (remaining > 0L) {
            val toRead = minOf(remaining, scratch.size.toLong()).toInt()
            inp.readFully(scratch, 0, toRead)
            remaining -= toRead
        }
    }

    private fun reportReceiveProgress(
        ctx: ReceiveCloneContext,
        deltaBytes: Long,
        phase: RootClonePhase,
        label: String,
        force: Boolean
    ) {
        val totalNow = ctx.totalReceivedBytes.addAndGet(deltaBytes)
        val winNow = ctx.windowBytes.addAndGet(deltaBytes)
        val now = System.currentTimeMillis()
        val prevEmit = ctx.lastUiEmitMs.get()
        if (force || now - prevEmit >= 200L) {
            if (force || ctx.lastUiEmitMs.compareAndSet(prevEmit, now)) {
                val winStart = ctx.windowStartMs.get()
                val elapsed = (now - winStart).coerceAtLeast(1L)
                val speed = (winNow * 1000L) / elapsed
                if (elapsed >= 1200L && ctx.windowStartMs.compareAndSet(winStart, now)) {
                    ctx.windowBytes.set(0L)
                }
                val planned = ctx.totalPlannedBytes.get()
                _state.value = _state.value.copy(
                    isRunning = true,
                    phase = phase,
                    currentSectionLabel = label,
                    bytesTransferred = totalNow,
                    totalBytesToTransfer = if (planned > 0L) maxOf(planned, totalNow) else 0L,
                    totalFilesToTransfer = ctx.totalPlannedFiles.get(),
                    bytesPerSecond = speed,
                    zeroForkDirectActive = true,
                    compressionSavedBytes = ctx.compressionSavedBytes.get(),
                    completedAppsCount = ctx.completedApps.get()
                )
            }
        }
    }

    private suspend fun streamRootCommandSectionV2(
        out: DataOutputStream,
        sectionType: Byte,
        sectionName: String,
        rootCommand: String,
        allowCompression: Boolean,
        deflater: Deflater,
        compressionSavedBytes: AtomicLong,
        onBytes: (Long) -> Unit
    ) {
        val nameBytes = sectionName.toByteArray(Charsets.UTF_8)
        out.writeByte(sectionType.toInt())
        out.writeInt(nameBytes.size)
        if (nameBytes.isNotEmpty()) out.write(nameBytes)

        val proc = rootManager.buildRootProcess(rootCommand).start()
        trackProcess(proc)
        val rawBuf = ByteArray(CHUNK_BUF_BYTES)
        val compBuf = if (allowCompression) ByteArray(CHUNK_BUF_BYTES + 4096) else ByteArray(0)
        try {
            proc.inputStream.use { procIn ->
                while (true) {
                    ensureActiveTransfer()
                    val read = readFullChunk(procIn, rawBuf)
                    if (read <= 0) break

                    if (allowCompression && read >= 512) {
                        deflater.reset()
                        deflater.setInput(rawBuf, 0, read)
                        deflater.finish()
                        var compLen = 0
                        while (!deflater.finished() && compLen < compBuf.size) {
                            val n = deflater.deflate(compBuf, compLen, compBuf.size - compLen)
                            if (n <= 0) break
                            compLen += n
                        }
                        if (deflater.finished() && compLen > 0 && compLen < (read * 92) / 100) {
                            out.writeInt(compLen)
                            out.writeByte(CHUNK_FLAG_DEFLATE.toInt())
                            out.write(compBuf, 0, compLen)
                            compressionSavedBytes.addAndGet((read - compLen).toLong())
                            onBytes(read.toLong())
                            continue
                        }
                    }

                    out.writeInt(read)
                    out.writeByte(CHUNK_FLAG_RAW.toInt())
                    out.write(rawBuf, 0, read)
                    onBytes(read.toLong())
                }
            }
            out.writeInt(0) // end-of-section sentinel
            out.flush()
            runCatching { proc.waitFor() }
        } finally {
            untrackProcess(proc)
            runCatching { proc.destroyForcibly() }
        }
    }

    private fun readFullChunk(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
            // Flush quickly if pipe pauses after partial read so UI stays live
            if (total >= 256 * 1024 && input.available() == 0) break
        }
        return total
    }

    private suspend fun pipeChunkedSectionIntoRootCommand(
        inp: DataInputStream,
        rootCommand: String,
        isV2Chunked: Boolean,
        inflater: Inflater?,
        compressionSavedBytes: AtomicLong,
        sessionCancelled: AtomicBoolean? = null,
        onBytes: (Long) -> Unit
    ): Long {
        val proc = rootManager.buildRootProcess(rootCommand).start()
        trackProcess(proc)
        val inBuf = ByteArray(CHUNK_BUF_BYTES + 4096)
        val outBuf = ByteArray(CHUNK_BUF_BYTES)
        var total = 0L
        try {
            var sinkBroken = false
            val procOut: OutputStream = BufferedOutputStream(proc.outputStream, CHUNK_BUF_BYTES)
            procOut.use { sink ->
                while (true) {
                    if (receiverStopFlag.get() || sessionCancelled?.get() == true || !coroutineContext.isActive) {
                        throw CancellationException("Cancelled")
                    }
                    val chunkLen = inp.readInt()
                    if (chunkLen <= 0) break
                    val flags = if (isV2Chunked) inp.readByte() else CHUNK_FLAG_RAW

                    if (flags == CHUNK_FLAG_DEFLATE && inflater != null && chunkLen <= inBuf.size) {
                        inp.readFully(inBuf, 0, chunkLen)
                        inflater.reset()
                        inflater.setInput(inBuf, 0, chunkLen)
                        var uncompressed = 0L
                        while (!inflater.finished()) {
                            val n = inflater.inflate(outBuf)
                            if (n <= 0) break
                            if (!sinkBroken) {
                                try {
                                    sink.write(outBuf, 0, n)
                                } catch (_: java.io.IOException) {
                                    sinkBroken = true
                                }
                            }
                            uncompressed += n
                        }
                        if (uncompressed > chunkLen) {
                            compressionSavedBytes.addAndGet(uncompressed - chunkLen)
                        }
                        total += uncompressed
                        onBytes(uncompressed)
                    } else {
                        var remaining = chunkLen
                        while (remaining > 0) {
                            val toRead = minOf(remaining, inBuf.size)
                            inp.readFully(inBuf, 0, toRead)
                            if (!sinkBroken) {
                                try {
                                    sink.write(inBuf, 0, toRead)
                                } catch (_: java.io.IOException) {
                                    sinkBroken = true
                                }
                            }
                            remaining -= toRead
                            total += toRead
                            onBytes(toRead.toLong())
                        }
                    }
                }
                if (!sinkBroken) runCatching { sink.flush() }
            }
            val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            if (exitCode != 0) {
                throw java.io.IOException("Root stream extraction failed (exit $exitCode)")
            }
            return total
        } finally {
            untrackProcess(proc)
            runCatching { proc.destroyForcibly() }
        }
    }

    private fun needsRootSpecialPermission(relPath: String): Boolean {
        val raw = relPath.trim().replace('\\', '/')
        val normalized = raw
            .removePrefix("/data/media/0/")
            .removePrefix("data/media/0/")
            .removePrefix("/storage/emulated/0/")
            .removePrefix("storage/emulated/0/")
            .trimStart('/')
        val lower = normalized.lowercase(java.util.Locale.ROOT)
        return lower == "android/data" ||
            lower.startsWith("android/data/") ||
            lower == "android/obb" ||
            lower.startsWith("android/obb/") ||
            lower.startsWith("data/data/") ||
            lower.startsWith("data/user/") ||
            lower.startsWith("data/user_de/") ||
            lower.startsWith("data/system/")
    }

    /**
     * Streams a chunked (optionally deflated) POSIX ustar tar archive cleanly in Kotlin:
     * - Normal paths (`!needsRootSpecialPermission`) are extracted via native `java.io.FileOutputStream`
     *   preserving modification timestamps with ZERO `su` shells and ZERO root file ownership.
     * - Protected paths (`Android/data`, `Android/obb`, `/data/...`) or entries whose normal write fails
     *   are forwarded verbatim (preserving PAX `'x'` / GNU `'L'` long-name blocks) to a single lazily
     *   opened `su -mm` `tar -xf -` pipe.
     */
    private suspend fun extractChunkedTarNormalFirst(
        inp: DataInputStream,
        destRoot: String,
        emulatedDestRoot: File,
        isV2Chunked: Boolean,
        inflater: Inflater?,
        compressionSavedBytes: AtomicLong,
        sessionCancelled: AtomicBoolean? = null,
        touchedNormalPaths: MutableSet<String>?,
        touchedRootPaths: MutableSet<String>?,
        onBytes: (Long) -> Unit
    ) {
        val callerContext = coroutineContext
        val chunkStream = object : InputStream() {
            private val inBuf = ByteArray(CHUNK_BUF_BYTES + 4096)
            private val inflateTmp = ByteArray(CHUNK_BUF_BYTES)
            private var inflatedBuf = ByteArray(CHUNK_BUF_BYTES + 65536)
            private var inflatedLen = 0
            private var inflatedPos = 0
            private var rawRemaining = 0
            var streamEnded = false

            private fun ensureChunkData(): Boolean {
                while (true) {
                    if (inflatedPos < inflatedLen || rawRemaining > 0) return true
                    if (streamEnded) return false
                    if (receiverStopFlag.get() || sessionCancelled?.get() == true || !callerContext.isActive) {
                        throw CancellationException("Cancelled")
                    }
                    val chunkLen = inp.readInt()
                    if (chunkLen <= 0) {
                        streamEnded = true
                        return false
                    }
                    val flags = if (isV2Chunked) inp.readByte() else CHUNK_FLAG_RAW
                    if (flags == CHUNK_FLAG_DEFLATE && inflater != null && chunkLen <= inBuf.size) {
                        inp.readFully(inBuf, 0, chunkLen)
                        inflater.reset()
                        inflater.setInput(inBuf, 0, chunkLen)
                        var totalUncomp = 0
                        while (!inflater.finished()) {
                            val n = inflater.inflate(inflateTmp)
                            if (n <= 0) break
                            if (totalUncomp + n > inflatedBuf.size) {
                                inflatedBuf = inflatedBuf.copyOf(maxOf(inflatedBuf.size * 2, totalUncomp + n + 4096))
                            }
                            System.arraycopy(inflateTmp, 0, inflatedBuf, totalUncomp, n)
                            totalUncomp += n
                        }
                        if (totalUncomp > chunkLen) {
                            compressionSavedBytes.addAndGet((totalUncomp - chunkLen).toLong())
                        }
                        if (totalUncomp > 0) {
                            inflatedLen = totalUncomp
                            inflatedPos = 0
                            onBytes(totalUncomp.toLong())
                            return true
                        }
                    } else {
                        rawRemaining = chunkLen
                        return true
                    }
                }
            }

            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n <= 0) -1 else (one[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len <= 0) return 0
                if (!ensureChunkData()) return -1
                if (inflatedPos < inflatedLen) {
                    val avail = inflatedLen - inflatedPos
                    val toCopy = minOf(len, avail)
                    System.arraycopy(inflatedBuf, inflatedPos, b, off, toCopy)
                    inflatedPos += toCopy
                    return toCopy
                }
                val toRead = minOf(len, rawRemaining)
                val n = inp.read(b, off, toRead)
                if (n <= 0) {
                    rawRemaining = 0
                    streamEnded = true
                    return -1
                }
                rawRemaining -= n
                onBytes(n.toLong())
                return n
            }

            fun drainRemainingChunks() {
                while (!streamEnded) {
                    if (rawRemaining > 0) {
                        val skipBuf = ByteArray(minOf(rawRemaining, 65536))
                        while (rawRemaining > 0) {
                            val n = inp.read(skipBuf, 0, minOf(rawRemaining, skipBuf.size))
                            if (n <= 0) {
                                rawRemaining = 0
                                streamEnded = true
                                return
                            }
                            rawRemaining -= n
                        }
                    }
                    val chunkLen = try { inp.readInt() } catch (_: Exception) { -1 }
                    if (chunkLen <= 0) {
                        streamEnded = true
                        break
                    }
                    if (isV2Chunked) runCatching { inp.readByte() }
                    var left = chunkLen
                    while (left > 0) {
                        val toRead = minOf(left, inBuf.size)
                        val n = inp.read(inBuf, 0, toRead)
                        if (n <= 0) {
                            streamEnded = true
                            return
                        }
                        left -= n
                    }
                }
            }
        }

        fun readFullyTar(buf: ByteArray, len: Int): Int {
            var total = 0
            while (total < len) {
                val n = chunkStream.read(buf, total, len - total)
                if (n <= 0) break
                total += n
            }
            return total
        }

        fun skipTarBytes(bytesToSkip: Long) {
            var left = bytesToSkip
            val scratch = ByteArray(64 * 1024)
            while (left > 0L) {
                val n = chunkStream.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
                if (n <= 0) break
                left -= n
            }
        }

        fun extractTarString(hdr: ByteArray, offset: Int, len: Int): String {
            var end = offset
            val limit = offset + len
            while (end < limit && hdr[end].toInt() != 0) end++
            return String(hdr, offset, end - offset, Charsets.UTF_8)
        }

        fun parseTarNumber(hdr: ByteArray, offset: Int, len: Int): Long {
            val first = hdr[offset].toInt() and 0xFF
            if ((first and 0x80) != 0) {
                var value = if ((first and 0x40) != 0) -1L else 0L
                value = (value shl 7) or (first and 0x7F).toLong()
                for (i in 1 until len) {
                    value = (value shl 8) or (hdr[offset + i].toInt() and 0xFF).toLong()
                }
                return value.coerceAtLeast(0L)
            }
            val raw = extractTarString(hdr, offset, len).trim()
            if (raw.isEmpty()) return 0L
            return raw.toLongOrNull(8)?.coerceAtLeast(0L) ?: 0L
        }

        fun parsePaxPath(bytes: ByteArray): String? {
            val text = String(bytes, Charsets.UTF_8)
            for (line in text.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val keyPart = line.substring(0, eq).substringAfter(' ')
                if (keyPart == "path") {
                    return line.substring(eq + 1)
                }
            }
            return null
        }

        val tarDestQ = rootManager.shellQuote(destRoot)
        var lazyRootProc: Process? = null
        var lazyRootOut: BufferedOutputStream? = null
        var lazyRootBroken = false

        fun ensureLazyRootTar(): BufferedOutputStream? {
            if (lazyRootBroken) return null
            if (lazyRootOut != null) return lazyRootOut
            return try {
                val cmd = "umask 0007; mkdir -p $tarDestQ && tar -xpf - -C $tarDestQ"
                val proc = rootManager.buildRootProcess(cmd).start()
                trackProcess(proc)
                lazyRootProc = proc
                val out = BufferedOutputStream(proc.outputStream, CHUNK_BUF_BYTES)
                lazyRootOut = out
                out
            } catch (_: Exception) {
                lazyRootBroken = true
                null
            }
        }

        fun forwardToRootTar(metaBlocks: List<ByteArray>, hdr: ByteArray, entrySize: Long, padLen: Int) {
            val rootSink = ensureLazyRootTar()
            if (rootSink != null) {
                try {
                    for (blk in metaBlocks) rootSink.write(blk)
                    rootSink.write(hdr)
                    val buf = ByteArray(64 * 1024)
                    var left = entrySize
                    while (left > 0L) {
                        val n = chunkStream.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                        if (n <= 0) break
                        rootSink.write(buf, 0, n)
                        left -= n
                    }
                    if (padLen > 0) {
                        val padBuf = ByteArray(padLen)
                        val r = readFullyTar(padBuf, padLen)
                        if (r > 0) rootSink.write(padBuf, 0, r)
                    }
                    return
                } catch (_: Exception) {
                    lazyRootBroken = true
                }
            }
            skipTarBytes(entrySize + padLen)
        }

        val hdr = ByteArray(512)
        val ioBuf = ByteArray(128 * 1024)
        var pendingLongName: String? = null
        var pendingPaxPath: String? = null
        val pendingMetaBlocks = ArrayList<ByteArray>(2)

        try {
            while (true) {
                if (receiverStopFlag.get() || sessionCancelled?.get() == true || !coroutineContext.isActive) {
                    throw CancellationException("Cancelled")
                }
                val got = readFullyTar(hdr, 512)
                if (got < 512) break
                if (hdr.all { it.toInt() == 0 }) {
                    // End-of-archive zero block; consume remaining trailer chunks
                    break
                }

                val rawType = hdr[156].toInt()
                val typeChar = if (rawType == 0) '0' else rawType.toChar()
                val entrySize = parseTarNumber(hdr, 124, 12)
                val mtimeSec = parseTarNumber(hdr, 136, 12)
                val padLen = ((512L - (entrySize % 512L)) % 512L).toInt()

                if (typeChar == 'L' || typeChar == 'x') {
                    if (entrySize > 1024L * 1024L) {
                        pendingMetaBlocks.clear()
                        skipTarBytes(entrySize + padLen)
                        continue
                    }
                    val payloadSize = entrySize.coerceAtLeast(0L).toInt()
                    val payload = ByteArray(payloadSize)
                    val readPayload = readFullyTar(payload, payloadSize)
                    val padBuf = ByteArray(padLen)
                    val readPad = if (padLen > 0) readFullyTar(padBuf, padLen) else 0

                    val rawBlk = ByteArray(512 + readPayload + readPad)
                    System.arraycopy(hdr, 0, rawBlk, 0, 512)
                    if (readPayload > 0) System.arraycopy(payload, 0, rawBlk, 512, readPayload)
                    if (readPad > 0) System.arraycopy(padBuf, 0, rawBlk, 512 + readPayload, readPad)
                    pendingMetaBlocks.add(rawBlk)

                    if (typeChar == 'L') {
                        pendingLongName = String(payload, 0, readPayload, Charsets.UTF_8).trimEnd('\u0000')
                    } else {
                        parsePaxPath(payload.copyOf(readPayload))?.let { pendingPaxPath = it }
                    }
                    continue
                }

                if (typeChar == 'g' || typeChar == 'K') {
                    pendingMetaBlocks.clear()
                    skipTarBytes(entrySize + padLen)
                    continue
                }

                val namePart = extractTarString(hdr, 0, 100)
                val prefixPart = extractTarString(hdr, 345, 155)
                val basePath = if (prefixPart.isNotEmpty()) "$prefixPart/$namePart" else namePart
                val relPath = (pendingPaxPath ?: pendingLongName ?: basePath)
                    .trim()
                    .trimStart('/')
                    .removePrefix("./")
                pendingPaxPath = null
                pendingLongName = null

                if (relPath.isEmpty() || relPath == "." || relPath.contains("..")) {
                    pendingMetaBlocks.clear()
                    skipTarBytes(entrySize + padLen)
                    continue
                }

                if (typeChar == '5') {
                    if (needsRootSpecialPermission(relPath)) {
                        touchedRootPaths?.add(relPath)
                        forwardToRootTar(pendingMetaBlocks, hdr, entrySize, padLen)
                    } else {
                        val dir = File(emulatedDestRoot, relPath)
                        val created = runCatching { dir.exists() || dir.mkdirs() }.getOrDefault(false)
                        if (created) {
                            touchedNormalPaths?.add(relPath)
                            skipTarBytes(entrySize + padLen)
                        } else {
                            touchedRootPaths?.add(relPath)
                            forwardToRootTar(pendingMetaBlocks, hdr, entrySize, padLen)
                        }
                    }
                    pendingMetaBlocks.clear()
                    continue
                }

                if (typeChar == '0') {
                    if (needsRootSpecialPermission(relPath)) {
                        touchedRootPaths?.add(relPath)
                        forwardToRootTar(pendingMetaBlocks, hdr, entrySize, padLen)
                        pendingMetaBlocks.clear()
                        continue
                    }

                    val destFile = File(emulatedDestRoot, relPath)
                    val preCheckedWritable = runCatching {
                        val parent = destFile.parentFile
                        val parentOk = parent == null || ((parent.exists() || parent.mkdirs()) && parent.canWrite())
                        parentOk && (!destFile.exists() || destFile.canWrite() || destFile.delete())
                    }.getOrDefault(false)

                    val normalFos = if (preCheckedWritable) {
                        runCatching { java.io.FileOutputStream(destFile) }.getOrNull()
                    } else null

                    if (normalFos != null) {
                        var writeFailed = false
                        var left = entrySize
                        try {
                            normalFos.use { fos ->
                                while (left > 0L) {
                                    val n = chunkStream.read(ioBuf, 0, minOf(left, ioBuf.size.toLong()).toInt())
                                    if (n <= 0) break
                                    if (!writeFailed) {
                                        try {
                                            fos.write(ioBuf, 0, n)
                                        } catch (_: Exception) {
                                            writeFailed = true
                                        }
                                    }
                                    left -= n
                                }
                                if (!writeFailed) fos.flush()
                            }
                        } catch (_: Exception) {
                            writeFailed = true
                        }
                        if (left > 0L) skipTarBytes(left)
                        skipTarBytes(padLen.toLong())
                        if (writeFailed) {
                            runCatching { destFile.delete() }
                            throw java.io.IOException("Failed writing normal storage file: $relPath")
                        } else {
                            if (mtimeSec > 0L) {
                                runCatching { destFile.setLastModified(mtimeSec * 1000L) }
                            }
                            touchedNormalPaths?.add(relPath)
                        }
                    } else {
                        touchedRootPaths?.add(relPath)
                        forwardToRootTar(pendingMetaBlocks, hdr, entrySize, padLen)
                    }
                    pendingMetaBlocks.clear()
                } else {
                    if (needsRootSpecialPermission(relPath) || typeChar == '2' || typeChar == '1') {
                        touchedRootPaths?.add(relPath)
                        forwardToRootTar(pendingMetaBlocks, hdr, entrySize, padLen)
                    } else {
                        skipTarBytes(entrySize + padLen)
                    }
                    pendingMetaBlocks.clear()
                }
            }
        } finally {
            runCatching { chunkStream.drainRemainingChunks() }
            val proc = lazyRootProc
            val rootOut = lazyRootOut
            if (rootOut != null) {
                runCatching {
                    rootOut.write(ByteArray(1024))
                    rootOut.flush()
                    rootOut.close()
                }
            }
            if (proc != null) {
                runCatching { proc.waitFor() }
                untrackProcess(proc)
                runCatching { proc.destroyForcibly() }
            }
        }
    }

    private fun drainChunkedSection(inp: DataInputStream, isV2Chunked: Boolean) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            val chunkLen = inp.readInt()
            if (chunkLen <= 0) break
            if (isV2Chunked) inp.readByte()
            var remaining = chunkLen
            while (remaining > 0) {
                val toRead = minOf(remaining, buf.size)
                inp.readFully(buf, 0, toRead)
                remaining -= toRead
            }
        }
    }

    private fun sanitizePackageName(raw: String): String =
        raw.filter { it.isLetterOrDigit() || it == '.' || it == '_' }.ifBlank { "unknown.app" }

    private suspend fun ensureActiveTransfer() {
        while (senderPausedFlag.get()) {
            if (senderCancelFlag.get() || !coroutineContext.isActive) {
                throw CancellationException("Root Turbo transfer cancelled")
            }
            delay(250L)
        }
        if (senderCancelFlag.get() || !coroutineContext.isActive) {
            throw CancellationException("Root Turbo transfer cancelled")
        }
    }

    private data class PullIndexedCandidate(
        val index: Int,
        val baseDir: String,
        val relativePath: String,
        val size: Long,
        val mtimeSec: Long
    )

    private fun writeUtfString(out: DataOutputStream, text: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        out.writeInt(b.size)
        if (b.isNotEmpty()) out.write(b)
    }

    private fun readUtfString(inp: DataInputStream, maxBytes: Int): String {
        val len = inp.readInt().coerceIn(0, maxBytes)
        if (len == 0) return ""
        val buf = ByteArray(len)
        inp.readFully(buf)
        return String(buf, Charsets.UTF_8)
    }

    private fun parsePullIndex(compressed: ByteArray): List<PullIndexedCandidate> {
        if (compressed.isEmpty()) return emptyList()
        val inflater = Inflater(false)
        val text = try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 3)
            val buf = ByteArray(32 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        } finally {
            inflater.end()
        }
        val result = ArrayList<PullIndexedCandidate>(1024)
        text.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val s1 = line.indexOf('|')
            if (s1 <= 0) return@forEach
            val s2 = line.indexOf('|', s1 + 1)
            if (s2 <= s1 + 1) return@forEach
            val s3 = line.indexOf('|', s2 + 1)
            if (s3 <= s2 + 1) return@forEach
            val idx = line.substring(0, s1).toIntOrNull() ?: return@forEach
            val size = line.substring(s1 + 1, s2).toLongOrNull() ?: return@forEach
            val mtime = line.substring(s2 + 1, s3).toLongOrNull() ?: return@forEach
            val rel = line.substring(s3 + 1).trim().trimStart('/')
            if (rel.isNotEmpty()) {
                result.add(PullIndexedCandidate(idx, "", rel, size, mtime))
            }
        }
        return result
    }

    private suspend fun handleRemoteListDir(inp: DataInputStream, out: DataOutputStream) {
        val reqPath = readUtfString(inp, 4096)
        val probe = rootManager.runRootCommand(
            "[ -d \"$RECEIVER_CLONE_ROOT\" ] && [ -n \"\$(ls -A \"$RECEIVER_CLONE_ROOT\" 2>/dev/null)\" ] && echo LP_YES || echo LP_NO",
            timeoutSeconds = 6
        )
        val localPulseExists = probe.stdout.contains("LP_YES")
        val targetPath = if (reqPath == "__AUTO__" || reqPath.isBlank()) {
            if (localPulseExists) RECEIVER_CLONE_ROOT else SENDER_STORAGE_ROOT
        } else {
            rootManager.toRootStoragePath(reqPath).trimEnd('/').ifEmpty { "/" }
        }
        val entries = rootManager.listRootDirectory(targetPath)
        out.writeInt(PROTOCOL_LIST_DIR)
        writeUtfString(out, targetPath)
        out.writeBoolean(localPulseExists)
        out.writeInt(entries.size)
        entries.forEach { entry ->
            writeUtfString(out, entry.path)
            writeUtfString(out, entry.name)
            out.writeBoolean(entry.isDirectory)
            out.writeLong(entry.size)
            out.writeLong(entry.lastModifiedMs)
        }
        out.flush()
    }

    private suspend fun handleRemotePullPaths(
        client: Socket,
        inp: DataInputStream,
        out: DataOutputStream
    ) {
        val requesterAlias = readUtfString(inp, 256).ifBlank { client.inetAddress?.hostAddress ?: "Primary Phone" }
        val pathCount = inp.readInt().coerceIn(0, 2000)
        val rawPaths = ArrayList<String>(pathCount)
        repeat(pathCount) {
            val p = rootManager.toRootStoragePath(readUtfString(inp, 4096)).trimEnd('/')
            if (p.isNotBlank()) rawPaths.add(p)
        }
        val allowCompression = inp.readBoolean()

        val groupedByBase = LinkedHashMap<String, MutableList<String>>()
        for (raw in rawPaths.distinct()) {
            val (baseDir, relArg) = when {
                raw == RECEIVER_CLONE_ROOT -> RECEIVER_CLONE_ROOT to "."
                raw.startsWith("$RECEIVER_CLONE_ROOT/") -> RECEIVER_CLONE_ROOT to raw.removePrefix("$RECEIVER_CLONE_ROOT/")
                raw == SENDER_STORAGE_ROOT -> SENDER_STORAGE_ROOT to "."
                raw.startsWith("$SENDER_STORAGE_ROOT/") -> SENDER_STORAGE_ROOT to raw.removePrefix("$SENDER_STORAGE_ROOT/")
                else -> {
                    val mntMatch = Regex("^(/mnt/media_rw/[^/]+)/(.+)$").find(raw)
                    val mediaUserMatch = Regex("^(/data/media/[^/]+)/(.+)$").find(raw)
                    when {
                        mntMatch != null -> mntMatch.groupValues[1] to mntMatch.groupValues[2]
                        mediaUserMatch != null -> mediaUserMatch.groupValues[1] to mediaUserMatch.groupValues[2]
                        else -> "/" to raw.trimStart('/').ifBlank { "." }
                    }
                }
            }
            groupedByBase.getOrPut(baseDir) { mutableListOf() }.add(relArg)
        }

        val candidates = ArrayList<PullIndexedCandidate>(1024)
        val seenRel = HashSet<String>(1024)
        for ((baseDir, targets) in groupedByBase) {
            val quotedTargets = targets.joinToString(" ") { rootManager.shellQuote(it) }
            val scanCmd = """
                cd ${rootManager.shellQuote(baseDir)} 2>/dev/null || exit 0
                find $quotedTargets -type f ! -name '*.lp_part' ! -path '*/.trashed*' ! -path '*/.thumbnails*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
            """.trimIndent()
            val entries = parseRawIndexLines(rootManager.runRootCommand(scanCmd, timeoutSeconds = 600).stdout)
            for (entry in entries) {
                val lower = entry.relativePath.lowercase(java.util.Locale.ROOT)
                if (seenRel.add(lower)) {
                    candidates.add(
                        PullIndexedCandidate(
                            index = candidates.size,
                            baseDir = baseDir,
                            relativePath = entry.relativePath,
                            size = entry.size,
                            mtimeSec = entry.mtimeSec
                        )
                    )
                }
            }
        }

        val indexText = buildString(candidates.size * 48) {
            for (c in candidates) {
                append(c.index).append('|')
                    .append(c.size).append('|')
                    .append(c.mtimeSec).append('|')
                    .append(c.relativePath).append('\n')
            }
        }
        val compressedIndex = compressIndexBytes(indexText)
        out.writeInt(compressedIndex.size)
        if (compressedIndex.isNotEmpty()) out.write(compressedIndex)
        out.flush()

        val neededCount = inp.readInt()
        if (neededCount <= 0) return
        val needed = ArrayList<PullIndexedCandidate>(neededCount.coerceAtMost(candidates.size))
        repeat(neededCount) {
            val idx = inp.readInt()
            if (idx in candidates.indices) {
                needed.add(candidates[idx])
            }
        }
        if (needed.isEmpty()) {
            out.writeByte(PULL_FRAME_END.toInt())
            out.flush()
            return
        }

        appendLog("Serving selective pull of ${needed.size} file(s) to $requesterAlias...")
        val deflater = Deflater(Deflater.BEST_SPEED, true)
        val readBuf = ByteArray(CHUNK_BUF_BYTES)
        val compBuf = if (allowCompression) ByteArray(CHUNK_BUF_BYTES + 4096) else ByteArray(0)
        val dummySaved = AtomicLong(0L)

        try {
            // Stream small files via grouped Zero-FUSE tar batches, and larger files directly
            val smallByBase = LinkedHashMap<String, MutableList<PullIndexedCandidate>>()
            val directFiles = ArrayList<PullIndexedCandidate>()
            for (c in needed) {
                if (c.size <= SMALL_FILE_TAR_THRESHOLD_BYTES) {
                    smallByBase.getOrPut(c.baseDir) { mutableListOf() }.add(c)
                } else {
                    directFiles.add(c)
                }
            }

            var batchId = 0
            for ((baseDir, list) in smallByBase) {
                var cur = ArrayList<String>(SMALL_TAR_BATCH_MAX_FILES)
                var curBytes = 0L
                var curCompressible = false

                suspend fun flushTar() {
                    if (cur.isEmpty()) return
                    batchId++
                    val listFile = writeTempPathListFile(cur, "lp_pull_${batchId}")
                    val qList = rootManager.shellQuote(listFile.absolutePath)
                    val tarCmd = "cd ${rootManager.shellQuote(baseDir)} && tar -cf - -T $qList"
                    try {
                        out.writeByte(PULL_FRAME_TAR.toInt())
                        out.writeInt(cur.size)
                        streamPullRootTarChunks(out, tarCmd, allowCompression && curCompressible, deflater, readBuf, compBuf)
                    } finally {
                        runCatching { listFile.delete() }
                    }
                    cur = ArrayList(SMALL_TAR_BATCH_MAX_FILES)
                    curBytes = 0L
                    curCompressible = false
                }

                for (item in list) {
                    cur.add(item.relativePath)
                    curBytes += item.size
                    if (!isPreCompressedFile(item.relativePath)) curCompressible = true
                    if (cur.size >= SMALL_TAR_BATCH_MAX_FILES || curBytes >= SMALL_TAR_BATCH_MAX_BYTES) {
                        flushTar()
                    }
                }
                flushTar()
            }

            for (item in directFiles) {
                if (receiverStopFlag.get() || !coroutineContext.isActive) break
                val rootFullPath = "${item.baseDir.trimEnd('/')}/${item.relativePath}"
                val directFile = File(rootManager.toEmulatedStoragePath(rootFullPath))
                val canDirect = directFile.isFile && directFile.canRead()
                val actualSize = if (canDirect) directFile.length() else item.size
                val stream: InputStream = if (canDirect) {
                    java.io.FileInputStream(directFile)
                } else {
                    rootManager.openRootReadStream(rootFullPath) ?: continue
                }

                out.writeByte(PULL_FRAME_FILE.toInt())
                writeUtfString(out, item.relativePath)
                out.writeLong(item.mtimeSec)
                out.writeLong(actualSize)
                out.writeByte(CHUNK_FLAG_RAW.toInt())
                out.writeLong(actualSize)

                stream.use { src ->
                    var remaining = actualSize
                    while (remaining > 0L) {
                        val toRead = minOf(remaining, readBuf.size.toLong()).toInt()
                        val n = src.read(readBuf, 0, toRead)
                        if (n <= 0) break
                        out.write(readBuf, 0, n)
                        remaining -= n
                    }
                    if (remaining > 0L) {
                        throw java.io.IOException("Pull source file truncated mid-stream: ${item.relativePath} ($remaining bytes missing)")
                    }
                }
                out.flush()
            }

            out.writeByte(PULL_FRAME_END.toInt())
            out.flush()
            appendLog("Completed selective pull (${needed.size} file(s)) to $requesterAlias")
        } finally {
            runCatching { deflater.end() }
            dummySaved.set(0L)
        }
    }

    private suspend fun streamPullRootTarChunks(
        out: DataOutputStream,
        rootCommand: String,
        allowCompression: Boolean,
        deflater: Deflater,
        rawBuf: ByteArray,
        compBuf: ByteArray
    ) {
        val proc = rootManager.buildRootProcess(rootCommand).start()
        trackProcess(proc)
        try {
            proc.inputStream.use { procIn ->
                while (true) {
                    if (receiverStopFlag.get() || !coroutineContext.isActive) break
                    val read = readFullChunk(procIn, rawBuf)
                    if (read <= 0) break
                    if (allowCompression && read >= 512 && compBuf.isNotEmpty()) {
                        deflater.reset()
                        deflater.setInput(rawBuf, 0, read)
                        deflater.finish()
                        var compLen = 0
                        while (!deflater.finished() && compLen < compBuf.size) {
                            val n = deflater.deflate(compBuf, compLen, compBuf.size - compLen)
                            if (n <= 0) break
                            compLen += n
                        }
                        if (deflater.finished() && compLen > 0 && compLen < (read * 92) / 100) {
                            out.writeInt(compLen)
                            out.writeByte(CHUNK_FLAG_DEFLATE.toInt())
                            out.write(compBuf, 0, compLen)
                            continue
                        }
                    }
                    out.writeInt(read)
                    out.writeByte(CHUNK_FLAG_RAW.toInt())
                    out.write(rawBuf, 0, read)
                }
            }
            out.writeInt(0)
            out.flush()
            val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            if (exitCode != 0 && !receiverStopFlag.get()) {
                throw java.io.IOException("Pull tar archive failed (exit $exitCode)")
            }
        } finally {
            untrackProcess(proc)
            runCatching { proc.destroyForcibly() }
        }
    }
}

package com.example.root

import android.content.Context
import android.os.SystemClock
import com.example.network.NetworkUtils
import com.example.network.TlsCertManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs

data class RemoteAppBackupEntry(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val ssaid: String?,
    val backedUpAtMs: Long,
    val totalBytes: Long,
    val apkCount: Int,
    val hasApk: Boolean,
    val hasUserData: Boolean,
    val hasDeData: Boolean,
    val hasExternalData: Boolean,
    val hasObb: Boolean,
    val hasExternalMedia: Boolean
)

data class DirectAppStreamState(
    val isReceiverArmed: Boolean = false,
    val isRunning: Boolean = false,
    val isSending: Boolean = false,
    val isPaused: Boolean = false,
    val peerLabel: String = "",
    val currentAppName: String = "",
    val currentStage: String = "",
    val completedApps: Int = 0,
    val totalApps: Int = 0,
    val bytesTransferred: Long = 0L,
    val expectedTotalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val activeStreamsCount: Int = 1,
    val activePathsSummary: String = "",
    val recentLogs: List<String> = emptyList(),
    val lastSummary: String? = null,
    val lastError: String? = null
) {
    val progressFraction: Float
        get() = when {
            expectedTotalBytes > 0L -> (bytesTransferred.toDouble() / expectedTotalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            totalApps > 0 -> (completedApps.toFloat() / totalApps.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Bidirectional Direct App Backup & Restore Streaming Engine (Port 53320):
 *
 * 1) Zero-Temp Live Backup Stream (Phone 1 -> Phone 2):
 *    Streams selected apps' base + split APKs, `/data/data`, `/data/user_de/0`, `Android/data`,
 *    `Android/obb`, `Android/media`, and exact SSAID straight from RAM over an 8 MB TCP socket
 *    into Phone 2's `/LocalPulse/AppBackups/<pkg>/` with zero temporary archive files on Phone 1.
 *
 * 2) Direct Saved-Backup Push (Phone 2 -> Main Phone):
 *    Pushes saved `/LocalPulse/AppBackups/<pkg>/` archives straight to Main Phone with optional
 *    auto-restore (APK + all data + SSAID) and optional post-restore temp cleanup.
 *
 * 3) Direct Remote Browse & Pull Restore (Main Phone <- Phone 2):
 *    Lists backed-up apps stored on Phone 2 (`LPLIST1`) and pulls selected backups back over the
 *    same TCP socket (`LPPULL1`) straight into Main Phone for one-tap restore + optional cleanup.
 */
class DirectAppStreamEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootManager: RootTurboManager,
    private val ssaidBackupManager: RootAppSsaidBackupManager
) {
    companion object {
        const val DIRECT_APP_STREAM_PORT = 53320
        private val MAGIC_PUSH_V1 = "LPAPP01\n".toByteArray(Charsets.US_ASCII)
        private val MAGIC_PUSH_V2 = "LPAPP02\n".toByteArray(Charsets.US_ASCII)
        private val MAGIC_PUSH_V3 = "LPAPP03\n".toByteArray(Charsets.US_ASCII)
        private val MAGIC_PUSH_V4 = "LPAPP04\n".toByteArray(Charsets.US_ASCII)
        private val MAGIC_WORKER_V4 = "LPAPPW4\n".toByteArray(Charsets.US_ASCII)
        private val MAGIC_LIST_BACKUPS = "LPLIST1\n".toByteArray(Charsets.US_ASCII)
        private val MAGIC_PULL_BACKUPS = "LPPULL1\n".toByteArray(Charsets.US_ASCII)

        private const val SOCKET_BUF_BYTES = 8 * 1024 * 1024
        private const val STREAM_BUF_BYTES = 2 * 1024 * 1024
        private const val PIPE_CHUNK_BYTES = 1 * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val SOCKET_READ_TIMEOUT_MS = 300_000
        private const val DELTA_BATCH_MAX_FILES = 200
        private const val DELTA_BATCH_MAX_BYTES = 32L * 1024L * 1024L
        private const val DIRECT_BATCH_MAX_FILES = 150
        private const val DIRECT_BATCH_MAX_BYTES = 32L * 1024L * 1024L
        private const val LARGE_FILE_STRIPE_THRESHOLD_BYTES = 32L * 1024L * 1024L
        private const val LARGE_FILE_STRIPE_CHUNK_BYTES = 16L * 1024L * 1024L
        private const val ROOT_DIRECT_FILE_THRESHOLD_BYTES = 2L * 1024L * 1024L

        private const val FRAME_APP_BEGIN = 1
        private const val FRAME_APK_FILE = 2
        private const val FRAME_TAR_STREAM = 3
        private const val FRAME_APP_COMMIT = 4
        private const val FRAME_SESSION_END = 5
        private const val FRAME_DELTA_QUERY = 6
        private const val FRAME_MIRROR_TAR_BATCH = 7
        private const val FRAME_CLEAR_APKS = 8
        private const val FRAME_WORKER_BATCH = 9
        private const val FRAME_WORKER_END = 10
        private const val FRAME_WORKER_DIRECT_FILES = 11
        private const val FRAME_WORKER_FILE_CHUNK = 12
        private const val FRAME_DIRECT_FILES = 13
        private const val FRAME_APP_COMMIT_LARGE = 14

        private const val ACK_APP_OK = 1
        private const val ACK_SESSION_DONE = 2
        private const val ACK_BATCH_OK = 3
        private const val ACK_SESSION_READY = 4
        private const val ACK_SESSION_READY_V5 = 5

        private val SAVED_ARCHIVE_CANDIDATES = listOf(
            "data.tar.gz", "data.tar",
            "data_de.tar.gz", "data_de.tar",
            "ext_data.tar.gz", "ext_data.tar",
            "obb.tar.gz", "obb.tar",
            "ext_media.tar.gz", "ext_media.tar"
        )

        private val MIRROR_TO_TAR_MAP = listOf(
            "mirror_data" to "data",
            "mirror_data_de" to "data_de",
            "mirror_ext_data" to "ext_data",
            "mirror_obb" to "obb",
            "mirror_ext_media" to "ext_media"
        )

        private val ALLOWED_MIRROR_SUBDIRS = MIRROR_TO_TAR_MAP.map { it.first }.toSet()
    }

    private val _state = MutableStateFlow(DirectAppStreamState())
    val state: StateFlow<DirectAppStreamState> = _state.asStateFlow()

    private var receiverJob: Job? = null
    private var receiverSocket: ServerSocket? = null
    private var activeTransferJob: Job? = null
    private var activeClientSocket: Socket? = null
    private val activeWorkerSockets = CopyOnWriteArrayList<Socket>()
    private val activeV4Sessions = ConcurrentHashMap<String, V4ReceiveSession>()
    private val chunkInitLock = Any()
    @Volatile
    private var cancelled = false
    @Volatile
    private var paused = false

    private class V4ReceiveSession(
        val sessionId: String,
        val onBytesReceived: (Long) -> Unit
    )

    private class SenderWorkerConn(
        val socket: Socket,
        val out: DataOutputStream,
        val inp: DataInputStream,
        val targetIp: String,
        val isSecondary: Boolean
    )

    private data class DeltaFileItem(
        val relPath: String,
        val size: Long,
        val mtimeSec: Long
    )

    private sealed class DirectWorkTask {
        data class DirectFileBatch(
            val entries: List<DeltaFileItem>
        ) : DirectWorkTask()

        data class FileChunkStripe(
            val relPath: String,
            val totalSize: Long,
            val mtimeSec: Long,
            val offset: Long,
            val length: Long
        ) : DirectWorkTask()

        data class RootTarBatch(
            val batchIdx: Int,
            val entries: List<DeltaFileItem>
        ) : DirectWorkTask()
    }

    private fun writeTempPathListFile(paths: List<String>, prefix: String): File {
        val listFile = File(
            context.cacheDir,
            "${prefix}_${android.os.Process.myPid()}_${System.nanoTime()}.txt"
        )
        listFile.writeText(paths.joinToString("\n") + "\n", Charsets.UTF_8)
        listFile.setReadable(true, false)
        return listFile
    }

    private fun appendLog(line: String, stage: String? = null) {
        _state.update { cur ->
            cur.copy(
                currentStage = stage ?: line,
                recentLogs = (cur.recentLogs + line).takeLast(35)
            )
        }
    }

    private fun openPeerSocket(cleanIp: String, timeoutMs: Int = SOCKET_READ_TIMEOUT_MS): Socket {
        return Socket().apply {
            runCatching { sendBufferSize = SOCKET_BUF_BYTES }
            runCatching { receiveBufferSize = SOCKET_BUF_BYTES }
            runCatching { tcpNoDelay = true }
            runCatching { keepAlive = true }
            runCatching { TlsCertManager.bindSocketToBestNetwork(this, cleanIp) }
            connect(InetSocketAddress(cleanIp, DIRECT_APP_STREAM_PORT), CONNECT_TIMEOUT_MS)
            soTimeout = timeoutMs
        }
    }

    /**
     * Arms the bidirectional raw-TCP listener on Port 53320 so peers can:
     * - Push zero-temp live backups or saved backups (`LPAPP01` / `LPAPP02`)
     * - Query the local `/LocalPulse/AppBackups` catalog (`LPLIST1`)
     * - Pull selected saved backups directly over the same socket (`LPPULL1`)
     */
    fun startReceiver(
        onSessionReceived: (receivedPackages: List<String>, autoRestore: Boolean, deleteAfterRestore: Boolean, senderAlias: String) -> Unit
    ) {
        if (receiverJob?.isActive == true) return
        cancelled = false
        receiverJob = scope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    runCatching { receiveBufferSize = SOCKET_BUF_BYTES }
                    bind(InetSocketAddress("0.0.0.0", DIRECT_APP_STREAM_PORT))
                }
                receiverSocket = ss
                _state.update {
                    it.copy(
                        isReceiverArmed = true,
                        lastError = null
                    )
                }

                while (isActive && !ss.isClosed) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    // Dispatch each accepted socket concurrently so LPAPPW4 parallel worker sockets
                    // stream alongside the LPAPP04 control socket across USB + Wi-Fi simultaneously!
                    launch(Dispatchers.IO) {
                        try {
                            handleIncomingConnection(client, onSessionReceived)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            val msg = e.message ?: "Direct app stream error"
                            _state.update {
                                it.copy(
                                    isRunning = false,
                                    isSending = false,
                                    bytesPerSecond = 0L,
                                    lastError = msg,
                                    currentStage = "Stream failed: $msg"
                                )
                            }
                        } finally {
                            runCatching { client.close() }
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Normal shutdown
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isReceiverArmed = false,
                        isRunning = false,
                        lastError = e.message ?: "Could not bind Direct App Stream receiver"
                    )
                }
            } finally {
                runCatching { receiverSocket?.close() }
                receiverSocket = null
                _state.update { it.copy(isReceiverArmed = false) }
            }
        }
    }

    fun stopReceiver() {
        receiverJob?.cancel()
        receiverJob = null
        runCatching { receiverSocket?.close() }
        receiverSocket = null
        _state.update { it.copy(isReceiverArmed = false) }
    }

    fun pauseActiveStream() {
        if (!_state.value.isRunning || !_state.value.isSending) return
        paused = true
        _state.update { it.copy(isPaused = true, bytesPerSecond = 0L, currentStage = "App stream paused — tap Resume to continue") }
    }

    fun resumeActiveStream() {
        if (!paused) return
        paused = false
        _state.update { it.copy(isPaused = false, currentStage = "Resuming app stream...") }
    }

    fun cancelActiveStream() {
        cancelled = true
        paused = false
        activeTransferJob?.cancel()
        activeTransferJob = null
        runCatching { activeClientSocket?.close() }
        activeClientSocket = null
        activeWorkerSockets.forEach { runCatching { it.close() } }
        activeWorkerSockets.clear()
        _state.update {
            it.copy(
                isRunning = false,
                isSending = false,
                isPaused = false,
                bytesPerSecond = 0L,
                currentStage = "Direct stream cancelled"
            )
        }
    }

    /**
     * Queries a peer device on Port 53320 for its saved `/LocalPulse/AppBackups/` catalog
     * so Main Phone can browse and pull backed-up apps directly from Phone 2.
     */
    suspend fun fetchRemoteBackups(peerIp: String): Result<List<RemoteAppBackupEntry>> = withContext(Dispatchers.IO) {
        val cleanIp = peerIp.trim()
        if (cleanIp.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Enter peer IP address first"))
        runCatching {
            openPeerSocket(cleanIp, timeoutMs = 15_000).use { sock ->
                val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 16 * 1024))
                val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
                out.write(MAGIC_LIST_BACKUPS)
                out.flush()

                val jsonLen = inp.readInt().coerceIn(0, 8 * 1024 * 1024)
                val payload = ByteArray(jsonLen)
                if (jsonLen > 0) inp.readFully(payload)
                val arr = JSONArray(String(payload, Charsets.UTF_8))
                val list = ArrayList<RemoteAppBackupEntry>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pkg = obj.optString("packageName").trim()
                    if (pkg.isEmpty()) continue
                    list.add(
                        RemoteAppBackupEntry(
                            packageName = pkg,
                            label = obj.optString("label", pkg).ifBlank { pkg },
                            versionName = obj.optString("versionName", "1.0"),
                            versionCode = obj.optLong("versionCode", 0L),
                            ssaid = obj.optString("ssaid", "").takeIf { it.isNotBlank() },
                            backedUpAtMs = obj.optLong("backedUpAtMs", 0L),
                            totalBytes = obj.optLong("totalBytes", 0L),
                            apkCount = obj.optInt("apkCount", 0),
                            hasApk = obj.optBoolean("hasApk", false),
                            hasUserData = obj.optBoolean("hasUserData", false),
                            hasDeData = obj.optBoolean("hasDeData", false),
                            hasExternalData = obj.optBoolean("hasExternalData", false),
                            hasObb = obj.optBoolean("hasObb", false),
                            hasExternalMedia = obj.optBoolean("hasExternalMedia", false)
                        )
                    )
                }
                list.sortedByDescending { it.backedUpAtMs }
            }
        }
    }

    /**
     * Option 1 (Pull directly from Main Phone):
     * Connects to Phone 2 (`peerIp:53320`), requests the chosen backed-up package names, receives
     * their APKs + all data archives + SSAID directly over the SAME socket into Main Phone's
     * `/LocalPulse/AppBackups/<pkg>`, and invokes [onPulledReady] so Main Phone restores immediately.
     */
    fun startPullBackupsFromPeer(
        peerIp: String,
        peerLabel: String,
        localAlias: String,
        packageNames: List<String>,
        expectedTotalBytes: Long,
        onPulledReady: (receivedPackages: List<String>) -> Unit,
        onFinished: (Boolean, String) -> Unit
    ) {
        val cleanIp = peerIp.trim()
        val cleanPkgs = packageNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanIp.isEmpty() || cleanPkgs.isEmpty()) return
        cancelled = false
        activeTransferJob?.cancel()
        activeTransferJob = scope.launch(Dispatchers.IO) {
            _state.value = DirectAppStreamState(
                isReceiverArmed = _state.value.isReceiverArmed,
                isRunning = true,
                isSending = false,
                peerLabel = peerLabel.ifBlank { cleanIp },
                totalApps = cleanPkgs.size,
                completedApps = 0,
                expectedTotalBytes = expectedTotalBytes,
                currentStage = "Connecting to $cleanIp:$DIRECT_APP_STREAM_PORT to pull ${cleanPkgs.size} backup(s)...",
                recentLogs = listOf("Direct Pull ← $cleanIp:$DIRECT_APP_STREAM_PORT (${cleanPkgs.size} app backup(s))")
            )

            var sock: Socket? = null
            try {
                sock = openPeerSocket(cleanIp)
                activeClientSocket = sock
                val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 64 * 1024))
                val inp = DataInputStream(BufferedInputStream(sock.getInputStream(), STREAM_BUF_BYTES))

                // Request selected packages from 2nd phone
                out.write(MAGIC_PULL_BACKUPS)
                out.writeUTF(localAlias.ifBlank { "Main Phone" })
                out.writeInt(cleanPkgs.size)
                for (pkg in cleanPkgs) {
                    out.writeUTF(pkg)
                }
                out.flush()

                // 2nd phone responds immediately on the same socket with LPAPP02 header + frames
                val magicBuf = ByteArray(8)
                inp.readFully(magicBuf)
                if (!magicBuf.contentEquals(MAGIC_PUSH_V2) && !magicBuf.contentEquals(MAGIC_PUSH_V1)) {
                    throw IllegalStateException("2nd phone returned unexpected stream header")
                }
                val isV2 = magicBuf.contentEquals(MAGIC_PUSH_V2)
                val (receivedPkgs, _, _, _) = receiveIncomingAppStreamBody(
                    inp = inp,
                    out = out,
                    isV2 = isV2,
                    autoRestoreOverride = true
                )
                if (receivedPkgs.isEmpty()) {
                    throw IllegalStateException("No matching backup folders found on ${peerLabel.ifBlank { cleanIp }}")
                }
                onPulledReady(receivedPkgs)
                onFinished(true, "Pulled ${receivedPkgs.size} app backup(s) from ${peerLabel.ifBlank { cleanIp }} — restoring now...")
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        bytesPerSecond = 0L,
                        currentStage = "Direct pull cancelled",
                        lastError = "Cancelled by user"
                    )
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Direct pull failed (ensure LocalPulse is open with Root on 2nd phone)"
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        bytesPerSecond = 0L,
                        currentStage = "Error: $msg",
                        lastError = msg
                    )
                }
                appendLog("✗ $msg")
                onFinished(false, msg)
            } finally {
                activeClientSocket = null
                runCatching { sock?.close() }
            }
        }
    }

    /**
     * Option 2 (Push saved backups from 2nd Phone -> Main Phone):
     * Streams already-backed-up `/LocalPulse/AppBackups/<pkg>/` folders straight over Port 53320
     * to Main Phone with `autoRestoreOnReceiver = true` and optional `deleteAfterRestoreOnReceiver`.
     */
    fun startPushSavedBackupsToPeer(
        targetIp: String,
        peerLabel: String,
        senderAlias: String,
        backups: List<AppSsaidBackupRecord>,
        autoRestoreOnReceiver: Boolean,
        deleteAfterRestoreOnReceiver: Boolean,
        onFinished: (Boolean, String) -> Unit
    ) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty() || backups.isEmpty()) return
        cancelled = false
        activeTransferJob?.cancel()
        activeTransferJob = scope.launch(Dispatchers.IO) {
            val expectedBytes = backups.sumOf { it.totalBytes.coerceAtLeast(0L) }
            _state.value = DirectAppStreamState(
                isReceiverArmed = _state.value.isReceiverArmed,
                isRunning = true,
                isSending = true,
                peerLabel = peerLabel.ifBlank { cleanIp },
                totalApps = backups.size,
                completedApps = 0,
                expectedTotalBytes = expectedBytes,
                currentStage = "Connecting to $cleanIp:$DIRECT_APP_STREAM_PORT to stream ${backups.size} backup(s)...",
                recentLogs = listOf("Direct Saved-Backup Push → $cleanIp:$DIRECT_APP_STREAM_PORT (${backups.size} app(s))")
            )

            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
            val bytesTotal = AtomicLong(0L)
            var lastSpeedMarkMs = SystemClock.elapsedRealtime()
            var lastSpeedMarkBytes = 0L

            fun reportBytes(delta: Long) {
                val nowTotal = bytesTotal.addAndGet(delta)
                val nowMs = SystemClock.elapsedRealtime()
                val dt = nowMs - lastSpeedMarkMs
                if (dt >= 350L) {
                    val bps = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                    lastSpeedMarkMs = nowMs
                    lastSpeedMarkBytes = nowTotal
                    _state.update { it.copy(bytesTransferred = nowTotal, bytesPerSecond = bps) }
                }
            }

            var socket: Socket? = null
            try {
                socket = openPeerSocket(cleanIp)
                activeClientSocket = socket

                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), STREAM_BUF_BYTES))
                val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))

                val streamedCount = streamSavedBackupListOverSocket(
                    out = out,
                    inp = inp,
                    senderAlias = senderAlias,
                    backups = backups,
                    autoRestore = autoRestoreOnReceiver,
                    deleteAfterRestore = deleteAfterRestoreOnReceiver,
                    expectedBytes = expectedBytes,
                    reportBytes = ::reportBytes
                )

                val totalStr = NetworkUtils.formatBytes(bytesTotal.get())
                val autoNote = if (autoRestoreOnReceiver) " (Auto-Restore triggered on ${peerLabel.ifBlank { cleanIp }})" else ""
                val summary = "Streamed $streamedCount/${backups.size} saved backup(s) ($totalStr) → ${peerLabel.ifBlank { cleanIp }}$autoNote"
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        completedApps = backups.size,
                        bytesTransferred = bytesTotal.get(),
                        bytesPerSecond = 0L,
                        currentStage = summary,
                        lastSummary = summary,
                        lastError = null
                    )
                }
                onFinished(true, summary)
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        bytesPerSecond = 0L,
                        currentStage = "Direct push cancelled",
                        lastError = "Cancelled by user"
                    )
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Direct push failed (ensure LocalPulse is open with Root on Main Phone)"
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        bytesPerSecond = 0L,
                        currentStage = "Error: $msg",
                        lastError = msg
                    )
                }
                appendLog("✗ $msg")
                onFinished(false, msg)
            } finally {
                activeClientSocket = null
                runCatching { socket?.close() }
                runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
            }
        }
    }

    /**
     * Streams live installed apps straight from Phone 1 to Phone 2 (`targetIp:53320`) with ZERO
     * temporary files created on Phone 1's storage.
     */
    fun startDirectStreamSend(
        targetIp: String,
        peerLabel: String,
        senderAlias: String,
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions,
        autoRestoreOnReceiver: Boolean,
        deleteAfterRestoreOnReceiver: Boolean = false,
        secondaryIp: String = "",
        onFinished: (Boolean, String) -> Unit
    ) {
        val cleanIp = targetIp.trim()
        val cleanSecondaryIp = secondaryIp.trim().takeIf { it.isNotEmpty() && it != cleanIp }.orEmpty()
        if (cleanIp.isEmpty() || apps.isEmpty()) return
        cancelled = false
        activeTransferJob?.cancel()
        activeTransferJob = scope.launch(Dispatchers.IO) {
            val expectedBytes = apps.sumOf { app ->
                (if (options.includeApk) app.apkBytes else 0L) +
                    (if (options.includeUserData) app.dataBytes else 0L) +
                    (if (options.includeExternalDataAndObb) app.androidFolderBytes else 0L)
            }
            _state.value = DirectAppStreamState(
                isReceiverArmed = _state.value.isReceiverArmed,
                isRunning = true,
                isSending = true,
                peerLabel = peerLabel.ifBlank { cleanIp },
                totalApps = apps.size,
                completedApps = 0,
                expectedTotalBytes = expectedBytes,
                activeStreamsCount = 1,
                activePathsSummary = if (cleanSecondaryIp.isNotEmpty()) "Connecting Dual-Path ($cleanIp + $cleanSecondaryIp)..." else "Connecting $cleanIp...",
                currentStage = "Connecting to $cleanIp:$DIRECT_APP_STREAM_PORT (Turbo Multi-Stream)...",
                recentLogs = listOf("Zero-Temp Direct Stream → $cleanIp:$DIRECT_APP_STREAM_PORT (${apps.size} app(s))")
            )

            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
            val bytesTotal = AtomicLong(0L)
            var lastSpeedMarkMs = SystemClock.elapsedRealtime()
            var lastSpeedMarkBytes = 0L
            val speedLock = Any()

            fun reportBytes(delta: Long) {
                if (delta <= 0L) return
                val nowTotal = bytesTotal.addAndGet(delta)
                val nowMs = SystemClock.elapsedRealtime()
                var bpsToPublish: Long? = null
                synchronized(speedLock) {
                    val dt = nowMs - lastSpeedMarkMs
                    if (dt >= 350L) {
                        bpsToPublish = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                        lastSpeedMarkMs = nowMs
                        lastSpeedMarkBytes = nowTotal
                    }
                }
                bpsToPublish?.let { bps ->
                    _state.update {
                        it.copy(bytesTransferred = nowTotal, bytesPerSecond = bps)
                    }
                }
            }

            var socket: Socket? = null
            val workers = mutableListOf<SenderWorkerConn>()
            var streamedOkCount = 0
            try {
                if (cleanSecondaryIp.isNotEmpty()) {
                    runCatching { rootManager.applyDualPathPolicyRouting(cleanIp, cleanSecondaryIp) }
                }
                val liveSsaidMap = if (options.includeSsaid) ssaidBackupManager.readAllAppSsaids() else emptyMap()
                val sessionId = UUID.randomUUID().toString()

                socket = openPeerSocket(cleanIp)
                activeClientSocket = socket

                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), STREAM_BUF_BYTES))
                val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))

                // 1) Session Header (LPAPP04 — negotiates V5 Zero-Fork Direct Binary + 16 MB Parallel Striping!)
                out.write(MAGIC_PUSH_V4)
                out.writeUTF(sessionId)
                out.writeUTF(senderAlias.ifBlank { "LocalPulse Phone" })
                out.writeInt(apps.size)
                out.writeBoolean(autoRestoreOnReceiver)
                out.writeBoolean(deleteAfterRestoreOnReceiver)
                out.writeLong(expectedBytes)
                out.flush()

                val readyAck = inp.readUnsignedByte()
                val supportsV5Direct = (readyAck == ACK_SESSION_READY_V5)
                if (readyAck == ACK_SESSION_READY || supportsV5Direct) {
                    // Match Root Cloning parallelism: 4× single-path or 6× Dual-Path (3× USB + 3× Wi-Fi)!
                    val workerTargets = if (cleanSecondaryIp.isNotEmpty()) {
                        listOf(
                            cleanIp to false,
                            cleanIp to false,
                            cleanIp to false,
                            cleanSecondaryIp to true,
                            cleanSecondaryIp to true,
                            cleanSecondaryIp to true
                        )
                    } else {
                        listOf(
                            cleanIp to false,
                            cleanIp to false,
                            cleanIp to false,
                            cleanIp to false
                        )
                    }
                    workerTargets.forEach { (wIp, isSec) ->
                        runCatching {
                            val ws = openPeerSocket(wIp, timeoutMs = SOCKET_READ_TIMEOUT_MS)
                            val wOut = DataOutputStream(BufferedOutputStream(ws.getOutputStream(), STREAM_BUF_BYTES))
                            val wInp = DataInputStream(BufferedInputStream(ws.getInputStream(), 64 * 1024))
                            wOut.write(MAGIC_WORKER_V4)
                            wOut.writeUTF(sessionId)
                            wOut.flush()
                            val wAck = wInp.readUnsignedByte()
                            if (wAck == ACK_SESSION_READY || wAck == ACK_SESSION_READY_V5) {
                                activeWorkerSockets.add(ws)
                                workers.add(SenderWorkerConn(ws, wOut, wInp, wIp, isSec))
                            } else {
                                runCatching { ws.close() }
                            }
                        }
                    }
                }

                val priCount = workers.count { !it.isSecondary }
                val secCount = workers.count { it.isSecondary }
                val modeTag = if (supportsV5Direct) "Zero-Fork Direct" else "Delta Tar"
                val pathBadge = when {
                    secCount > 0 -> "Dual-Path $modeTag: ${priCount}× Primary + ${secCount}× Secondary (${workers.size} streams)"
                    workers.isNotEmpty() -> "Turbo $modeTag: ${workers.size}× parallel streams"
                    else -> "Single-Stream $modeTag"
                }
                _state.update {
                    it.copy(
                        activeStreamsCount = workers.size.coerceAtLeast(1),
                        activePathsSummary = pathBadge
                    )
                }
                appendLog("⚡ $pathBadge")

                val copyBuf = ByteArray(PIPE_CHUNK_BYTES)
                var totalSkippedFiles = 0
                var totalSkippedBytes = 0L

                for ((index, app) in apps.withIndex()) {
                    if (cancelled || !isActive) throw CancellationException("Cancelled")
                    val pkg = app.packageName
                    val pkgQ = rootManager.shellQuote(pkg)
                    val ssaidVal = if (options.includeSsaid) (liveSsaidMap[pkg] ?: app.currentSsaid).orEmpty() else ""

                    _state.update {
                        it.copy(
                            currentAppName = app.label,
                            completedApps = index,
                            currentStage = "[${index + 1}/${apps.size}] Checking Delta Sync index for ${app.label}..."
                        )
                    }
                    appendLog("[${index + 1}/${apps.size}] Delta-syncing ${app.label} ($pkg)...")

                    rootManager.runRootCommand("am force-stop $pkgQ >/dev/null 2>&1 || true", timeoutSeconds = 8)

                    // 1.5) Query Phone 2's existing backup state (versionCode, APKs, and mirror_* file index)
                    out.writeByte(FRAME_DELTA_QUERY)
                    out.writeUTF(pkg)
                    out.flush()

                    val remoteVersionCode = inp.readLong()
                    val remoteApkCount = inp.readInt().coerceIn(0, 256)
                    val remoteApkMap = HashMap<String, Long>(remoteApkCount)
                    repeat(remoteApkCount) {
                        val name = inp.readUTF()
                        val sz = inp.readLong()
                        remoteApkMap[name] = sz
                    }
                    val remoteIdxLen = inp.readInt().coerceAtLeast(0)
                    val remoteIdxCompressed = ByteArray(remoteIdxLen)
                    if (remoteIdxLen > 0) inp.readFully(remoteIdxCompressed)
                    val remoteFileMap = parseCompressedDeltaIndex(remoteIdxCompressed)

                    // FRAME_APP_BEGIN (V3 updates /LocalPulse/AppBackups/<pkg> in-place without wiping unchanged files!)
                    out.writeByte(FRAME_APP_BEGIN)
                    out.writeUTF(pkg)
                    out.writeUTF(app.label)
                    out.writeUTF(app.versionName)
                    out.writeLong(app.versionCode)
                    out.writeUTF(ssaidVal)
                    out.writeBoolean(options.includeApk)
                    out.writeBoolean(options.includeUserData)
                    out.writeBoolean(options.includeExternalDataAndObb)
                    out.writeBoolean(options.includeSsaid)

                    // 2) Delta-Sync Base + Split APKs (skip completely if versionCode & APK sizes already match!)
                    var apkCount = 0
                    var appSkippedFiles = 0
                    var appSkippedBytes = 0L
                    if (options.includeApk) {
                        val apkPathsRes = rootManager.runRootCommand(
                            "pm path $pkgQ 2>/dev/null | sed 's/^package://'",
                            timeoutSeconds = 10
                        )
                        val apkPaths = apkPathsRes.stdout.lineSequence()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && it.endsWith(".apk") }
                            .toList()

                        val localApks = apkPaths.mapIndexedNotNull { idx, apkPath ->
                            val apkFile = File(apkPath)
                            val apkSize = getFileSizeDirectOrRoot(apkFile, apkPath)
                            if (apkSize <= 0L) null else Triple(apkFile.name.ifBlank { "base_$idx.apk" }, apkPath, apkSize)
                        }

                        val apksAlreadyUpToDate = localApks.isNotEmpty() &&
                            remoteVersionCode == app.versionCode &&
                            remoteApkMap.size == localApks.size &&
                            localApks.all { (name, _, sz) -> remoteApkMap[name] == sz }

                        if (apksAlreadyUpToDate) {
                            apkCount = localApks.size
                            val savedApkBytes = localApks.sumOf { it.third }
                            appSkippedFiles += localApks.size
                            appSkippedBytes += savedApkBytes
                            appendLog("${app.label}: APKs already up-to-date (skipped ${NetworkUtils.formatBytes(savedApkBytes)})")
                        } else {
                            out.writeByte(FRAME_CLEAR_APKS)
                            for ((apkName, apkPath, apkSize) in localApks) {
                                while (paused && !cancelled) { Thread.sleep(200L) }
                                if (cancelled) throw CancellationException("Cancelled")
                                _state.update { it.copy(currentStage = "${app.label} • Streaming $apkName...") }
                                out.writeByte(FRAME_APK_FILE)
                                out.writeUTF(apkName)
                                out.writeLong(apkSize)
                                openDirectOrRootInput(File(apkPath), apkPath).use { fis ->
                                    copyExactBytesToOut(fis, out, apkSize, copyBuf, ::reportBytes)
                                }
                                apkCount++
                            }
                        }
                    }

                    // 3) Archive /data/data & /data/user_de/0 cleanly (Swift Backup style tar preserving POSIX/symlinks + WAL checkpoint)
                    //    + Zero-Fork Direct Binary Delta-Sync for Android/data, Android/obb, Android/media!
                    if (options.includeUserData) {
                        rootManager.runRootCommand(
                            """
                            am force-stop ${rootManager.shellQuote(pkg)} >/dev/null 2>&1 || true
                            if command -v sqlite3 >/dev/null 2>&1; then
                              for d in "/data/user/0/$pkg" "/data/data/$pkg" "/data/user_de/0/$pkg"; do
                                [ -d "${'$'}d" ] && find "${'$'}d" -maxdepth 4 -type f -name '*.db' 2>/dev/null | while IFS= read -r db; do
                                  sqlite3 "${'$'}db" 'PRAGMA wal_checkpoint(TRUNCATE);' >/dev/null 2>&1 || true
                                done
                              done
                            fi
                            """.trimIndent(),
                            timeoutSeconds = 20
                        )
                        streamDirectoryTarOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            sourceDir = "/data/user/0/$pkg",
                            archiveName = "data.tar",
                            tarFlags = "cf",
                            excludes = listOf("./cache", "./code_cache", "./lib", "./no_backup"),
                            stageLabel = "${app.label} • Streaming /data/data (POSIX tar)...",
                            onBytes = ::reportBytes
                        )
                        streamDirectoryTarOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            sourceDir = "/data/user_de/0/$pkg",
                            archiveName = "data_de.tar",
                            tarFlags = "cf",
                            excludes = listOf("./cache", "./code_cache"),
                            stageLabel = "${app.label} • Streaming /data/user_de (POSIX tar)...",
                            onBytes = ::reportBytes
                        )
                    }

                    if (options.includeExternalDataAndObb) {
                        val (s3, b3) = streamDirectoryDeltaMirrorOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            pkgName = pkg,
                            sourceDir = "/data/media/0/Android/data/$pkg",
                            mirrorSubdir = "mirror_ext_data",
                            excludes = listOf("cache"),
                            remoteFileMap = remoteFileMap,
                            stageLabel = "${app.label} • Streaming Android/data...",
                            workers = workers,
                            supportsV5Direct = supportsV5Direct,
                            onBytes = ::reportBytes
                        )
                        appSkippedFiles += s3
                        appSkippedBytes += b3

                        val (s4, b4) = streamDirectoryDeltaMirrorOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            pkgName = pkg,
                            sourceDir = "/data/media/0/Android/obb/$pkg",
                            mirrorSubdir = "mirror_obb",
                            excludes = emptyList(),
                            remoteFileMap = remoteFileMap,
                            stageLabel = "${app.label} • Streaming Android/obb...",
                            workers = workers,
                            supportsV5Direct = supportsV5Direct,
                            onBytes = ::reportBytes
                        )
                        appSkippedFiles += s4
                        appSkippedBytes += b4

                        val (s5, b5) = streamDirectoryDeltaMirrorOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            pkgName = pkg,
                            sourceDir = "/data/media/0/Android/media/$pkg",
                            mirrorSubdir = "mirror_ext_media",
                            excludes = emptyList(),
                            remoteFileMap = remoteFileMap,
                            stageLabel = "${app.label} • Streaming Android/media...",
                            workers = workers,
                            supportsV5Direct = supportsV5Direct,
                            onBytes = ::reportBytes
                        )
                        appSkippedFiles += s5
                        appSkippedBytes += b5
                    }

                    totalSkippedFiles += appSkippedFiles
                    totalSkippedBytes += appSkippedBytes

                    // 4) Capture Runtime Permissions + AppOps & build manifest.json in RAM
                    val permsBundle = if (options.includePermissionsAndAppOps) {
                        ssaidBackupManager.collectPermissionsAndAppOps(pkg)
                    } else {
                        RootAppSsaidBackupManager.PermissionsBundle()
                    }
                    val manifestJson = JSONObject().apply {
                        put("packageName", pkg)
                        put("label", app.label)
                        put("versionName", app.versionName)
                        put("versionCode", app.versionCode)
                        put("ssaid", ssaidVal)
                        put("backedUpAtMs", System.currentTimeMillis())
                        put("apkCount", apkCount)
                        put("includeApk", options.includeApk)
                        put("includeUserData", options.includeUserData)
                        put("includeExternalDataAndObb", options.includeExternalDataAndObb)
                        put("includePermissionsAndAppOps", options.includePermissionsAndAppOps)
                        put("permissionsCount", permsBundle.grantedRuntimePermissions.size)
                        put("appOpsCount", permsBundle.appOps.size)
                        if (permsBundle.grantedRuntimePermissions.isNotEmpty()) {
                            put("runtimePermissions", JSONArray(permsBundle.grantedRuntimePermissions))
                        }
                        if (permsBundle.appOps.isNotEmpty()) {
                            put("appOps", JSONArray(permsBundle.appOps.map { (op, mode) -> "$op $mode" }))
                        }
                        put("streamedZeroTemp", true)
                        put("deltaMirrorFormat", true)
                    }.toString(2)

                    val manifestBytes = manifestJson.toByteArray(Charsets.UTF_8)
                    if (manifestBytes.size <= 60_000) {
                        out.writeByte(FRAME_APP_COMMIT)
                        out.writeUTF(manifestJson)
                    } else {
                        out.writeByte(FRAME_APP_COMMIT_LARGE)
                        out.writeInt(manifestBytes.size)
                        out.write(manifestBytes)
                    }
                    out.writeUTF(ssaidVal)
                    out.writeInt(apkCount)
                    out.flush()

                    val ack = inp.readUnsignedByte()
                    if (ack != ACK_APP_OK) {
                        throw IllegalStateException("2nd phone did not acknowledge commit for ${app.label}")
                    }

                    streamedOkCount++
                    val ssaidNote = if (ssaidVal.isNotBlank()) " • SSAID saved" else ""
                    val skipNote = if (appSkippedFiles > 0) " • skipped $appSkippedFiles unchanged (${NetworkUtils.formatBytes(appSkippedBytes)})" else ""
                    appendLog("✓ ${app.label} synced on 2nd phone$skipNote$ssaidNote")
                    _state.update { it.copy(completedApps = streamedOkCount, bytesTransferred = bytesTotal.get()) }
                }

                // 5) Gracefully close worker sockets, then signal Session End
                workers.forEach { w ->
                    runCatching {
                        w.out.writeByte(FRAME_WORKER_END)
                        w.out.flush()
                    }
                    runCatching { w.socket.close() }
                }
                workers.clear()
                activeWorkerSockets.clear()

                out.writeByte(FRAME_SESSION_END)
                out.flush()
                runCatching { inp.readUnsignedByte() }

                val totalBytesSent = bytesTotal.get()
                val totalStr = NetworkUtils.formatBytes(totalBytesSent)
                val skipSummary = if (totalSkippedFiles > 0) " • Delta Sync skipped $totalSkippedFiles unchanged (${NetworkUtils.formatBytes(totalSkippedBytes)})" else ""
                val autoNote = if (autoRestoreOnReceiver) " (Auto-Restore triggered on 2nd phone)" else ""
                val summary = "Synced $streamedOkCount/${apps.size} app(s) ($totalStr sent$skipSummary) → ${peerLabel.ifBlank { cleanIp }}$autoNote"
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        completedApps = apps.size,
                        bytesTransferred = totalBytesSent,
                        expectedTotalBytes = totalBytesSent,
                        bytesPerSecond = 0L,
                        currentStage = summary,
                        lastSummary = summary,
                        lastError = null
                    )
                }
                onFinished(true, summary)
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        bytesPerSecond = 0L,
                        currentStage = "Zero-Temp stream cancelled",
                        lastError = "Cancelled by user"
                    )
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Direct stream failed (ensure LocalPulse is open with Root on 2nd phone)"
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        bytesPerSecond = 0L,
                        currentStage = "Error: $msg",
                        lastError = msg
                    )
                }
                appendLog("✗ $msg")
                onFinished(false, msg)
            } finally {
                workers.forEach { runCatching { it.socket.close() } }
                activeWorkerSockets.forEach { runCatching { it.close() } }
                activeWorkerSockets.clear()
                activeClientSocket = null
                runCatching { socket?.close() }
                runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
            }
        }
    }

    /**
     * Streams already-saved backup folders (`/LocalPulse/AppBackups/<pkg>/`) directly over [out]
     * using `LPAPP02` framing—shared by both Push (Phone 2 -> Main) and Pull (Main <- Phone 2).
     */
    private suspend fun streamSavedBackupListOverSocket(
        out: DataOutputStream,
        inp: DataInputStream,
        senderAlias: String,
        backups: List<AppSsaidBackupRecord>,
        autoRestore: Boolean,
        deleteAfterRestore: Boolean,
        expectedBytes: Long,
        reportBytes: (Long) -> Unit
    ): Int {
        out.write(MAGIC_PUSH_V2)
        out.writeUTF(senderAlias.ifBlank { "LocalPulse Backup Phone" })
        out.writeInt(backups.size)
        out.writeBoolean(autoRestore)
        out.writeBoolean(deleteAfterRestore)
        out.writeLong(expectedBytes)
        out.flush()

        val copyBuf = ByteArray(PIPE_CHUNK_BYTES)
        var streamedCount = 0

        for ((index, bk) in backups.withIndex()) {
            if (cancelled) throw CancellationException("Cancelled")
            val pkg = sanitizePackageName(bk.packageName)
            val rootDir = bk.backupDirPath.trimEnd('/')
            val emulatedDir = File(rootManager.toEmulatedStoragePath(rootDir))
            val ssaidVal = bk.ssaid.orEmpty()

            _state.update {
                it.copy(
                    currentAppName = bk.label,
                    completedApps = index,
                    currentStage = "[${index + 1}/${backups.size}] Streaming saved backup: ${bk.label}..."
                )
            }
            appendLog("[${index + 1}/${backups.size}] Streaming saved backup ${bk.label} ($pkg)...")

            out.writeByte(FRAME_APP_BEGIN)
            out.writeUTF(pkg)
            out.writeUTF(bk.label)
            out.writeUTF(bk.versionName)
            out.writeLong(bk.versionCode)
            out.writeUTF(ssaidVal)
            out.writeBoolean(bk.hasApk)
            out.writeBoolean(bk.hasUserData || bk.hasDeData)
            out.writeBoolean(bk.hasExternalData || bk.hasObb || bk.hasExternalMedia)
            out.writeBoolean(!bk.ssaid.isNullOrBlank())

            // 1) Stream saved APKs from apks/
            var apkCount = 0
            val apksEmulatedDir = File(emulatedDir, "apks")
            val directApks: List<String> = if (apksEmulatedDir.isDirectory && apksEmulatedDir.canRead()) {
                apksEmulatedDir.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
                    ?.map { it.name }
                    .orEmpty()
            } else emptyList()
            val apkNames: List<String> = if (directApks.isNotEmpty()) {
                directApks
            } else {
                rootManager.runRootCommand(
                    "ls -1 ${rootManager.shellQuote("$rootDir/apks")} 2>/dev/null | grep -i '\\.apk$'",
                    timeoutSeconds = 8
                ).stdout.lineSequence().map { it.trim() }.filter { it.endsWith(".apk", ignoreCase = true) }.toList()
            }

            for (apkName in apkNames) {
                if (cancelled) throw CancellationException("Cancelled")
                val apkRootPath = "$rootDir/apks/$apkName"
                val apkFile = File(apksEmulatedDir, apkName)
                val apkSize = getFileSizeDirectOrRoot(apkFile, apkRootPath)
                if (apkSize <= 0L) continue
                _state.update { it.copy(currentStage = "${bk.label} • Streaming $apkName...") }
                out.writeByte(FRAME_APK_FILE)
                out.writeUTF(apkName)
                out.writeLong(apkSize)
                openDirectOrRootInput(apkFile, apkRootPath).use { fis ->
                    copyExactBytesToOut(fis, out, apkSize, copyBuf, reportBytes)
                }
                apkCount++
            }

            // 2) Stream saved tar/tar.gz archives straight off UFS (zero re-tarring!)
            val streamedBaseSections = mutableSetOf<String>()
            for (archiveName in SAVED_ARCHIVE_CANDIDATES) {
                if (cancelled) throw CancellationException("Cancelled")
                val archRootPath = "$rootDir/$archiveName"
                val archFile = File(emulatedDir, archiveName)
                val archSize = getFileSizeDirectOrRoot(archFile, archRootPath)
                if (archSize <= 0L) continue

                streamedBaseSections.add(archiveName.substringBefore(".tar"))
                _state.update { it.copy(currentStage = "${bk.label} • Streaming $archiveName...") }
                out.writeByte(FRAME_TAR_STREAM)
                out.writeUTF(archiveName)
                openDirectOrRootInput(archFile, archRootPath).use { fis ->
                    while (true) {
                        if (cancelled) throw CancellationException("Cancelled")
                        val n = fis.read(copyBuf)
                        if (n <= 0) break
                        out.writeInt(n)
                        out.write(copyBuf, 0, n)
                        reportBytes(n.toLong())
                    }
                }
                out.writeInt(0) // End-of-archive sentinel
            }

            // 2.5) Also stream incremental mirror_* directories on-the-fly as raw .tar for seamless restore!
            for ((mirrorSubdir, baseSection) in MIRROR_TO_TAR_MAP) {
                if (cancelled) throw CancellationException("Cancelled")
                if (streamedBaseSections.contains(baseSection)) continue
                streamDirectoryTarOverSocket(
                    out = out,
                    copyBuf = copyBuf,
                    sourceDir = "$rootDir/$mirrorSubdir",
                    archiveName = "$baseSection.tar",
                    tarFlags = "cf",
                    excludes = emptyList(),
                    stageLabel = "${bk.label} • Streaming $mirrorSubdir for restore...",
                    onBytes = reportBytes
                )
            }

            // 3) Read manifest.json (or synthesize if missing) + commit
            val manifestFile = File(emulatedDir, "manifest.json")
            val manifestJson = runCatching {
                if (manifestFile.isFile && manifestFile.canRead()) {
                    manifestFile.readText(Charsets.UTF_8)
                } else {
                    rootManager.runRootCommand(
                        "cat ${rootManager.shellQuote("$rootDir/manifest.json")} 2>/dev/null",
                        timeoutSeconds = 6
                    ).stdout
                }
            }.getOrNull()?.takeIf { it.trim().startsWith("{") } ?: JSONObject().apply {
                put("packageName", pkg)
                put("label", bk.label)
                put("versionName", bk.versionName)
                put("versionCode", bk.versionCode)
                put("ssaid", ssaidVal)
                put("backedUpAtMs", bk.backedUpAtMs)
                put("apkCount", apkCount)
                put("includeApk", bk.hasApk)
                put("includeUserData", bk.hasUserData || bk.hasDeData)
                put("includeExternalDataAndObb", bk.hasExternalData || bk.hasObb || bk.hasExternalMedia)
            }.toString(2)

            val manifestBytes = manifestJson.toByteArray(Charsets.UTF_8)
            if (manifestBytes.size <= 60_000) {
                out.writeByte(FRAME_APP_COMMIT)
                out.writeUTF(manifestJson)
            } else {
                out.writeByte(FRAME_APP_COMMIT_LARGE)
                out.writeInt(manifestBytes.size)
                out.write(manifestBytes)
            }
            out.writeUTF(ssaidVal)
            out.writeInt(apkCount)
            out.flush()

            val ack = inp.readUnsignedByte()
            if (ack != ACK_APP_OK) {
                throw IllegalStateException("Peer did not acknowledge ${bk.label}")
            }
            streamedCount++
            appendLog("✓ ${bk.label} delivered to peer")
            _state.update { it.copy(completedApps = streamedCount) }
        }

        out.writeByte(FRAME_SESSION_END)
        out.flush()
        runCatching { inp.readUnsignedByte() }
        return streamedCount
    }

    private suspend fun streamDirectoryTarOverSocket(
        out: DataOutputStream,
        copyBuf: ByteArray,
        sourceDir: String,
        archiveName: String,
        tarFlags: String,
        excludes: List<String>,
        stageLabel: String,
        onBytes: (Long) -> Unit
    ) {
        val dirQ = rootManager.shellQuote(sourceDir)
        val existsRes = rootManager.runRootCommand(
            "if [ -d $dirQ ] && [ -n \"\$(ls -A $dirQ 2>/dev/null)\" ]; then echo YES; else echo NO; fi",
            timeoutSeconds = 8
        )
        if (!existsRes.stdout.contains("YES")) return

        _state.update { it.copy(currentStage = stageLabel) }
        val excludeArgs = excludes.joinToString(" ") { "--exclude=${rootManager.shellQuote(it)}" }
        val tarCmd = if (excludes.isEmpty()) {
            "tar -$tarFlags - -C $dirQ ."
        } else {
            "if tar --help 2>&1 | grep -q -- '--exclude'; then tar -$tarFlags - $excludeArgs -C $dirQ .; else tar -$tarFlags - -C $dirQ .; fi"
        }
        val process = rootManager.buildRootProcess(tarCmd).start()
        var wroteHeader = false
        try {
            process.inputStream.use { tarIn ->
                while (true) {
                    if (cancelled) {
                        process.destroyForcibly()
                        throw CancellationException("Cancelled")
                    }
                    val n = tarIn.read(copyBuf)
                    if (n <= 0) break
                    if (!wroteHeader) {
                        out.writeByte(FRAME_TAR_STREAM)
                        out.writeUTF(archiveName)
                        wroteHeader = true
                    }
                    out.writeInt(n)
                    out.write(copyBuf, 0, n)
                    onBytes(n.toLong())
                }
            }
            if (wroteHeader) {
                out.writeInt(0)
            }
        } finally {
            runCatching { process.waitFor() }
            runCatching { process.destroy() }
        }
    }

    /**
     * V5 Zero-Fork Direct Binary + 16 MB Parallel File Striping Delta Sync Streamer:
     * - Scans with 600s timeout so massive 10+ GB WhatsApp/Android folders never truncate mid-scan.
     * - Streams directly readable files (`Android/media`, `Android/obb`) via Zero-Fork Direct Binary
     *   (`FileInputStream`) and 16 MB parallel `RandomAccessFile` stripes across all 4×–6× workers
     *   (matching Root Cloning wire speed with ZERO `su` forks and ZERO `tar` bugs!).
     * - Streams root-only large files (>= 2 MB) directly via `openRootReadStream`, and tiny root-only
     *   files via Kotlin-written list files (ZERO `ARG_MAX`!) with automatic per-file direct fallback.
     */
    private suspend fun streamDirectoryDeltaMirrorOverSocket(
        out: DataOutputStream,
        copyBuf: ByteArray,
        pkgName: String,
        sourceDir: String,
        mirrorSubdir: String,
        excludes: List<String>,
        remoteFileMap: Map<String, Pair<Long, Long>>,
        stageLabel: String,
        workers: List<SenderWorkerConn>,
        supportsV5Direct: Boolean,
        onBytes: (Long) -> Unit
    ): Pair<Int, Long> {
        val dirQ = rootManager.shellQuote(sourceDir)
        val findExcludes = excludes.joinToString(" ") { ex ->
            "! -path './$ex/*' ! -path './$ex'"
        }
        val scanCmd = """
            if [ -d $dirQ ]; then
                cd $dirQ && find . -type f ! -name '*.lp_part' $findExcludes -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
            fi
        """.trimIndent()
        val scanRes = rootManager.runRootCommand(scanCmd, timeoutSeconds = 600)
        if (scanRes.stdout.isBlank()) return 0 to 0L

        val toTransfer = mutableListOf<DeltaFileItem>()
        var skippedCount = 0
        var skippedBytes = 0L

        scanRes.stdout.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val firstSep = line.indexOf('|')
            if (firstSep <= 0) return@forEach
            val secondSep = line.indexOf('|', firstSep + 1)
            if (secondSep <= firstSep + 1) return@forEach
            val size = line.substring(0, firstSep).toLongOrNull() ?: return@forEach
            val mtime = line.substring(firstSep + 1, secondSep).toLongOrNull() ?: return@forEach
            val relPath = line.substring(secondSep + 1).removePrefix("./")
            if (relPath.isBlank() || relPath.contains('\n') || relPath.contains('\r')) return@forEach

            val remote = remoteFileMap["$mirrorSubdir/$relPath"]
            if (isDeltaFileUnchanged(size, mtime, remote)) {
                skippedCount++
                skippedBytes += size
            } else {
                toTransfer.add(DeltaFileItem(relPath, size, mtime))
            }
        }

        if (toTransfer.isEmpty()) {
            if (skippedCount > 0) {
                appendLog("$mirrorSubdir: 100% up-to-date (skipped $skippedCount unchanged, ${NetworkUtils.formatBytes(skippedBytes)})")
            }
            return skippedCount to skippedBytes
        }

        val transferBytes = toTransfer.sumOf { it.size }
        _state.update {
            it.copy(
                currentStage = "$stageLabel (${toTransfer.size} file(s) • ${NetworkUtils.formatBytes(transferBytes)})"
            )
        }
        if (skippedCount > 0) {
            appendLog("$mirrorSubdir: sending ${toTransfer.size} changed (${NetworkUtils.formatBytes(transferBytes)}), skipping $skippedCount unchanged (${NetworkUtils.formatBytes(skippedBytes)})")
        }

        // Build work queue: V5 uses Zero-Fork Direct Binary + 16 MB Parallel File Striping!
        val tasks = mutableListOf<DirectWorkTask>()
        val emulatedBaseDir = File(rootManager.toEmulatedStoragePath(sourceDir))
        val isPotentiallyDirectReadable = !sourceDir.startsWith("/data/data") &&
            !sourceDir.startsWith("/data/user_de") &&
            !sourceDir.contains("/Android/data") &&
            emulatedBaseDir.isDirectory &&
            emulatedBaseDir.canRead()

        if (supportsV5Direct) {
            val directEntries = mutableListOf<DeltaFileItem>()
            val smallRootOnlyEntries = mutableListOf<DeltaFileItem>()
            val allowChunkStriping = workers.size >= 2

            for (item in toTransfer) {
                val directFile = if (isPotentiallyDirectReadable) File(emulatedBaseDir, item.relPath) else null
                val canDirectRead = directFile != null && directFile.isFile && directFile.canRead()
                when {
                    canDirectRead && allowChunkStriping && item.size >= LARGE_FILE_STRIPE_THRESHOLD_BYTES -> {
                        var offset = 0L
                        while (offset < item.size) {
                            val len = minOf(LARGE_FILE_STRIPE_CHUNK_BYTES, item.size - offset)
                            tasks.add(
                                DirectWorkTask.FileChunkStripe(
                                    relPath = item.relPath,
                                    totalSize = item.size,
                                    mtimeSec = item.mtimeSec,
                                    offset = offset,
                                    length = len
                                )
                            )
                            offset += len
                        }
                    }
                    canDirectRead || item.size >= ROOT_DIRECT_FILE_THRESHOLD_BYTES -> {
                        directEntries.add(item)
                    }
                    else -> {
                        smallRootOnlyEntries.add(item)
                    }
                }
            }

            // Pack direct-stream entries into parallel batches (150 files / 32 MB)
            var curDirect = mutableListOf<DeltaFileItem>()
            var curDirectBytes = 0L
            for (item in directEntries) {
                curDirect.add(item)
                curDirectBytes += item.size
                if (curDirect.size >= DIRECT_BATCH_MAX_FILES || curDirectBytes >= DIRECT_BATCH_MAX_BYTES) {
                    tasks.add(DirectWorkTask.DirectFileBatch(curDirect))
                    curDirect = mutableListOf()
                    curDirectBytes = 0L
                }
            }
            if (curDirect.isNotEmpty()) {
                tasks.add(DirectWorkTask.DirectFileBatch(curDirect))
            }

            // Pack small root-only entries (< 2 MB in /data/data or Android/data) into safe zero-ARG_MAX tar batches
            var curTar = mutableListOf<DeltaFileItem>()
            var curTarBytes = 0L
            var tarIdx = 0
            for (item in smallRootOnlyEntries) {
                curTar.add(item)
                curTarBytes += item.size
                if (curTar.size >= DELTA_BATCH_MAX_FILES || curTarBytes >= DELTA_BATCH_MAX_BYTES) {
                    tasks.add(DirectWorkTask.RootTarBatch(tarIdx++, curTar))
                    curTar = mutableListOf()
                    curTarBytes = 0L
                }
            }
            if (curTar.isNotEmpty()) {
                tasks.add(DirectWorkTask.RootTarBatch(tarIdx, curTar))
            }
        } else {
            // Legacy V4 receiver compatibility — still uses safe zero-ARG_MAX file lists!
            var curTar = mutableListOf<DeltaFileItem>()
            var curTarBytes = 0L
            var tarIdx = 0
            for (item in toTransfer) {
                curTar.add(item)
                curTarBytes += item.size
                if (curTar.size >= DELTA_BATCH_MAX_FILES || curTarBytes >= DELTA_BATCH_MAX_BYTES) {
                    tasks.add(DirectWorkTask.RootTarBatch(tarIdx++, curTar))
                    curTar = mutableListOf()
                    curTarBytes = 0L
                }
            }
            if (curTar.isNotEmpty()) {
                tasks.add(DirectWorkTask.RootTarBatch(tarIdx, curTar))
            }
        }

        // Dispatch across parallel workers whenever we have workers and tasks!
        if (workers.isNotEmpty() && tasks.size >= 2) {
            out.flush()
            val queue = ConcurrentLinkedQueue<DirectWorkTask>(tasks)
            val fallbackTasks = ConcurrentLinkedQueue<DirectWorkTask>()

            coroutineScope {
                workers.map { worker ->
                    async(Dispatchers.IO) {
                        val wBuf = ByteArray(PIPE_CHUNK_BYTES)
                        while (!cancelled) {
                            val task = queue.poll() ?: break
                            val sentOk = runCatching {
                                when (task) {
                                    is DirectWorkTask.DirectFileBatch -> {
                                        sendDirectFileBatchOverSocket(
                                            targetOut = worker.out,
                                            copyBuf = wBuf,
                                            sourceDir = sourceDir,
                                            emulatedBaseDir = emulatedBaseDir,
                                            entries = task.entries,
                                            isWorkerSocket = true,
                                            pkgName = pkgName,
                                            mirrorSubdir = mirrorSubdir,
                                            onBytes = onBytes
                                        )
                                    }
                                    is DirectWorkTask.FileChunkStripe -> {
                                        sendFileChunkStripeOverWorker(
                                            targetOut = worker.out,
                                            copyBuf = wBuf,
                                            sourceDir = sourceDir,
                                            emulatedBaseDir = emulatedBaseDir,
                                            stripe = task,
                                            pkgName = pkgName,
                                            mirrorSubdir = mirrorSubdir,
                                            onBytes = onBytes
                                        )
                                    }
                                    is DirectWorkTask.RootTarBatch -> {
                                        val tarBytesSent = sendSingleMirrorTarBatch(
                                            targetOut = worker.out,
                                            copyBuf = wBuf,
                                            dirQ = dirQ,
                                            batchIdx = task.batchIdx,
                                            batchPaths = task.entries.map { it.relPath },
                                            isWorkerSocket = true,
                                            pkgName = pkgName,
                                            mirrorSubdir = mirrorSubdir,
                                            onBytes = onBytes
                                        )
                                        // Safety net: if Toybox tar produced 0 bytes for non-empty batch, re-queue as direct root binary!
                                        val expectedBatchBytes = task.entries.sumOf { it.size }
                                        if (supportsV5Direct && expectedBatchBytes > 0L && tarBytesSent == 0L) {
                                            fallbackTasks.add(DirectWorkTask.DirectFileBatch(task.entries))
                                        }
                                    }
                                }
                                worker.out.flush()
                                val ack = worker.inp.readUnsignedByte()
                                ack == ACK_BATCH_OK
                            }.getOrDefault(false)
                            if (!sentOk) {
                                // Close dropped worker socket immediately so receiver doesn't stall waiting for remaining bytes
                                runCatching { worker.socket.close() }
                                fallbackTasks.add(task)
                                break
                            }
                        }
                    }
                }.awaitAll()
            }

            // Drain any fallback tasks cleanly over the primary control stream
            val fallbackFullFilesSent = HashSet<String>()
            while (true) {
                val fb = fallbackTasks.poll() ?: break
                if (fb is DirectWorkTask.FileChunkStripe && !fallbackFullFilesSent.add(fb.relPath)) {
                    continue
                }
                sendTaskOnControlStream(
                    out = out,
                    copyBuf = copyBuf,
                    sourceDir = sourceDir,
                    dirQ = dirQ,
                    emulatedBaseDir = emulatedBaseDir,
                    pkgName = pkgName,
                    mirrorSubdir = mirrorSubdir,
                    task = fb,
                    supportsV5Direct = supportsV5Direct,
                    onBytes = onBytes
                )
            }
            return skippedCount to skippedBytes
        }

        // Single-task or single-socket path on the control stream
        for (task in tasks) {
            sendTaskOnControlStream(
                out = out,
                copyBuf = copyBuf,
                sourceDir = sourceDir,
                dirQ = dirQ,
                emulatedBaseDir = emulatedBaseDir,
                pkgName = pkgName,
                mirrorSubdir = mirrorSubdir,
                task = task,
                supportsV5Direct = supportsV5Direct,
                onBytes = onBytes
            )
        }
        return skippedCount to skippedBytes
    }

    private suspend fun sendTaskOnControlStream(
        out: DataOutputStream,
        copyBuf: ByteArray,
        sourceDir: String,
        dirQ: String,
        emulatedBaseDir: File,
        pkgName: String,
        mirrorSubdir: String,
        task: DirectWorkTask,
        supportsV5Direct: Boolean,
        onBytes: (Long) -> Unit
    ) {
        when (task) {
            is DirectWorkTask.DirectFileBatch -> {
                sendDirectFileBatchOverSocket(
                    targetOut = out,
                    copyBuf = copyBuf,
                    sourceDir = sourceDir,
                    emulatedBaseDir = emulatedBaseDir,
                    entries = task.entries,
                    isWorkerSocket = false,
                    pkgName = pkgName,
                    mirrorSubdir = mirrorSubdir,
                    onBytes = onBytes
                )
            }
            is DirectWorkTask.FileChunkStripe -> {
                // On control fallback, stream the full file cleanly via direct binary (avoids missing chunk frame on control)
                sendDirectFileBatchOverSocket(
                    targetOut = out,
                    copyBuf = copyBuf,
                    sourceDir = sourceDir,
                    emulatedBaseDir = emulatedBaseDir,
                    entries = listOf(DeltaFileItem(task.relPath, task.totalSize, task.mtimeSec)),
                    isWorkerSocket = false,
                    pkgName = pkgName,
                    mirrorSubdir = mirrorSubdir,
                    onBytes = onBytes
                )
            }
            is DirectWorkTask.RootTarBatch -> {
                val tarBytesSent = sendSingleMirrorTarBatch(
                    targetOut = out,
                    copyBuf = copyBuf,
                    dirQ = dirQ,
                    batchIdx = task.batchIdx,
                    batchPaths = task.entries.map { it.relPath },
                    isWorkerSocket = false,
                    pkgName = pkgName,
                    mirrorSubdir = mirrorSubdir,
                    onBytes = onBytes
                )
                val expectedBatchBytes = task.entries.sumOf { it.size }
                if (supportsV5Direct && expectedBatchBytes > 0L && tarBytesSent == 0L) {
                    sendDirectFileBatchOverSocket(
                        targetOut = out,
                        copyBuf = copyBuf,
                        sourceDir = sourceDir,
                        emulatedBaseDir = emulatedBaseDir,
                        entries = task.entries,
                        isWorkerSocket = false,
                        pkgName = pkgName,
                        mirrorSubdir = mirrorSubdir,
                        onBytes = onBytes
                    )
                }
            }
        }
    }

    private fun sendDirectFileBatchOverSocket(
        targetOut: DataOutputStream,
        copyBuf: ByteArray,
        sourceDir: String,
        emulatedBaseDir: File,
        entries: List<DeltaFileItem>,
        isWorkerSocket: Boolean,
        pkgName: String,
        mirrorSubdir: String,
        onBytes: (Long) -> Unit
    ) {
        if (isWorkerSocket) {
            targetOut.writeByte(FRAME_WORKER_DIRECT_FILES)
            targetOut.writeUTF(pkgName)
            targetOut.writeUTF(mirrorSubdir)
        } else {
            targetOut.writeByte(FRAME_DIRECT_FILES)
            targetOut.writeUTF(mirrorSubdir)
        }

        for (entry in entries) {
            if (cancelled) throw CancellationException("Cancelled")
            val cleanRel = entry.relPath.trimStart('/')
            if (cleanRel.isEmpty() || cleanRel.contains("..")) continue

            val rootFullPath = "${sourceDir.trimEnd('/')}/$cleanRel"
            val directFile = File(emulatedBaseDir, cleanRel)
            val canReadDirect = directFile.isFile && directFile.canRead()
            val actualSize = if (canReadDirect) directFile.length().coerceAtLeast(0L) else entry.size.coerceAtLeast(0L)
            val relBytes = cleanRel.toByteArray(Charsets.UTF_8)

            val inputStream = runCatching {
                if (canReadDirect) FileInputStream(directFile)
                else rootManager.openRootReadStream(rootFullPath)
            }.getOrElse {
                rootManager.openRootReadStream(rootFullPath)
            }

            inputStream.use { fis ->
                targetOut.writeInt(relBytes.size)
                targetOut.write(relBytes)
                targetOut.writeLong(entry.mtimeSec)
                targetOut.writeLong(actualSize)
                if (actualSize > 0L) {
                    copyExactBytesToOut(fis, targetOut, actualSize, copyBuf, onBytes)
                }
            }
        }
        // End-of-batch sentinel
        targetOut.writeInt(0)
    }

    private fun sendFileChunkStripeOverWorker(
        targetOut: DataOutputStream,
        copyBuf: ByteArray,
        sourceDir: String,
        emulatedBaseDir: File,
        stripe: DirectWorkTask.FileChunkStripe,
        pkgName: String,
        mirrorSubdir: String,
        onBytes: (Long) -> Unit
    ) {
        if (cancelled) throw CancellationException("Cancelled")
        val cleanRel = stripe.relPath.trimStart('/')
        val directFile = File(emulatedBaseDir, cleanRel)
        val useDirectRaf = directFile.isFile && directFile.canRead()
        val openedRaf: RandomAccessFile? = if (useDirectRaf) {
            RandomAccessFile(directFile, "r")
        } else null
        val openedRoot: InputStream? = if (openedRaf == null) {
            val rootFullPath = "${sourceDir.trimEnd('/')}/$cleanRel"
            rootManager.openRootReadStream(rootFullPath, offset = stripe.offset)
        } else null

        try {
            if (openedRaf != null) {
                openedRaf.seek(stripe.offset)
            }
            targetOut.writeByte(FRAME_WORKER_FILE_CHUNK)
            targetOut.writeUTF(pkgName)
            targetOut.writeUTF(mirrorSubdir)
            targetOut.writeUTF(cleanRel)
            targetOut.writeLong(stripe.totalSize)
            targetOut.writeLong(stripe.mtimeSec)
            targetOut.writeLong(stripe.offset)
            targetOut.writeLong(stripe.length)

            var remaining = stripe.length
            if (openedRaf != null) {
                while (remaining > 0L) {
                    if (cancelled) throw CancellationException("Cancelled")
                    val toRead = minOf(remaining, copyBuf.size.toLong()).toInt()
                    val n = openedRaf.read(copyBuf, 0, toRead)
                    if (n <= 0) break
                    targetOut.write(copyBuf, 0, n)
                    remaining -= n
                    onBytes(n.toLong())
                }
            } else if (openedRoot != null) {
                while (remaining > 0L) {
                    if (cancelled) throw CancellationException("Cancelled")
                    val toRead = minOf(remaining, copyBuf.size.toLong()).toInt()
                    val n = openedRoot.read(copyBuf, 0, toRead)
                    if (n <= 0) break
                    targetOut.write(copyBuf, 0, n)
                    remaining -= n
                    onBytes(n.toLong())
                }
            }
            if (remaining > 0L) {
                throw IllegalStateException("Unexpected EOF while streaming ${stripe.relPath} ($remaining bytes missing)")
            }
        } finally {
            runCatching { openedRaf?.close() }
            runCatching { openedRoot?.close() }
        }
    }

    private suspend fun sendSingleMirrorTarBatch(
        targetOut: DataOutputStream,
        copyBuf: ByteArray,
        dirQ: String,
        batchIdx: Int,
        batchPaths: List<String>,
        isWorkerSocket: Boolean,
        pkgName: String,
        mirrorSubdir: String,
        onBytes: (Long) -> Unit
    ): Long {
        if (cancelled) throw CancellationException("Cancelled")
        // Write path list directly from Kotlin into cacheDir — ZERO ARG_MAX / E2BIG limit!
        val listFile = writeTempPathListFile(batchPaths, "lp_appdelta_$batchIdx")
        val listQ = rootManager.shellQuote(listFile.absolutePath)
        val tarCmd = "cd $dirQ && tar -cf - -T $listQ 2>/dev/null || true"
        val process = rootManager.buildRootProcess(tarCmd).start()
        var wroteHeader = false
        var totalSent = 0L
        try {
            process.inputStream.use { tarIn ->
                while (true) {
                    if (cancelled) {
                        process.destroyForcibly()
                        throw CancellationException("Cancelled")
                    }
                    val n = tarIn.read(copyBuf)
                    if (n <= 0) break
                    if (!wroteHeader) {
                        if (isWorkerSocket) {
                            targetOut.writeByte(FRAME_WORKER_BATCH)
                            targetOut.writeUTF(pkgName)
                            targetOut.writeUTF(mirrorSubdir)
                        } else {
                            targetOut.writeByte(FRAME_MIRROR_TAR_BATCH)
                            targetOut.writeUTF(mirrorSubdir)
                        }
                        wroteHeader = true
                    }
                    targetOut.writeInt(n)
                    targetOut.write(copyBuf, 0, n)
                    totalSent += n.toLong()
                    onBytes(n.toLong())
                }
            }
            if (wroteHeader) {
                targetOut.writeInt(0)
            } else if (isWorkerSocket) {
                // Send empty batch header so receiver still sends ACK_BATCH_OK and stays in sync
                targetOut.writeByte(FRAME_WORKER_BATCH)
                targetOut.writeUTF(pkgName)
                targetOut.writeUTF(mirrorSubdir)
                targetOut.writeInt(0)
            }
            return totalSent
        } finally {
            runCatching { process.waitFor() }
            runCatching { process.destroy() }
            runCatching { listFile.delete() }
        }
    }

    private fun isDeltaFileUnchanged(
        localSize: Long,
        localMtimeSec: Long,
        remote: Pair<Long, Long>?
    ): Boolean {
        if (remote == null) return false
        val (remoteSize, remoteMtime) = remote
        if (remoteSize != localSize) return false
        if (abs(remoteMtime - localMtimeSec) <= 2L) return true
        if (localSize > 0L && localMtimeSec > 0L && remoteMtime >= localMtimeSec - 2L) return true
        return false
    }

    private fun compressDeltaIndex(rawText: String): ByteArray {
        val raw = rawText.toByteArray(Charsets.UTF_8)
        if (raw.isEmpty()) return ByteArray(0)
        val deflater = Deflater(Deflater.BEST_SPEED, false)
        return try {
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream(minOf(raw.size, 256 * 1024))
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

    private fun parseCompressedDeltaIndex(compressed: ByteArray): HashMap<String, Pair<Long, Long>> {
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
        rawText.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val firstSep = line.indexOf('|')
            if (firstSep <= 0) return@forEach
            val secondSep = line.indexOf('|', firstSep + 1)
            if (secondSep <= firstSep + 1) return@forEach
            val size = line.substring(0, firstSep).toLongOrNull() ?: return@forEach
            val mtime = line.substring(firstSep + 1, secondSep).toLongOrNull() ?: return@forEach
            val path = line.substring(secondSep + 1).removePrefix("./")
            if (path.isNotBlank()) {
                map[path] = size to mtime
            }
        }
        return map
    }

    private suspend fun handleIncomingConnection(
        client: Socket,
        onSessionReceived: (List<String>, Boolean, Boolean, String) -> Unit
    ) {
        runCatching { client.receiveBufferSize = SOCKET_BUF_BYTES }
        runCatching { client.sendBufferSize = SOCKET_BUF_BYTES }
        runCatching { client.tcpNoDelay = true }
        client.soTimeout = SOCKET_READ_TIMEOUT_MS

        val inp = DataInputStream(BufferedInputStream(client.getInputStream(), STREAM_BUF_BYTES))
        val out = DataOutputStream(BufferedOutputStream(client.getOutputStream(), STREAM_BUF_BYTES))

        val magicBuf = ByteArray(8)
        inp.readFully(magicBuf)

        when {
            magicBuf.contentEquals(MAGIC_LIST_BACKUPS) -> {
                val localBackups = ssaidBackupManager.listAvailableBackups()
                val arr = JSONArray()
                for (bk in localBackups) {
                    arr.put(
                        JSONObject().apply {
                            put("packageName", bk.packageName)
                            put("label", bk.label)
                            put("versionName", bk.versionName)
                            put("versionCode", bk.versionCode)
                            put("ssaid", bk.ssaid.orEmpty())
                            put("backedUpAtMs", bk.backedUpAtMs)
                            put("totalBytes", bk.totalBytes)
                            put("apkCount", bk.apkCount)
                            put("hasApk", bk.hasApk)
                            put("hasUserData", bk.hasUserData)
                            put("hasDeData", bk.hasDeData)
                            put("hasExternalData", bk.hasExternalData)
                            put("hasObb", bk.hasObb)
                            put("hasExternalMedia", bk.hasExternalMedia)
                        }
                    )
                }
                val bytes = arr.toString().toByteArray(Charsets.UTF_8)
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            }

            magicBuf.contentEquals(MAGIC_PULL_BACKUPS) -> {
                val requesterAlias = inp.readUTF()
                val count = inp.readInt().coerceIn(0, 500)
                val requestedPkgs = LinkedHashSet<String>()
                repeat(count) {
                    requestedPkgs.add(sanitizePackageName(inp.readUTF()))
                }
                val available = ssaidBackupManager.listAvailableBackups()
                val matched = available.filter { requestedPkgs.contains(it.packageName) }
                val expectedBytes = matched.sumOf { it.totalBytes.coerceAtLeast(0L) }

                val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
                val bytesSent = AtomicLong(0L)
                var lastSpeedMarkMs = SystemClock.elapsedRealtime()
                var lastSpeedMarkBytes = 0L

                fun reportTx(delta: Long) {
                    val nowTotal = bytesSent.addAndGet(delta)
                    val nowMs = SystemClock.elapsedRealtime()
                    val dt = nowMs - lastSpeedMarkMs
                    if (dt >= 350L) {
                        val bps = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                        lastSpeedMarkMs = nowMs
                        lastSpeedMarkBytes = nowTotal
                        _state.update { it.copy(bytesTransferred = nowTotal, bytesPerSecond = bps) }
                    }
                }

                _state.update {
                    it.copy(
                        isRunning = true,
                        isSending = true,
                        peerLabel = requesterAlias,
                        totalApps = matched.size,
                        completedApps = 0,
                        bytesTransferred = 0L,
                        expectedTotalBytes = expectedBytes,
                        bytesPerSecond = 0L,
                        lastError = null,
                        currentStage = "Serving ${matched.size} backup(s) to $requesterAlias...",
                        recentLogs = listOf("Serving ${matched.size} saved backup(s) to $requesterAlias")
                    )
                }
                try {
                    val served = streamSavedBackupListOverSocket(
                        out = out,
                        inp = inp,
                        senderAlias = NetworkUtils.getDeviceModel(),
                        backups = matched,
                        autoRestore = true,
                        deleteAfterRestore = false,
                        expectedBytes = expectedBytes,
                        reportBytes = ::reportTx
                    )
                    val summary = "Served $served backup(s) (${NetworkUtils.formatBytes(bytesSent.get())}) to $requesterAlias"
                    _state.update {
                        it.copy(
                            isRunning = false,
                            isSending = false,
                            completedApps = served,
                            bytesTransferred = bytesSent.get(),
                            bytesPerSecond = 0L,
                            currentStage = summary,
                            lastSummary = summary
                        )
                    }
                } finally {
                    runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
                }
            }

            magicBuf.contentEquals(MAGIC_WORKER_V4) -> {
                handleIncomingV4WorkerSocket(inp, out)
            }

            magicBuf.contentEquals(MAGIC_PUSH_V1) ||
                magicBuf.contentEquals(MAGIC_PUSH_V2) ||
                magicBuf.contentEquals(MAGIC_PUSH_V3) ||
                magicBuf.contentEquals(MAGIC_PUSH_V4) -> {
                val isV4 = magicBuf.contentEquals(MAGIC_PUSH_V4)
                val isV3 = isV4 || magicBuf.contentEquals(MAGIC_PUSH_V3)
                val isV2 = isV3 || magicBuf.contentEquals(MAGIC_PUSH_V2)
                val sessionId = if (isV4) inp.readUTF() else null
                if (isV4) {
                    runCatching { rootManager.applyReceiverDualPathSymmetry() }
                }
                val (receivedPackages, autoRestore, deleteAfterRestore, senderAlias) =
                    receiveIncomingAppStreamBody(
                        inp = inp,
                        out = out,
                        isV2 = isV2,
                        isV3 = isV3,
                        v4SessionId = sessionId,
                        autoRestoreOverride = null
                    )
                if (receivedPackages.isNotEmpty()) {
                    onSessionReceived(receivedPackages, autoRestore, deleteAfterRestore, senderAlias)
                }
            }
        }
    }

    private suspend fun handleIncomingV4WorkerSocket(
        inp: DataInputStream,
        out: DataOutputStream
    ) {
        val sessionId = inp.readUTF()
        val session = activeV4Sessions[sessionId]
        if (session == null) {
            out.writeByte(0)
            out.flush()
            return
        }
        out.writeByte(ACK_SESSION_READY_V5)
        out.flush()

        val wBuf = ByteArray(PIPE_CHUNK_BYTES)
        while (true) {
            val frame = try {
                inp.readUnsignedByte()
            } catch (_: Exception) {
                break
            }
            if (frame == FRAME_WORKER_END) break

            when (frame) {
                FRAME_WORKER_BATCH -> {
                    val pkg = sanitizePackageName(inp.readUTF())
                    val mirrorSubdir = inp.readUTF().trim()
                    if (!ALLOWED_MIRROR_SUBDIRS.contains(mirrorSubdir)) break

                    val pkgRoot = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$pkg"
                    val mirrorDir = "$pkgRoot/$mirrorSubdir"
                    val mirrorQ = rootManager.shellQuote(mirrorDir)
                    val baseSection = MIRROR_TO_TAR_MAP.firstOrNull { it.first == mirrorSubdir }?.second
                    val legacyCleanup = if (baseSection != null) {
                        "rm -f ${rootManager.shellQuote("$pkgRoot/$baseSection.tar")} ${rootManager.shellQuote("$pkgRoot/$baseSection.tar.gz")} >/dev/null 2>&1 || true;"
                    } else ""

                    val firstChunkLen = inp.readInt()
                    if (firstChunkLen > 0) {
                        val proc = rootManager.buildRootProcess(
                            "$legacyCleanup mkdir -p $mirrorQ && tar -xf - -C $mirrorQ"
                        ).start()
                        try {
                            BufferedOutputStream(proc.outputStream, STREAM_BUF_BYTES).use { tarOut ->
                                var chunkLen = firstChunkLen
                                while (chunkLen > 0) {
                                    var remaining = chunkLen
                                    while (remaining > 0) {
                                        val toRead = minOf(remaining, wBuf.size)
                                        val n = inp.read(wBuf, 0, toRead)
                                        if (n <= 0) throw IllegalStateException("Worker closed mid-batch $mirrorSubdir")
                                        tarOut.write(wBuf, 0, n)
                                        remaining -= n
                                        session.onBytesReceived(n.toLong())
                                    }
                                    chunkLen = inp.readInt()
                                }
                                tarOut.flush()
                            }
                            val exitCode = proc.waitFor()
                            if (exitCode != 0) {
                                throw IllegalStateException("Worker tar extraction failed for $mirrorSubdir (exit $exitCode)")
                            }
                        } finally {
                            runCatching { proc.destroy() }
                        }
                    }
                    out.writeByte(ACK_BATCH_OK)
                    out.flush()
                }

                FRAME_WORKER_DIRECT_FILES -> {
                    val pkg = sanitizePackageName(inp.readUTF())
                    val mirrorSubdir = inp.readUTF().trim()
                    if (!ALLOWED_MIRROR_SUBDIRS.contains(mirrorSubdir)) break
                    val mirrorRootPath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$pkg/$mirrorSubdir"
                    val mirrorEmulatedDir = File("${RootAppSsaidBackupManager.APP_BACKUPS_SDCARD_PATH}/$pkg/$mirrorSubdir")
                    receiveDirectFileBatchFromStream(
                        inp = inp,
                        copyBuf = wBuf,
                        mirrorEmulatedDir = mirrorEmulatedDir,
                        mirrorRootPath = mirrorRootPath,
                        onBytes = session.onBytesReceived
                    )
                    out.writeByte(ACK_BATCH_OK)
                    out.flush()
                }

                FRAME_WORKER_FILE_CHUNK -> {
                    val pkg = sanitizePackageName(inp.readUTF())
                    val mirrorSubdir = inp.readUTF().trim()
                    if (!ALLOWED_MIRROR_SUBDIRS.contains(mirrorSubdir)) break
                    val relPath = inp.readUTF().trimStart('/')
                    require(relPath.isNotEmpty() && !relPath.contains("..")) { "Invalid chunk path: $relPath" }
                    val totalSize = inp.readLong().coerceAtLeast(0L)
                    val mtimeSec = inp.readLong()
                    val offset = inp.readLong().coerceAtLeast(0L)
                    val chunkLen = inp.readLong().coerceAtLeast(0L)

                    val mirrorRootPath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$pkg/$mirrorSubdir"
                    val mirrorEmulatedDir = File("${RootAppSsaidBackupManager.APP_BACKUPS_SDCARD_PATH}/$pkg/$mirrorSubdir")
                    receiveFileChunkStripeFromStream(
                        inp = inp,
                        copyBuf = wBuf,
                        mirrorEmulatedDir = mirrorEmulatedDir,
                        mirrorRootPath = mirrorRootPath,
                        relPath = relPath,
                        totalSize = totalSize,
                        mtimeSec = mtimeSec,
                        offset = offset,
                        chunkLen = chunkLen,
                        onBytes = session.onBytesReceived
                    )
                    out.writeByte(ACK_BATCH_OK)
                    out.flush()
                }

                else -> break
            }
        }
    }

    private suspend fun receiveDirectFileBatchFromStream(
        inp: DataInputStream,
        copyBuf: ByteArray,
        mirrorEmulatedDir: File,
        mirrorRootPath: String,
        onBytes: (Long) -> Unit
    ) {
        val rootMtimeFixes = ArrayList<Pair<String, Long>>()
        while (true) {
            val relLen = inp.readInt()
            if (relLen <= 0) break
            require(relLen <= 8192) { "Invalid direct file path length: $relLen" }
            val relBytes = ByteArray(relLen)
            inp.readFully(relBytes)
            val relPath = String(relBytes, Charsets.UTF_8).trimStart('/')
            require(relPath.isNotEmpty() && !relPath.contains("..")) { "Invalid direct file path: $relPath" }
            val mtimeSec = inp.readLong()
            val fileSize = inp.readLong().coerceAtLeast(0L)

            openDirectOrRootOutput(mirrorEmulatedDir, mirrorRootPath, relPath) { targetOut ->
                var remaining = fileSize
                while (remaining > 0L) {
                    val toRead = minOf(remaining, copyBuf.size.toLong()).toInt()
                    val n = inp.read(copyBuf, 0, toRead)
                    if (n <= 0) throw IllegalStateException("Stream closed mid-file $relPath")
                    targetOut.write(copyBuf, 0, n)
                    remaining -= n
                    onBytes(n.toLong())
                }
            }
            if (mtimeSec > 0L) {
                val applied = runCatching { File(mirrorEmulatedDir, relPath).setLastModified(mtimeSec * 1000L) }.getOrDefault(false)
                if (!applied) {
                    rootMtimeFixes.add("${mirrorRootPath.trimEnd('/')}/$relPath" to mtimeSec)
                }
            }
        }
        if (rootMtimeFixes.isNotEmpty()) {
            val scriptFile = File(context.cacheDir, "lp_app_mt_${android.os.Process.myPid()}_${System.nanoTime()}.sh")
            try {
                scriptFile.bufferedWriter(Charsets.UTF_8).use { w ->
                    for ((fullPath, mt) in rootMtimeFixes) {
                        w.write("touch -d \"@$mt\" ${rootManager.shellQuote(fullPath)} 2>/dev/null || true\n")
                    }
                }
                scriptFile.setReadable(true, false)
                rootManager.runRootCommand("sh ${rootManager.shellQuote(scriptFile.absolutePath)}", timeoutSeconds = 45)
            } finally {
                runCatching { scriptFile.delete() }
            }
        }
    }

    private suspend fun receiveFileChunkStripeFromStream(
        inp: DataInputStream,
        copyBuf: ByteArray,
        mirrorEmulatedDir: File,
        mirrorRootPath: String,
        relPath: String,
        totalSize: Long,
        mtimeSec: Long,
        offset: Long,
        chunkLen: Long,
        onBytes: (Long) -> Unit
    ) {
        val targetFile = File(mirrorEmulatedDir, relPath)
        val openedRaf = runCatching {
            synchronized(chunkInitLock) {
                targetFile.parentFile?.let { p -> if (!p.exists()) p.mkdirs() }
                RandomAccessFile(targetFile, "rw").also { raf ->
                    if (raf.length() != totalSize) {
                        runCatching { raf.setLength(totalSize) }
                    }
                }
            }
        }.getOrNull()

        if (openedRaf != null) {
            openedRaf.use { raf ->
                raf.seek(offset)
                var remaining = chunkLen
                while (remaining > 0L) {
                    val toRead = minOf(remaining, copyBuf.size.toLong()).toInt()
                    val n = inp.read(copyBuf, 0, toRead)
                    if (n <= 0) throw IllegalStateException("Stream closed mid-chunk $relPath")
                    raf.write(copyBuf, 0, n)
                    remaining -= n
                    onBytes(n.toLong())
                }
            }
            if (mtimeSec > 0L && offset + chunkLen >= totalSize) {
                val applied = runCatching { targetFile.setLastModified(mtimeSec * 1000L) }.getOrDefault(false)
                if (!applied) {
                    val fullRootPath = "${mirrorRootPath.trimEnd('/')}/$relPath"
                    rootManager.runRootCommand("touch -d \"@$mtimeSec\" ${rootManager.shellQuote(fullRootPath)} 2>/dev/null || true", timeoutSeconds = 6)
                }
            }
            return
        }

        // Root dd fallback if emulated path isn't directly writable
        val fullRootPath = "${mirrorRootPath.trimEnd('/')}/$relPath"
        val parentRoot = fullRootPath.substringBeforeLast('/')
        val blockSize = when {
            offset % 65536L == 0L -> 65536L
            offset % 4096L == 0L -> 4096L
            else -> 1L
        }
        val seekBlocks = offset / blockSize
        val ddCmd = "mkdir -p ${rootManager.shellQuote(parentRoot)} && dd of=${rootManager.shellQuote(fullRootPath)} bs=$blockSize seek=$seekBlocks conv=notrunc 2>/dev/null"
        val proc = rootManager.buildRootProcess(ddCmd).start()
        try {
            BufferedOutputStream(proc.outputStream, STREAM_BUF_BYTES).use { out ->
                var remaining = chunkLen
                while (remaining > 0L) {
                    val toRead = minOf(remaining, copyBuf.size.toLong()).toInt()
                    val n = inp.read(copyBuf, 0, toRead)
                    if (n <= 0) throw IllegalStateException("Stream closed mid-root-chunk $relPath")
                    out.write(copyBuf, 0, n)
                    remaining -= n
                    onBytes(n.toLong())
                }
                out.flush()
            }
            val exitCode = proc.waitFor()
            if (exitCode != 0) {
                throw IllegalStateException("Root chunk write failed for $relPath (exit $exitCode)")
            }
            if (mtimeSec > 0L && offset + chunkLen >= totalSize) {
                rootManager.runRootCommand("touch -d \"@$mtimeSec\" ${rootManager.shellQuote(fullRootPath)} 2>/dev/null || true", timeoutSeconds = 6)
            }
        } finally {
            runCatching { proc.destroy() }
        }
    }

    private data class ReceiveResult(
        val receivedPackages: List<String>,
        val autoRestore: Boolean,
        val deleteAfterRestore: Boolean,
        val senderAlias: String
    )

    private suspend fun receiveIncomingAppStreamBody(
        inp: DataInputStream,
        out: DataOutputStream,
        isV2: Boolean,
        isV3: Boolean = false,
        v4SessionId: String? = null,
        autoRestoreOverride: Boolean?
    ): ReceiveResult {
        val senderAlias = inp.readUTF()
        val appCount = inp.readInt().coerceIn(0, 500)
        val wireAutoRestore = inp.readBoolean()
        val deleteAfterRestore = if (isV2) inp.readBoolean() else false
        val expectedBytes = inp.readLong().coerceAtLeast(0L)
        val autoRestore = autoRestoreOverride ?: wireAutoRestore

        val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
        val bytesReceived = AtomicLong(0L)
        var lastSpeedMarkMs = SystemClock.elapsedRealtime()
        var lastSpeedMarkBytes = 0L
        val rxSpeedLock = Any()

        fun reportRxBytes(delta: Long) {
            if (delta <= 0L) return
            val nowTotal = bytesReceived.addAndGet(delta)
            val nowMs = SystemClock.elapsedRealtime()
            var bpsToPublish: Long? = null
            synchronized(rxSpeedLock) {
                val dt = nowMs - lastSpeedMarkMs
                if (dt >= 350L) {
                    bpsToPublish = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                    lastSpeedMarkMs = nowMs
                    lastSpeedMarkBytes = nowTotal
                }
            }
            bpsToPublish?.let { bps ->
                _state.update {
                    it.copy(bytesTransferred = nowTotal, bytesPerSecond = bps)
                }
            }
        }

        _state.update {
            it.copy(
                isRunning = true,
                isSending = false,
                peerLabel = senderAlias,
                totalApps = appCount,
                completedApps = 0,
                bytesTransferred = 0L,
                expectedTotalBytes = expectedBytes,
                bytesPerSecond = 0L,
                lastError = null,
                currentStage = "Receiving $appCount app(s) from $senderAlias...",
                recentLogs = listOf("Receiving $appCount app backup(s) from $senderAlias" + if (isV3) " (Turbo Zero-Fork)" else "")
            )
        }

        val receivedPackages = mutableListOf<String>()
        val copyBuf = ByteArray(PIPE_CHUNK_BYTES)

        var currentPkg = ""
        var currentLabel = ""
        var currentStagingRootPath = ""
        var currentStagingEmulatedDir: File? = null

        try {
            rootManager.runRootCommand(
                "mkdir -p ${rootManager.shellQuote(RootAppSsaidBackupManager.APP_BACKUPS_ROOT)} && chmod 0777 ${rootManager.shellQuote(RootAppSsaidBackupManager.APP_BACKUPS_ROOT)}",
                timeoutSeconds = 8
            )
            if (v4SessionId != null) {
                activeV4Sessions[v4SessionId] = V4ReceiveSession(v4SessionId, ::reportRxBytes)
                out.writeByte(ACK_SESSION_READY_V5)
                out.flush()
            }

            while (true) {
                val frameType = inp.readUnsignedByte()
                when (frameType) {
                    FRAME_DELTA_QUERY -> {
                        val rawPkg = inp.readUTF()
                        val pkg = sanitizePackageName(rawPkg)
                        val pkgDir = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$pkg"
                        val pkgQ = rootManager.shellQuote(pkgDir)
                        _state.update { it.copy(currentStage = "Scanning existing backup for $pkg (Delta Sync)...") }

                        val probeScript = """
                            VC=0
                            if [ -f $pkgQ/manifest.json ]; then
                                VC=${'$'}(grep -m1 '"versionCode"' $pkgQ/manifest.json 2>/dev/null | sed 's/[^0-9]//g')
                            fi
                            echo "VC|${'$'}{VC:-0}"
                            if [ -d $pkgQ/apks ]; then
                                for ap in $pkgQ/apks/*.apk; do
                                    [ -f "${'$'}ap" ] || continue
                                    SZ=${'$'}(stat -c '%s' "${'$'}ap" 2>/dev/null || wc -c < "${'$'}ap")
                                    echo "APK|${'$'}(basename "${'$'}ap")|${'$'}{SZ:-0}"
                                done
                            fi
                            if [ -d $pkgQ ]; then
                                cd $pkgQ && for m in mirror_data mirror_data_de mirror_ext_data mirror_obb mirror_ext_media; do
                                    if [ -d "${'$'}m" ]; then
                                        find "${'$'}m" -type f ! -name '*.lp_part' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
                                    fi
                                done
                            fi
                        """.trimIndent()
                        val probeRes = rootManager.runRootCommand(probeScript, timeoutSeconds = 600)
                        var existingVc = 0L
                        val existingApks = mutableListOf<Pair<String, Long>>()
                        val idxSb = StringBuilder()
                        probeRes.stdout.lineSequence().forEach { line ->
                            when {
                                line.startsWith("VC|") -> {
                                    existingVc = line.removePrefix("VC|").trim().toLongOrNull() ?: 0L
                                }
                                line.startsWith("APK|") -> {
                                    val p = line.split('|')
                                    val name = p.getOrNull(1)?.trim().orEmpty()
                                    val sz = p.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L
                                    if (name.isNotEmpty() && sz > 0L) existingApks.add(name to sz)
                                }
                                line.contains('|') -> {
                                    idxSb.append(line).append('\n')
                                }
                            }
                        }
                        val compressedIdx = compressDeltaIndex(idxSb.toString())
                        out.writeLong(existingVc)
                        out.writeInt(existingApks.size)
                        for ((name, sz) in existingApks) {
                            out.writeUTF(name)
                            out.writeLong(sz)
                        }
                        out.writeInt(compressedIdx.size)
                        if (compressedIdx.isNotEmpty()) out.write(compressedIdx)
                        out.flush()
                    }

                    FRAME_APP_BEGIN -> {
                        val rawPkg = inp.readUTF()
                        val pkg = sanitizePackageName(rawPkg)
                        currentPkg = pkg
                        currentLabel = inp.readUTF()
                        inp.readUTF() // versionName
                        inp.readLong() // versionCode
                        inp.readUTF() // ssaid
                        inp.readBoolean() // includeApk
                        inp.readBoolean() // includeUserData
                        inp.readBoolean() // includeExtAndroid
                        inp.readBoolean() // includeSsaid

                        if (isV3) {
                            // In-place incremental update: preserve existing unchanged files for Delta Sync!
                            currentStagingRootPath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$pkg"
                            currentStagingEmulatedDir = File("${RootAppSsaidBackupManager.APP_BACKUPS_SDCARD_PATH}/$pkg")
                            val targetQ = rootManager.shellQuote(currentStagingRootPath)
                            rootManager.runRootCommand(
                                "mkdir -p $targetQ/apks && chmod 0777 $targetQ $targetQ/apks >/dev/null 2>&1 || true",
                                timeoutSeconds = 10
                            )
                        } else {
                            currentStagingRootPath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$pkg.staging"
                            currentStagingEmulatedDir = File("${RootAppSsaidBackupManager.APP_BACKUPS_SDCARD_PATH}/$pkg.staging")
                            val stagingQ = rootManager.shellQuote(currentStagingRootPath)
                            rootManager.runRootCommand(
                                "rm -rf $stagingQ && mkdir -p $stagingQ/apks && chmod -R 0777 $stagingQ",
                                timeoutSeconds = 10
                            )
                        }
                        _state.update {
                            it.copy(
                                currentAppName = currentLabel,
                                currentStage = "Receiving $currentLabel from $senderAlias..."
                            )
                        }
                        appendLog("Receiving $currentLabel ($pkg)...")
                    }

                    FRAME_CLEAR_APKS -> {
                        val apksQ = rootManager.shellQuote("$currentStagingRootPath/apks")
                        rootManager.runRootCommand(
                            "rm -rf $apksQ && mkdir -p $apksQ && chmod 0777 $apksQ >/dev/null 2>&1 || true",
                            timeoutSeconds = 8
                        )
                    }

                    FRAME_APK_FILE -> {
                        val apkName = sanitizeFileName(inp.readUTF())
                        val apkSize = inp.readLong().coerceAtLeast(0L)
                        val relPath = "apks/$apkName"
                        openDirectOrRootOutput(currentStagingEmulatedDir, currentStagingRootPath, relPath) { targetOut ->
                            var remaining = apkSize
                            while (remaining > 0L) {
                                val toRead = minOf(remaining, copyBuf.size.toLong()).toInt()
                                val n = inp.read(copyBuf, 0, toRead)
                                if (n <= 0) throw IllegalStateException("Stream closed mid-APK $apkName")
                                targetOut.write(copyBuf, 0, n)
                                remaining -= n
                                reportRxBytes(n.toLong())
                            }
                        }
                    }

                    FRAME_TAR_STREAM -> {
                        val archiveName = sanitizeFileName(inp.readUTF())
                        // Remove conflicting archive/mirror formats so restore always uses the newly streamed payload
                        val conflictingCleanup = when (archiveName) {
                            "data.tar" -> listOf("data.tar.gz", "mirror_data")
                            "data.tar.gz" -> listOf("data.tar", "mirror_data")
                            "data_de.tar" -> listOf("data_de.tar.gz", "mirror_data_de")
                            "data_de.tar.gz" -> listOf("data_de.tar", "mirror_data_de")
                            "ext_data.tar" -> listOf("ext_data.tar.gz", "mirror_ext_data")
                            "ext_data.tar.gz" -> listOf("ext_data.tar", "mirror_ext_data")
                            "obb.tar" -> listOf("obb.tar.gz", "mirror_obb")
                            "obb.tar.gz" -> listOf("obb.tar", "mirror_obb")
                            "ext_media.tar" -> listOf("ext_media.tar.gz", "mirror_ext_media")
                            "ext_media.tar.gz" -> listOf("ext_media.tar", "mirror_ext_media")
                            else -> emptyList()
                        }
                        if (conflictingCleanup.isNotEmpty()) {
                            val rmTargets = conflictingCleanup.joinToString(" ") {
                                rootManager.shellQuote("$currentStagingRootPath/$it")
                            }
                            runCatching {
                                rootManager.runRootCommand("rm -rf $rmTargets >/dev/null 2>&1 || true", timeoutSeconds = 10)
                            }
                        }
                        _state.update { it.copy(currentStage = "$currentLabel • Writing $archiveName...") }
                        openDirectOrRootOutput(currentStagingEmulatedDir, currentStagingRootPath, archiveName) { targetOut ->
                            while (true) {
                                val chunkLen = inp.readInt()
                                if (chunkLen <= 0) break
                                var remaining = chunkLen
                                while (remaining > 0) {
                                    val toRead = minOf(remaining, copyBuf.size)
                                    val n = inp.read(copyBuf, 0, toRead)
                                    if (n <= 0) throw IllegalStateException("Stream closed mid-archive $archiveName")
                                    targetOut.write(copyBuf, 0, n)
                                    remaining -= n
                                    reportRxBytes(n.toLong())
                                }
                            }
                        }
                    }

                    FRAME_MIRROR_TAR_BATCH -> {
                        val mirrorSubdir = inp.readUTF().trim()
                        require(ALLOWED_MIRROR_SUBDIRS.contains(mirrorSubdir)) { "Invalid mirror subdir: $mirrorSubdir" }
                        val mirrorDir = "$currentStagingRootPath/$mirrorSubdir"
                        val mirrorQ = rootManager.shellQuote(mirrorDir)
                        val baseSection = MIRROR_TO_TAR_MAP.firstOrNull { it.first == mirrorSubdir }?.second
                        val legacyCleanup = if (baseSection != null) {
                            "rm -f ${rootManager.shellQuote("$currentStagingRootPath/$baseSection.tar")} ${rootManager.shellQuote("$currentStagingRootPath/$baseSection.tar.gz")} >/dev/null 2>&1 || true;"
                        } else ""

                        _state.update { it.copy(currentStage = "$currentLabel • Extracting ($mirrorSubdir)...") }
                        val proc = rootManager.buildRootProcess(
                            "$legacyCleanup mkdir -p $mirrorQ && tar -xf - -C $mirrorQ"
                        ).start()
                        try {
                            BufferedOutputStream(proc.outputStream, STREAM_BUF_BYTES).use { tarOut ->
                                while (true) {
                                    val chunkLen = inp.readInt()
                                    if (chunkLen <= 0) break
                                    var remaining = chunkLen
                                    while (remaining > 0) {
                                        val toRead = minOf(remaining, copyBuf.size)
                                        val n = inp.read(copyBuf, 0, toRead)
                                        if (n <= 0) throw IllegalStateException("Stream closed mid-delta $mirrorSubdir")
                                        tarOut.write(copyBuf, 0, n)
                                        remaining -= n
                                        reportRxBytes(n.toLong())
                                    }
                                }
                                tarOut.flush()
                            }
                            val exitCode = proc.waitFor()
                            if (exitCode != 0) {
                                throw IllegalStateException("Tar extraction failed for $mirrorSubdir (exit $exitCode)")
                            }
                        } finally {
                            runCatching { proc.destroy() }
                        }
                    }

                    FRAME_DIRECT_FILES -> {
                        val mirrorSubdir = inp.readUTF().trim()
                        require(ALLOWED_MIRROR_SUBDIRS.contains(mirrorSubdir)) { "Invalid mirror subdir: $mirrorSubdir" }
                        val baseSection = MIRROR_TO_TAR_MAP.firstOrNull { it.first == mirrorSubdir }?.second
                        if (baseSection != null) {
                            val staleTarQ = rootManager.shellQuote("$currentStagingRootPath/$baseSection.tar")
                            val staleGzQ = rootManager.shellQuote("$currentStagingRootPath/$baseSection.tar.gz")
                            runCatching {
                                rootManager.runRootCommand("rm -f $staleTarQ $staleGzQ >/dev/null 2>&1 || true", timeoutSeconds = 8)
                            }
                        }
                        val mirrorDir = "$currentStagingRootPath/$mirrorSubdir"
                        val stagingEmulated = currentStagingEmulatedDir
                            ?: File("${RootAppSsaidBackupManager.APP_BACKUPS_SDCARD_PATH}/$currentPkg")
                        val mirrorEmulatedDir = File(stagingEmulated, mirrorSubdir)
                        _state.update { it.copy(currentStage = "$currentLabel • Writing ($mirrorSubdir)...") }
                        receiveDirectFileBatchFromStream(
                            inp = inp,
                            copyBuf = copyBuf,
                            mirrorEmulatedDir = mirrorEmulatedDir,
                            mirrorRootPath = mirrorDir,
                            onBytes = ::reportRxBytes
                        )
                    }

                    FRAME_APP_COMMIT, FRAME_APP_COMMIT_LARGE -> {
                        val manifestJson = if (frameType == FRAME_APP_COMMIT_LARGE) {
                            val jsonLen = inp.readInt().coerceIn(0, 16 * 1024 * 1024)
                            val bytes = ByteArray(jsonLen)
                            if (jsonLen > 0) inp.readFully(bytes)
                            String(bytes, Charsets.UTF_8)
                        } else {
                            inp.readUTF()
                        }
                        val ssaidVal = inp.readUTF()
                        inp.readInt() // apkCount

                        openDirectOrRootOutput(currentStagingEmulatedDir, currentStagingRootPath, "manifest.json") { targetOut ->
                            targetOut.write(manifestJson.toByteArray(Charsets.UTF_8))
                        }
                        if (ssaidVal.isNotBlank()) {
                            openDirectOrRootOutput(currentStagingEmulatedDir, currentStagingRootPath, "ssaid.txt") { targetOut ->
                                targetOut.write((ssaidVal + "\n").toByteArray(Charsets.UTF_8))
                            }
                        }
                        runCatching {
                            val obj = JSONObject(manifestJson)
                            obj.optJSONArray("runtimePermissions")?.let { arr ->
                                val lines = (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() }
                                if (lines.isNotEmpty()) {
                                    openDirectOrRootOutput(currentStagingEmulatedDir, currentStagingRootPath, "permissions.txt") { targetOut ->
                                        targetOut.write((lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                                    }
                                }
                            }
                            obj.optJSONArray("appOps")?.let { arr ->
                                val lines = (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() }
                                if (lines.isNotEmpty()) {
                                    openDirectOrRootOutput(currentStagingEmulatedDir, currentStagingRootPath, "appops.txt") { targetOut ->
                                        targetOut.write((lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                                    }
                                }
                            }
                        }

                        val finalRootPath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$currentPkg"
                        val stagingQ = rootManager.shellQuote(currentStagingRootPath)
                        val finalQ = rootManager.shellQuote(finalRootPath)
                        if (!isV3) {
                            rootManager.runRootCommand(
                                "rm -rf $finalQ && mv $stagingQ $finalQ",
                                timeoutSeconds = 20
                            )
                        }

                        receivedPackages.add(currentPkg)
                        out.writeByte(ACK_APP_OK)
                        out.flush()

                        _state.update {
                            it.copy(
                                completedApps = receivedPackages.size,
                                bytesTransferred = bytesReceived.get()
                            )
                        }
                        appendLog("✓ Saved $currentLabel in /LocalPulse/AppBackups/$currentPkg")
                    }

                    FRAME_SESSION_END -> {
                        // Single deferred ownership/SELinux fix on user-visible files & external dirs (without clobbering private mirror_data POSIX bits!)
                        if (receivedPackages.isNotEmpty()) {
                            val fixCmd = receivedPackages.joinToString("\n") { p ->
                                val basePath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$p"
                                val pq = rootManager.shellQuote(basePath)
                                buildString {
                                    append("chown 1023:1023 $pq >/dev/null 2>&1 || true; ")
                                    append("chmod 2770 $pq >/dev/null 2>&1 || true; ")
                                    append("find $pq -maxdepth 1 -type f -exec chown 1023:1023 {} + -exec chmod 0660 {} + >/dev/null 2>&1 || true; ")
                                    for (sub in listOf("apks", "mirror_ext_data", "mirror_obb", "mirror_ext_media")) {
                                        val subQ = rootManager.shellQuote("$basePath/$sub")
                                        append("if [ -d $subQ ]; then ")
                                        append("chown -R 1023:1023 $subQ >/dev/null 2>&1 || true; ")
                                        append("find $subQ -type d -exec chmod 2770 {} + 2>/dev/null || true; ")
                                        append("find $subQ -type f -exec chmod 0660 {} + 2>/dev/null || true; ")
                                        append("fi; ")
                                    }
                                    append("restorecon -RF $pq >/dev/null 2>&1 || true")
                                }
                            }
                            runCatching { rootManager.runRootCommand(fixCmd, timeoutSeconds = 60) }
                        }
                        out.writeByte(ACK_SESSION_DONE)
                        out.flush()
                        break
                    }

                    else -> throw IllegalStateException("Unknown Direct App Stream frame: $frameType")
                }
            }

            val rxTotal = bytesReceived.get()
            val totalStr = NetworkUtils.formatBytes(rxTotal)
            val summary = "Received ${receivedPackages.size} app backup(s) ($totalStr) from $senderAlias" +
                if (autoRestore) " — starting Auto-Restore..." else " — ready in Restore tab"
            _state.update {
                it.copy(
                    isRunning = false,
                    isSending = false,
                    completedApps = receivedPackages.size,
                    bytesTransferred = rxTotal,
                    expectedTotalBytes = rxTotal,
                    bytesPerSecond = 0L,
                    currentStage = summary,
                    lastSummary = summary,
                    lastError = null
                )
            }
            return ReceiveResult(receivedPackages, autoRestore, deleteAfterRestore, senderAlias)
        } catch (e: Exception) {
            // Only remove temporary .staging folders on legacy V1/V2; keep V3 in-place mirror intact for instant Delta Sync resume!
            if (!isV3 && currentStagingRootPath.isNotBlank()) {
                runCatching {
                    rootManager.runRootCommand("rm -rf ${rootManager.shellQuote(currentStagingRootPath)}", timeoutSeconds = 8)
                }
            }
            throw e
        } finally {
            if (v4SessionId != null) {
                activeV4Sessions.remove(v4SessionId)
            }
            runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
        }
    }

    private suspend fun getFileSizeDirectOrRoot(file: File, rootPath: String): Long {
        if (file.isFile && file.canRead()) {
            return file.length().coerceAtLeast(0L)
        }
        val q = rootManager.shellQuote(rootPath)
        val res = rootManager.runRootCommand(
            "if [ -f $q ]; then stat -c '%s' $q 2>/dev/null || wc -c < $q; else echo 0; fi",
            timeoutSeconds = 6
        )
        return res.stdout.trim().lines().lastOrNull()?.trim()?.toLongOrNull() ?: 0L
    }

    private fun openDirectOrRootInput(file: File, rootPath: String): InputStream {
        return if (file.isFile && file.canRead()) {
            FileInputStream(file)
        } else {
            rootManager.openRootReadStream(rootPath)
        }
    }

    private fun copyExactBytesToOut(
        fis: InputStream,
        out: DataOutputStream,
        exactSize: Long,
        copyBuf: ByteArray,
        reportBytes: (Long) -> Unit
    ) {
        var remaining = exactSize
        while (remaining > 0L) {
            if (cancelled) throw CancellationException("Cancelled")
            val toRead = minOf(remaining, copyBuf.size.toLong()).toInt()
            val n = fis.read(copyBuf, 0, toRead)
            if (n <= 0) break
            out.write(copyBuf, 0, n)
            remaining -= n
            reportBytes(n.toLong())
        }
        if (remaining > 0L) {
            throw IllegalStateException("Unexpected EOF while streaming file bytes ($remaining bytes missing)")
        }
    }

    private inline fun openDirectOrRootOutput(
        stagingEmulatedDir: File?,
        stagingRootPath: String,
        relPath: String,
        block: (OutputStream) -> Unit
    ) {
        val emulatedTarget = stagingEmulatedDir?.let { File(it, relPath) }
        val directOpened = runCatching {
            if (emulatedTarget != null) {
                emulatedTarget.parentFile?.mkdirs()
                BufferedOutputStream(FileOutputStream(emulatedTarget), STREAM_BUF_BYTES)
            } else null
        }.getOrNull()

        if (directOpened != null) {
            directOpened.use { out ->
                block(out)
                out.flush()
            }
            return
        }

        val fullRootPath = "$stagingRootPath/$relPath"
        val parentRoot = fullRootPath.substringBeforeLast('/')
        val proc = rootManager.buildRootProcess(
            "mkdir -p ${rootManager.shellQuote(parentRoot)} && cat > ${rootManager.shellQuote(fullRootPath)}"
        ).start()
        try {
            BufferedOutputStream(proc.outputStream, STREAM_BUF_BYTES).use { out ->
                block(out)
                out.flush()
            }
            val exitCode = proc.waitFor()
            if (exitCode != 0) {
                val errTxt = runCatching { proc.errorStream.bufferedReader().readText().trim() }.getOrDefault("")
                throw java.io.IOException("Root write failed for $relPath (exit $exitCode${if (errTxt.isNotBlank()) ": $errTxt" else ""})")
            }
        } finally {
            runCatching { proc.destroy() }
        }
    }

    private fun sanitizePackageName(raw: String): String {
        val clean = raw.trim().replace(Regex("[^a-zA-Z0-9._-]"), "")
        require(clean.isNotBlank() && !clean.contains("..")) { "Invalid package name: $raw" }
        return clean
    }

    private fun sanitizeFileName(raw: String): String {
        val clean = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        require(clean.isNotBlank() && !clean.contains("..")) { "Invalid file name: $raw" }
        return clean
    }
}

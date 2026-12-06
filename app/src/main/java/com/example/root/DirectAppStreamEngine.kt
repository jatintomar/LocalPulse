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
            totalApps > 0 -> (completedApps.toFloat() / totalApps.toFloat()).toFloat().coerceIn(0f, 1f)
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
        private const val SOCKET_READ_TIMEOUT_MS = 120_000
        private const val DELTA_BATCH_MAX_FILES = 600
        private const val DELTA_BATCH_MAX_BYTES = 32L * 1024L * 1024L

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

        private const val ACK_APP_OK = 1
        private const val ACK_SESSION_DONE = 2
        private const val ACK_BATCH_OK = 3
        private const val ACK_SESSION_READY = 4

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
    @Volatile
    private var cancelled = false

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

    fun cancelActiveStream() {
        cancelled = true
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

            fun reportBytes(delta: Long) {
                val nowTotal = bytesTotal.addAndGet(delta)
                val nowMs = SystemClock.elapsedRealtime()
                val dt = nowMs - lastSpeedMarkMs
                if (dt >= 350L) {
                    val bps = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                    lastSpeedMarkMs = nowMs
                    lastSpeedMarkBytes = nowTotal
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

                // 1) Session Header (LPAPP04 — Incremental Delta Sync + Multi-Stream Dual-Path)
                out.write(MAGIC_PUSH_V4)
                out.writeUTF(sessionId)
                out.writeUTF(senderAlias.ifBlank { "LocalPulse Phone" })
                out.writeInt(apps.size)
                out.writeBoolean(autoRestoreOnReceiver)
                out.writeBoolean(deleteAfterRestoreOnReceiver)
                out.writeLong(expectedBytes)
                out.flush()

                val readyAck = inp.readUnsignedByte()
                if (readyAck == ACK_SESSION_READY) {
                    // Open parallel worker sockets across primary + optional secondary IP (USB + Wi-Fi!)
                    val workerTargets = if (cleanSecondaryIp.isNotEmpty()) {
                        listOf(
                            cleanIp to false,
                            cleanIp to false,
                            cleanSecondaryIp to true,
                            cleanSecondaryIp to true
                        )
                    } else {
                        listOf(cleanIp to false, cleanIp to false)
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
                            if (wAck == ACK_SESSION_READY) {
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
                val pathBadge = when {
                    secCount > 0 -> "Dual-Path Active: ${priCount}× Primary + ${secCount}× Secondary (${workers.size} parallel streams)"
                    workers.isNotEmpty() -> "Turbo Multi-Stream: ${workers.size}× parallel streams"
                    else -> "Single-Stream Delta Sync"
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

                    // 3) Delta-Sync /data/data, /data/user_de/0, Android/data, Android/obb, Android/media
                    //    Only new or modified files are streamed into mirror_<section>/ on Phone 2
                    //    (distributed across all Dual-Path worker sockets when multiple batches exist!).
                    if (options.includeUserData) {
                        val (s1, b1) = streamDirectoryDeltaMirrorOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            pkgName = pkg,
                            sourceDir = "/data/data/$pkg",
                            mirrorSubdir = "mirror_data",
                            excludes = listOf("cache", "code_cache", "lib", "no_backup"),
                            remoteFileMap = remoteFileMap,
                            stageLabel = "${app.label} • Delta-syncing /data/data...",
                            workers = workers,
                            onBytes = ::reportBytes
                        )
                        appSkippedFiles += s1
                        appSkippedBytes += b1

                        val (s2, b2) = streamDirectoryDeltaMirrorOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            pkgName = pkg,
                            sourceDir = "/data/user_de/0/$pkg",
                            mirrorSubdir = "mirror_data_de",
                            excludes = listOf("cache", "code_cache"),
                            remoteFileMap = remoteFileMap,
                            stageLabel = "${app.label} • Delta-syncing /data/user_de...",
                            workers = workers,
                            onBytes = ::reportBytes
                        )
                        appSkippedFiles += s2
                        appSkippedBytes += b2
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
                            stageLabel = "${app.label} • Delta-syncing Android/data...",
                            workers = workers,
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
                            stageLabel = "${app.label} • Delta-syncing Android/obb...",
                            workers = workers,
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
                            stageLabel = "${app.label} • Delta-syncing Android/media...",
                            workers = workers,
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

                    out.writeByte(FRAME_APP_COMMIT)
                    out.writeUTF(manifestJson)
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
            val apkNames: List<String> = if (apksEmulatedDir.isDirectory && apksEmulatedDir.canRead()) {
                apksEmulatedDir.listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }?.map { it.name }.orEmpty()
            } else {
                rootManager.runRootCommand(
                    "ls -1 ${rootManager.shellQuote("$rootDir/apks")} 2>/dev/null | grep '\\.apk$'",
                    timeoutSeconds = 8
                ).stdout.lineSequence().map { it.trim() }.filter { it.endsWith(".apk") }.toList()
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

            out.writeByte(FRAME_APP_COMMIT)
            out.writeUTF(manifestJson)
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
        val tarCmd = "tar -$tarFlags - $excludeArgs -C $dirQ . 2>/dev/null || tar -$tarFlags - -C $dirQ . 2>/dev/null"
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
     * Incremental Delta Sync streamer for App Backup tab (`LPAPP03`):
     * Compares every local file in [sourceDir] against Phone 2's existing [mirrorSubdir] index
     * (`remoteFileMap["$mirrorSubdir/$relPath"]`), skips unchanged files completely, and streams
     * ONLY new or modified files in raw `tar -cf - -T` batches into `/LocalPulse/AppBackups/<pkg>/<mirrorSubdir>/`.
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
        val scanRes = rootManager.runRootCommand(scanCmd, timeoutSeconds = 90)
        if (scanRes.stdout.isBlank()) return 0 to 0L

        val toTransfer = mutableListOf<Pair<String, Long>>()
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
                toTransfer.add(relPath to size)
            }
        }

        if (toTransfer.isEmpty()) {
            if (skippedCount > 0) {
                appendLog("$mirrorSubdir: 100% up-to-date (skipped $skippedCount unchanged, ${NetworkUtils.formatBytes(skippedBytes)})")
            }
            return skippedCount to skippedBytes
        }

        val transferBytes = toTransfer.sumOf { it.second }
        _state.update {
            it.copy(
                currentStage = "$stageLabel (${toTransfer.size} changed • ${NetworkUtils.formatBytes(transferBytes)})"
            )
        }
        if (skippedCount > 0) {
            appendLog("$mirrorSubdir: sending ${toTransfer.size} new/changed (${NetworkUtils.formatBytes(transferBytes)}), skipping $skippedCount unchanged (${NetworkUtils.formatBytes(skippedBytes)})")
        }

        // Partition changed files into batches for parallel streaming across USB + Wi-Fi workers
        val batches = mutableListOf<List<String>>()
        var curPaths = mutableListOf<String>()
        var curBytes = 0L
        for ((rel, sz) in toTransfer) {
            curPaths.add(rel)
            curBytes += sz
            if (curPaths.size >= DELTA_BATCH_MAX_FILES || curBytes >= DELTA_BATCH_MAX_BYTES) {
                batches.add(curPaths)
                curPaths = mutableListOf()
                curBytes = 0L
            }
        }
        if (curPaths.isNotEmpty()) batches.add(curPaths)

        // If we have parallel LPAPPW4 workers and multiple batches, stream them concurrently across USB + Wi-Fi!
        if (workers.isNotEmpty() && batches.size >= 2) {
            out.flush()
            val queue = ConcurrentLinkedQueue<Pair<Int, List<String>>>()
            batches.forEachIndexed { idx, list -> queue.add(idx to list) }
            val fallbackBatches = ConcurrentLinkedQueue<Pair<Int, List<String>>>()

            coroutineScope {
                workers.map { worker ->
                    async(Dispatchers.IO) {
                        val wBuf = ByteArray(PIPE_CHUNK_BYTES)
                        while (!cancelled) {
                            val item = queue.poll() ?: break
                            val (batchIdx, batchPaths) = item
                            val sentOk = runCatching {
                                sendSingleMirrorTarBatch(
                                    targetOut = worker.out,
                                    copyBuf = wBuf,
                                    dirQ = dirQ,
                                    batchIdx = batchIdx,
                                    batchPaths = batchPaths,
                                    isWorkerSocket = true,
                                    pkgName = pkgName,
                                    mirrorSubdir = mirrorSubdir,
                                    onBytes = onBytes
                                )
                                worker.out.flush()
                                val ack = worker.inp.readUnsignedByte()
                                ack == ACK_BATCH_OK
                            }.getOrDefault(false)
                            if (!sentOk) {
                                // Worker socket dropped (e.g., Wi-Fi blip) — re-queue for primary/fallback!
                                fallbackBatches.add(item)
                                break
                            }
                        }
                    }
                }.awaitAll()
            }

            // Drain any batches that fell back if a secondary worker disconnected
            while (true) {
                val fb = fallbackBatches.poll() ?: break
                sendSingleMirrorTarBatch(
                    targetOut = out,
                    copyBuf = copyBuf,
                    dirQ = dirQ,
                    batchIdx = fb.first,
                    batchPaths = fb.second,
                    isWorkerSocket = false,
                    pkgName = pkgName,
                    mirrorSubdir = mirrorSubdir,
                    onBytes = onBytes
                )
            }
            return skippedCount to skippedBytes
        }

        // Single-batch or single-socket path on the control stream
        for ((batchIdx, batchPaths) in batches.withIndex()) {
            sendSingleMirrorTarBatch(
                targetOut = out,
                copyBuf = copyBuf,
                dirQ = dirQ,
                batchIdx = batchIdx,
                batchPaths = batchPaths,
                isWorkerSocket = false,
                pkgName = pkgName,
                mirrorSubdir = mirrorSubdir,
                onBytes = onBytes
            )
        }
        return skippedCount to skippedBytes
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
    ) {
        if (cancelled) throw CancellationException("Cancelled")
        val listPath = "/data/local/tmp/lp_appdelta_${android.os.Process.myPid()}_${batchIdx}_${System.nanoTime()}.txt"
        val b64 = android.util.Base64.encodeToString(
            batchPaths.joinToString("\n").toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP
        )
        val tarCmd = """
            echo '$b64' | base64 -d > '$listPath'
            cd $dirQ && tar -cf - -T '$listPath' 2>/dev/null || true
            rm -f '$listPath'
        """.trimIndent()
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
        } finally {
            runCatching { process.waitFor() }
            runCatching { process.destroy() }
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
        out.writeByte(ACK_SESSION_READY)
        out.flush()

        val wBuf = ByteArray(PIPE_CHUNK_BYTES)
        while (true) {
            val frame = try {
                inp.readUnsignedByte()
            } catch (_: Exception) {
                break
            }
            if (frame == FRAME_WORKER_END) break
            if (frame != FRAME_WORKER_BATCH) break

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

            var firstChunkLen = inp.readInt()
            if (firstChunkLen > 0) {
                val proc = rootManager.buildRootProcess(
                    "$legacyCleanup mkdir -p $mirrorQ && tar -xpf - -C $mirrorQ 2>/dev/null || true"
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
                } finally {
                    runCatching { proc.waitFor() }
                    runCatching { proc.destroy() }
                }
            }
            out.writeByte(ACK_BATCH_OK)
            out.flush()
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

        fun reportRxBytes(delta: Long) {
            val nowTotal = bytesReceived.addAndGet(delta)
            val nowMs = SystemClock.elapsedRealtime()
            val dt = nowMs - lastSpeedMarkMs
            if (dt >= 350L) {
                val bps = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                lastSpeedMarkMs = nowMs
                lastSpeedMarkBytes = nowTotal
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
                recentLogs = listOf("Receiving $appCount app backup(s) from $senderAlias" + if (isV3) " (Delta Sync)" else "")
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
                out.writeByte(ACK_SESSION_READY)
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
                        val probeRes = rootManager.runRootCommand(probeScript, timeoutSeconds = 90)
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

                        _state.update { it.copy(currentStage = "$currentLabel • Extracting Delta Sync ($mirrorSubdir)...") }
                        val proc = rootManager.buildRootProcess(
                            "$legacyCleanup mkdir -p $mirrorQ && tar -xpf - -C $mirrorQ 2>/dev/null || true"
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
                        } finally {
                            runCatching { proc.waitFor() }
                            runCatching { proc.destroy() }
                        }
                    }

                    FRAME_APP_COMMIT -> {
                        val manifestJson = inp.readUTF()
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
                        val finalizeCmd = if (isV3) {
                            """
                            chown -R media_rw:media_rw $finalQ >/dev/null 2>&1 || true
                            restorecon -RF $finalQ >/dev/null 2>&1 || true
                            """.trimIndent()
                        } else {
                            """
                            rm -rf $finalQ
                            mv $stagingQ $finalQ
                            chown -R media_rw:media_rw $finalQ >/dev/null 2>&1 || true
                            restorecon -RF $finalQ >/dev/null 2>&1 || true
                            """.trimIndent()
                        }
                        rootManager.runRootCommand(finalizeCmd, timeoutSeconds = 20)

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
            val zeros = ByteArray(minOf(remaining, 64 * 1024L).toInt())
            while (remaining > 0L) {
                val pad = minOf(remaining, zeros.size.toLong()).toInt()
                out.write(zeros, 0, pad)
                remaining -= pad
            }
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
        } finally {
            runCatching { proc.waitFor() }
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

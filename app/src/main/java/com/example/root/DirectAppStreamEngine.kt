package com.example.root

import android.content.Context
import android.os.SystemClock
import com.example.network.NetworkUtils
import com.example.network.TlsCertManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.util.concurrent.atomic.AtomicLong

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
        private val MAGIC_LIST_BACKUPS = "LPLIST1\n".toByteArray(Charsets.US_ASCII)
        private val MAGIC_PULL_BACKUPS = "LPPULL1\n".toByteArray(Charsets.US_ASCII)

        private const val SOCKET_BUF_BYTES = 8 * 1024 * 1024
        private const val STREAM_BUF_BYTES = 2 * 1024 * 1024
        private const val PIPE_CHUNK_BYTES = 1 * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val SOCKET_READ_TIMEOUT_MS = 90_000

        private const val FRAME_APP_BEGIN = 1
        private const val FRAME_APK_FILE = 2
        private const val FRAME_TAR_STREAM = 3
        private const val FRAME_APP_COMMIT = 4
        private const val FRAME_SESSION_END = 5

        private const val ACK_APP_OK = 1
        private const val ACK_SESSION_DONE = 2

        private val SAVED_ARCHIVE_CANDIDATES = listOf(
            "data.tar.gz", "data.tar",
            "data_de.tar.gz", "data_de.tar",
            "ext_data.tar.gz", "ext_data.tar",
            "obb.tar.gz", "obb.tar",
            "ext_media.tar.gz", "ext_media.tar"
        )
    }

    private val _state = MutableStateFlow(DirectAppStreamState())
    val state: StateFlow<DirectAppStreamState> = _state.asStateFlow()

    private var receiverJob: Job? = null
    private var receiverSocket: ServerSocket? = null
    private var activeTransferJob: Job? = null
    private var activeClientSocket: Socket? = null
    @Volatile
    private var cancelled = false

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
        onFinished: (Boolean, String) -> Unit
    ) {
        val cleanIp = targetIp.trim()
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
                currentStage = "Connecting to $cleanIp:$DIRECT_APP_STREAM_PORT (Zero-Temp Stream)...",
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
            var streamedOkCount = 0
            try {
                val liveSsaidMap = if (options.includeSsaid) ssaidBackupManager.readAllAppSsaids() else emptyMap()

                socket = openPeerSocket(cleanIp)
                activeClientSocket = socket

                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), STREAM_BUF_BYTES))
                val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))

                // 1) Session Header (LPAPP02)
                out.write(MAGIC_PUSH_V2)
                out.writeUTF(senderAlias.ifBlank { "LocalPulse Phone" })
                out.writeInt(apps.size)
                out.writeBoolean(autoRestoreOnReceiver)
                out.writeBoolean(deleteAfterRestoreOnReceiver)
                out.writeLong(expectedBytes)
                out.flush()

                val copyBuf = ByteArray(PIPE_CHUNK_BYTES)

                for ((index, app) in apps.withIndex()) {
                    if (cancelled || !isActive) throw CancellationException("Cancelled")
                    val pkg = app.packageName
                    val pkgQ = rootManager.shellQuote(pkg)
                    val ssaidVal = if (options.includeSsaid) (liveSsaidMap[pkg] ?: app.currentSsaid).orEmpty() else ""

                    _state.update {
                        it.copy(
                            currentAppName = app.label,
                            completedApps = index,
                            currentStage = "[${index + 1}/${apps.size}] Streaming ${app.label} directly (0 temp bytes)..."
                        )
                    }
                    appendLog("[${index + 1}/${apps.size}] Zero-Temp streaming ${app.label} ($pkg)...")

                    rootManager.runRootCommand("am force-stop $pkgQ >/dev/null 2>&1 || true", timeoutSeconds = 8)

                    // FRAME_APP_BEGIN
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

                    // 2) Stream Base + Split APKs directly from /data/app/... -> TCP socket
                    var apkCount = 0
                    if (options.includeApk) {
                        val apkPathsRes = rootManager.runRootCommand(
                            "pm path $pkgQ 2>/dev/null | sed 's/^package://'",
                            timeoutSeconds = 10
                        )
                        val apkPaths = apkPathsRes.stdout.lineSequence()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && it.endsWith(".apk") }
                            .toList()

                        for (apkPath in apkPaths) {
                            if (cancelled) throw CancellationException("Cancelled")
                            val apkFile = File(apkPath)
                            val apkSize = getFileSizeDirectOrRoot(apkFile, apkPath)
                            if (apkSize <= 0L) continue
                            val apkName = apkFile.name.ifBlank { "base_$apkCount.apk" }
                            _state.update { it.copy(currentStage = "${app.label} • Streaming $apkName...") }

                            out.writeByte(FRAME_APK_FILE)
                            out.writeUTF(apkName)
                            out.writeLong(apkSize)

                            openDirectOrRootInput(apkFile, apkPath).use { fis ->
                                copyExactBytesToOut(fis, out, apkSize, copyBuf, ::reportBytes)
                            }
                            apkCount++
                        }
                    }

                    // 3) Pipe live tar streams directly from RAM -> TCP socket (ZERO temp files on Phone 1!)
                    val tarCompressFlag = if (options.compressArchives) "czf" else "cf"
                    val tarCompressExt = if (options.compressArchives) "tar.gz" else "tar"

                    if (options.includeUserData) {
                        streamDirectoryTarOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            sourceDir = "/data/data/$pkg",
                            archiveName = "data.$tarCompressExt",
                            tarFlags = tarCompressFlag,
                            excludes = listOf("cache", "code_cache", "lib"),
                            stageLabel = "${app.label} • Streaming /data/data...",
                            onBytes = ::reportBytes
                        )
                        streamDirectoryTarOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            sourceDir = "/data/user_de/0/$pkg",
                            archiveName = "data_de.$tarCompressExt",
                            tarFlags = tarCompressFlag,
                            excludes = listOf("cache", "code_cache"),
                            stageLabel = "${app.label} • Streaming /data/user_de...",
                            onBytes = ::reportBytes
                        )
                    }

                    if (options.includeExternalDataAndObb) {
                        streamDirectoryTarOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            sourceDir = "/data/media/0/Android/data/$pkg",
                            archiveName = "ext_data.$tarCompressExt",
                            tarFlags = tarCompressFlag,
                            excludes = listOf("cache"),
                            stageLabel = "${app.label} • Streaming Android/data...",
                            onBytes = ::reportBytes
                        )
                        streamDirectoryTarOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            sourceDir = "/data/media/0/Android/obb/$pkg",
                            archiveName = "obb.tar",
                            tarFlags = "cf",
                            excludes = emptyList(),
                            stageLabel = "${app.label} • Streaming Android/obb (raw turbo)...",
                            onBytes = ::reportBytes
                        )
                        streamDirectoryTarOverSocket(
                            out = out,
                            copyBuf = copyBuf,
                            sourceDir = "/data/media/0/Android/media/$pkg",
                            archiveName = "ext_media.tar",
                            tarFlags = "cf",
                            excludes = emptyList(),
                            stageLabel = "${app.label} • Streaming Android/media (raw turbo)...",
                            onBytes = ::reportBytes
                        )
                    }

                    // 4) Build manifest.json in RAM and send FRAME_APP_COMMIT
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
                        put("streamedZeroTemp", true)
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
                    appendLog("✓ ${app.label} committed on 2nd phone$ssaidNote")
                    _state.update { it.copy(completedApps = streamedOkCount, bytesTransferred = bytesTotal.get()) }
                }

                // 5) Session End
                out.writeByte(FRAME_SESSION_END)
                out.flush()
                runCatching { inp.readUnsignedByte() }

                val totalStr = NetworkUtils.formatBytes(bytesTotal.get())
                val autoNote = if (autoRestoreOnReceiver) " (Auto-Restore triggered on 2nd phone)" else ""
                val summary = "Streamed $streamedOkCount/${apps.size} app(s) ($totalStr, 0 temp bytes on Phone 1) → ${peerLabel.ifBlank { cleanIp }}$autoNote"
                _state.update {
                    it.copy(
                        isRunning = false,
                        isSending = false,
                        completedApps = apps.size,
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
            for (archiveName in SAVED_ARCHIVE_CANDIDATES) {
                if (cancelled) throw CancellationException("Cancelled")
                val archRootPath = "$rootDir/$archiveName"
                val archFile = File(emulatedDir, archiveName)
                val archSize = getFileSizeDirectOrRoot(archFile, archRootPath)
                if (archSize <= 0L) continue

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

            magicBuf.contentEquals(MAGIC_PUSH_V1) || magicBuf.contentEquals(MAGIC_PUSH_V2) -> {
                val isV2 = magicBuf.contentEquals(MAGIC_PUSH_V2)
                val (receivedPackages, autoRestore, deleteAfterRestore, senderAlias) =
                    receiveIncomingAppStreamBody(inp = inp, out = out, isV2 = isV2, autoRestoreOverride = null)
                if (receivedPackages.isNotEmpty()) {
                    onSessionReceived(receivedPackages, autoRestore, deleteAfterRestore, senderAlias)
                }
            }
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
                recentLogs = listOf("Receiving $appCount app backup(s) from $senderAlias")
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

            while (true) {
                val frameType = inp.readUnsignedByte()
                when (frameType) {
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

                        currentStagingRootPath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$pkg.staging"
                        currentStagingEmulatedDir = File("${RootAppSsaidBackupManager.APP_BACKUPS_SDCARD_PATH}/$pkg.staging")

                        val stagingQ = rootManager.shellQuote(currentStagingRootPath)
                        rootManager.runRootCommand(
                            "rm -rf $stagingQ && mkdir -p $stagingQ/apks && chmod -R 0777 $stagingQ",
                            timeoutSeconds = 10
                        )
                        _state.update {
                            it.copy(
                                currentAppName = currentLabel,
                                currentStage = "Receiving $currentLabel from $senderAlias..."
                            )
                        }
                        appendLog("Receiving $currentLabel ($pkg)...")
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

                        val finalRootPath = "${RootAppSsaidBackupManager.APP_BACKUPS_ROOT}/$currentPkg"
                        val stagingQ = rootManager.shellQuote(currentStagingRootPath)
                        val finalQ = rootManager.shellQuote(finalRootPath)
                        rootManager.runRootCommand(
                            """
                            rm -rf $finalQ
                            mv $stagingQ $finalQ
                            chown -R media_rw:media_rw $finalQ >/dev/null 2>&1 || true
                            restorecon -RF $finalQ >/dev/null 2>&1 || true
                            """.trimIndent(),
                            timeoutSeconds = 15
                        )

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

            val totalStr = NetworkUtils.formatBytes(bytesReceived.get())
            val summary = "Received ${receivedPackages.size} app backup(s) ($totalStr) from $senderAlias" +
                if (autoRestore) " — starting Auto-Restore..." else " — ready in Restore tab"
            _state.update {
                it.copy(
                    isRunning = false,
                    isSending = false,
                    completedApps = receivedPackages.size,
                    bytesTransferred = bytesReceived.get(),
                    bytesPerSecond = 0L,
                    currentStage = summary,
                    lastSummary = summary,
                    lastError = null
                )
            }
            return ReceiveResult(receivedPackages, autoRestore, deleteAfterRestore, senderAlias)
        } catch (e: Exception) {
            if (currentStagingRootPath.isNotBlank()) {
                runCatching {
                    rootManager.runRootCommand("rm -rf ${rootManager.shellQuote(currentStagingRootPath)}", timeoutSeconds = 8)
                }
            }
            throw e
        } finally {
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

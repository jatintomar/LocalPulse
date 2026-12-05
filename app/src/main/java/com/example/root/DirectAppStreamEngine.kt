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
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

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
            totalApps > 0 -> (completedApps.toFloat() / totalApps.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Zero-Temp Direct App-to-2nd-Phone Streaming Engine (Port 53320):
 *
 * Streams selected apps' base + split APKs, private `/data/data`, device-encrypted `/data/user_de/0`,
 * `Android/data`, `Android/obb`, `Android/media`, and exact Android SSAID directly from Phone 1's
 * RAM pipe over an 8 MB raw TCP socket straight into Phone 2's `/LocalPulse/AppBackups/<pkg>/`
 * staging folder—zero temporary archive files written on Phone 1!
 *
 * Smart compression:
 * - Compressible `/data/data`, `/data/user_de/0`, and `Android/data` obey the Gzip toggle.
 * - Pre-compressed `Android/obb` and `Android/media` always stream raw uncompressed at full
 *   USB 3.2 / Wi-Fi 6 wire speed.
 * - Atomic staging commit: `manifest.json` + atomic `mv <pkg>.staging -> <pkg>` only happen after
 *   every byte arrives, with optional automatic restore on Phone 2.
 */
class DirectAppStreamEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootManager: RootTurboManager,
    private val ssaidBackupManager: RootAppSsaidBackupManager
) {
    companion object {
        const val DIRECT_APP_STREAM_PORT = 53320
        private val MAGIC = "LPAPP01\n".toByteArray(Charsets.US_ASCII)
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
    }

    private val _state = MutableStateFlow(DirectAppStreamState())
    val state: StateFlow<DirectAppStreamState> = _state.asStateFlow()

    private var receiverJob: Job? = null
    private var receiverSocket: ServerSocket? = null
    private var senderJob: Job? = null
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

    /**
     * Arms the lightweight raw-TCP receiver on Port 53320 on Phone 2 so Phone 1 can stream
     * selective app backups straight into `/LocalPulse/AppBackups/` with zero temp files.
     */
    fun startReceiver(
        onSessionReceived: (receivedPackages: List<String>, autoRestore: Boolean, senderAlias: String) -> Unit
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
                        handleIncomingAppStream(client, onSessionReceived)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        val msg = e.message ?: "Direct app stream receive error"
                        _state.update {
                            it.copy(
                                isRunning = false,
                                isSending = false,
                                bytesPerSecond = 0L,
                                lastError = msg,
                                currentStage = "Receive failed: $msg"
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
        senderJob?.cancel()
        senderJob = null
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
     * Streams selected apps straight from Phone 1 to Phone 2 (`targetIp:53320`) with ZERO
     * temporary files created on Phone 1's storage.
     */
    fun startDirectStreamSend(
        targetIp: String,
        peerLabel: String,
        senderAlias: String,
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions,
        autoRestoreOnReceiver: Boolean,
        onFinished: (Boolean, String) -> Unit
    ) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty() || apps.isEmpty()) return
        cancelled = false
        senderJob?.cancel()
        senderJob = scope.launch(Dispatchers.IO) {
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
                // Read freshest SSAID map right before streaming
                val liveSsaidMap = if (options.includeSsaid) ssaidBackupManager.readAllAppSsaids() else emptyMap()

                socket = Socket().apply {
                    runCatching { sendBufferSize = SOCKET_BUF_BYTES }
                    runCatching { receiveBufferSize = SOCKET_BUF_BYTES }
                    runCatching { tcpNoDelay = true }
                    runCatching { TlsCertManager.bindSocketToBestNetwork(this, cleanIp) }
                    connect(InetSocketAddress(cleanIp, DIRECT_APP_STREAM_PORT), CONNECT_TIMEOUT_MS)
                    soTimeout = SOCKET_READ_TIMEOUT_MS
                }
                activeClientSocket = socket

                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), STREAM_BUF_BYTES))
                val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))

                // 1) Session Header
                out.write(MAGIC)
                out.writeUTF(senderAlias.ifBlank { "LocalPulse Phone" })
                out.writeInt(apps.size)
                out.writeBoolean(autoRestoreOnReceiver)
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

                    // Freeze app cleanly so SQLite DBs aren't mid-write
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
                            val apkSize = if (apkFile.exists() && apkFile.canRead()) {
                                apkFile.length()
                            } else {
                                rootManager.runRootCommand(
                                    "stat -c '%s' ${rootManager.shellQuote(apkPath)} 2>/dev/null || wc -c < ${rootManager.shellQuote(apkPath)}",
                                    timeoutSeconds = 8
                                ).stdout.trim().toLongOrNull() ?: 0L
                            }
                            if (apkSize <= 0L) continue
                            val apkName = apkFile.name.ifBlank { "base_$apkCount.apk" }
                            _state.update { it.copy(currentStage = "${app.label} • Streaming $apkName...") }

                            out.writeByte(FRAME_APK_FILE)
                            out.writeUTF(apkName)
                            out.writeLong(apkSize)

                            val stream = if (apkFile.exists() && apkFile.canRead()) {
                                FileInputStream(apkFile)
                            } else {
                                rootManager.openRootReadStream(apkPath)
                            }
                            stream.use { fis ->
                                var remaining = apkSize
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
                        // OBB & Android/media are already compressed (game assets, videos, photos): stream raw for full wire speed!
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

                    // Wait for Phone 2 atomic commit ACK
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
                runCatching { inp.readUnsignedByte() } // ACK_SESSION_DONE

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
     * Checks if [sourceDir] exists and is non-empty, then pipes `tar -c[z]f -` straight from stdout
     * into chunked length-prefixed frames over the TCP socket—zero temporary archive on Phone 1.
     */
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
                // End-of-tar-stream sentinel
                out.writeInt(0)
            }
        } finally {
            runCatching { process.waitFor() }
            runCatching { process.destroy() }
        }
    }

    private suspend fun handleIncomingAppStream(
        client: Socket,
        onSessionReceived: (List<String>, Boolean, String) -> Unit
    ) {
        runCatching { client.receiveBufferSize = SOCKET_BUF_BYTES }
        runCatching { client.sendBufferSize = SOCKET_BUF_BYTES }
        runCatching { client.tcpNoDelay = true }
        client.soTimeout = SOCKET_READ_TIMEOUT_MS

        val inp = DataInputStream(BufferedInputStream(client.getInputStream(), STREAM_BUF_BYTES))
        val out = DataOutputStream(BufferedOutputStream(client.getOutputStream(), 64 * 1024))

        val magicBuf = ByteArray(MAGIC.size)
        inp.readFully(magicBuf)
        if (!magicBuf.contentEquals(MAGIC)) return

        val senderAlias = inp.readUTF()
        val appCount = inp.readInt().coerceIn(0, 500)
        val autoRestore = inp.readBoolean()
        val expectedBytes = inp.readLong().coerceAtLeast(0L)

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
                currentStage = "Receiving $appCount app(s) from $senderAlias (Zero-Temp Stream)...",
                recentLogs = listOf("Incoming Zero-Temp App Stream from $senderAlias ($appCount app(s))")
            )
        }

        val receivedPackages = mutableListOf<String>()
        val copyBuf = ByteArray(PIPE_CHUNK_BYTES)

        var currentPkg = ""
        var currentLabel = ""
        var currentStagingRootPath = ""
        var currentStagingEmulatedDir: File? = null

        try {
            // Ensure /data/media/0/LocalPulse/AppBackups exists and is directly writable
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

                        // Atomic commit: replace final <pkg> directory and repair ownership + SELinux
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
            if (receivedPackages.isNotEmpty()) {
                onSessionReceived(receivedPackages, autoRestore, senderAlias)
            }
        } catch (e: Exception) {
            // Clean up any partial uncommitted staging directory so no half-broken backup remains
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

    /**
     * Writes directly via Java `FileOutputStream` (2 MB buffer, zero `su` fork overhead) whenever
     * `/storage/emulated/0/LocalPulse/AppBackups/` is directly writable, falling back automatically
     * to a root `cat >` pipe if All Files Access is not granted yet.
     */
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

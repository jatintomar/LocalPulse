package com.example.network

import com.example.data.DeviceHealthSnapshot
import com.example.data.FinalizationResult
import com.example.data.PartialStorageManager
import com.example.data.TransferDiagnosticLog
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.model.CompletedManifestEntry
import com.example.model.CompletedTransferRecord
import com.example.model.ConflictPolicy
import com.example.model.DeltaApplyResultDto
import com.example.model.DeltaManifestResponseDto
import com.example.model.DeviceInfoDto
import com.example.model.FileMetaDto
import com.example.model.FileProgressItem
import com.example.model.FileTransferStatus
import com.example.model.OffsetMismatchErrorDto
import com.example.model.PendingIncomingRequest
import com.example.model.PrepareUploadRequestDto
import com.example.model.PrepareUploadResponseDto
import com.example.model.ResumeStatusResponseDto
import com.example.model.SessionStatus
import com.example.model.SimpleErrorDto
import com.example.model.TransferDirection
import com.example.network.NetworkUtils.toHexString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * High-Throughput Embedded HTTP/1.1 & Optional HTTPS/TLS Streaming Server:
 * - LocalSend v2 compatible (`/info`, `/register`, `/prepare-upload`, `/upload`, `/cancel`, `/resume-status`)
 * - 1 MB TCP buffers + 512 KB stream buffers + HTTP/1.1 Keep-Alive connection reuse
 * - On-the-fly streaming SHA-256 (for offset == 0) + Background Finalization Queue (Semaphore(2))
 *   with single-pass verify-while-copy so multi-file/folder transfers stream continuously without pauses
 * - Free Storage Pre-Check (`StatFs`) during `prepare-upload` (HTTP 507 if insufficient space)
 * - Optional self-signed TLS mode via `TlsCertManager`
 */
class LocalSendServer(
    private val scope: CoroutineScope,
    private val storage: PartialStorageManager,
    private val settingsProvider: () -> AppSettings,
    private val onPeerRegistered: (DeviceInfoDto, String) -> Unit,
    private val onReceiveSessionUpdated: (ActiveTransferSession?) -> Unit,
    private val onTransferCompleted: (CompletedTransferRecord) -> Unit,
    private val onPartialsChanged: () -> Unit,
    private val healthProvider: () -> DeviceHealthSnapshot? = { null }
) {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _boundPort = MutableStateFlow(53317)
    val boundPort: StateFlow<Int> = _boundPort.asStateFlow()

    private val _isHttpsActive = MutableStateFlow(false)
    val isHttpsActive: StateFlow<Boolean> = _isHttpsActive.asStateFlow()

    private val _serverError = MutableStateFlow<String?>(null)
    val serverError: StateFlow<String?> = _serverError.asStateFlow()

    private val _pendingRequest = MutableStateFlow<PendingIncomingRequest?>(null)
    val pendingRequest: StateFlow<PendingIncomingRequest?> = _pendingRequest.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val activeSessions = ConcurrentHashMap<String, ReceiveSessionContext>()
    private val pendingApprovals = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val finalizationSemaphore = Semaphore(2)

    private val infoAdapter = NetworkUtils.moshi.adapter(DeviceInfoDto::class.java)
    private val prepareReqAdapter = NetworkUtils.moshi.adapter(PrepareUploadRequestDto::class.java)
    private val prepareRespAdapter = NetworkUtils.moshi.adapter(PrepareUploadResponseDto::class.java)
    private val offsetErrAdapter = NetworkUtils.moshi.adapter(OffsetMismatchErrorDto::class.java)
    private val resumeStatusAdapter = NetworkUtils.moshi.adapter(ResumeStatusResponseDto::class.java)
    private val simpleErrAdapter = NetworkUtils.moshi.adapter(SimpleErrorDto::class.java)
    private val deltaManifestAdapter = NetworkUtils.moshi.adapter(DeltaManifestResponseDto::class.java)
    private val deltaApplyAdapter = NetworkUtils.moshi.adapter(DeltaApplyResultDto::class.java)

    private data class ReceiveFileSlot(
        val meta: FileMetaDto,
        val token: String,
        val stagingKey: String,
        val initialOffset: Long,
        val skippedCompleted: Boolean,
        val completedChunkSet: MutableSet<Int> = ConcurrentHashMap.newKeySet(),
        val chunkBytesWritten: AtomicLong = AtomicLong(initialOffset),
        val chunkSpeeds: ConcurrentHashMap<Int, Long> = ConcurrentHashMap()
    )

    private class ReceiveSessionContext(
        val sessionId: String,
        val senderAlias: String,
        val senderIp: String,
        val senderFingerprint: String,
        val protocol: String,
        val conflictPolicy: ConflictPolicy,
        val slots: ConcurrentHashMap<String, ReceiveFileSlot>,
        val progressMap: ConcurrentHashMap<String, FileProgressItem>,
        val fileSpeeds: ConcurrentHashMap<String, Long> = ConcurrentHashMap(),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val cancelledFileIds: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet(),
        val activeFileSockets: ConcurrentHashMap<String, Socket> = ConcurrentHashMap(),
        val startedAtMs: Long = System.currentTimeMillis(),
        @Volatile var completedAtMs: Long? = null,
        @Volatile var peakBytesPerSecond: Long = 0L,
        @Volatile var transportSummary: String? = null,
        val speedHistory: ArrayDeque<Long> = ArrayDeque(42),
        @Volatile var lastSpeedSampleMs: Long = 0L
    ) {
        fun totalSpeed(): Long = fileSpeeds.values.sum()

        @Synchronized
        fun recordSpeedSample(speed: Long): List<Long> {
            val now = System.currentTimeMillis()
            if (speed > peakBytesPerSecond) {
                peakBytesPerSecond = speed
            }
            if (speed > 0L && now - lastSpeedSampleMs >= 300L) {
                if (speedHistory.size >= 40) speedHistory.removeFirst()
                speedHistory.addLast(speed)
                lastSpeedSampleMs = now
            }
            return speedHistory.toList()
        }
    }

    fun start(port: Int, useHttps: Boolean = settingsProvider().httpsEnabled) {
        stop()
        _serverError.value = null
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val sock: ServerSocket = if (useHttps) {
                    val factory = TlsCertManager.getServerSslSocketFactory(settingsProvider().alias)
                    factory.createServerSocket().apply {
                        reuseAddress = true
                        runCatching { receiveBufferSize = TlsCertManager.effectiveSocketBufferBytes() }
                        bind(InetSocketAddress("0.0.0.0", port))
                    }
                } else {
                    ServerSocket().apply {
                        reuseAddress = true
                        runCatching { receiveBufferSize = TlsCertManager.effectiveSocketBufferBytes() }
                        bind(InetSocketAddress("0.0.0.0", port))
                    }
                }
                serverSocket = sock
                _boundPort.value = port
                _isHttpsActive.value = useHttps
                _isRunning.value = true

                while (isActive && !sock.isClosed) {
                    val client = try {
                        sock.accept()
                    } catch (_: Exception) {
                        break
                    }
                    scope.launch(Dispatchers.IO) {
                        handleClientSocket(client)
                    }
                }
            } catch (e: Exception) {
                _serverError.value = e.message ?: "Could not bind port $port"
                _isRunning.value = false
                _isHttpsActive.value = false
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeSessions.values.forEach { ctx ->
            ctx.cancelled.set(true)
            ctx.activeSockets.forEach { runCatching { it.close() } }
        }
        activeSessions.clear()
        pendingApprovals.values.forEach { it.complete(false) }
        pendingApprovals.clear()
        _pendingRequest.value = null
        _isRunning.value = false
    }

    fun respondToPendingRequest(sessionId: String, accepted: Boolean) {
        pendingApprovals.remove(sessionId)?.complete(accepted)
        if (_pendingRequest.value?.sessionId == sessionId) {
            _pendingRequest.value = null
        }
    }

    fun cancelActiveReceive(sessionId: String) {
        val ctx = activeSessions[sessionId] ?: return
        ctx.cancelled.set(true)
        ctx.activeSockets.forEach { runCatching { it.close() } }
        ctx.fileSpeeds.clear()
        emitSessionUpdate(ctx, SessionStatus.CANCELLED, "Transfer cancelled")
        activeSessions.remove(sessionId)
    }

    fun cancelSingleReceiveFile(sessionId: String, fileId: String) {
        val ctx = activeSessions[sessionId] ?: return
        ctx.cancelledFileIds.add(fileId)
        ctx.fileSpeeds.remove(fileId)
        ctx.activeFileSockets.remove(fileId)?.let { runCatching { it.close() } }

        val slot = ctx.slots[fileId]
        if (slot != null) {
            storage.discardPartial(slot.stagingKey)
            onPartialsChanged()
        }

        val current = ctx.progressMap[fileId]
        if (current != null &&
            current.status != FileTransferStatus.COMPLETED &&
            current.status != FileTransferStatus.SKIPPED_COMPLETED
        ) {
            ctx.progressMap[fileId] = current.copy(
                bytesPerSecond = 0L,
                stageLabel = "Cancelled",
                status = FileTransferStatus.CANCELLED,
                errorMessage = "Cancelled by user"
            )
        }
        evaluateAndEmitSessionStatus(ctx)
    }

    private suspend fun handleClientSocket(socket: Socket) {
        runCatching {
            val sockBuf = TlsCertManager.effectiveSocketBufferBytes()
            socket.soTimeout = 30_000
            socket.tcpNoDelay = true
            socket.receiveBufferSize = sockBuf
            socket.sendBufferSize = sockBuf
        }
        try {
            val input = BufferedInputStream(socket.getInputStream(), TlsCertManager.STREAM_BUFFER_BYTES)
            val output = socket.getOutputStream()
            val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"

            // HTTP/1.1 Keep-Alive loop so multiple files reuse the same warmed-up TCP window
            while (!socket.isClosed) {
                val requestLine = readAsciiLine(input) ?: break
                if (requestLine.isEmpty()) continue
                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    writeJsonResponse(output, 400, "Bad Request", simpleErrAdapter.toJson(SimpleErrorDto("Malformed request")), keepAlive = false)
                    break
                }
                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1]
                val httpVersion = parts.getOrNull(2)?.uppercase(Locale.US) ?: "HTTP/1.1"
                val path = rawTarget.substringBefore('?')
                val queryParams = parseQueryParams(rawTarget.substringAfter('?', ""))

                val headers = HashMap<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).trim().lowercase(Locale.US)
                        val value = line.substring(colon + 1).trim()
                        headers[key] = value
                    }
                }

                val connHeader = headers["connection"]?.lowercase(Locale.US)
                val clientWantsKeepAlive = when {
                    connHeader?.contains("close") == true -> false
                    connHeader?.contains("keep-alive") == true -> true
                    else -> httpVersion == "HTTP/1.1"
                }

                if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                    output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                }

                val canReuse = when {
                    method == "GET" && (path == "/api/localsend/v2/info" || path == "/api/localsend/v1/info") -> {
                        handleInfo(output, clientWantsKeepAlive)
                        clientWantsKeepAlive
                    }
                    method == "POST" && path == "/api/localsend/v2/register" -> {
                        val bodyBytes = readSmallBody(input, headers)
                        handleRegister(output, bodyBytes, remoteIp, clientWantsKeepAlive)
                        clientWantsKeepAlive
                    }
                    method == "POST" && path == "/api/localsend/v2/prepare-upload" -> {
                        val bodyBytes = readSmallBody(input, headers)
                        handlePrepareUpload(output, bodyBytes, queryParams, remoteIp, clientWantsKeepAlive)
                        clientWantsKeepAlive
                    }
                    method == "POST" && path == "/api/localsend/v2/upload" -> {
                        handleUploadStream(socket, input, output, headers, queryParams, clientWantsKeepAlive)
                    }
                    method == "POST" && path == "/api/localsend/v2/upload-chunk" -> {
                        handleUploadChunkStream(socket, input, output, headers, queryParams, clientWantsKeepAlive)
                    }
                    method == "POST" && path == "/api/localsend/v2/complete-chunks" -> {
                        handleCompleteChunks(output, queryParams, clientWantsKeepAlive)
                    }
                    method == "POST" && path == "/api/localsend/v2/upload-batch" -> {
                        handleUploadBatchStream(socket, input, output, headers, queryParams, clientWantsKeepAlive)
                    }
                    method == "GET" && path == "/api/localsend/v2/delta-manifest" -> {
                        handleDeltaManifest(output, queryParams, clientWantsKeepAlive)
                        clientWantsKeepAlive
                    }
                    method == "POST" && path == "/api/localsend/v2/upload-delta" -> {
                        handleUploadDeltaStream(socket, input, output, headers, queryParams, clientWantsKeepAlive)
                    }
                    method == "POST" && path == "/api/localsend/v2/benchmark/sink" -> {
                        LocalServerExtensions.handleBenchmarkSink(
                            input = input,
                            output = output,
                            headers = headers,
                            keepAlive = clientWantsKeepAlive,
                            readAsciiLine = ::readAsciiLine,
                            writeJson = ::writeJsonResponse
                        )
                    }
                    method == "GET" && path == "/api/localsend/v2/benchmark/source" -> {
                        LocalServerExtensions.handleBenchmarkSource(
                            output = output,
                            queryParams = queryParams,
                            keepAlive = clientWantsKeepAlive
                        )
                    }
                    method == "GET" && path == "/api/localsend/v2/browse" -> {
                        LocalServerExtensions.handleRemoteBrowse(
                            output = output,
                            queryParams = queryParams,
                            settings = settingsProvider(),
                            keepAlive = clientWantsKeepAlive,
                            writeJson = ::writeJsonResponse
                        )
                        clientWantsKeepAlive
                    }
                    method == "GET" && path == "/api/localsend/v2/download" -> {
                        LocalServerExtensions.handleRemoteDownload(
                            output = output,
                            headers = headers,
                            queryParams = queryParams,
                            settings = settingsProvider(),
                            keepAlive = clientWantsKeepAlive,
                            writeJson = ::writeJsonResponse
                        )
                    }
                    method == "GET" && path == "/api/localsend/v2/resume-status" -> {
                        handleResumeStatus(output, queryParams, clientWantsKeepAlive)
                        clientWantsKeepAlive
                    }
                    method == "POST" && path == "/api/localsend/v2/cancel" -> {
                        val sid = queryParams["sessionId"]
                        if (sid != null) cancelActiveReceive(sid)
                        writeJsonResponse(output, 200, "OK", """{"status":"cancelled"}""", keepAlive = clientWantsKeepAlive)
                        clientWantsKeepAlive
                    }
                    method == "POST" && path == "/api/localsend/v2/cancel-file" -> {
                        val sid = queryParams["sessionId"]
                        val fid = queryParams["fileId"]
                        if (sid != null && fid != null) cancelSingleReceiveFile(sid, fid)
                        writeJsonResponse(output, 200, "OK", """{"status":"file_cancelled"}""", keepAlive = clientWantsKeepAlive)
                        clientWantsKeepAlive
                    }
                    else -> {
                        writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Unknown route: $path")), keepAlive = false)
                        false
                    }
                }

                if (!canReuse) break
            }
        } catch (_: Exception) {
            // Connection closed, timed out, or aborted by peer — partial bytes on disk remain safely staged
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun handleInfo(output: OutputStream, keepAlive: Boolean) {
        val settings = settingsProvider()
        val health = healthProvider()
        val info = DeviceInfoDto(
            alias = settings.alias,
            version = "2.1",
            deviceModel = NetworkUtils.getDeviceModel(),
            deviceType = "mobile",
            fingerprint = settings.fingerprint,
            port = settings.port,
            protocol = if (_isHttpsActive.value) "https" else "http",
            download = settings.allowRemoteBrowse,
            resumableV1 = true,
            supportsChunkedUpload = true,
            supportsBatchStream = true,
            supportsRemoteBrowse = settings.allowRemoteBrowse,
            supportsBenchmark = true,
            supportsDeltaBlocks = true,
            batteryPercent = health?.batteryPercent?.takeIf { it in 0..100 },
            isCharging = health?.isCharging,
            freeStorageBytes = health?.freeStorageBytes?.takeIf { it > 0L },
            totalStorageBytes = health?.totalStorageBytes?.takeIf { it > 0L }
        )
        writeJsonResponse(output, 200, "OK", infoAdapter.toJson(info), keepAlive = keepAlive)
    }

    private fun handleRegister(output: OutputStream, bodyBytes: ByteArray, remoteIp: String, keepAlive: Boolean) {
        val info = runCatching { infoAdapter.fromJson(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
        if (info != null) {
            onPeerRegistered(info, remoteIp)
        }
        handleInfo(output, keepAlive)
    }

    private suspend fun handlePrepareUpload(
        output: OutputStream,
        bodyBytes: ByteArray,
        queryParams: Map<String, String>,
        remoteIp: String,
        keepAlive: Boolean
    ) {
        val settings = settingsProvider()
        val requiredPin = settings.pin.trim()
        if (requiredPin.isNotEmpty()) {
            val suppliedPin = queryParams["pin"]?.trim().orEmpty()
            if (suppliedPin != requiredPin) {
                writeJsonResponse(output, 401, "Unauthorized", simpleErrAdapter.toJson(SimpleErrorDto("Invalid PIN")), keepAlive = keepAlive)
                return
            }
        }

        val req = runCatching { prepareReqAdapter.fromJson(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
        if (req == null || req.files.isEmpty()) {
            writeJsonResponse(output, 400, "Bad Request", simpleErrAdapter.toJson(SimpleErrorDto("Invalid prepare-upload payload")), keepAlive = keepAlive)
            return
        }

        val sessionId = req.sessionId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val senderFp = req.info.fingerprint.ifBlank { remoteIp }
        val effectiveConflictPolicy = req.conflictPolicy?.let { raw ->
            runCatching { ConflictPolicy.valueOf(raw) }.getOrNull()
        } ?: settings.conflictPolicy

        val resumeOffsets = LinkedHashMap<String, Long>()
        val completedChunksMap = LinkedHashMap<String, List<Int>>()
        val completedFiles = mutableListOf<String>()
        val slots = ConcurrentHashMap<String, ReceiveFileSlot>()
        val progressMap = ConcurrentHashMap<String, FileProgressItem>()
        val manifestSnapshot = storage.loadCompletedManifestSnapshot()

        var resumableCount = 0
        var resumableBytesTotal = 0L
        var remainingBytesNeeded = 0L
        var largestRemainingFile = 0L

        for ((fileKey, meta) in req.files) {
            val normalizedMeta = meta.copy(id = meta.id.ifBlank { fileKey })
            val isFolderOrMulti = req.files.size > 1 || !normalizedMeta.relativePath.isNullOrBlank()
            val alreadyDone = storage.shouldSkipByConflictPolicy(
                fileMeta = normalizedMeta,
                policy = effectiveConflictPolicy,
                saveLocationMode = settings.saveLocationMode,
                manifestSnapshot = manifestSnapshot,
                isFolderOrMulti = isFolderOrMulti
            )

            if (alreadyDone) {
                completedFiles.add(fileKey)
                val token = UUID.randomUUID().toString().replace("-", "")
                val key = storage.stagingKeyFor(senderFp, normalizedMeta)
                slots[fileKey] = ReceiveFileSlot(
                    meta = normalizedMeta,
                    token = token,
                    stagingKey = key,
                    initialOffset = normalizedMeta.size,
                    skippedCompleted = true
                )
                progressMap[fileKey] = FileProgressItem(
                    fileId = fileKey,
                    fileName = normalizedMeta.fileName,
                    relativePath = normalizedMeta.relativePath,
                    size = normalizedMeta.size,
                    bytesTransferred = normalizedMeta.size,
                    resumedFromBytes = normalizedMeta.size,
                    status = FileTransferStatus.SKIPPED_COMPLETED,
                    verifiedSha256 = true
                )
            } else {
                val (stagingKey, existingBytes) = storage.inspectOrPreparePartial(
                    sessionId = sessionId,
                    senderFingerprint = senderFp,
                    senderAlias = req.info.alias,
                    fileMeta = normalizedMeta
                )
                val (savedChunkSize, savedCompletedChunks) = storage.getCompletedChunks(stagingKey)
                val effectiveChunkResumeBytes = if (savedChunkSize != null && savedCompletedChunks.isNotEmpty()) {
                    completedChunksMap[fileKey] = savedCompletedChunks
                    (savedCompletedChunks.size.toLong() * savedChunkSize).coerceAtMost(normalizedMeta.size)
                } else {
                    existingBytes
                }

                if (existingBytes > 0L && savedCompletedChunks.isEmpty()) {
                    resumeOffsets[fileKey] = existingBytes
                }
                if (effectiveChunkResumeBytes > 0L) {
                    resumableCount++
                    resumableBytesTotal += effectiveChunkResumeBytes
                }
                val fileRem = (normalizedMeta.size - effectiveChunkResumeBytes).coerceAtLeast(0L)
                remainingBytesNeeded += fileRem
                if (normalizedMeta.size > largestRemainingFile) {
                    largestRemainingFile = normalizedMeta.size
                }

                val token = UUID.randomUUID().toString().replace("-", "")
                val slot = ReceiveFileSlot(
                    meta = normalizedMeta,
                    token = token,
                    stagingKey = stagingKey,
                    initialOffset = effectiveChunkResumeBytes,
                    skippedCompleted = false
                )
                slot.completedChunkSet.addAll(savedCompletedChunks)
                slots[fileKey] = slot
                progressMap[fileKey] = FileProgressItem(
                    fileId = fileKey,
                    fileName = normalizedMeta.fileName,
                    relativePath = normalizedMeta.relativePath,
                    size = normalizedMeta.size,
                    bytesTransferred = effectiveChunkResumeBytes,
                    resumedFromBytes = effectiveChunkResumeBytes,
                    status = FileTransferStatus.QUEUED
                )
            }
        }

        // Free Storage Pre-Check (StatFs): ensure receiver has space for remaining files + largest single staging file
        val availableBytes = storage.getAvailableStorageBytes()
        val safetyReserve = 32L * 1024 * 1024 // 32 MB OS reserve
        val minimumRequired = remainingBytesNeeded + safetyReserve
        val comfortableRequired = remainingBytesNeeded + largestRemainingFile + safetyReserve
        if (remainingBytesNeeded > 0L && availableBytes < minimumRequired) {
            val msg = "Insufficient storage on receiver: need ${NetworkUtils.formatBytes(remainingBytesNeeded)}, only ${NetworkUtils.formatBytes(availableBytes)} free"
            writeJsonResponse(output, 507, "Insufficient Storage", simpleErrAdapter.toJson(SimpleErrorDto(msg)), keepAlive = keepAlive)
            return
        }
        val lowStorageWarning = remainingBytesNeeded > 0L && availableBytes < comfortableRequired

        val alreadyApproved = activeSessions.containsKey(sessionId)
        val isTrustedSender = senderFp.isNotBlank() && settings.trustedFingerprints.contains(senderFp)
        val accepted = if (settings.quickSave || isTrustedSender || alreadyApproved) {
            true
        } else {
            val deferred = CompletableDeferred<Boolean>()
            pendingApprovals[sessionId] = deferred
            _pendingRequest.value = PendingIncomingRequest(
                sessionId = sessionId,
                senderAlias = req.info.alias,
                senderIp = remoteIp,
                senderModel = req.info.deviceModel,
                senderFingerprint = senderFp,
                files = req.files.values.toList(),
                resumableFileCount = resumableCount,
                resumableBytes = resumableBytesTotal,
                alreadyCompletedCount = completedFiles.size,
                requiresPin = requiredPin.isNotEmpty(),
                availableStorageBytes = availableBytes,
                requiredStorageBytes = remainingBytesNeeded,
                lowStorageWarning = lowStorageWarning
            )
            val result = withTimeoutOrNull(60_000L) { deferred.await() } ?: false
            pendingApprovals.remove(sessionId)
            if (_pendingRequest.value?.sessionId == sessionId) {
                _pendingRequest.value = null
            }
            result
        }

        if (!accepted) {
            writeJsonResponse(output, 403, "Forbidden", simpleErrAdapter.toJson(SimpleErrorDto("Transfer declined by receiver")), keepAlive = keepAlive)
            return
        }

        val ctx = ReceiveSessionContext(
            sessionId = sessionId,
            senderAlias = req.info.alias,
            senderIp = remoteIp,
            senderFingerprint = senderFp,
            protocol = if (_isHttpsActive.value) "https" else "http",
            conflictPolicy = effectiveConflictPolicy,
            slots = slots,
            progressMap = progressMap
        )
        activeSessions[sessionId] = ctx

        val allSkipped = slots.values.all { it.skippedCompleted }
        if (allSkipped) {
            ctx.completedAtMs = System.currentTimeMillis()
        }
        emitSessionUpdate(
            ctx,
            if (allSkipped) SessionStatus.COMPLETED else SessionStatus.ACTIVE,
            when {
                allSkipped -> "All ${completedFiles.size} files already up to date (${effectiveConflictPolicy.shortLabel})"
                resumableCount > 0 || completedFiles.isNotEmpty() ->
                    "Resuming: $resumableCount partial, ${completedFiles.size} skipped"
                else -> null
            }
        )

        val tokenMap = slots.mapValues { it.value.token }
        val response = PrepareUploadResponseDto(
            sessionId = sessionId,
            files = tokenMap,
            resumeOffsets = resumeOffsets.ifEmpty { null },
            completedFiles = completedFiles.ifEmpty { null },
            supportsChunkedUpload = true,
            supportsBatchStream = true,
            supportsDeltaBlocks = true,
            completedChunks = completedChunksMap.ifEmpty { null },
            chunkSizeBytes = DEFAULT_CHUNK_SIZE_BYTES
        )
        writeJsonResponse(output, 200, "OK", prepareRespAdapter.toJson(response), keepAlive = keepAlive)
    }

    private fun handleResumeStatus(output: OutputStream, queryParams: Map<String, String>, keepAlive: Boolean) {
        val sessionId = queryParams["sessionId"].orEmpty()
        val ctx = activeSessions[sessionId]
        if (ctx == null) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Session not found")), keepAlive = keepAlive)
            return
        }
        val offsets = LinkedHashMap<String, Long>()
        val completed = mutableListOf<String>()
        for ((fileId, slot) in ctx.slots) {
            val prog = ctx.progressMap[fileId]
            if (slot.skippedCompleted ||
                prog?.status == FileTransferStatus.COMPLETED ||
                prog?.status == FileTransferStatus.SKIPPED_COMPLETED ||
                prog?.status == FileTransferStatus.FINALIZING ||
                prog?.status == FileTransferStatus.CANCELLED
            ) {
                completed.add(fileId)
            } else {
                val staged = storage.getCurrentPartBytes(slot.stagingKey)
                if (staged > 0L) offsets[fileId] = staged
            }
        }
        val dto = ResumeStatusResponseDto(
            sessionId = sessionId,
            resumeOffsets = offsets,
            completedFiles = completed
        )
        writeJsonResponse(output, 200, "OK", resumeStatusAdapter.toJson(dto), keepAlive = keepAlive)
    }

    /**
     * Returns `true` if the underlying HTTP/1.1 connection is clean and reusable for Keep-Alive.
     */
    private fun handleUploadStream(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        clientWantsKeepAlive: Boolean
    ): Boolean {
        val sessionId = queryParams["sessionId"].orEmpty()
        val fileId = queryParams["fileId"].orEmpty()
        val token = queryParams["token"].orEmpty()
        val requestedOffset = queryParams["offset"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

        val ctx = activeSessions[sessionId]
        if (ctx == null) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Unknown session")), keepAlive = false)
            return false
        }
        val slot = ctx.slots[fileId]
        if (slot == null || slot.token != token) {
            writeJsonResponse(output, 403, "Forbidden", simpleErrAdapter.toJson(SimpleErrorDto("Invalid file token")), keepAlive = false)
            return false
        }
        if (ctx.cancelled.get()) {
            writeJsonResponse(output, 409, "Conflict", simpleErrAdapter.toJson(SimpleErrorDto("Session cancelled")), keepAlive = false)
            return false
        }
        if (ctx.cancelledFileIds.contains(fileId)) {
            writeJsonResponse(output, 410, "Gone", simpleErrAdapter.toJson(SimpleErrorDto("File cancelled")), keepAlive = false)
            return false
        }

        val partFile = storage.partFileForKey(slot.stagingKey)
        val currentPartLength = if (partFile.exists()) partFile.length() else 0L

        if (requestedOffset != currentPartLength) {
            val mismatch = OffsetMismatchErrorDto(
                message = "Offset mismatch: expected $currentPartLength, got $requestedOffset",
                receivedBytes = currentPartLength,
                expectedOffset = currentPartLength
            )
            writeJsonResponse(output, 409, "Conflict", offsetErrAdapter.toJson(mismatch), keepAlive = false)
            return false
        }

        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull()
        val canKeepAlive = clientWantsKeepAlive && (isChunked || contentLength != null)

        val settings = settingsProvider()
        val expectedSha = slot.meta.sha256?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
        // Single-pass optimization: if receiving from offset 0 with expected SHA-256, hash ON THE FLY during receive!
        val onTheFlyDigest = if (settings.verifySha256 && expectedSha != null && requestedOffset == 0L) {
            MessageDigest.getInstance("SHA-256")
        } else {
            null
        }

        ctx.activeSockets.add(socket)
        ctx.activeFileSockets[fileId] = socket
        var bytesWrittenTotal = currentPartLength
        var lastEmitMs = System.currentTimeMillis()
        var lastMetaFlushMs = lastEmitMs
        var windowBytes = 0L
        var windowStartMs = lastEmitMs

        try {
            ctx.progressMap[fileId] = (ctx.progressMap[fileId] ?: FileProgressItem(
                fileId = fileId,
                fileName = slot.meta.fileName,
                relativePath = slot.meta.relativePath,
                size = slot.meta.size
            )).copy(
                bytesTransferred = currentPartLength,
                resumedFromBytes = currentPartLength,
                bytesPerSecond = 0L,
                stageLabel = "Transferring",
                status = FileTransferStatus.TRANSFERRING,
                errorMessage = null
            )
            emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)

            partFile.parentFile?.mkdirs()
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.seek(requestedOffset)

                val onChunk: (ByteArray, Int) -> Unit = { buf, len ->
                    if (ctx.cancelled.get() || ctx.cancelledFileIds.contains(fileId)) {
                        throw InterruptedException("Transfer cancelled")
                    }
                    raf.write(buf, 0, len)
                    onTheFlyDigest?.update(buf, 0, len)
                    bytesWrittenTotal += len
                    windowBytes += len
                    val now = System.currentTimeMillis()
                    if (now - lastMetaFlushMs >= 1_500L) {
                        storage.updatePartProgress(slot.stagingKey, bytesWrittenTotal)
                        lastMetaFlushMs = now
                    }
                    if (now - lastEmitMs >= 180L) {
                        val elapsed = (now - windowStartMs).coerceAtLeast(1L)
                        val speed = (windowBytes * 1000L) / elapsed
                        if (elapsed >= 1_200L) {
                            windowBytes = 0L
                            windowStartMs = now
                        }
                        ctx.fileSpeeds[fileId] = speed
                        ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                            bytesTransferred = bytesWrittenTotal,
                            bytesPerSecond = speed,
                            stageLabel = "Transferring",
                            status = FileTransferStatus.TRANSFERRING
                        )
                        emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)
                        lastEmitMs = now
                    }
                }

                if (isChunked) {
                    streamChunkedBody(input, onChunk)
                } else if (contentLength != null) {
                    streamFixedLengthBody(input, contentLength, onChunk)
                } else {
                    streamUntilEof(input, onChunk)
                }
                raf.fd.sync()
            }

            ctx.fileSpeeds.remove(fileId)
            storage.updatePartProgress(slot.stagingKey, bytesWrittenTotal)
            onPartialsChanged()

            if (ctx.cancelledFileIds.contains(fileId)) {
                storage.discardPartial(slot.stagingKey)
                onPartialsChanged()
                return false
            }

            if (slot.meta.size > 0L && bytesWrittenTotal < slot.meta.size) {
                ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                    bytesTransferred = bytesWrittenTotal,
                    bytesPerSecond = 0L,
                    stageLabel = "Partial saved",
                    status = FileTransferStatus.PAUSED,
                    errorMessage = "Partial saved (${NetworkUtils.formatBytes(bytesWrittenTotal)})"
                )
                emitSessionUpdate(ctx, SessionStatus.PAUSED, "Connection interrupted — partial saved for resume")
                writeJsonResponse(output, 408, "Request Timeout", simpleErrAdapter.toJson(SimpleErrorDto("Incomplete stream; partial saved")), keepAlive = false)
                return false
            }

            // If on-the-fly SHA-256 ran (offset == 0), check it instantaneously before returning HTTP 200!
            var alreadyVerifiedSha = false
            if (onTheFlyDigest != null && expectedSha != null) {
                val actualSha = onTheFlyDigest.digest().toHexString()
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    storage.discardPartial(slot.stagingKey)
                    onPartialsChanged()
                    ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                        bytesTransferred = 0L,
                        bytesPerSecond = 0L,
                        stageLabel = "Checksum mismatch",
                        status = FileTransferStatus.FAILED,
                        errorMessage = "SHA-256 mismatch — partial discarded"
                    )
                    emitSessionUpdate(ctx, SessionStatus.FAILED, "Checksum mismatch on ${slot.meta.fileName}")
                    writeJsonResponse(output, 422, "Unprocessable Entity", simpleErrAdapter.toJson(SimpleErrorDto("SHA-256 checksum mismatch")), keepAlive = canKeepAlive)
                    return canKeepAlive
                }
                alreadyVerifiedSha = true
            }

            // Background Finalization Queue:
            // Immediately return HTTP 200 OK so the sender begins the next file with ZERO pause,
            // while a bounded worker (Semaphore(2)) performs the single-pass verify-while-copy to Downloads/SAF!
            ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                bytesTransferred = slot.meta.size.coerceAtLeast(bytesWrittenTotal),
                bytesPerSecond = 0L,
                stageLabel = if (alreadyVerifiedSha) "Saving" else if (settings.verifySha256 && expectedSha != null) "Verifying & Saving" else "Saving",
                status = FileTransferStatus.FINALIZING
            )
            emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)

            val capturedFinalBytes = slot.meta.size.coerceAtLeast(bytesWrittenTotal)
            val finResult = finalizeReceivedFileSync(
                ctx = ctx,
                fileId = fileId,
                slot = slot,
                finalBytes = capturedFinalBytes,
                expectedSha = if (settings.verifySha256) expectedSha else null,
                alreadyVerified = alreadyVerifiedSha,
                settingsSnapshot = settings
            )
            when (finResult) {
                is FinalizationResult.ChecksumMismatch -> {
                    writeJsonResponse(
                        output,
                        422,
                        "Unprocessable Entity",
                        simpleErrAdapter.toJson(SimpleErrorDto("SHA-256 checksum mismatch during finalization")),
                        keepAlive = false
                    )
                    return false
                }
                null -> {
                    writeJsonResponse(
                        output,
                        500,
                        "Internal Server Error",
                        simpleErrAdapter.toJson(SimpleErrorDto("Failed to finalize received file to target storage")),
                        keepAlive = false
                    )
                    return false
                }
                is FinalizationResult.Success -> {
                    writeJsonResponse(
                        output,
                        200,
                        "OK",
                        """{"status":"ok","finalizing":false,"verifiedSha256":${finResult.verifiedSha256}}""",
                        keepAlive = canKeepAlive
                    )
                }
            }

            return canKeepAlive
        } catch (e: Exception) {
            ctx.fileSpeeds.remove(fileId)
            if (ctx.cancelledFileIds.contains(fileId)) {
                storage.discardPartial(slot.stagingKey)
                onPartialsChanged()
                evaluateAndEmitSessionStatus(ctx)
            } else {
                storage.updatePartProgress(slot.stagingKey, bytesWrittenTotal)
                onPartialsChanged()
                if (!ctx.cancelled.get()) {
                    ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                        bytesTransferred = bytesWrittenTotal,
                        bytesPerSecond = 0L,
                        stageLabel = "Paused",
                        status = FileTransferStatus.PAUSED,
                        errorMessage = "Paused at ${NetworkUtils.formatBytes(bytesWrittenTotal)} — ready to resume"
                    )
                    emitSessionUpdate(ctx, SessionStatus.PAUSED, "Stream interrupted — partial bytes safely staged")
                }
            }
            return false
        } finally {
            ctx.activeFileSockets.remove(fileId, socket)
            ctx.activeSockets.remove(socket)
        }
    }

    /**
     * Multi-Stream Chunk Upload Endpoint (`POST /api/localsend/v2/upload-chunk`):
     * Writes an incoming byte-range chunk directly at [chunkOffset] into the `.part` file via
     * positional `FileChannel.write(ByteBuffer, position)` (lock-free `pwrite` for parallel streams!).
     */
    private fun handleUploadChunkStream(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        clientWantsKeepAlive: Boolean
    ): Boolean {
        val sessionId = queryParams["sessionId"].orEmpty()
        val fileId = queryParams["fileId"].orEmpty()
        val token = queryParams["token"].orEmpty()
        val chunkIndex = queryParams["chunkIndex"]?.toIntOrNull() ?: -1
        val chunkOffset = queryParams["offset"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val chunkSize = queryParams["chunkSize"]?.toLongOrNull()?.coerceAtLeast(1L) ?: DEFAULT_CHUNK_SIZE_BYTES
        val expectedLength = queryParams["chunkLength"]?.toLongOrNull()
            ?: headers["content-length"]?.toLongOrNull()

        val ctx = activeSessions[sessionId]
        if (ctx == null) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Unknown session")), keepAlive = false)
            return false
        }
        val slot = ctx.slots[fileId]
        if (slot == null || slot.token != token || chunkIndex < 0) {
            writeJsonResponse(output, 403, "Forbidden", simpleErrAdapter.toJson(SimpleErrorDto("Invalid chunk request")), keepAlive = false)
            return false
        }
        if (ctx.cancelled.get() || ctx.cancelledFileIds.contains(fileId)) {
            writeJsonResponse(output, 410, "Gone", simpleErrAdapter.toJson(SimpleErrorDto("Cancelled")), keepAlive = false)
            return false
        }

        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull()
        val canKeepAlive = clientWantsKeepAlive && (isChunked || contentLength != null)

        val partFile = storage.partFileForKey(slot.stagingKey)
        partFile.parentFile?.mkdirs()

        ctx.activeSockets.add(socket)
        ctx.transportSummary = "Multi-Stream Chunked"
        var writePos = chunkOffset
        var chunkWritten = 0L
        var lastEmitMs = System.currentTimeMillis()
        var windowBytes = 0L
        var windowStartMs = lastEmitMs

        try {
            RandomAccessFile(partFile, "rw").use { raf ->
                if (raf.length() < slot.meta.size) {
                    synchronized(slot) {
                        if (raf.length() < slot.meta.size) {
                            raf.setLength(slot.meta.size)
                        }
                    }
                }
                val channel = raf.channel
                val onChunkBytes: (ByteArray, Int) -> Unit = { buf, len ->
                    if (ctx.cancelled.get() || ctx.cancelledFileIds.contains(fileId)) {
                        throw InterruptedException("Transfer cancelled")
                    }
                    val bb = ByteBuffer.wrap(buf, 0, len)
                    while (bb.hasRemaining()) {
                        val written = channel.write(bb, writePos)
                        writePos += written
                    }
                    chunkWritten += len
                    windowBytes += len
                    val totalNow = slot.chunkBytesWritten.addAndGet(len.toLong()).coerceAtMost(slot.meta.size)
                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= 180L) {
                        val elapsed = (now - windowStartMs).coerceAtLeast(1L)
                        val chunkSpd = (windowBytes * 1000L) / elapsed
                        if (elapsed >= 1_000L) {
                            windowBytes = 0L
                            windowStartMs = now
                        }
                        slot.chunkSpeeds[chunkIndex] = chunkSpd
                        val totalFileSpeed = slot.chunkSpeeds.values.sum()
                        ctx.fileSpeeds[fileId] = totalFileSpeed
                        val cur = ctx.progressMap[fileId]
                        if (cur != null) {
                            ctx.progressMap[fileId] = cur.copy(
                                bytesTransferred = totalNow,
                                bytesPerSecond = totalFileSpeed,
                                stageLabel = "Multi-Stream (${slot.chunkSpeeds.size}x)",
                                status = FileTransferStatus.TRANSFERRING
                            )
                        }
                        emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)
                        lastEmitMs = now
                    }
                }

                if (isChunked) {
                    streamChunkedBody(input, onChunkBytes)
                } else if (contentLength != null) {
                    streamFixedLengthBody(input, contentLength, onChunkBytes)
                } else {
                    streamUntilEof(input, onChunkBytes)
                }
            }

            slot.chunkSpeeds.remove(chunkIndex)
            ctx.fileSpeeds[fileId] = slot.chunkSpeeds.values.sum()

            if (expectedLength != null && chunkWritten < expectedLength) {
                writeJsonResponse(output, 408, "Request Timeout", simpleErrAdapter.toJson(SimpleErrorDto("Incomplete chunk")), keepAlive = false)
                return false
            }

            slot.completedChunkSet.add(chunkIndex)
            storage.recordCompletedChunk(
                stagingKey = slot.stagingKey,
                chunkIndex = chunkIndex,
                chunkSizeBytes = chunkSize,
                receivedBytesTotal = slot.chunkBytesWritten.get()
            )
            onPartialsChanged()

            writeJsonResponse(
                output,
                200,
                "OK",
                """{"status":"chunk_ok","chunkIndex":$chunkIndex,"bytesWritten":$chunkWritten}""",
                keepAlive = canKeepAlive
            )
            return canKeepAlive
        } catch (_: Exception) {
            slot.chunkSpeeds.remove(chunkIndex)
            ctx.fileSpeeds[fileId] = slot.chunkSpeeds.values.sum()
            return false
        } finally {
            ctx.activeSockets.remove(socket)
        }
    }

    /**
     * Finalizes a multi-stream chunked file once all chunks have landed in `.part`.
     */
    private fun handleCompleteChunks(
        output: OutputStream,
        queryParams: Map<String, String>,
        keepAlive: Boolean
    ): Boolean {
        val sessionId = queryParams["sessionId"].orEmpty()
        val fileId = queryParams["fileId"].orEmpty()
        val token = queryParams["token"].orEmpty()
        val ctx = activeSessions[sessionId]
        val slot = ctx?.slots?.get(fileId)
        if (ctx == null || slot == null || slot.token != token) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Invalid session or file")), keepAlive = false)
            return false
        }

        val settings = settingsProvider()
        val expectedSha = slot.meta.sha256?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
        ctx.fileSpeeds.remove(fileId)
        slot.chunkSpeeds.clear()
        ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
            bytesTransferred = slot.meta.size,
            bytesPerSecond = 0L,
            stageLabel = if (settings.verifySha256 && expectedSha != null) "Verifying & Saving" else "Saving",
            status = FileTransferStatus.FINALIZING
        )
        emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)

        val result = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            finalizationSemaphore.withPermit {
                finalizeReceivedFileSync(
                    ctx = ctx,
                    fileId = fileId,
                    slot = slot,
                    finalBytes = slot.meta.size,
                    expectedSha = if (settings.verifySha256) expectedSha else null,
                    alreadyVerified = false,
                    settingsSnapshot = settings
                )
            }
        }

        return when (result) {
            is FinalizationResult.Success -> {
                writeJsonResponse(
                    output,
                    200,
                    "OK",
                    """{"status":"ok","finalizing":false,"verifiedSha256":${result.verifiedSha256}}""",
                    keepAlive = keepAlive
                )
                keepAlive
            }
            is FinalizationResult.ChecksumMismatch -> {
                writeJsonResponse(
                    output,
                    422,
                    "Unprocessable Entity",
                    simpleErrAdapter.toJson(SimpleErrorDto("SHA-256 mismatch during finalization — file discarded")),
                    keepAlive = false
                )
                false
            }
            null -> {
                val errMsg = ctx.progressMap[fileId]?.errorMessage ?: "Failed saving to destination"
                val code = if (errMsg.contains("space", ignoreCase = true) || errMsg.contains("ENOSPC", ignoreCase = true)) 507 else 500
                val reason = if (code == 507) "Insufficient Storage" else "Internal Server Error"
                writeJsonResponse(
                    output,
                    code,
                    reason,
                    simpleErrAdapter.toJson(SimpleErrorDto(errMsg)),
                    keepAlive = false
                )
                false
            }
        }
    }

    /**
     * On-the-Fly Small-File Turbo Batching Endpoint (`POST /api/localsend/v2/upload-batch`):
     * Unpacks a continuous framed stream of small files over a single persistent TCP socket
     * (zero per-file HTTP handshakes, zero temp zip archives!).
     */
    private fun handleUploadBatchStream(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        clientWantsKeepAlive: Boolean
    ): Boolean {
        val sessionId = queryParams["sessionId"].orEmpty()
        val ctx = activeSessions[sessionId]
        if (ctx == null) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Unknown session")), keepAlive = false)
            return false
        }
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull()
        val canKeepAlive = clientWantsKeepAlive && (isChunked || contentLength != null)
        val settings = settingsProvider()

        val bodyStream: InputStream = if (isChunked) {
            HttpChunkedInputStream(input, ::readAsciiLine)
        } else {
            input
        }
        val dataIn = DataInputStream(BufferedInputStream(bodyStream, TlsCertManager.STREAM_BUFFER_BYTES))

        ctx.activeSockets.add(socket)
        ctx.transportSummary = "Small-File Turbo Stream"
        val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
        var batchFilesCount = 0
        var windowBytes = 0L
        var windowStartMs = System.currentTimeMillis()
        var lastEmitMs = windowStartMs

        try {
            while (!ctx.cancelled.get()) {
                val fileIdLen = try {
                    dataIn.readInt()
                } catch (_: EOFException) {
                    break
                }
                if (fileIdLen <= 0) break // Sentinel 0 = clean end of batch
                if (fileIdLen > 4096) throw IllegalStateException("Corrupt batch frame header")
                val fileIdBytes = ByteArray(fileIdLen)
                dataIn.readFully(fileIdBytes)
                val fileId = String(fileIdBytes, Charsets.UTF_8)

                val tokenLen = dataIn.readInt()
                if (tokenLen < 0 || tokenLen > 4096) throw IllegalStateException("Corrupt batch token header")
                val tokenBytes = ByteArray(tokenLen)
                dataIn.readFully(tokenBytes)
                val token = String(tokenBytes, Charsets.UTF_8)

                val fileLen = dataIn.readLong().coerceAtLeast(0L)
                val slot = ctx.slots[fileId]
                val valid = slot != null && slot.token == token && !ctx.cancelledFileIds.contains(fileId)

                if (!valid) {
                    // Drain payload safely so stream stays aligned
                    var skipRem = fileLen
                    while (skipRem > 0L) {
                        val n = dataIn.read(buf, 0, minOf(buf.size.toLong(), skipRem).toInt())
                        if (n <= 0) throw EOFException("Unexpected EOF skipping batch file")
                        skipRem -= n
                    }
                    continue
                }

                val partFile = storage.partFileForKey(slot!!.stagingKey)
                partFile.parentFile?.mkdirs()
                val expectedSha = slot.meta.sha256?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
                val digest = if (settings.verifySha256 && expectedSha != null) MessageDigest.getInstance("SHA-256") else null

                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.setLength(0L)
                    var rem = fileLen
                    while (rem > 0L) {
                        val toRead = minOf(buf.size.toLong(), rem).toInt()
                        val n = dataIn.read(buf, 0, toRead)
                        if (n <= 0) throw EOFException("Unexpected EOF inside batch file $fileId")
                        raf.write(buf, 0, n)
                        digest?.update(buf, 0, n)
                        rem -= n
                        windowBytes += n
                    }
                }

                var verifiedSha = false
                if (digest != null && expectedSha != null) {
                    val actual = digest.digest().toHexString()
                    if (!actual.equals(expectedSha, ignoreCase = true)) {
                        storage.discardPartial(slot.stagingKey)
                        ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                            status = FileTransferStatus.FAILED,
                            stageLabel = "Checksum mismatch",
                            errorMessage = "SHA-256 mismatch in turbo stream"
                        )
                        continue
                    }
                    verifiedSha = true
                }

                batchFilesCount++
                val now = System.currentTimeMillis()
                val elapsed = (now - windowStartMs).coerceAtLeast(1L)
                val batchSpeed = (windowBytes * 1000L) / elapsed
                if (elapsed >= 1_000L) {
                    windowBytes = 0L
                    windowStartMs = now
                }
                ctx.fileSpeeds["__batch__"] = batchSpeed
                ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                    bytesTransferred = fileLen,
                    bytesPerSecond = 0L,
                    stageLabel = "Saving",
                    status = FileTransferStatus.FINALIZING
                )
                if (now - lastEmitMs >= 160L) {
                    emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)
                    lastEmitMs = now
                }

                val finResult = finalizeReceivedFileSync(
                    ctx = ctx,
                    fileId = fileId,
                    slot = slot,
                    finalBytes = fileLen,
                    expectedSha = if (settings.verifySha256) expectedSha else null,
                    alreadyVerified = verifiedSha,
                    settingsSnapshot = settings
                )
                if (finResult !is FinalizationResult.Success) {
                    ctx.fileSpeeds.remove("__batch__")
                    writeJsonResponse(
                        output,
                        500,
                        "Internal Server Error",
                        simpleErrAdapter.toJson(SimpleErrorDto("Failed to finalize batch item ${slot.meta.fileName}")),
                        keepAlive = false
                    )
                    return false
                }
            }

            ctx.fileSpeeds.remove("__batch__")
            emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)
            writeJsonResponse(
                output,
                200,
                "OK",
                """{"status":"batch_ok","count":$batchFilesCount}""",
                keepAlive = canKeepAlive
            )
            return canKeepAlive
        } catch (e: Exception) {
            ctx.fileSpeeds.remove("__batch__")
            writeJsonResponse(
                output,
                500,
                "Internal Server Error",
                simpleErrAdapter.toJson(SimpleErrorDto(e.message ?: "Batch stream interrupted")),
                keepAlive = false
            )
            return false
        } finally {
            ctx.activeSockets.remove(socket)
        }
    }

    /**
     * Sub-Chunk Delta Block Manifest Endpoint (`GET /api/localsend/v2/delta-manifest`):
     * If a previous version of the target file exists locally, returns its 512 KB–1 MB block hashes
     * so the sender only uploads modified blocks.
     */
    private fun handleDeltaManifest(
        output: OutputStream,
        queryParams: Map<String, String>,
        keepAlive: Boolean
    ) {
        val sessionId = queryParams["sessionId"].orEmpty()
        val fileId = queryParams["fileId"].orEmpty()
        val token = queryParams["token"].orEmpty()
        val ctx = activeSessions[sessionId]
        val slot = ctx?.slots?.get(fileId)
        if (ctx == null || slot == null || slot.token != token) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Invalid session or file")), keepAlive = keepAlive)
            return
        }
        val settings = settingsProvider()
        val existing = storage.findExistingDestinationFile(slot.meta, settings.saveLocationMode)
        if (existing == null || existing.length() < 1024L * 1024L) {
            writeJsonResponse(
                output,
                200,
                "OK",
                deltaManifestAdapter.toJson(DeltaManifestResponseDto(available = false)),
                keepAlive = keepAlive
            )
            return
        }
        val blockSize = DeltaBlockEngine.chooseBlockSize(maxOf(slot.meta.size, existing.length()))
        val hashes = runCatching { DeltaBlockEngine.computeBlockHashes(existing, blockSize) }.getOrDefault(emptyList())
        val resp = if (hashes.isNotEmpty()) {
            DeltaManifestResponseDto(
                available = true,
                blockSize = blockSize,
                existingSize = existing.length(),
                blockHashes = hashes
            )
        } else {
            DeltaManifestResponseDto(available = false)
        }
        writeJsonResponse(output, 200, "OK", deltaManifestAdapter.toJson(resp), keepAlive = keepAlive)
    }

    /**
     * Sub-Chunk Delta Block Reconstruction Endpoint (`POST /api/localsend/v2/upload-delta`):
     * Rebuilds `.part` by copying matching blocks directly from the existing local file and
     * reading only modified literal blocks from the wire.
     */
    private fun handleUploadDeltaStream(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        clientWantsKeepAlive: Boolean
    ): Boolean {
        val sessionId = queryParams["sessionId"].orEmpty()
        val fileId = queryParams["fileId"].orEmpty()
        val token = queryParams["token"].orEmpty()
        val blockSize = queryParams["blockSize"]?.toIntOrNull()?.coerceIn(65536, 4 * 1024 * 1024)
            ?: DeltaBlockEngine.SMALL_BLOCK_BYTES
        val ctx = activeSessions[sessionId]
        val slot = ctx?.slots?.get(fileId)
        if (ctx == null || slot == null || slot.token != token) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Invalid session or file")), keepAlive = false)
            return false
        }
        if (ctx.cancelled.get() || ctx.cancelledFileIds.contains(fileId)) {
            writeJsonResponse(output, 410, "Gone", simpleErrAdapter.toJson(SimpleErrorDto("Cancelled")), keepAlive = false)
            return false
        }

        val settings = settingsProvider()
        val existingFile = storage.findExistingDestinationFile(slot.meta, settings.saveLocationMode)
        if (existingFile == null || !existingFile.exists() || !existingFile.canRead()) {
            writeJsonResponse(output, 409, "Conflict", simpleErrAdapter.toJson(SimpleErrorDto("Basis file unavailable for delta")), keepAlive = false)
            return false
        }

        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull()
        val canKeepAlive = clientWantsKeepAlive && (isChunked || contentLength != null)
        val bodyStream: InputStream = if (isChunked) {
            HttpChunkedInputStream(input, ::readAsciiLine)
        } else {
            input
        }
        val dataIn = DataInputStream(BufferedInputStream(bodyStream, TlsCertManager.STREAM_BUFFER_BYTES))

        val partFile = storage.partFileForKey(slot.stagingKey)
        partFile.parentFile?.mkdirs()
        val expectedSha = slot.meta.sha256?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
        val digest = if (settings.verifySha256 && expectedSha != null) MessageDigest.getInstance("SHA-256") else null

        ctx.activeSockets.add(socket)
        ctx.activeFileSockets[fileId] = socket
        ctx.transportSummary = "Sub-Chunk Delta Sync"

        var totalWritten = 0L
        var copiedBlocks = 0
        var uploadedBlocks = 0
        var savedBytes = 0L
        var windowBytes = 0L
        var windowStartMs = System.currentTimeMillis()
        var lastEmitMs = windowStartMs

        try {
            val buf = ByteArray(blockSize)
            RandomAccessFile(existingFile, "r").use { basisRaf ->
                RandomAccessFile(partFile, "rw").use { outRaf ->
                    outRaf.setLength(0L)
                    while (true) {
                        if (ctx.cancelled.get() || ctx.cancelledFileIds.contains(fileId)) {
                            throw InterruptedException("Transfer cancelled")
                        }
                        val op = dataIn.read()
                        if (op == -1 || op == DeltaBlockEngine.OP_EOF) break
                        when (op) {
                            DeltaBlockEngine.OP_COPY_EXISTING -> {
                                val basisIndex = dataIn.readInt()
                                val len = dataIn.readInt()
                                if (basisIndex < 0 || len <= 0 || len > buf.size) {
                                    throw IllegalStateException("Invalid delta copy op")
                                }
                                val basisOffset = basisIndex.toLong() * blockSize.toLong()
                                basisRaf.seek(basisOffset)
                                basisRaf.readFully(buf, 0, len)
                                outRaf.write(buf, 0, len)
                                digest?.update(buf, 0, len)
                                totalWritten += len
                                savedBytes += len
                                copiedBlocks++
                                windowBytes += len
                            }
                            DeltaBlockEngine.OP_LITERAL_DATA -> {
                                val len = dataIn.readInt()
                                if (len <= 0 || len > buf.size) {
                                    throw IllegalStateException("Invalid delta literal len")
                                }
                                dataIn.readFully(buf, 0, len)
                                outRaf.write(buf, 0, len)
                                digest?.update(buf, 0, len)
                                totalWritten += len
                                uploadedBlocks++
                                windowBytes += len
                            }
                            else -> throw IllegalStateException("Unknown delta op: $op")
                        }

                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 160L) {
                            val elapsed = (now - windowStartMs).coerceAtLeast(1L)
                            val speed = (windowBytes * 1000L) / elapsed
                            if (elapsed >= 1_000L) {
                                windowBytes = 0L
                                windowStartMs = now
                            }
                            ctx.fileSpeeds[fileId] = speed
                            ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                                bytesTransferred = totalWritten.coerceAtMost(slot.meta.size),
                                bytesPerSecond = speed,
                                stageLabel = "Delta (saved ${NetworkUtils.formatBytes(savedBytes)})",
                                status = FileTransferStatus.TRANSFERRING
                            )
                            emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)
                            lastEmitMs = now
                        }
                    }
                    outRaf.fd.sync()
                }
            }

            ctx.fileSpeeds.remove(fileId)
            var alreadyVerified = false
            if (digest != null && expectedSha != null) {
                val actual = digest.digest().toHexString()
                if (!actual.equals(expectedSha, ignoreCase = true)) {
                    storage.discardPartial(slot.stagingKey)
                    writeJsonResponse(output, 422, "Unprocessable Entity", simpleErrAdapter.toJson(SimpleErrorDto("Delta SHA-256 mismatch")), keepAlive = canKeepAlive)
                    return canKeepAlive
                }
                alreadyVerified = true
            }

            TransferDiagnosticLog.log(
                "DELTA",
                "Received ${slot.meta.fileName} via Sub-Chunk Delta: copied $copiedBlocks local blocks (${NetworkUtils.formatBytes(savedBytes)} saved), uploaded $uploadedBlocks modified blocks"
            )

            ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                bytesTransferred = totalWritten,
                bytesPerSecond = 0L,
                stageLabel = "Delta Saved (${NetworkUtils.formatBytes(savedBytes)} skipped)",
                status = FileTransferStatus.FINALIZING
            )
            emitSessionUpdate(ctx, SessionStatus.ACTIVE, null)

            val forceOverwrite = true // Delta upload specifically updates the existing basis file
            val finResult = finalizeReceivedFileSync(
                ctx = ctx,
                fileId = fileId,
                slot = slot,
                finalBytes = totalWritten,
                expectedSha = if (settings.verifySha256) expectedSha else null,
                alreadyVerified = alreadyVerified,
                settingsSnapshot = settings,
                forceOverwriteExisting = forceOverwrite,
                deltaBytesSaved = savedBytes
            )
            when (finResult) {
                is FinalizationResult.ChecksumMismatch -> {
                    writeJsonResponse(
                        output,
                        422,
                        "Unprocessable Entity",
                        simpleErrAdapter.toJson(SimpleErrorDto("Delta SHA-256 mismatch during finalization")),
                        keepAlive = false
                    )
                    return false
                }
                null -> {
                    writeJsonResponse(
                        output,
                        500,
                        "Internal Server Error",
                        simpleErrAdapter.toJson(SimpleErrorDto("Delta finalization failed to save target file")),
                        keepAlive = false
                    )
                    return false
                }
                is FinalizationResult.Success -> {
                    val resultDto = DeltaApplyResultDto(
                        status = "delta_ok",
                        copiedBlocks = copiedBlocks,
                        uploadedBlocks = uploadedBlocks,
                        savedBytes = savedBytes,
                        verifiedSha256 = finResult.verifiedSha256
                    )
                    writeJsonResponse(output, 200, "OK", deltaApplyAdapter.toJson(resultDto), keepAlive = canKeepAlive)
                }
            }
            return canKeepAlive
        } catch (e: Exception) {
            ctx.fileSpeeds.remove(fileId)
            storage.discardPartial(slot.stagingKey)
            TransferDiagnosticLog.log("DELTA", "Delta upload error for ${slot.meta.fileName}: ${e.message}", isError = true)
            writeJsonResponse(output, 500, "Internal Server Error", simpleErrAdapter.toJson(SimpleErrorDto(e.message ?: "Delta failed")), keepAlive = false)
            return false
        } finally {
            ctx.activeFileSockets.remove(fileId, socket)
            ctx.activeSockets.remove(socket)
        }
    }

    private fun finalizeReceivedFileAsync(
        ctx: ReceiveSessionContext,
        fileId: String,
        slot: ReceiveFileSlot,
        finalBytes: Long,
        expectedSha: String?,
        alreadyVerified: Boolean,
        settingsSnapshot: AppSettings,
        forceOverwriteExisting: Boolean = false,
        deltaBytesSaved: Long = 0L
    ) {
        finalizeReceivedFileSync(
            ctx = ctx,
            fileId = fileId,
            slot = slot,
            finalBytes = finalBytes,
            expectedSha = expectedSha,
            alreadyVerified = alreadyVerified,
            settingsSnapshot = settingsSnapshot,
            forceOverwriteExisting = forceOverwriteExisting,
            deltaBytesSaved = deltaBytesSaved
        )
    }

    private fun finalizeReceivedFileSync(
        ctx: ReceiveSessionContext,
        fileId: String,
        slot: ReceiveFileSlot,
        finalBytes: Long,
        expectedSha: String?,
        alreadyVerified: Boolean,
        settingsSnapshot: AppSettings,
        forceOverwriteExisting: Boolean = false,
        deltaBytesSaved: Long = 0L
    ): FinalizationResult? {
        if (ctx.cancelled.get() || ctx.cancelledFileIds.contains(fileId)) {
            storage.discardPartial(slot.stagingKey)
            onPartialsChanged()
            return null
        }
        return try {
            val result = storage.finalizePartFileWithVerify(
                stagingKey = slot.stagingKey,
                fileName = slot.meta.fileName,
                relativePath = slot.meta.relativePath,
                mimeType = slot.meta.fileType,
                saveLocationMode = settingsSnapshot.saveLocationMode,
                customSafTreeUri = settingsSnapshot.saveTreeUri,
                expectedSha256 = expectedSha,
                alreadyVerified = alreadyVerified,
                lastModified = slot.meta.lastModified,
                overwriteExisting = forceOverwriteExisting || ctx.conflictPolicy == ConflictPolicy.OVERWRITE_IF_NEWER
            )
            onPartialsChanged()

            when (result) {
                is FinalizationResult.ChecksumMismatch -> {
                    ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                        bytesTransferred = 0L,
                        bytesPerSecond = 0L,
                        stageLabel = "Checksum failed",
                        status = FileTransferStatus.FAILED,
                        errorMessage = "SHA-256 mismatch during finalization — file discarded"
                    )
                    emitSessionUpdate(ctx, SessionStatus.FAILED, "Checksum mismatch on ${slot.meta.fileName}")
                }
                is FinalizationResult.Success -> {
                    ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                        bytesTransferred = finalBytes,
                        bytesPerSecond = 0L,
                        stageLabel = when {
                            deltaBytesSaved > 0L -> "Delta (-${NetworkUtils.formatBytes(deltaBytesSaved)})"
                            result.verifiedSha256 -> "Verified"
                            else -> "Saved"
                        },
                        status = FileTransferStatus.COMPLETED,
                        verifiedSha256 = result.verifiedSha256,
                        savedLocation = result.savedLocation
                    )
                    val completedNow = System.currentTimeMillis()
                    storage.recordCompletedManifest(
                        CompletedManifestEntry(
                            fileName = slot.meta.fileName,
                            relativePath = slot.meta.relativePath,
                            size = finalBytes,
                            lastModified = slot.meta.lastModified,
                            quickHash = slot.meta.quickHash,
                            sha256 = slot.meta.sha256,
                            verifiedSha256 = result.verifiedSha256,
                            savedLocation = result.savedLocation,
                            completedAtEpochMs = completedNow
                        )
                    )
                    onTransferCompleted(
                        CompletedTransferRecord(
                            id = UUID.randomUUID().toString(),
                            direction = TransferDirection.RECEIVE.name,
                            fileName = slot.meta.fileName,
                            relativePath = slot.meta.relativePath,
                            size = finalBytes,
                            mimeType = slot.meta.fileType,
                            peerAlias = ctx.senderAlias,
                            savedUriOrPath = result.savedLocation,
                            verifiedSha256 = result.verifiedSha256,
                            resumedFromBytes = slot.initialOffset,
                            completedAtEpochMs = completedNow,
                            deltaBytesSaved = deltaBytesSaved
                        )
                    )
                    evaluateAndEmitSessionStatus(ctx)
                }
            }
            result
        } catch (e: Exception) {
            ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                bytesPerSecond = 0L,
                stageLabel = "Save error",
                status = FileTransferStatus.FAILED,
                errorMessage = e.message ?: "Failed saving to destination"
            )
            emitSessionUpdate(ctx, SessionStatus.FAILED, "Save error on ${slot.meta.fileName}")
            null
        }
    }

    private fun evaluateAndEmitSessionStatus(ctx: ReceiveSessionContext) {
        if (ctx.cancelled.get()) return
        val values = ctx.progressMap.values
        val allCancelled = values.isNotEmpty() && values.all { it.status == FileTransferStatus.CANCELLED }
        if (allCancelled) {
            ctx.cancelled.set(true)
            emitSessionUpdate(ctx, SessionStatus.CANCELLED, "Transfer cancelled")
            activeSessions.remove(ctx.sessionId)
            return
        }
        val anyActiveOrQueued = values.any {
            it.status == FileTransferStatus.TRANSFERRING ||
                it.status == FileTransferStatus.FINALIZING ||
                it.status == FileTransferStatus.QUEUED ||
                it.status == FileTransferStatus.HASHING ||
                it.status == FileTransferStatus.RETRYING
        }
        val anyFailed = values.any { it.status == FileTransferStatus.FAILED }
        val allFinished = values.all {
            it.status == FileTransferStatus.COMPLETED ||
                it.status == FileTransferStatus.SKIPPED_COMPLETED ||
                it.status == FileTransferStatus.CANCELLED
        }
        val cancelledCount = values.count { it.status == FileTransferStatus.CANCELLED }
        val nextStatus = when {
            allFinished -> SessionStatus.COMPLETED
            anyFailed && !anyActiveOrQueued -> SessionStatus.FAILED
            !anyActiveOrQueued && values.any { it.status == FileTransferStatus.PAUSED } -> SessionStatus.PAUSED
            else -> SessionStatus.ACTIVE
        }
        if (nextStatus == SessionStatus.COMPLETED && ctx.completedAtMs == null) {
            ctx.completedAtMs = System.currentTimeMillis()
        }
        val banner = when (nextStatus) {
            SessionStatus.COMPLETED -> if (cancelledCount > 0) {
                "Transfer completed ($cancelledCount file(s) cancelled)"
            } else {
                "Transfer completed"
            }
            else -> null
        }
        emitSessionUpdate(ctx, nextStatus, banner)
    }

    private fun emitSessionUpdate(
        ctx: ReceiveSessionContext,
        status: SessionStatus,
        banner: String?
    ) {
        val currentSpeed = ctx.totalSpeed()
        val history = ctx.recordSpeedSample(currentSpeed)
        if ((status == SessionStatus.COMPLETED || status == SessionStatus.FAILED || status == SessionStatus.CANCELLED) &&
            ctx.completedAtMs == null
        ) {
            ctx.completedAtMs = System.currentTimeMillis()
        }
        val session = ActiveTransferSession(
            sessionId = ctx.sessionId,
            direction = TransferDirection.RECEIVE,
            peerAlias = ctx.senderAlias,
            peerIp = ctx.senderIp,
            peerPort = _boundPort.value,
            peerFingerprint = ctx.senderFingerprint,
            peerProtocol = ctx.protocol,
            status = status,
            files = ctx.progressMap.values.toList(),
            bytesPerSecond = currentSpeed,
            statusBanner = banner,
            startedAtMs = ctx.startedAtMs,
            completedAtMs = ctx.completedAtMs,
            speedHistory = history,
            peakBytesPerSecond = ctx.peakBytesPerSecond,
            transportSummary = ctx.transportSummary
        )
        onReceiveSessionUpdated(session)
    }

    // --- Minimal RFC-compliant HTTP/1.1 streaming helpers (512 KB buffers) ---

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (b == '\n'.code) {
                if (prev == '\r'.code && sb.isNotEmpty()) {
                    sb.setLength(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
            prev = b
            if (sb.length > 16_384) throw IllegalStateException("HTTP header line too long")
        }
    }

    private fun readSmallBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
        if (isChunked) {
            streamChunkedBody(input) { buf, len -> out.write(buf, 0, len) }
        } else if (contentLength > 0L) {
            val capped = contentLength.coerceAtMost(8 * 1024 * 1024L)
            streamFixedLengthBody(input, capped) { buf, len -> out.write(buf, 0, len) }
        }
        return out.toByteArray()
    }

    private fun streamFixedLengthBody(
        input: InputStream,
        length: Long,
        onChunk: (ByteArray, Int) -> Unit
    ) {
        val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val read = input.read(buf, 0, toRead)
            if (read <= 0) {
                throw IllegalStateException("Unexpected EOF inside fixed-length HTTP body ($remaining bytes missing)")
            }
            onChunk(buf, read)
            remaining -= read
        }
    }

    private fun streamChunkedBody(input: InputStream, onChunk: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
        while (true) {
            val sizeLine = readAsciiLine(input)?.trim() ?: break
            val chunkSize = sizeLine.substringBefore(';').trim().toLongOrNull(16) ?: break
            if (chunkSize <= 0L) {
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            var remaining = chunkSize
            while (remaining > 0L) {
                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                val read = input.read(buf, 0, toRead)
                if (read <= 0) throw IllegalStateException("Unexpected EOF inside chunked stream")
                onChunk(buf, read)
                remaining -= read
            }
            readAsciiLine(input)
        }
    }

    private fun streamUntilEof(input: InputStream, onChunk: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            onChunk(buf, read)
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            val key = if (eq >= 0) pair.substring(0, eq) else pair
            val value = if (eq >= 0) pair.substring(eq + 1) else ""
            val decodedKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
            val decodedVal = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            map[decodedKey] = decodedVal
        }
        return map
    }

    private fun writeJsonResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        json: String,
        keepAlive: Boolean = true
    ) {
        val bodyBytes = json.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            if (keepAlive) {
                append("Connection: keep-alive\r\n")
                append("Keep-Alive: timeout=30, max=200\r\n\r\n")
            } else {
                append("Connection: close\r\n\r\n")
            }
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES = 16L * 1024L * 1024L // 16 MB per parallel chunk
    }
}

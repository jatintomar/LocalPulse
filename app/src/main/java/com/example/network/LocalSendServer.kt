package com.example.network

import com.example.data.FinalizationResult
import com.example.data.PartialStorageManager
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.model.CompletedManifestEntry
import com.example.model.CompletedTransferRecord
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
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
    private val onPartialsChanged: () -> Unit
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

    private data class ReceiveFileSlot(
        val meta: FileMetaDto,
        val token: String,
        val stagingKey: String,
        val initialOffset: Long,
        val skippedCompleted: Boolean
    )

    private class ReceiveSessionContext(
        val sessionId: String,
        val senderAlias: String,
        val senderIp: String,
        val senderFingerprint: String,
        val protocol: String,
        val slots: ConcurrentHashMap<String, ReceiveFileSlot>,
        val progressMap: ConcurrentHashMap<String, FileProgressItem>,
        val fileSpeeds: ConcurrentHashMap<String, Long> = ConcurrentHashMap(),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val cancelledFileIds: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet(),
        val activeFileSockets: ConcurrentHashMap<String, Socket> = ConcurrentHashMap(),
        val startedAtMs: Long = System.currentTimeMillis()
    ) {
        fun totalSpeed(): Long = fileSpeeds.values.sum()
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
        val info = DeviceInfoDto(
            alias = settings.alias,
            version = "2.1",
            deviceModel = NetworkUtils.getDeviceModel(),
            deviceType = "mobile",
            fingerprint = settings.fingerprint,
            port = settings.port,
            protocol = if (_isHttpsActive.value) "https" else "http",
            download = false,
            resumableV1 = true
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

        val resumeOffsets = LinkedHashMap<String, Long>()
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
            val alreadyDone = isFolderOrMulti && storage.isAlreadyCompletedForSender(normalizedMeta, manifestSnapshot)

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
                if (existingBytes > 0L) {
                    resumeOffsets[fileKey] = existingBytes
                    resumableCount++
                    resumableBytesTotal += existingBytes
                }
                val fileRem = (normalizedMeta.size - existingBytes).coerceAtLeast(0L)
                remainingBytesNeeded += fileRem
                if (normalizedMeta.size > largestRemainingFile) {
                    largestRemainingFile = normalizedMeta.size
                }

                val token = UUID.randomUUID().toString().replace("-", "")
                slots[fileKey] = ReceiveFileSlot(
                    meta = normalizedMeta,
                    token = token,
                    stagingKey = stagingKey,
                    initialOffset = existingBytes,
                    skippedCompleted = false
                )
                progressMap[fileKey] = FileProgressItem(
                    fileId = fileKey,
                    fileName = normalizedMeta.fileName,
                    relativePath = normalizedMeta.relativePath,
                    size = normalizedMeta.size,
                    bytesTransferred = existingBytes,
                    resumedFromBytes = existingBytes,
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
        val accepted = if (settings.quickSave || alreadyApproved) {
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
            slots = slots,
            progressMap = progressMap
        )
        activeSessions[sessionId] = ctx

        val allSkipped = slots.values.all { it.skippedCompleted }
        emitSessionUpdate(
            ctx,
            if (allSkipped) SessionStatus.COMPLETED else SessionStatus.ACTIVE,
            when {
                allSkipped -> "All ${completedFiles.size} files already received"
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
            completedFiles = completedFiles.ifEmpty { null }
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

            writeJsonResponse(
                output,
                200,
                "OK",
                """{"status":"ok","finalizing":true,"verifiedSha256":${alreadyVerifiedSha || (settings.verifySha256 && expectedSha != null)}}""",
                keepAlive = canKeepAlive
            )

            val capturedFinalBytes = slot.meta.size.coerceAtLeast(bytesWrittenTotal)
            scope.launch(Dispatchers.IO) {
                finalizationSemaphore.withPermit {
                    finalizeReceivedFileAsync(
                        ctx = ctx,
                        fileId = fileId,
                        slot = slot,
                        finalBytes = capturedFinalBytes,
                        expectedSha = if (settings.verifySha256) expectedSha else null,
                        alreadyVerified = alreadyVerifiedSha,
                        settingsSnapshot = settings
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

    private fun finalizeReceivedFileAsync(
        ctx: ReceiveSessionContext,
        fileId: String,
        slot: ReceiveFileSlot,
        finalBytes: Long,
        expectedSha: String?,
        alreadyVerified: Boolean,
        settingsSnapshot: AppSettings
    ) {
        if (ctx.cancelled.get() || ctx.cancelledFileIds.contains(fileId)) {
            storage.discardPartial(slot.stagingKey)
            onPartialsChanged()
            return
        }
        try {
            val result = storage.finalizePartFileWithVerify(
                stagingKey = slot.stagingKey,
                fileName = slot.meta.fileName,
                relativePath = slot.meta.relativePath,
                mimeType = slot.meta.fileType,
                saveLocationMode = settingsSnapshot.saveLocationMode,
                customSafTreeUri = settingsSnapshot.saveTreeUri,
                expectedSha256 = expectedSha,
                alreadyVerified = alreadyVerified,
                lastModified = slot.meta.lastModified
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
                        stageLabel = if (result.verifiedSha256) "Verified" else "Saved",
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
                            completedAtEpochMs = completedNow
                        )
                    )
                    evaluateAndEmitSessionStatus(ctx)
                }
            }
        } catch (e: Exception) {
            ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                bytesPerSecond = 0L,
                stageLabel = "Save error",
                status = FileTransferStatus.FAILED,
                errorMessage = e.message ?: "Failed saving to destination"
            )
            emitSessionUpdate(ctx, SessionStatus.FAILED, "Save error on ${slot.meta.fileName}")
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
            bytesPerSecond = ctx.totalSpeed(),
            statusBanner = banner,
            startedAtMs = ctx.startedAtMs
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
            if (read <= 0) break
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
}

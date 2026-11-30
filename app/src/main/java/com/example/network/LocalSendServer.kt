package com.example.network

import com.example.data.PartialStorageManager
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Embedded zero-buffering Kotlin Coroutines HTTP/1.1 streaming server implementing:
 * - LocalSend v2 protocol (`/api/localsend/v2/info`, `/register`, `/prepare-upload`, `/upload`, `/cancel`)
 * - Feature 1: Byte-level resume (`offset` query parameter, HTTP 409 offset reconciliation, `.part` staging + copy-on-completion)
 * - Feature 2: Folder resume (already-completed file skip list + partial file resume offsets)
 * - Feature 3: Session robustness & SHA-256 verification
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

    private val _serverError = MutableStateFlow<String?>(null)
    val serverError: StateFlow<String?> = _serverError.asStateFlow()

    private val _pendingRequest = MutableStateFlow<PendingIncomingRequest?>(null)
    val pendingRequest: StateFlow<PendingIncomingRequest?> = _pendingRequest.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val activeSessions = ConcurrentHashMap<String, ReceiveSessionContext>()
    private val pendingApprovals = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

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
        val slots: ConcurrentHashMap<String, ReceiveFileSlot>,
        val progressMap: ConcurrentHashMap<String, FileProgressItem>,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet(),
        val startedAtMs: Long = System.currentTimeMillis()
    )

    fun start(port: Int) {
        stop()
        _serverError.value = null
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val sock = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", port))
                }
                serverSocket = sock
                _boundPort.value = port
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
        emitSessionUpdate(ctx, SessionStatus.CANCELLED, 0L, "Transfer cancelled")
        activeSessions.remove(sessionId)
    }

    private suspend fun handleClientSocket(socket: Socket) {
        socket.soTimeout = 30_000
        socket.tcpNoDelay = true
        try {
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val output = socket.getOutputStream()
            val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeJsonResponse(output, 400, "Bad Request", simpleErrAdapter.toJson(SimpleErrorDto("Malformed request")))
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]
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

            // Support HTTP/1.1 Expect: 100-continue
            if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }

            when {
                method == "GET" && (path == "/api/localsend/v2/info" || path == "/api/localsend/v1/info") -> {
                    handleInfo(output)
                }
                method == "POST" && path == "/api/localsend/v2/register" -> {
                    val bodyBytes = readSmallBody(input, headers)
                    handleRegister(output, bodyBytes, remoteIp)
                }
                method == "POST" && path == "/api/localsend/v2/prepare-upload" -> {
                    val bodyBytes = readSmallBody(input, headers)
                    handlePrepareUpload(output, bodyBytes, queryParams, remoteIp)
                }
                method == "POST" && path == "/api/localsend/v2/upload" -> {
                    handleUploadStream(socket, input, output, headers, queryParams)
                }
                method == "GET" && path == "/api/localsend/v2/resume-status" -> {
                    handleResumeStatus(output, queryParams)
                }
                method == "POST" && path == "/api/localsend/v2/cancel" -> {
                    val sid = queryParams["sessionId"]
                    if (sid != null) cancelActiveReceive(sid)
                    writeJsonResponse(output, 200, "OK", """{"status":"cancelled"}""")
                }
                else -> {
                    writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Unknown route: $path")))
                }
            }
        } catch (_: Exception) {
            // Connection reset or aborted by peer — partial bytes on disk remain safely staged
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun handleInfo(output: OutputStream) {
        val settings = settingsProvider()
        val info = DeviceInfoDto(
            alias = settings.alias,
            version = "2.1",
            deviceModel = NetworkUtils.getDeviceModel(),
            deviceType = "mobile",
            fingerprint = settings.fingerprint,
            port = settings.port,
            protocol = "http",
            download = false,
            resumableV1 = true
        )
        writeJsonResponse(output, 200, "OK", infoAdapter.toJson(info))
    }

    private fun handleRegister(output: OutputStream, bodyBytes: ByteArray, remoteIp: String) {
        val info = runCatching { infoAdapter.fromJson(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
        if (info != null) {
            onPeerRegistered(info, remoteIp)
        }
        handleInfo(output)
    }

    private suspend fun handlePrepareUpload(
        output: OutputStream,
        bodyBytes: ByteArray,
        queryParams: Map<String, String>,
        remoteIp: String
    ) {
        val settings = settingsProvider()
        val requiredPin = settings.pin.trim()
        if (requiredPin.isNotEmpty()) {
            val suppliedPin = queryParams["pin"]?.trim().orEmpty()
            if (suppliedPin != requiredPin) {
                writeJsonResponse(output, 401, "Unauthorized", simpleErrAdapter.toJson(SimpleErrorDto("Invalid PIN")))
                return
            }
        }

        val req = runCatching { prepareReqAdapter.fromJson(String(bodyBytes, Charsets.UTF_8)) }.getOrNull()
        if (req == null || req.files.isEmpty()) {
            writeJsonResponse(output, 400, "Bad Request", simpleErrAdapter.toJson(SimpleErrorDto("Invalid prepare-upload payload")))
            return
        }

        val sessionId = req.sessionId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val senderFp = req.info.fingerprint.ifBlank { remoteIp }

        // Inspect staging directory & history for Feature 1 (byte-level resume) & Feature 2 (folder skip)
        val resumeOffsets = LinkedHashMap<String, Long>()
        val completedFiles = mutableListOf<String>()
        val slots = ConcurrentHashMap<String, ReceiveFileSlot>()
        val progressMap = ConcurrentHashMap<String, FileProgressItem>()

        var resumableCount = 0
        var resumableBytesTotal = 0L

        for ((fileKey, meta) in req.files) {
            val normalizedMeta = meta.copy(id = meta.id.ifBlank { fileKey })
            val isFolderOrMulti = req.files.size > 1 || !normalizedMeta.relativePath.isNullOrBlank()
            val alreadyDone = isFolderOrMulti && storage.isAlreadyCompletedForSender(req.info.alias, normalizedMeta)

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

        // Check Quick Save or prompt user interactively (auto-approve if resuming an active session)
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
                requiresPin = requiredPin.isNotEmpty()
            )
            val result = withTimeoutOrNull(60_000L) { deferred.await() } ?: false
            pendingApprovals.remove(sessionId)
            if (_pendingRequest.value?.sessionId == sessionId) {
                _pendingRequest.value = null
            }
            result
        }

        if (!accepted) {
            writeJsonResponse(output, 403, "Forbidden", simpleErrAdapter.toJson(SimpleErrorDto("Transfer declined by receiver")))
            return
        }

        val ctx = ReceiveSessionContext(
            sessionId = sessionId,
            senderAlias = req.info.alias,
            senderIp = remoteIp,
            senderFingerprint = senderFp,
            slots = slots,
            progressMap = progressMap
        )
        activeSessions[sessionId] = ctx

        val allSkipped = slots.values.all { it.skippedCompleted }
        emitSessionUpdate(
            ctx,
            if (allSkipped) SessionStatus.COMPLETED else SessionStatus.ACTIVE,
            0L,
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
        writeJsonResponse(output, 200, "OK", prepareRespAdapter.toJson(response))
    }

    private fun handleResumeStatus(output: OutputStream, queryParams: Map<String, String>) {
        val sessionId = queryParams["sessionId"].orEmpty()
        val ctx = activeSessions[sessionId]
        if (ctx == null) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Session not found")))
            return
        }
        val offsets = LinkedHashMap<String, Long>()
        val completed = mutableListOf<String>()
        for ((fileId, slot) in ctx.slots) {
            val prog = ctx.progressMap[fileId]
            if (slot.skippedCompleted || prog?.status == FileTransferStatus.COMPLETED || prog?.status == FileTransferStatus.SKIPPED_COMPLETED) {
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
        writeJsonResponse(output, 200, "OK", resumeStatusAdapter.toJson(dto))
    }

    private fun handleUploadStream(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>
    ) {
        val sessionId = queryParams["sessionId"].orEmpty()
        val fileId = queryParams["fileId"].orEmpty()
        val token = queryParams["token"].orEmpty()
        val requestedOffset = queryParams["offset"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

        val ctx = activeSessions[sessionId]
        if (ctx == null) {
            writeJsonResponse(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("Unknown session")))
            return
        }
        val slot = ctx.slots[fileId]
        if (slot == null || slot.token != token) {
            writeJsonResponse(output, 403, "Forbidden", simpleErrAdapter.toJson(SimpleErrorDto("Invalid file token")))
            return
        }
        if (ctx.cancelled.get()) {
            writeJsonResponse(output, 409, "Conflict", simpleErrAdapter.toJson(SimpleErrorDto("Session cancelled")))
            return
        }

        val partFile = storage.partFileForKey(slot.stagingKey)
        val currentPartLength = if (partFile.exists()) partFile.length() else 0L

        // Feature 1: Strict byte-offset validation with HTTP 409 Conflict reconciliation
        if (requestedOffset != currentPartLength) {
            val mismatch = OffsetMismatchErrorDto(
                message = "Offset mismatch: expected $currentPartLength, got $requestedOffset",
                receivedBytes = currentPartLength,
                expectedOffset = currentPartLength
            )
            writeJsonResponse(output, 409, "Conflict", offsetErrAdapter.toJson(mismatch))
            return
        }

        ctx.activeSockets.add(socket)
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
                status = FileTransferStatus.TRANSFERRING,
                errorMessage = null
            )
            emitSessionUpdate(ctx, SessionStatus.ACTIVE, 0L, null)

            partFile.parentFile?.mkdirs()
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.seek(requestedOffset)
                val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
                val contentLength = headers["content-length"]?.toLongOrNull()

                val onChunk: (ByteArray, Int) -> Unit = { buf, len ->
                    if (ctx.cancelled.get()) {
                        throw InterruptedException("Session cancelled")
                    }
                    raf.write(buf, 0, len)
                    bytesWrittenTotal += len
                    windowBytes += len
                    val now = System.currentTimeMillis()
                    if (now - lastMetaFlushMs >= 1_500L) {
                        storage.updatePartProgress(slot.stagingKey, bytesWrittenTotal)
                        lastMetaFlushMs = now
                    }
                    if (now - lastEmitMs >= 200L) {
                        val elapsed = (now - windowStartMs).coerceAtLeast(1L)
                        val speed = (windowBytes * 1000L) / elapsed
                        if (elapsed >= 1_200L) {
                            windowBytes = 0L
                            windowStartMs = now
                        }
                        ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                            bytesTransferred = bytesWrittenTotal,
                            status = FileTransferStatus.TRANSFERRING
                        )
                        emitSessionUpdate(ctx, SessionStatus.ACTIVE, speed, null)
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

            // Persist exact written byte count immediately
            storage.updatePartProgress(slot.stagingKey, bytesWrittenTotal)
            onPartialsChanged()

            if (slot.meta.size > 0L && bytesWrittenTotal < slot.meta.size) {
                // Truncated transfer: keep `.part` file intact for seamless resume!
                ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                    bytesTransferred = bytesWrittenTotal,
                    status = FileTransferStatus.PAUSED,
                    errorMessage = "Partial saved (${NetworkUtils.formatBytes(bytesWrittenTotal)})"
                )
                emitSessionUpdate(ctx, SessionStatus.PAUSED, 0L, "Connection interrupted — partial saved for resume")
                writeJsonResponse(output, 408, "Request Timeout", simpleErrAdapter.toJson(SimpleErrorDto("Incomplete stream; partial saved")))
                return
            }

            // Feature 1 & 3: Verify SHA-256 checksum on full `.part` file if provided & enabled
            val settings = settingsProvider()
            ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                bytesTransferred = bytesWrittenTotal,
                status = FileTransferStatus.FINALIZING
            )
            emitSessionUpdate(ctx, SessionStatus.ACTIVE, 0L, "Verifying & saving ${slot.meta.fileName}...")

            var shaVerified = false
            val expectedSha = slot.meta.sha256?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
            if (settings.verifySha256 && expectedSha != null) {
                val actualSha = NetworkUtils.computeSha256(partFile)
                if (actualSha != expectedSha) {
                    storage.discardPartial(slot.stagingKey)
                    onPartialsChanged()
                    ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                        bytesTransferred = 0L,
                        status = FileTransferStatus.FAILED,
                        errorMessage = "SHA-256 mismatch — partial discarded"
                    )
                    emitSessionUpdate(ctx, SessionStatus.FAILED, 0L, "Checksum mismatch on ${slot.meta.fileName}")
                    writeJsonResponse(output, 422, "Unprocessable Entity", simpleErrAdapter.toJson(SimpleErrorDto("SHA-256 checksum mismatch")))
                    return
                }
                shaVerified = true
            }

            // Atomic copy-on-completion from app-private `.part` to SAF Tree or MediaStore Downloads
            val savedLocation = storage.finalizePartFile(
                stagingKey = slot.stagingKey,
                fileName = slot.meta.fileName,
                relativePath = slot.meta.relativePath,
                mimeType = slot.meta.fileType,
                customSafTreeUri = settings.saveTreeUri
            )
            onPartialsChanged()

            ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                bytesTransferred = slot.meta.size.coerceAtLeast(bytesWrittenTotal),
                status = FileTransferStatus.COMPLETED,
                verifiedSha256 = shaVerified,
                savedLocation = savedLocation
            )

            onTransferCompleted(
                CompletedTransferRecord(
                    id = UUID.randomUUID().toString(),
                    direction = TransferDirection.RECEIVE.name,
                    fileName = slot.meta.fileName,
                    relativePath = slot.meta.relativePath,
                    size = slot.meta.size.coerceAtLeast(bytesWrittenTotal),
                    mimeType = slot.meta.fileType,
                    peerAlias = ctx.senderAlias,
                    savedUriOrPath = savedLocation,
                    verifiedSha256 = shaVerified,
                    resumedFromBytes = slot.initialOffset,
                    completedAtEpochMs = System.currentTimeMillis()
                )
            )

            val allDone = ctx.progressMap.values.all {
                it.status == FileTransferStatus.COMPLETED || it.status == FileTransferStatus.SKIPPED_COMPLETED
            }
            emitSessionUpdate(
                ctx,
                if (allDone) SessionStatus.COMPLETED else SessionStatus.ACTIVE,
                0L,
                if (allDone) "Transfer completed" else null
            )

            writeJsonResponse(output, 200, "OK", """{"status":"ok","verifiedSha256":$shaVerified}""")
        } catch (e: Exception) {
            storage.updatePartProgress(slot.stagingKey, bytesWrittenTotal)
            onPartialsChanged()
            if (!ctx.cancelled.get()) {
                ctx.progressMap[fileId] = ctx.progressMap[fileId]!!.copy(
                    bytesTransferred = bytesWrittenTotal,
                    status = FileTransferStatus.PAUSED,
                    errorMessage = "Paused at ${NetworkUtils.formatBytes(bytesWrittenTotal)} — ready to resume"
                )
                emitSessionUpdate(ctx, SessionStatus.PAUSED, 0L, "Stream interrupted — partial bytes safely staged")
            }
        } finally {
            ctx.activeSockets.remove(socket)
        }
    }

    private fun emitSessionUpdate(
        ctx: ReceiveSessionContext,
        status: SessionStatus,
        speed: Long,
        banner: String?
    ) {
        val session = ActiveTransferSession(
            sessionId = ctx.sessionId,
            direction = TransferDirection.RECEIVE,
            peerAlias = ctx.senderAlias,
            peerIp = ctx.senderIp,
            peerPort = _boundPort.value,
            peerFingerprint = ctx.senderFingerprint,
            status = status,
            files = ctx.progressMap.values.toList(),
            bytesPerSecond = speed,
            statusBanner = banner,
            startedAtMs = ctx.startedAtMs
        )
        onReceiveSessionUpdated(session)
    }

    // --- Minimal RFC-compliant HTTP/1.1 streaming helpers ---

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
            val capped = contentLength.coerceAtMost(4 * 1024 * 1024L)
            streamFixedLengthBody(input, capped) { buf, len -> out.write(buf, 0, len) }
        }
        return out.toByteArray()
    }

    private fun streamFixedLengthBody(
        input: InputStream,
        length: Long,
        onChunk: (ByteArray, Int) -> Unit
    ) {
        val buf = ByteArray(128 * 1024)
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
        val buf = ByteArray(128 * 1024)
        while (true) {
            val sizeLine = readAsciiLine(input)?.trim() ?: break
            val chunkSize = sizeLine.substringBefore(';').trim().toLongOrNull(16) ?: break
            if (chunkSize <= 0L) {
                // Consume trailing headers until blank line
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
            // Consume CRLF after chunk payload
            readAsciiLine(input)
        }
    }

    private fun streamUntilEof(input: InputStream, onChunk: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(128 * 1024)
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

    private fun writeJsonResponse(output: OutputStream, status: Int, reason: String, json: String) {
        val bodyBytes = json.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }
}

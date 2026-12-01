package com.example.network

import android.content.Context
import android.net.Uri
import com.example.data.PartialStorageManager
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.model.CompletedTransferRecord
import com.example.model.DeviceInfoDto
import com.example.model.DiscoveredDevice
import com.example.model.FileMetaDto
import com.example.model.FileProgressItem
import com.example.model.FileTransferStatus
import com.example.model.OffsetMismatchErrorDto
import com.example.model.PersistedFileEntry
import com.example.model.PersistedSessionRecord
import com.example.model.PrepareUploadRequestDto
import com.example.model.PrepareUploadResponseDto
import com.example.model.SelectedTransferItem
import com.example.model.SessionStatus
import com.example.model.TransferDirection
import com.example.root.RootTurboManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * High-Speed Parallel Resumable Streaming Upload Engine for LocalPulse:
 * - Parallel File Transfers: Adaptive bounded concurrency (up to 3 concurrent streams; heavy >=50 MB
 *   files capped to max 2 streams) so multi-file folders saturate Wi-Fi / Hotspot bandwidth.
 * - Fast-Start (Zero Upfront Wait): Computes instant <5 ms `quickHash` (size + head/tail 64 KB)
 *   for large files so transfers begin immediately at 0s; pre-hashes small files (<= 16 MB).
 * - 1 MB TCP Socket Buffers + 512 KB Stream Buffers + HTTP/1.1 Keep-Alive connection pool.
 * - Optional HTTPS/TLS peer support (self-signed LocalSend v2 LAN certs).
 * - Instant Auto-Resume Wakeup: breaks out of exponential backoff immediately when Wi-Fi/Hotspot reconnects.
 */
class ResumableUploadClient(
    private val context: Context,
    private val storage: PartialStorageManager,
    private val settingsProvider: () -> AppSettings,
    private val reconnectEvents: SharedFlow<Unit>? = null,
    private val rootManager: RootTurboManager? = null
) {
    private val client: OkHttpClient = TlsCertManager.configureLanClient(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(6, 60, TimeUnit.SECONDS))
            .retryOnConnectionFailure(false)
    ).build()

    private val prepareReqAdapter = NetworkUtils.moshi.adapter(PrepareUploadRequestDto::class.java)
    private val prepareRespAdapter = NetworkUtils.moshi.adapter(PrepareUploadResponseDto::class.java)
    private val offsetErrAdapter = NetworkUtils.moshi.adapter(OffsetMismatchErrorDto::class.java)

    private val pauseRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val cancelledFileIds = ConcurrentHashMap.newKeySet<String>()
    private val activeCalls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    private val activeFileCalls = ConcurrentHashMap<String, okhttp3.Call>()

    fun requestPause() {
        pauseRequested.set(true)
        activeCalls.forEach { runCatching { it.cancel() } }
    }

    fun requestCancel() {
        cancelRequested.set(true)
        activeCalls.forEach { runCatching { it.cancel() } }
    }

    fun cancelFile(fileId: String) {
        cancelledFileIds.add(fileId)
        activeFileCalls.remove(fileId)?.let { runCatching { it.cancel() } }
    }

    suspend fun sendItems(
        target: DiscoveredDevice,
        items: List<SelectedTransferItem>,
        pin: String? = null,
        existingSessionId: String? = null,
        onSessionUpdate: (ActiveTransferSession) -> Unit,
        onFileCompleted: (CompletedTransferRecord) -> Unit
    ) = withContext(Dispatchers.IO) {
        pauseRequested.set(false)
        cancelRequested.set(false)
        cancelledFileIds.clear()
        activeFileCalls.clear()

        val settings = settingsProvider()
        val sessionId = existingSessionId ?: UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()
        val scheme = if (target.protocol.equals("https", ignoreCase = true)) "https" else "http"

        val orderedIds = items.map { it.id }
        val progressMap = ConcurrentHashMap<String, FileProgressItem>()
        val fileSpeeds = ConcurrentHashMap<String, Long>()
        val shaCache = ConcurrentHashMap<String, String>()
        val quickHashCache = ConcurrentHashMap<String, String>()
        val lastUiEmitMs = AtomicLong(0L)
        val fatalErrorRef = AtomicReference<String?>(null)
        val networkPausedRef = AtomicBoolean(false)

        for (item in items) {
            progressMap[item.id] = FileProgressItem(
                fileId = item.id,
                fileName = item.fileName,
                relativePath = item.relativePath,
                size = item.size,
                status = FileTransferStatus.QUEUED
            )
        }

        fun snapshotFiles(): List<FileProgressItem> = orderedIds.mapNotNull { progressMap[it] }

        fun buildSession(
            status: SessionStatus,
            retryAttempt: Int = 0,
            retryDelay: Int = 0,
            banner: String? = null
        ): ActiveTransferSession = ActiveTransferSession(
            sessionId = sessionId,
            direction = TransferDirection.SEND,
            peerAlias = target.alias,
            peerIp = target.ip,
            peerPort = target.port,
            peerFingerprint = target.fingerprint,
            peerProtocol = scheme,
            status = status,
            files = snapshotFiles(),
            bytesPerSecond = fileSpeeds.values.sum(),
            retryAttempt = retryAttempt,
            retryDelaySeconds = retryDelay,
            statusBanner = banner,
            startedAtMs = startedAt
        )

        fun emitThrottled(status: SessionStatus, banner: String? = null, force: Boolean = false) {
            val now = System.currentTimeMillis()
            val prev = lastUiEmitMs.get()
            if (force || now - prev >= 140L) {
                if (force || lastUiEmitMs.compareAndSet(prev, now)) {
                    onSessionUpdate(buildSession(status = status, banner = banner))
                }
            }
        }

        fun persistCheckpoint(status: SessionStatus) {
            val filesNow = snapshotFiles()
            val allFinished = filesNow.all {
                it.status == FileTransferStatus.COMPLETED ||
                    it.status == FileTransferStatus.SKIPPED_COMPLETED ||
                    it.status == FileTransferStatus.CANCELLED
            }
            if (allFinished || status == SessionStatus.CANCELLED) {
                storage.removeResumableSession(sessionId)
                return
            }
            val persistedFiles = items.mapNotNull { item ->
                val p = progressMap[item.id] ?: return@mapNotNull null
                if (p.status == FileTransferStatus.CANCELLED) return@mapNotNull null
                PersistedFileEntry(
                    fileId = item.id,
                    fileName = item.fileName,
                    relativePath = item.relativePath,
                    mimeType = item.mimeType,
                    size = item.size,
                    bytesTransferred = p.bytesTransferred,
                    status = p.status.name,
                    uriString = item.uriString,
                    textContent = item.textContent,
                    sha256 = shaCache[item.id],
                    quickHash = quickHashCache[item.id],
                    lastModified = item.lastModified,
                    verifiedSha256 = p.verifiedSha256
                )
            }
            storage.upsertResumableSession(
                PersistedSessionRecord(
                    sessionId = sessionId,
                    direction = TransferDirection.SEND.name,
                    peerAlias = target.alias,
                    peerIp = target.ip,
                    peerPort = target.port,
                    peerFingerprint = target.fingerprint,
                    peerProtocol = scheme,
                    createdAtEpochMs = startedAt,
                    updatedAtEpochMs = System.currentTimeMillis(),
                    status = status.name,
                    files = persistedFiles
                )
            )
        }

        try {
            // 1. Fast-Start Fingerprinting (eliminates multi-second/minute upfront hashing wait on big files!)
            //    - Computes <5ms quickHash (size + first/last 64KB) for every file
            //    - Computes full SHA-256 upfront ONLY for small files (<= 16 MB) when verifySha256 is enabled
            emitThrottled(SessionStatus.PREPARING, banner = "Preparing fast-start fingerprints...", force = true)
            for (item in items) {
                ensureNotStopped()
                if (cancelledFileIds.contains(item.id)) {
                    progressMap[item.id] = progressMap[item.id]!!.copy(
                        bytesPerSecond = 0L,
                        status = FileTransferStatus.CANCELLED,
                        stageLabel = "Cancelled",
                        errorMessage = "Cancelled by user"
                    )
                    continue
                }
                val qh = computeItemQuickHash(item)
                if (qh != null) quickHashCache[item.id] = qh
                if (settings.verifySha256 && item.size <= FAST_FULL_HASH_THRESHOLD_BYTES) {
                    progressMap[item.id] = progressMap[item.id]!!.copy(
                        status = FileTransferStatus.HASHING,
                        stageLabel = "Hashing"
                    )
                    val sha = computeItemSha256(item)
                    if (sha != null) shaCache[item.id] = sha
                    progressMap[item.id] = progressMap[item.id]!!.copy(
                        status = FileTransferStatus.QUEUED,
                        stageLabel = null
                    )
                }
            }

            // 2. Handshake: POST /api/localsend/v2/prepare-upload
            emitThrottled(
                SessionStatus.WAITING_APPROVAL,
                banner = "Waiting for ${target.alias} to accept (${scheme.uppercase()})...",
                force = true
            )

            val fileDtos = LinkedHashMap<String, FileMetaDto>()
            for (item in items) {
                if (cancelledFileIds.contains(item.id)) continue
                fileDtos[item.id] = FileMetaDto(
                    id = item.id,
                    fileName = item.fileName,
                    size = item.size,
                    fileType = item.mimeType,
                    sha256 = shaCache[item.id],
                    quickHash = quickHashCache[item.id],
                    preview = item.textContent?.take(200),
                    relativePath = item.relativePath,
                    lastModified = item.lastModified
                )
            }

            val prepareBody = PrepareUploadRequestDto(
                info = DeviceInfoDto(
                    alias = settings.alias,
                    version = "2.1",
                    deviceModel = NetworkUtils.getDeviceModel(),
                    deviceType = "mobile",
                    fingerprint = settings.fingerprint,
                    port = settings.port,
                    protocol = if (settings.httpsEnabled) "https" else "http",
                    resumableV1 = true
                ),
                files = fileDtos,
                sessionId = existingSessionId
            )

            val pinQuery = if (!pin.isNullOrBlank()) "?pin=${urlEncode(pin)}" else ""
            val prepareUrl = "$scheme://${target.ip}:${target.port}/api/localsend/v2/prepare-upload$pinQuery"
            val prepareRequest = Request.Builder()
                .url(prepareUrl)
                .post(prepareReqAdapter.toJson(prepareBody).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val prepareResponse = executePrepare(prepareRequest)
                ?: run {
                    persistCheckpoint(SessionStatus.FAILED)
                    emitThrottled(SessionStatus.FAILED, banner = "Could not connect to ${target.alias}", force = true)
                    return@withContext
                }

            val negotiatedSessionId = prepareResponse.sessionId.ifBlank { sessionId }
            val completedSet = prepareResponse.completedFiles?.toSet().orEmpty()
            val resumeOffsets = prepareResponse.resumeOffsets.orEmpty()

            for (item in items) {
                when {
                    completedSet.contains(item.id) -> {
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = item.size,
                            resumedFromBytes = item.size,
                            status = FileTransferStatus.SKIPPED_COMPLETED,
                            stageLabel = "Skipped",
                            verifiedSha256 = true
                        )
                    }
                    (resumeOffsets[item.id] ?: 0L) > 0L -> {
                        val off = resumeOffsets[item.id]!!
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = off,
                            resumedFromBytes = off,
                            status = FileTransferStatus.QUEUED,
                            stageLabel = "Resume ready"
                        )
                    }
                }
            }

            persistCheckpoint(SessionStatus.ACTIVE)
            emitThrottled(SessionStatus.ACTIVE, force = true)

            // 3. Parallel File Upload Pool (2–3 concurrent streams; heavy >=50 MB files capped to max 2 streams)
            val maxParallel = settings.maxParallelStreams.coerceIn(1, 3)
            val streamSemaphore = Semaphore(maxParallel)
            val heavyFileSemaphore = Semaphore(minOf(2, maxParallel))

            val pendingItems = items.filter { item ->
                val st = progressMap[item.id]?.status
                st != FileTransferStatus.SKIPPED_COMPLETED &&
                    st != FileTransferStatus.COMPLETED &&
                    st != FileTransferStatus.CANCELLED
            }

            coroutineScope {
                pendingItems.map { item ->
                    async(Dispatchers.IO) {
                        if (cancelledFileIds.contains(item.id)) {
                            fileSpeeds.remove(item.id)
                            progressMap[item.id] = progressMap[item.id]!!.copy(
                                bytesPerSecond = 0L,
                                status = FileTransferStatus.CANCELLED,
                                stageLabel = "Cancelled",
                                errorMessage = "Cancelled by user"
                            )
                            notifyRemoteCancelFile(target, scheme, negotiatedSessionId, item.id)
                            persistCheckpoint(SessionStatus.ACTIVE)
                            emitThrottled(SessionStatus.ACTIVE, force = true)
                            return@async
                        }

                        val token = prepareResponse.files[item.id] ?: return@async
                        val isHeavy = item.size >= HEAVY_FILE_THRESHOLD_BYTES

                        val runUpload: suspend () -> Unit = {
                            if (fatalErrorRef.get() == null && !networkPausedRef.get()) {
                                uploadFileWithResumeLoop(
                                    target = target,
                                    scheme = scheme,
                                    negotiatedSessionId = negotiatedSessionId,
                                    item = item,
                                    token = token,
                                    initialOffset = resumeOffsets[item.id] ?: 0L,
                                    maxRetries = if (settings.autoRetryBackoff) 8 else 1,
                                    progressMap = progressMap,
                                    fileSpeeds = fileSpeeds,
                                    fatalErrorRef = fatalErrorRef,
                                    networkPausedRef = networkPausedRef,
                                    onEmit = { st, attempt, delaySec, banner, force ->
                                        if (attempt > 0) {
                                            onSessionUpdate(buildSession(st, attempt, delaySec, banner))
                                        } else {
                                            emitThrottled(st, banner, force)
                                        }
                                    },
                                    onPersist = { st -> persistCheckpoint(st) },
                                    onFileCompleted = onFileCompleted
                                )
                            }
                        }

                        streamSemaphore.withPermit {
                            if (cancelledFileIds.contains(item.id)) {
                                fileSpeeds.remove(item.id)
                                progressMap[item.id] = progressMap[item.id]!!.copy(
                                    bytesPerSecond = 0L,
                                    status = FileTransferStatus.CANCELLED,
                                    stageLabel = "Cancelled",
                                    errorMessage = "Cancelled by user"
                                )
                                notifyRemoteCancelFile(target, scheme, negotiatedSessionId, item.id)
                                persistCheckpoint(SessionStatus.ACTIVE)
                                emitThrottled(SessionStatus.ACTIVE, force = true)
                            } else if (isHeavy) {
                                heavyFileSemaphore.withPermit { runUpload() }
                            } else {
                                runUpload()
                            }
                        }
                    }
                }.awaitAll()
            }

            fileSpeeds.clear()
            ensureNotStopped()

            if (networkPausedRef.get()) {
                persistCheckpoint(SessionStatus.PAUSED)
                emitThrottled(
                    SessionStatus.PAUSED,
                    banner = "Paused after network drop — will auto-resume when Wi-Fi returns",
                    force = true
                )
                return@withContext
            }

            val fatalErr = fatalErrorRef.get()
            if (fatalErr != null) {
                persistCheckpoint(SessionStatus.FAILED)
                emitThrottled(SessionStatus.FAILED, banner = fatalErr, force = true)
                return@withContext
            }

            val finalFiles = snapshotFiles()
            val allCancelled = finalFiles.isNotEmpty() && finalFiles.all { it.status == FileTransferStatus.CANCELLED }
            val anyFailed = finalFiles.any { it.status == FileTransferStatus.FAILED }
            val cancelledCount = finalFiles.count { it.status == FileTransferStatus.CANCELLED }
            val finalStatus = when {
                allCancelled -> SessionStatus.CANCELLED
                anyFailed -> SessionStatus.FAILED
                else -> SessionStatus.COMPLETED
            }
            val finalBanner = when (finalStatus) {
                SessionStatus.CANCELLED -> "Transfer cancelled"
                SessionStatus.FAILED -> "Some files failed"
                else -> if (cancelledCount > 0) {
                    "Completed ($cancelledCount file(s) cancelled)"
                } else {
                    "All files sent successfully"
                }
            }
            persistCheckpoint(finalStatus)
            emitThrottled(
                finalStatus,
                banner = finalBanner,
                force = true
            )
        } catch (_: PausedException) {
            fileSpeeds.clear()
            for (id in orderedIds) {
                val cur = progressMap[id] ?: continue
                if (cur.status == FileTransferStatus.TRANSFERRING || cur.status == FileTransferStatus.RETRYING) {
                    progressMap[id] = cur.copy(bytesPerSecond = 0L, status = FileTransferStatus.PAUSED, stageLabel = "Paused")
                }
            }
            persistCheckpoint(SessionStatus.PAUSED)
            onSessionUpdate(buildSession(SessionStatus.PAUSED, banner = "Transfer paused — checkpoint saved"))
        } catch (_: CancelledException) {
            fileSpeeds.clear()
            notifyRemoteCancel(target, scheme, sessionId)
            for (id in orderedIds) {
                val cur = progressMap[id] ?: continue
                if (cur.status != FileTransferStatus.COMPLETED && cur.status != FileTransferStatus.SKIPPED_COMPLETED) {
                    progressMap[id] = cur.copy(bytesPerSecond = 0L, status = FileTransferStatus.CANCELLED, stageLabel = "Cancelled")
                }
            }
            persistCheckpoint(SessionStatus.CANCELLED)
            onSessionUpdate(buildSession(SessionStatus.CANCELLED, banner = "Transfer cancelled"))
        } catch (e: CancellationException) {
            fileSpeeds.clear()
            persistCheckpoint(SessionStatus.PAUSED)
            throw e
        } catch (e: Exception) {
            fileSpeeds.clear()
            persistCheckpoint(SessionStatus.FAILED)
            onSessionUpdate(buildSession(SessionStatus.FAILED, banner = e.message ?: "Transfer error"))
        }
    }

    private suspend fun uploadFileWithResumeLoop(
        target: DiscoveredDevice,
        scheme: String,
        negotiatedSessionId: String,
        item: SelectedTransferItem,
        token: String,
        initialOffset: Long,
        maxRetries: Int,
        progressMap: ConcurrentHashMap<String, FileProgressItem>,
        fileSpeeds: ConcurrentHashMap<String, Long>,
        fatalErrorRef: AtomicReference<String?>,
        networkPausedRef: AtomicBoolean,
        onEmit: (SessionStatus, Int, Int, String?, Boolean) -> Unit,
        onPersist: (SessionStatus) -> Unit,
        onFileCompleted: (CompletedTransferRecord) -> Unit
    ) {
        var offset = initialOffset
        var retryAttempt = 0
        var offsetAdjustments = 0

        try {
            while (true) {
                ensureNotStopped(item.id)
                if (fatalErrorRef.get() != null || networkPausedRef.get()) return

                progressMap[item.id] = progressMap[item.id]!!.copy(
                    bytesTransferred = offset,
                    resumedFromBytes = maxOf(progressMap[item.id]!!.resumedFromBytes, offset),
                    status = FileTransferStatus.TRANSFERRING,
                    stageLabel = if (offset > 0L) "Resuming" else "Transferring",
                    errorMessage = null
                )
                onEmit(
                    SessionStatus.ACTIVE,
                    0,
                    0,
                    if (offset > 0L) "Resumed ${item.fileName} from ${NetworkUtils.formatBytes(offset)}" else null,
                    true
                )

                val outcome = uploadSingleAttempt(
                    target = target,
                    scheme = scheme,
                    sessionId = negotiatedSessionId,
                    item = item,
                    token = token,
                    offset = offset,
                    onProgress = { sentTotal, speed ->
                        fileSpeeds[item.id] = speed
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = sentTotal,
                            bytesPerSecond = speed,
                            stageLabel = "Transferring",
                            status = FileTransferStatus.TRANSFERRING
                        )
                        onEmit(SessionStatus.ACTIVE, 0, 0, null, false)
                    }
                )

                fileSpeeds.remove(item.id)

                when (outcome) {
                    is UploadAttemptResult.Success -> {
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = item.size,
                            bytesPerSecond = 0L,
                            status = FileTransferStatus.COMPLETED,
                            stageLabel = if (outcome.verifiedSha256) "Verified" else "Sent",
                            verifiedSha256 = outcome.verifiedSha256
                        )
                        onPersist(SessionStatus.ACTIVE)
                        onFileCompleted(
                            CompletedTransferRecord(
                                id = UUID.randomUUID().toString(),
                                direction = TransferDirection.SEND.name,
                                fileName = item.fileName,
                                relativePath = item.relativePath,
                                size = item.size,
                                mimeType = item.mimeType,
                                peerAlias = target.alias,
                                savedUriOrPath = item.uriString,
                                verifiedSha256 = outcome.verifiedSha256,
                                resumedFromBytes = progressMap[item.id]!!.resumedFromBytes,
                                completedAtEpochMs = System.currentTimeMillis()
                            )
                        )
                        onEmit(SessionStatus.ACTIVE, 0, 0, null, true)
                        return
                    }

                    is UploadAttemptResult.FileCancelled -> {
                        throw FileCancelledException(item.id)
                    }

                    is UploadAttemptResult.OffsetConflict -> {
                        offset = outcome.receivedBytes.coerceIn(0L, item.size)
                        offsetAdjustments++
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = offset,
                            resumedFromBytes = offset,
                            bytesPerSecond = 0L,
                            stageLabel = "Syncing offset"
                        )
                        onPersist(SessionStatus.ACTIVE)
                        if (offsetAdjustments > 6) {
                            progressMap[item.id] = progressMap[item.id]!!.copy(
                                status = FileTransferStatus.FAILED,
                                stageLabel = "Failed",
                                errorMessage = "Repeated offset mismatch"
                            )
                            return
                        }
                        continue
                    }

                    is UploadAttemptResult.RetryableFailure -> {
                        ensureNotStopped(item.id)
                        offset = outcome.lastSentBytes.coerceAtLeast(offset)
                        retryAttempt++
                        if (retryAttempt > maxRetries) {
                            progressMap[item.id] = progressMap[item.id]!!.copy(
                                bytesTransferred = offset,
                                bytesPerSecond = 0L,
                                status = FileTransferStatus.PAUSED,
                                stageLabel = "Paused",
                                errorMessage = outcome.message
                            )
                            networkPausedRef.set(true)
                            onPersist(SessionStatus.PAUSED)
                            return
                        }

                        val delaySec = backoffSeconds(retryAttempt)
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = offset,
                            bytesPerSecond = 0L,
                            status = FileTransferStatus.RETRYING,
                            stageLabel = "Retry ${retryAttempt}/$maxRetries",
                            errorMessage = "Reconnecting in ${delaySec}s (${retryAttempt}/$maxRetries)..."
                        )
                        onPersist(SessionStatus.RETRYING)

                        // Wait with instant wakeup if Wi-Fi/Hotspot reconnects via ConnectivityManager!
                        val wokeEarly = waitBackoffWithReconnectWakeup(
                            delaySeconds = delaySec,
                            fileId = item.id,
                            onTick = { secLeft ->
                                onEmit(
                                    SessionStatus.RETRYING,
                                    retryAttempt,
                                    secLeft,
                                    "Network interrupted — retrying in ${secLeft}s (attempt $retryAttempt/$maxRetries)",
                                    true
                                )
                            }
                        )
                        if (wokeEarly) {
                            onEmit(
                                SessionStatus.ACTIVE,
                                0,
                                0,
                                "Network reconnected — resuming immediately!",
                                true
                            )
                        }
                    }

                    is UploadAttemptResult.FatalFailure -> {
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesPerSecond = 0L,
                            status = FileTransferStatus.FAILED,
                            stageLabel = "Failed",
                            errorMessage = outcome.message
                        )
                        fatalErrorRef.compareAndSet(null, outcome.message)
                        return
                    }
                }
            }
        } catch (_: FileCancelledException) {
            fileSpeeds.remove(item.id)
            progressMap[item.id] = progressMap[item.id]!!.copy(
                bytesPerSecond = 0L,
                status = FileTransferStatus.CANCELLED,
                stageLabel = "Cancelled",
                errorMessage = "Cancelled by user"
            )
            notifyRemoteCancelFile(target, scheme, negotiatedSessionId, item.id)
            onPersist(SessionStatus.ACTIVE)
            onEmit(SessionStatus.ACTIVE, 0, 0, "Cancelled ${item.fileName}", true)
        }
    }

    /**
     * Sleeps for [delaySeconds] while updating countdown every second AND immediately waking up
     * if [reconnectEvents] emits a Wi-Fi/Hotspot reconnect signal.
     */
    private suspend fun waitBackoffWithReconnectWakeup(
        delaySeconds: Int,
        fileId: String? = null,
        onTick: (Int) -> Unit
    ): Boolean {
        val reconnectFlow = reconnectEvents
        for (secLeft in delaySeconds downTo 1) {
            onTick(secLeft)
            val steps = 6
            val stepMs = 1000L / steps
            repeat(steps) {
                ensureNotStopped(fileId)
                if (reconnectFlow != null) {
                    val woke = coroutineScope {
                        val timerJob = async {
                            delay(stepMs)
                            false
                        }
                        val netJob = async {
                            reconnectFlow.first()
                            true
                        }
                        val res = select<Boolean> {
                            timerJob.onAwait { it }
                            netJob.onAwait { it }
                        }
                        timerJob.cancel()
                        netJob.cancel()
                        res
                    }
                    if (woke) return true
                } else {
                    delay(stepMs)
                }
            }
        }
        return false
    }

    private fun executePrepare(request: Request): PrepareUploadResponseDto? {
        val call = client.newCall(request)
        activeCalls.add(call)
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string().orEmpty()
                    val msg = when (resp.code) {
                        401 -> "Invalid PIN required by receiver"
                        403 -> "Receiver declined the transfer"
                        409 -> "Receiver is busy with another session"
                        507 -> "Insufficient free storage on receiver"
                        else -> "Handshake failed (HTTP ${resp.code}): $errText"
                    }
                    throw IOException(msg)
                }
                val body = resp.body?.string() ?: return null
                prepareRespAdapter.fromJson(body)
            }
        } catch (e: Exception) {
            if (pauseRequested.get()) throw PausedException()
            if (cancelRequested.get()) throw CancelledException()
            throw e
        } finally {
            activeCalls.remove(call)
        }
    }

    private sealed class UploadAttemptResult {
        data class Success(val verifiedSha256: Boolean) : UploadAttemptResult()
        data object FileCancelled : UploadAttemptResult()
        data class OffsetConflict(val receivedBytes: Long) : UploadAttemptResult()
        data class RetryableFailure(val lastSentBytes: Long, val message: String) : UploadAttemptResult()
        data class FatalFailure(val message: String) : UploadAttemptResult()
    }

    private suspend fun uploadSingleAttempt(
        target: DiscoveredDevice,
        scheme: String,
        sessionId: String,
        item: SelectedTransferItem,
        token: String,
        offset: Long,
        onProgress: (Long, Long) -> Unit
    ): UploadAttemptResult {
        val remainingBytes = (item.size - offset).coerceAtLeast(0L)
        var latestSent = offset

        val body = object : RequestBody() {
            override fun contentType(): MediaType = item.mimeType.ifBlank { "application/octet-stream" }.toMediaType()
            override fun contentLength(): Long = remainingBytes

            override fun writeTo(sink: BufferedSink) {
                val isRootUri = item.uriString?.startsWith("root:") == true
                openItemStream(item, if (isRootUri) offset else 0L).use { rawStream ->
                    if (!isRootUri) {
                        skipFully(rawStream, offset)
                    }
                    val buffer = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
                    var sentTotal = offset
                    var windowBytes = 0L
                    var windowStart = System.currentTimeMillis()
                    var lastEmit = windowStart

                    while (true) {
                        if (pauseRequested.get()) throw PausedException()
                        if (cancelRequested.get()) throw CancelledException()
                        if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
                        val read = rawStream.read(buffer)
                        if (read <= 0) break
                        sink.write(buffer, 0, read)
                        sentTotal += read
                        latestSent = sentTotal
                        windowBytes += read

                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 160L) {
                            val elapsed = (now - windowStart).coerceAtLeast(1L)
                            val speed = (windowBytes * 1000L) / elapsed
                            if (elapsed >= 1_200L) {
                                windowBytes = 0L
                                windowStart = now
                            }
                            onProgress(sentTotal, speed)
                            lastEmit = now
                        }
                    }
                    sink.flush()
                    onProgress(sentTotal, 0L)
                }
            }
        }

        val url = buildString {
            append(scheme).append("://").append(target.ip).append(':').append(target.port)
            append("/api/localsend/v2/upload")
            append("?sessionId=").append(urlEncode(sessionId))
            append("&fileId=").append(urlEncode(item.id))
            append("&token=").append(urlEncode(token))
            append("&offset=").append(offset)
        }

        val request = Request.Builder()
            .url(url)
            .header("Connection", "keep-alive")
            .post(body)
            .build()

        val call = client.newCall(request)
        activeCalls.add(call)
        activeFileCalls[item.id] = call
        return try {
            call.execute().use { resp ->
                val respBody = resp.body?.string().orEmpty()
                when {
                    resp.isSuccessful -> {
                        val verified = respBody.contains("\"verifiedSha256\":true")
                        UploadAttemptResult.Success(verifiedSha256 = verified)
                    }
                    resp.code == 410 -> {
                        UploadAttemptResult.FileCancelled
                    }
                    resp.code == 409 -> {
                        val parsed = runCatching { offsetErrAdapter.fromJson(respBody) }.getOrNull()
                        if (parsed != null) {
                            UploadAttemptResult.OffsetConflict(parsed.receivedBytes)
                        } else {
                            UploadAttemptResult.RetryableFailure(latestSent, "Conflict (HTTP 409)")
                        }
                    }
                    resp.code == 507 -> {
                        UploadAttemptResult.FatalFailure("Insufficient free storage on receiver")
                    }
                    resp.code == 403 || resp.code == 404 || resp.code == 422 -> {
                        UploadAttemptResult.FatalFailure("Peer rejected file (HTTP ${resp.code})")
                    }
                    else -> {
                        UploadAttemptResult.RetryableFailure(latestSent, "HTTP ${resp.code}")
                    }
                }
            }
        } catch (e: PausedException) {
            throw e
        } catch (e: CancelledException) {
            throw e
        } catch (e: FileCancelledException) {
            throw e
        } catch (e: Exception) {
            if (pauseRequested.get()) throw PausedException()
            if (cancelRequested.get()) throw CancelledException()
            if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
            if (!coroutineContext.isActive) throw CancellationException("Upload cancelled")
            UploadAttemptResult.RetryableFailure(latestSent, e.message ?: "Network interrupted")
        } finally {
            activeFileCalls.remove(item.id, call)
            activeCalls.remove(call)
        }
    }

    private fun openItemStream(item: SelectedTransferItem, offset: Long = 0L): InputStream {
        if (item.textContent != null) {
            return ByteArrayInputStream(item.textContent.toByteArray(Charsets.UTF_8))
        }
        val uriStr = item.uriString ?: throw IOException("Source URI missing for ${item.fileName}")
        val uri = Uri.parse(uriStr)
        if (uri.scheme == "root") {
            val path = uri.path ?: throw IOException("Invalid root path for ${item.fileName}")
            return rootManager?.openRootReadStream(path, offset)
                ?: throw IOException("Root engine unavailable for ${item.fileName}")
        }
        if (uri.scheme == "file") {
            val path = uri.path ?: throw IOException("Invalid file path for ${item.fileName}")
            val f = java.io.File(path)
            if (!f.canRead() && rootManager != null) {
                return rootManager.openRootReadStream(path, offset)
            }
            return java.io.FileInputStream(f)
        }
        return context.contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot open file ${item.fileName} (permission may have expired)")
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        if (bytesToSkip <= 0L) return
        if (input is java.io.FileInputStream) {
            val sought = runCatching {
                input.channel.position(bytesToSkip)
                true
            }.getOrDefault(false)
            if (sought) return
        }
        var remaining = bytesToSkip
        val discard = ByteArray(128 * 1024)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (read <= 0) break
                remaining -= read
            }
        }
    }

    private fun computeItemQuickHash(item: SelectedTransferItem): String? {
        if (item.textContent != null) {
            return NetworkUtils.computeQuickHash(item.textContent.toByteArray(Charsets.UTF_8))
        }
        val uriStr = item.uriString ?: return null
        val uri = Uri.parse(uriStr)
        if (uri.scheme == "root") {
            val path = uri.path ?: return null
            return rootManager?.computeRootQuickHash(path, item.size)
        }
        if (uri.scheme == "file") {
            val file = uri.path?.let { java.io.File(it) } ?: return null
            if (!file.canRead() && rootManager != null) {
                return rootManager.computeRootQuickHash(file.absolutePath, item.size)
            }
            return NetworkUtils.computeQuickHash(file)
        }
        return runCatching {
            NetworkUtils.computeQuickHash(context.contentResolver, uri, item.size)
        }.getOrNull()
    }

    private fun computeItemSha256(item: SelectedTransferItem): String? {
        if (item.textContent != null) {
            return NetworkUtils.computeSha256(item.textContent.toByteArray(Charsets.UTF_8))
        }
        val uriStr = item.uriString ?: return null
        val uri = Uri.parse(uriStr)
        if (uri.scheme == "root") {
            val path = uri.path ?: return null
            return rootManager?.computeRootSha256(path)
        }
        if (uri.scheme == "file") {
            val file = uri.path?.let { java.io.File(it) } ?: return null
            if (!file.canRead() && rootManager != null) {
                return rootManager.computeRootSha256(file.absolutePath)
            }
            return runCatching { NetworkUtils.computeSha256(file) }.getOrNull()
        }
        return runCatching {
            NetworkUtils.computeSha256(context.contentResolver, uri)
        }.getOrNull()
    }

    private fun notifyRemoteCancel(target: DiscoveredDevice, scheme: String, sessionId: String) {
        runCatching {
            val req = Request.Builder()
                .url("$scheme://${target.ip}:${target.port}/api/localsend/v2/cancel?sessionId=${urlEncode(sessionId)}")
                .post("".toRequestBody(null))
                .build()
            client.newCall(req).execute().close()
        }
    }

    private fun notifyRemoteCancelFile(
        target: DiscoveredDevice,
        scheme: String,
        sessionId: String,
        fileId: String
    ) {
        runCatching {
            val req = Request.Builder()
                .url(
                    "$scheme://${target.ip}:${target.port}/api/localsend/v2/cancel-file" +
                        "?sessionId=${urlEncode(sessionId)}&fileId=${urlEncode(fileId)}"
                )
                .post("".toRequestBody(null))
                .build()
            client.newCall(req).execute().close()
        }
    }

    private suspend fun ensureNotStopped(fileId: String? = null) {
        if (pauseRequested.get()) throw PausedException()
        if (cancelRequested.get()) throw CancelledException()
        if (fileId != null && cancelledFileIds.contains(fileId)) throw FileCancelledException(fileId)
        if (!coroutineContext.isActive) throw CancellationException()
    }

    private fun backoffSeconds(attempt: Int): Int = when (attempt) {
        1 -> 1
        2 -> 2
        3 -> 4
        4 -> 8
        else -> 15
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private class PausedException : Exception()
    private class CancelledException : Exception()
    private class FileCancelledException(val fileId: String) : Exception()

    companion object {
        private const val FAST_FULL_HASH_THRESHOLD_BYTES = 16L * 1024 * 1024 // 16 MB
        private const val HEAVY_FILE_THRESHOLD_BYTES = 50L * 1024 * 1024     // 50 MB
    }
}

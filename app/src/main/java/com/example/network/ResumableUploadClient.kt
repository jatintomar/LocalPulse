package com.example.network

import android.content.Context
import android.net.Uri
import com.example.data.PartialStorageManager
import com.example.data.TransferDiagnosticLog
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.model.CompletedTransferRecord
import com.example.model.DeltaApplyResultDto
import com.example.model.DeltaManifestResponseDto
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
import kotlinx.coroutines.channels.Channel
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
import java.util.concurrent.atomic.AtomicInteger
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
            .connectionPool(ConnectionPool(16, 60, TimeUnit.SECONDS))
            .retryOnConnectionFailure(false)
    ).build()

    private val prepareReqAdapter = NetworkUtils.moshi.adapter(PrepareUploadRequestDto::class.java)
    private val prepareRespAdapter = NetworkUtils.moshi.adapter(PrepareUploadResponseDto::class.java)
    private val offsetErrAdapter = NetworkUtils.moshi.adapter(OffsetMismatchErrorDto::class.java)
    private val deltaManifestAdapter = NetworkUtils.moshi.adapter(DeltaManifestResponseDto::class.java)
    private val deltaApplyAdapter = NetworkUtils.moshi.adapter(DeltaApplyResultDto::class.java)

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
        secondaryTargetIp: String? = null,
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
        val cleanSecondaryIp = secondaryTargetIp
            ?.trim()
            ?.takeIf { it.isNotBlank() && it != target.ip && settings.dualPathMultipathEnabled }

        val orderedIds = items.map { it.id }
        val progressMap = ConcurrentHashMap<String, FileProgressItem>()
        val fileSpeeds = ConcurrentHashMap<String, Long>()
        val primaryLinkSpeeds = ConcurrentHashMap<String, Long>()
        val secondaryLinkSpeeds = ConcurrentHashMap<String, Long>()
        val primaryLinkLabel = TlsCertManager.classifyPeerLinkLabel(target.ip)
        val secondaryLinkLabel = cleanSecondaryIp?.let { TlsCertManager.classifyPeerLinkLabel(it) }
        val shaCache = ConcurrentHashMap<String, String>()
        val quickHashCache = ConcurrentHashMap<String, String>()
        val lastUiEmitMs = AtomicLong(0L)
        val fatalErrorRef = AtomicReference<String?>(null)
        val networkPausedRef = AtomicBoolean(false)
        val transportLabelRef = AtomicReference<String?>(
            if (cleanSecondaryIp != null) "Adaptive Dual-Path: $primaryLinkLabel + $secondaryLinkLabel" else primaryLinkLabel
        )
        val multipathScheduler = DynamicMultipathScheduler(
            primaryIp = target.ip,
            secondaryIp = cleanSecondaryIp,
            primaryLabel = primaryLinkLabel,
            secondaryLabel = secondaryLinkLabel
        )
        val hasRootItems = items.any { it.uriString?.startsWith("root:") == true }
        val rootFastPathActive = rootManager != null && (settings.useRootInNormalMode || hasRootItems)

        if (cleanSecondaryIp != null && rootManager != null) {
            runCatching { rootManager.applyDualPathPolicyRouting(target.ip, cleanSecondaryIp) }
        }
        TransferDiagnosticLog.log(
            "TRANSFER",
            "Starting send to ${target.alias} (${target.ip}:${target.port}) — ${items.size} item(s), " +
                "${NetworkUtils.formatBytes(items.sumOf { it.size })}" +
                (if (cleanSecondaryIp != null) ", Dual-Path + $cleanSecondaryIp" else "") +
                (if (rootFastPathActive) ", Zero-FUSE Root I/O ON" else "")
        )

        val speedHistoryLock = Any()
        val speedHistory = ArrayDeque<Long>(42)
        var peakBytesPerSecond = 0L
        var lastSpeedSampleMs = 0L
        var completedAtMs: Long? = null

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
        ): ActiveTransferSession {
            val currentSpeed = fileSpeeds.values.sum()
            val primarySpeed = primaryLinkSpeeds.values.sum()
            val secondarySpeed = secondaryLinkSpeeds.values.sum()
            val historySnapshot: List<Long>
            val peakSnapshot: Long
            synchronized(speedHistoryLock) {
                if (currentSpeed > peakBytesPerSecond) peakBytesPerSecond = currentSpeed
                val now = System.currentTimeMillis()
                if (currentSpeed > 0L && now - lastSpeedSampleMs >= 300L) {
                    if (speedHistory.size >= 40) speedHistory.removeFirst()
                    speedHistory.addLast(currentSpeed)
                    lastSpeedSampleMs = now
                }
                if ((status == SessionStatus.COMPLETED || status == SessionStatus.FAILED || status == SessionStatus.CANCELLED) &&
                    completedAtMs == null
                ) {
                    completedAtMs = now
                }
                historySnapshot = speedHistory.toList()
                peakSnapshot = peakBytesPerSecond
            }
            return ActiveTransferSession(
                sessionId = sessionId,
                direction = TransferDirection.SEND,
                peerAlias = target.alias,
                peerIp = target.ip,
                peerPort = target.port,
                peerFingerprint = target.fingerprint,
                peerProtocol = scheme,
                status = status,
                files = snapshotFiles(),
                bytesPerSecond = currentSpeed,
                retryAttempt = retryAttempt,
                retryDelaySeconds = retryDelay,
                statusBanner = banner,
                startedAtMs = startedAt,
                completedAtMs = completedAtMs,
                speedHistory = historySnapshot,
                peakBytesPerSecond = peakSnapshot,
                transportSummary = transportLabelRef.get(),
                primaryLinkSpeedBps = if (primarySpeed > 0L) primarySpeed else if (cleanSecondaryIp == null) currentSpeed else 0L,
                secondaryLinkSpeedBps = secondarySpeed,
                primaryLinkLabel = primaryLinkLabel,
                secondaryLinkLabel = secondaryLinkLabel
            )
        }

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
            // 1. Adaptive Parallel + Batched Fast-Start Fingerprinting:
            //    - Never spawns per-file `su` shells (eliminates 30-min hang on huge Android/data folders like WhatsApp)
            //    - Huge batches (>250 files) start in <1s using fast metadata / parallel quickHash
            //    - Small/medium root batches use 120-path batched sha256sum; normal files hash in parallel (4 workers)
            emitThrottled(SessionStatus.PREPARING, banner = "Preparing fast-start fingerprints (0/${items.size})...", force = true)
            val activeItems = ArrayList<SelectedTransferItem>(items.size)
            for (item in items) {
                ensureNotStopped()
                if (cancelledFileIds.contains(item.id)) {
                    progressMap[item.id] = progressMap[item.id]!!.copy(
                        bytesPerSecond = 0L,
                        status = FileTransferStatus.CANCELLED,
                        stageLabel = "Cancelled",
                        errorMessage = "Cancelled by user"
                    )
                } else {
                    activeItems.add(item)
                }
            }

            fun isRootBackedItem(it: SelectedTransferItem): Boolean {
                val u = it.uriString ?: return false
                if (u.startsWith("root:")) return true
                if (u.startsWith("file:")) {
                    val path = Uri.parse(u).path ?: return false
                    return !java.io.File(path).canRead()
                }
                return false
            }

            val totalActive = activeItems.size.coerceAtLeast(1)
            val fingerprintedCount = AtomicInteger(0)
            val isHugeTransfer = activeItems.size > ROOT_BATCH_PREHASH_MAX_COUNT

            if (isHugeTransfer) {
                val normalQuickTargets = ArrayList<SelectedTransferItem>()
                for (item in activeItems) {
                    if (isRootBackedItem(item) || activeItems.size > PARALLEL_QUICKHASH_MAX_FILES) {
                        quickHashCache[item.id] = "m:${item.size}:${item.lastModified ?: 0L}"
                        fingerprintedCount.incrementAndGet()
                    } else {
                        normalQuickTargets.add(item)
                    }
                }
                if (normalQuickTargets.isNotEmpty()) {
                    val hashSem = Semaphore(4)
                    coroutineScope {
                        normalQuickTargets.map { item ->
                            async(Dispatchers.IO) {
                                hashSem.withPermit {
                                    ensureNotStopped()
                                    val qh = computeItemQuickHash(item)
                                    if (qh != null) quickHashCache[item.id] = qh
                                    val done = fingerprintedCount.incrementAndGet()
                                    emitThrottled(
                                        SessionStatus.PREPARING,
                                        banner = "Preparing fast-start fingerprints ($done/$totalActive)...",
                                        force = false
                                    )
                                }
                            }
                        }.awaitAll()
                    }
                }
            } else {
                val rootBatchItems = ArrayList<SelectedTransferItem>()
                val normalItems = ArrayList<SelectedTransferItem>()
                for (item in activeItems) {
                    if (isRootBackedItem(item)) rootBatchItems.add(item) else normalItems.add(item)
                }

                if (rootBatchItems.isNotEmpty()) {
                    if (settings.verifySha256 && rootManager != null) {
                        val shaTargets = rootBatchItems.filter { it.size <= FAST_FULL_HASH_THRESHOLD_BYTES }
                        val pathByItemId = LinkedHashMap<String, String>(shaTargets.size)
                        for (it in shaTargets) {
                            val p = it.uriString?.let { s -> Uri.parse(s).path }
                            if (!p.isNullOrBlank()) pathByItemId[it.id] = p
                        }
                        val baseDone = fingerprintedCount.get()
                        val shaMap = rootManager.computeRootSha256Batch(pathByItemId.values.toList()) { chunkDone ->
                            emitThrottled(
                                SessionStatus.PREPARING,
                                banner = "Preparing fast-start fingerprints (${baseDone + chunkDone}/$totalActive)...",
                                force = false
                            )
                        }
                        for (item in rootBatchItems) {
                            val p = pathByItemId[item.id]
                            val sha = p?.let { shaMap[it] ?: shaMap[rootManager.toRootStoragePath(it)] }
                            if (sha != null) {
                                shaCache[item.id] = sha
                                quickHashCache[item.id] = sha.take(32)
                            } else {
                                quickHashCache[item.id] = "r:${item.size}:${item.lastModified ?: 0L}"
                            }
                            fingerprintedCount.incrementAndGet()
                        }
                    } else {
                        for (item in rootBatchItems) {
                            quickHashCache[item.id] = "r:${item.size}:${item.lastModified ?: 0L}"
                            fingerprintedCount.incrementAndGet()
                        }
                    }
                }

                if (normalItems.isNotEmpty()) {
                    val hashSem = Semaphore(4)
                    coroutineScope {
                        normalItems.map { item ->
                            async(Dispatchers.IO) {
                                hashSem.withPermit {
                                    ensureNotStopped()
                                    val qh = computeItemQuickHash(item)
                                    if (qh != null) quickHashCache[item.id] = qh
                                    if (settings.verifySha256 && item.size <= FAST_FULL_HASH_THRESHOLD_BYTES) {
                                        val sha = computeItemSha256(item)
                                        if (sha != null) shaCache[item.id] = sha
                                    }
                                    val done = fingerprintedCount.incrementAndGet()
                                    emitThrottled(
                                        SessionStatus.PREPARING,
                                        banner = "Preparing fast-start fingerprints ($done/$totalActive)...",
                                        force = false
                                    )
                                }
                            }
                        }.awaitAll()
                    }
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
                sessionId = existingSessionId,
                conflictPolicy = settings.conflictPolicy.name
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
            val completedChunksMap = prepareResponse.completedChunks.orEmpty()
            val negotiatedChunkSize = prepareResponse.chunkSizeBytes ?: CHUNK_SIZE_DEFAULT_BYTES

            for (item in items) {
                val existingChunks = completedChunksMap[item.id].orEmpty()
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
                    existingChunks.isNotEmpty() -> {
                        val resumedBytes = (existingChunks.size.toLong() * negotiatedChunkSize).coerceAtMost(item.size)
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = resumedBytes,
                            resumedFromBytes = resumedBytes,
                            status = FileTransferStatus.QUEUED,
                            stageLabel = "Chunk resume ready"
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

            val pendingItems = items.filter { item ->
                val st = progressMap[item.id]?.status
                st != FileTransferStatus.SKIPPED_COMPLETED &&
                    st != FileTransferStatus.COMPLETED &&
                    st != FileTransferStatus.CANCELLED
            }

            // 3A. On-the-Fly Small-File Turbo Batching (<2 MB, >= 4 files)
            val eligibleForBatch = if (settings.smallFileBatchEnabled && prepareResponse.supportsBatchStream) {
                pendingItems.filter { item ->
                    item.size in 1L..SMALL_FILE_BATCH_THRESHOLD_BYTES &&
                        (resumeOffsets[item.id] ?: 0L) == 0L &&
                        completedChunksMap[item.id].isNullOrEmpty() &&
                        prepareResponse.files.containsKey(item.id)
                }
            } else {
                emptyList()
            }

            val batchSetIds = if (eligibleForBatch.size >= SMALL_FILE_BATCH_MIN_COUNT) {
                eligibleForBatch.map { it.id }.toSet()
            } else {
                emptySet()
            }

            if (batchSetIds.isNotEmpty()) {
                val baseLabel = if (cleanSecondaryIp != null) {
                    "Adaptive Dual-Path + Turbo Batch"
                } else if (rootFastPathActive) {
                    "Zero-FUSE Root Turbo Stream"
                } else {
                    "Small-File Turbo Stream"
                }
                transportLabelRef.set(baseLabel)
                val batchedChunks = eligibleForBatch.chunked(350)
                val verifiedShaIds = if (settings.verifySha256) shaCache.keys.toSet() else emptySet()
                val batchSemaphore = Semaphore(2)
                coroutineScope {
                    batchedChunks.mapIndexed { idx, batch ->
                        async(Dispatchers.IO) {
                            batchSemaphore.withPermit {
                                val (chosenIp, _) = multipathScheduler.acquireNextPath()
                                val batchStartMs = System.currentTimeMillis()
                                try {
                                    val ok = uploadSmallFileBatch(
                                        targetIp = chosenIp,
                                        targetPort = target.port,
                                        targetAlias = target.alias,
                                        targetFingerprint = target.fingerprint,
                                        scheme = scheme,
                                        sessionId = negotiatedSessionId,
                                        batch = batch,
                                        tokens = prepareResponse.files,
                                        verifiedShaIds = verifiedShaIds,
                                        progressMap = progressMap,
                                        fileSpeeds = fileSpeeds,
                                        speedKey = "__batch_$idx",
                                        useRootZeroFuse = rootFastPathActive,
                                        onEmit = { st, banner, force -> emitThrottled(st, banner, force) },
                                        onFileCompleted = onFileCompleted
                                    )
                                    val elapsedMs = (System.currentTimeMillis() - batchStartMs).coerceAtLeast(1L)
                                    if (ok) {
                                        multipathScheduler.recordSuccess(chosenIp, batch.sumOf { it.size }, elapsedMs, elapsedMs / 4)
                                        persistCheckpoint(SessionStatus.ACTIVE)
                                    } else {
                                        multipathScheduler.recordFailure(chosenIp, "batch stream failed")
                                    }
                                } finally {
                                    multipathScheduler.releasePath(chosenIp)
                                }
                            }
                        }
                    }.awaitAll()
                }
            }

            // 3B. Parallel Upload Pool (Multi-Stream Chunked for >50 MB + Dual-Path Multipath across Wi-Fi & USB)
            val remainingAfterBatch = pendingItems.filter { item ->
                val st = progressMap[item.id]?.status
                st != FileTransferStatus.COMPLETED &&
                    st != FileTransferStatus.SKIPPED_COMPLETED &&
                    st != FileTransferStatus.CANCELLED
            }

            val maxParallel = settings.maxParallelStreams.coerceIn(1, 6)
            val streamSemaphore = Semaphore(if (cleanSecondaryIp != null) maxOf(4, maxParallel) else maxParallel)
            val heavyFileSemaphore = Semaphore(if (cleanSecondaryIp != null) 2 else minOf(2, maxParallel))

            coroutineScope {
                remainingAfterBatch.mapIndexed { itemIdx, item ->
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
                        val canUseDelta = prepareResponse.supportsDeltaBlocks &&
                            item.size >= DeltaBlockEngine.MIN_DELTA_FILE_BYTES &&
                            item.textContent == null &&
                            (resumeOffsets[item.id] ?: 0L) == 0L &&
                            completedChunksMap[item.id].isNullOrEmpty()
                        val canUseChunked = settings.chunkedLargeFilesEnabled &&
                            prepareResponse.supportsChunkedUpload &&
                            isHeavy &&
                            item.textContent == null &&
                            (resumeOffsets[item.id] ?: 0L) == 0L

                        val runUpload: suspend () -> Unit = {
                            if (fatalErrorRef.get() == null && !networkPausedRef.get()) {
                                // 1) Sub-Chunk Delta / Block Deduplication for large modified files (>= 4 MB)
                                val deltaCompleted = if (canUseDelta) {
                                    tryUploadFileDelta(
                                        target = target,
                                        scheme = scheme,
                                        sessionId = negotiatedSessionId,
                                        item = item,
                                        token = token,
                                        progressMap = progressMap,
                                        fileSpeeds = fileSpeeds,
                                        onEmit = { st, banner, force -> emitThrottled(st, banner, force) },
                                        onPersist = { st -> persistCheckpoint(st) },
                                        onFileCompleted = onFileCompleted
                                    )
                                } else false

                                if (!deltaCompleted && fatalErrorRef.get() == null && !networkPausedRef.get() && !cancelledFileIds.contains(item.id)) {
                                    if (canUseChunked) {
                                        val chunkWorkers = if (cleanSecondaryIp != null) 6 else maxOf(4, minOf(6, maxParallel + 1))
                                        transportLabelRef.set(
                                            if (cleanSecondaryIp != null) multipathScheduler.formatWeightSummary()
                                            else "Multi-Stream Chunked (${chunkWorkers}x)"
                                        )
                                        val chunkedSuccess = uploadLargeFileChunked(
                                            target = target,
                                            secondaryIp = cleanSecondaryIp,
                                            scheduler = multipathScheduler,
                                            transportLabelRef = transportLabelRef,
                                            scheme = scheme,
                                            sessionId = negotiatedSessionId,
                                            item = item,
                                            token = token,
                                            baseChunkSize = negotiatedChunkSize,
                                            alreadyDoneChunks = completedChunksMap[item.id].orEmpty().toSet(),
                                            workerCount = chunkWorkers,
                                            maxRetries = if (settings.autoRetryBackoff) 5 else 1,
                                            progressMap = progressMap,
                                            fileSpeeds = fileSpeeds,
                                            primaryLinkSpeeds = primaryLinkSpeeds,
                                            secondaryLinkSpeeds = secondaryLinkSpeeds,
                                            onEmit = { st, banner, force -> emitThrottled(st, banner, force) },
                                            onPersist = { st -> persistCheckpoint(st) },
                                            onFileCompleted = onFileCompleted
                                        )
                                        if (!chunkedSuccess && fatalErrorRef.get() == null && !networkPausedRef.get() && !cancelledFileIds.contains(item.id)) {
                                            val (chosenIp, _) = multipathScheduler.acquireNextPath()
                                            try {
                                                uploadFileWithResumeLoop(
                                                    target = target.copy(ip = chosenIp),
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
                                                    scheduler = multipathScheduler,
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
                                            } finally {
                                                multipathScheduler.releasePath(chosenIp)
                                            }
                                        }
                                    } else {
                                        val (chosenIp, _) = multipathScheduler.acquireNextPath()
                                        try {
                                            uploadFileWithResumeLoop(
                                                target = target.copy(ip = chosenIp),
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
                                                scheduler = multipathScheduler,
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
                                        } finally {
                                            multipathScheduler.releasePath(chosenIp)
                                        }
                                    }
                                }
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
            val failedItems = finalFiles.filter { it.status == FileTransferStatus.FAILED }
            val anyFailed = failedItems.isNotEmpty()
            val cancelledCount = finalFiles.count { it.status == FileTransferStatus.CANCELLED }

            // Record failed files in history so users get 1-Tap "Retry Failed" on TransfersScreen!
            val nowDone = System.currentTimeMillis()
            val itemById = items.associateBy { it.id }
            for (failed in failedItems) {
                val src = itemById[failed.fileId]
                onFileCompleted(
                    CompletedTransferRecord(
                        id = UUID.randomUUID().toString(),
                        direction = TransferDirection.SEND.name,
                        fileName = failed.fileName,
                        relativePath = failed.relativePath,
                        size = failed.size,
                        mimeType = src?.mimeType ?: "application/octet-stream",
                        peerAlias = target.alias,
                        savedUriOrPath = src?.uriString,
                        verifiedSha256 = false,
                        resumedFromBytes = failed.resumedFromBytes,
                        completedAtEpochMs = nowDone,
                        failed = true,
                        errorMessage = failed.errorMessage ?: "Transfer failed",
                        peerIp = target.ip,
                        peerPort = target.port,
                        peerFingerprint = target.fingerprint,
                        peerProtocol = scheme
                    )
                )
            }

            val finalStatus = when {
                allCancelled -> SessionStatus.CANCELLED
                anyFailed -> SessionStatus.FAILED
                else -> SessionStatus.COMPLETED
            }
            TransferDiagnosticLog.log(
                "TRANSFER",
                "Finished send to ${target.alias}: status=$finalStatus, ok=${finalFiles.count { it.status == FileTransferStatus.COMPLETED || it.status == FileTransferStatus.SKIPPED_COMPLETED }}/${finalFiles.size}, failed=${failedItems.size} | ${multipathScheduler.buildDiagnosticSummary()}",
                isError = anyFailed
            )
            val finalBanner = when (finalStatus) {
                SessionStatus.CANCELLED -> "Transfer cancelled"
                SessionStatus.FAILED -> "${failedItems.size} file(s) failed — tap Retry Failed in Transfers"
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
        scheduler: DynamicMultipathScheduler? = null,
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

                val attemptStartMs = System.currentTimeMillis()
                val outcome = uploadSingleAttempt(
                    target = target,
                    scheme = scheme,
                    sessionId = negotiatedSessionId,
                    item = item,
                    token = token,
                    offset = offset,
                    onProgress = { sentTotal, speed ->
                        fileSpeeds[item.id] = speed
                        scheduler?.recordLiveSample(target.ip, speed, 0L)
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
                        val elapsed = (System.currentTimeMillis() - attemptStartMs).coerceAtLeast(1L)
                        scheduler?.recordSuccess(target.ip, (item.size - offset).coerceAtLeast(0L), elapsed, elapsed / 4)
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
                                completedAtEpochMs = System.currentTimeMillis(),
                                peerIp = target.ip,
                                peerPort = target.port,
                                peerFingerprint = target.fingerprint,
                                peerProtocol = scheme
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

    /**
     * Resolves a direct filesystem path (e.g. `/storage/emulated/0/...`) from `file://`, `root://`,
     * or Android `ExternalStorageProvider` `content://` URIs so Root Zero-FUSE mode can bypass
     * Android's slow FUSE daemon and read straight from `/data/media/0/...`.
     */
    private fun resolveDirectStoragePath(uri: Uri): String? {
        return when (uri.scheme) {
            "root", "file" -> uri.path
            "content" -> {
                if (uri.authority == "com.android.externalstorage.documents") {
                    val docId = runCatching { android.provider.DocumentsContract.getDocumentId(uri) }.getOrNull()
                        ?: uri.lastPathSegment
                    if (docId != null && docId.startsWith("primary:")) {
                        val rel = docId.removePrefix("primary:").trimStart('/')
                        if (rel.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$rel"
                    } else null
                } else null
            }
            else -> null
        }
    }

    private fun isProtectedRootPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val norm = path.replace('\\', '/')
        return norm.contains("/Android/data", ignoreCase = true) ||
            norm.startsWith("Android/data", ignoreCase = true) ||
            norm.contains("/Android/obb", ignoreCase = true) ||
            norm.startsWith("Android/obb", ignoreCase = true) ||
            norm.startsWith("/data/")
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
            if ((!f.canRead() || isProtectedRootPath(path)) && rootManager != null) {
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

    /**
     * Sub-Chunk Delta / Block Deduplication Upload:
     * 1) Queries receiver's `/api/localsend/v2/delta-manifest` for existing 512 KB–1 MB block hashes.
     * 2) Hashes local blocks and checks positional + content-addressable matches.
     * 3) If >= 15% of the file (>= 1 MB) matches existing blocks, streams ONLY modified blocks
     *    via `/api/localsend/v2/upload-delta` and skips unchanged blocks across the wire!
     */
    private suspend fun tryUploadFileDelta(
        target: DiscoveredDevice,
        scheme: String,
        sessionId: String,
        item: SelectedTransferItem,
        token: String,
        progressMap: ConcurrentHashMap<String, FileProgressItem>,
        fileSpeeds: ConcurrentHashMap<String, Long>,
        onEmit: (SessionStatus, String?, Boolean) -> Unit,
        onPersist: (SessionStatus) -> Unit,
        onFileCompleted: (CompletedTransferRecord) -> Unit
    ): Boolean {
        val manifestUrl = buildString {
            append(scheme).append("://").append(target.ip).append(':').append(target.port)
            append("/api/localsend/v2/delta-manifest")
            append("?sessionId=").append(urlEncode(sessionId))
            append("&fileId=").append(urlEncode(item.id))
            append("&token=").append(urlEncode(token))
        }
        val manifestReq = Request.Builder()
            .url(manifestUrl)
            .header("Connection", "keep-alive")
            .get()
            .build()
        val manifestCall = client.newCall(manifestReq)
        activeCalls.add(manifestCall)
        val manifest = try {
            manifestCall.execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body?.string() ?: return false
                runCatching { deltaManifestAdapter.fromJson(body) }.getOrNull()
            }
        } catch (_: Exception) {
            return false
        } finally {
            activeCalls.remove(manifestCall)
        }

        if (manifest == null || !manifest.available || manifest.blockHashes.isEmpty()) return false

        val blockSize = manifest.blockSize.coerceIn(65536, 4 * 1024 * 1024)
        // Map hash -> basis block index (content-addressable lookup catches shifted blocks too!)
        val hashToBasisIndex = HashMap<String, Int>(manifest.blockHashes.size * 2)
        manifest.blockHashes.forEachIndexed { idx, h -> hashToBasisIndex.putIfAbsent(h, idx) }

        progressMap[item.id] = progressMap[item.id]!!.copy(
            status = FileTransferStatus.HASHING,
            stageLabel = "Delta scanning blocks..."
        )
        onEmit(SessionStatus.ACTIVE, null, true)

        // Pass 1: Compute local block hashes and evaluate dedup savings
        val localHashes = try {
            openItemStream(item, 0L).use { stream ->
                DeltaBlockEngine.computeBlockHashes(stream, blockSize)
            }
        } catch (_: Exception) {
            return false
        }
        if (localHashes.isEmpty()) return false

        var matchingBlocks = 0
        for (i in localHashes.indices) {
            val h = localHashes[i]
            val samePosMatch = i < manifest.blockHashes.size && manifest.blockHashes[i] == h
            if (samePosMatch || hashToBasisIndex.containsKey(h)) {
                matchingBlocks++
            }
        }
        val estimatedSavedBytes = matchingBlocks.toLong() * blockSize.toLong()
        val matchRatio = matchingBlocks.toDouble() / localHashes.size.toDouble()
        if (matchRatio < 0.15 || estimatedSavedBytes < 1024L * 1024L) {
            return false
        }

        TransferDiagnosticLog.log(
            "DELTA",
            "Delta match on ${item.fileName}: $matchingBlocks/${localHashes.size} blocks (${(matchRatio * 100).toInt()}%, ~${NetworkUtils.formatBytes(estimatedSavedBytes)} skipped)"
        )

        progressMap[item.id] = progressMap[item.id]!!.copy(
            status = FileTransferStatus.TRANSFERRING,
            stageLabel = "Delta Sync (${(matchRatio * 100).toInt()}% dedup)"
        )
        onEmit(SessionStatus.ACTIVE, "Delta Sync saving ~${NetworkUtils.formatBytes(estimatedSavedBytes)} on ${item.fileName}", true)

        val deltaBody = object : RequestBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun writeTo(sink: BufferedSink) {
                val buf = ByteArray(blockSize)
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                var processedBytes = 0L
                var windowBytes = 0L
                var windowStart = System.currentTimeMillis()
                var lastEmit = windowStart
                var blockIdx = 0

                openItemStream(item, 0L).use { stream ->
                    while (true) {
                        if (pauseRequested.get()) throw PausedException()
                        if (cancelRequested.get()) throw CancelledException()
                        if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
                        var filled = 0
                        while (filled < blockSize) {
                            val n = stream.read(buf, filled, blockSize - filled)
                            if (n <= 0) break
                            filled += n
                        }
                        if (filled <= 0) break

                        val hash = DeltaBlockEngine.hashSingleBlock(buf, filled, digest)
                        val basisIdx = when {
                            blockIdx < manifest.blockHashes.size && manifest.blockHashes[blockIdx] == hash -> blockIdx
                            else -> hashToBasisIndex[hash]
                        }
                        if (basisIdx != null) {
                            sink.writeByte(DeltaBlockEngine.OP_COPY_EXISTING)
                            sink.writeInt(basisIdx)
                            sink.writeInt(filled)
                        } else {
                            sink.writeByte(DeltaBlockEngine.OP_LITERAL_DATA)
                            sink.writeInt(filled)
                            sink.write(buf, 0, filled)
                        }
                        blockIdx++
                        processedBytes += filled
                        windowBytes += filled

                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 160L) {
                            val elapsed = (now - windowStart).coerceAtLeast(1L)
                            val effSpeed = (windowBytes * 1000L) / elapsed
                            if (elapsed >= 1_000L) {
                                windowBytes = 0L
                                windowStart = now
                            }
                            fileSpeeds[item.id] = effSpeed
                            progressMap[item.id] = progressMap[item.id]!!.copy(
                                bytesTransferred = processedBytes.coerceAtMost(item.size),
                                bytesPerSecond = effSpeed,
                                stageLabel = "Delta (${(matchRatio * 100).toInt()}% dedup)",
                                status = FileTransferStatus.TRANSFERRING
                            )
                            onEmit(SessionStatus.ACTIVE, null, false)
                            lastEmit = now
                        }
                    }
                }
                sink.writeByte(DeltaBlockEngine.OP_EOF)
                sink.flush()
            }
        }

        val uploadDeltaUrl = buildString {
            append(scheme).append("://").append(target.ip).append(':').append(target.port)
            append("/api/localsend/v2/upload-delta")
            append("?sessionId=").append(urlEncode(sessionId))
            append("&fileId=").append(urlEncode(item.id))
            append("&token=").append(urlEncode(token))
            append("&blockSize=").append(blockSize)
        }
        val uploadReq = Request.Builder()
            .url(uploadDeltaUrl)
            .header("Connection", "keep-alive")
            .post(deltaBody)
            .build()
        val uploadCall = client.newCall(uploadReq)
        activeCalls.add(uploadCall)
        activeFileCalls[item.id] = uploadCall
        return try {
            uploadCall.execute().use { resp ->
                fileSpeeds.remove(item.id)
                if (!resp.isSuccessful) return false
                val respStr = resp.body?.string().orEmpty()
                val parsed = runCatching { deltaApplyAdapter.fromJson(respStr) }.getOrNull()
                val saved = parsed?.savedBytes ?: estimatedSavedBytes
                val verified = parsed?.verifiedSha256 ?: false
                progressMap[item.id] = progressMap[item.id]!!.copy(
                    bytesTransferred = item.size,
                    bytesPerSecond = 0L,
                    status = FileTransferStatus.COMPLETED,
                    stageLabel = "Delta (-${NetworkUtils.formatBytes(saved)})",
                    verifiedSha256 = verified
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
                        verifiedSha256 = verified,
                        resumedFromBytes = 0L,
                        completedAtEpochMs = System.currentTimeMillis(),
                        peerIp = target.ip,
                        peerPort = target.port,
                        peerFingerprint = target.fingerprint,
                        peerProtocol = scheme,
                        deltaBytesSaved = saved
                    )
                )
                onEmit(SessionStatus.ACTIVE, "Delta Sync saved ${NetworkUtils.formatBytes(saved)} on ${item.fileName}", true)
                true
            }
        } catch (e: PausedException) {
            throw e
        } catch (e: CancelledException) {
            throw e
        } catch (e: FileCancelledException) {
            throw e
        } catch (_: Exception) {
            fileSpeeds.remove(item.id)
            false
        } finally {
            activeFileCalls.remove(item.id, uploadCall)
            activeCalls.remove(uploadCall)
        }
    }

    /**
     * Multi-Stream Parallel Chunk Upload for Single Large Files (>50 MB):
     * Uses [DynamicMultipathScheduler] to dynamically route chunks across USB and Wi-Fi based on
     * real-time RTT, throughput, and backpressure stalls, with instant automatic failover!
     */
    private suspend fun uploadLargeFileChunked(
        target: DiscoveredDevice,
        secondaryIp: String?,
        scheduler: DynamicMultipathScheduler,
        transportLabelRef: AtomicReference<String?>,
        scheme: String,
        sessionId: String,
        item: SelectedTransferItem,
        token: String,
        baseChunkSize: Long,
        alreadyDoneChunks: Set<Int>,
        workerCount: Int,
        maxRetries: Int,
        progressMap: ConcurrentHashMap<String, FileProgressItem>,
        fileSpeeds: ConcurrentHashMap<String, Long>,
        primaryLinkSpeeds: ConcurrentHashMap<String, Long>,
        secondaryLinkSpeeds: ConcurrentHashMap<String, Long>,
        onEmit: (SessionStatus, String?, Boolean) -> Unit,
        onPersist: (SessionStatus) -> Unit,
        onFileCompleted: (CompletedTransferRecord) -> Unit
    ): Boolean {
        val adaptiveChunkSize = maxOf(baseChunkSize, (item.size + 255L) / 256L)
        val totalChunks = ((item.size + adaptiveChunkSize - 1L) / adaptiveChunkSize).toInt().coerceAtLeast(1)
        if (totalChunks <= 1) return false

        val initialBytesDone = alreadyDoneChunks.sumOf { idx ->
            val off = idx.toLong() * adaptiveChunkSize
            minOf(adaptiveChunkSize, (item.size - off).coerceAtLeast(0L))
        }.coerceAtMost(item.size)

        val totalSentAtomic = AtomicLong(initialBytesDone)
        val chunkSpeeds = ConcurrentHashMap<Int, Long>()
        val failedFlag = AtomicBoolean(false)
        val effectiveWorkers = workerCount.coerceIn(2, 6)

        progressMap[item.id] = progressMap[item.id]!!.copy(
            bytesTransferred = initialBytesDone,
            resumedFromBytes = maxOf(progressMap[item.id]!!.resumedFromBytes, initialBytesDone),
            status = FileTransferStatus.TRANSFERRING,
            stageLabel = if (secondaryIp != null) "Adaptive Dual-Path (${effectiveWorkers}x)" else "Multi-Stream (${effectiveWorkers}x)",
            errorMessage = null
        )
        onEmit(SessionStatus.ACTIVE, null, true)

        val chunkQueue = Channel<Int>(Channel.UNLIMITED)
        for (idx in 0 until totalChunks) {
            if (!alreadyDoneChunks.contains(idx)) {
                chunkQueue.trySend(idx)
            }
        }
        chunkQueue.close()

        try {
            coroutineScope {
                (0 until effectiveWorkers).map { workerIdx ->
                    async(Dispatchers.IO) {
                        val workerSpeedKey = "${item.id}_w$workerIdx"
                        try {
                            for (chunkIdx in chunkQueue) {
                                if (failedFlag.get()) break
                                ensureNotStopped(item.id)
                                val chunkOffset = chunkIdx.toLong() * adaptiveChunkSize
                                val chunkLen = minOf(adaptiveChunkSize, (item.size - chunkOffset).coerceAtLeast(0L))

                                var attempt = 0
                                var chunkOk = false
                                while (attempt <= maxRetries && !chunkOk && !failedFlag.get()) {
                                    ensureNotStopped(item.id)
                                    val (chosenIp, isSec) = scheduler.acquireNextPath()
                                    val chunkStartMs = System.currentTimeMillis()
                                    val uploaded = try {
                                        uploadSingleChunkAttempt(
                                            targetIp = chosenIp,
                                            targetPort = target.port,
                                            scheme = scheme,
                                            sessionId = sessionId,
                                            item = item,
                                            token = token,
                                            chunkIndex = chunkIdx,
                                            chunkOffset = chunkOffset,
                                            chunkLength = chunkLen,
                                            chunkSize = adaptiveChunkSize,
                                            totalChunks = totalChunks,
                                            onDeltaBytes = { delta, chunkBps, writeLatencyMs ->
                                                scheduler.recordLiveSample(chosenIp, chunkBps, writeLatencyMs)
                                                if (secondaryIp != null) {
                                                    transportLabelRef.set(scheduler.formatWeightSummary())
                                                }
                                                val sentNow = totalSentAtomic.addAndGet(delta).coerceAtMost(item.size)
                                                chunkSpeeds[chunkIdx] = chunkBps
                                                if (isSec) {
                                                    secondaryLinkSpeeds[workerSpeedKey] = chunkBps
                                                    primaryLinkSpeeds.remove(workerSpeedKey)
                                                } else {
                                                    primaryLinkSpeeds[workerSpeedKey] = chunkBps
                                                    secondaryLinkSpeeds.remove(workerSpeedKey)
                                                }
                                                val aggregateSpeed = chunkSpeeds.values.sum()
                                                fileSpeeds[item.id] = aggregateSpeed
                                                progressMap[item.id] = progressMap[item.id]!!.copy(
                                                    bytesTransferred = sentNow,
                                                    bytesPerSecond = aggregateSpeed,
                                                    stageLabel = if (secondaryIp != null) {
                                                        "Adaptive (${chunkSpeeds.size}x)"
                                                    } else {
                                                        "Multi-Stream (${chunkSpeeds.size}x)"
                                                    },
                                                    status = FileTransferStatus.TRANSFERRING
                                                )
                                                onEmit(SessionStatus.ACTIVE, null, false)
                                            }
                                        )
                                    } finally {
                                        scheduler.releasePath(chosenIp)
                                    }
                                    val chunkElapsed = (System.currentTimeMillis() - chunkStartMs).coerceAtLeast(1L)
                                    chunkSpeeds.remove(chunkIdx)
                                    primaryLinkSpeeds.remove(workerSpeedKey)
                                    secondaryLinkSpeeds.remove(workerSpeedKey)
                                    fileSpeeds[item.id] = chunkSpeeds.values.sum()
                                    if (uploaded) {
                                        scheduler.recordSuccess(chosenIp, chunkLen, chunkElapsed, chunkElapsed / 6)
                                        chunkOk = true
                                    } else {
                                        scheduler.recordFailure(chosenIp, "chunk #$chunkIdx attempt ${attempt + 1} failed")
                                        attempt++
                                        if (attempt <= maxRetries) {
                                            delay(backoffSeconds(attempt) * 1000L)
                                        }
                                    }
                                }
                                if (!chunkOk) {
                                    failedFlag.set(true)
                                }
                            }
                        } finally {
                            primaryLinkSpeeds.remove(workerSpeedKey)
                            secondaryLinkSpeeds.remove(workerSpeedKey)
                        }
                    }
                }.awaitAll()
            }

            fileSpeeds.remove(item.id)
            if (failedFlag.get()) return false

            // Finalize chunks on receiver
            val completeUrl = buildString {
                append(scheme).append("://").append(target.ip).append(':').append(target.port)
                append("/api/localsend/v2/complete-chunks")
                append("?sessionId=").append(urlEncode(sessionId))
                append("&fileId=").append(urlEncode(item.id))
                append("&token=").append(urlEncode(token))
            }
            val completeReq = Request.Builder()
                .url(completeUrl)
                .header("Connection", "keep-alive")
                .post("".toRequestBody(null))
                .build()
            val completeCall = client.newCall(completeReq)
            activeCalls.add(completeCall)
            val verifiedSha = try {
                completeCall.execute().use { resp ->
                    if (!resp.isSuccessful) return false
                    resp.body?.string().orEmpty().contains("\"verifiedSha256\":true")
                }
            } finally {
                activeCalls.remove(completeCall)
            }

            progressMap[item.id] = progressMap[item.id]!!.copy(
                bytesTransferred = item.size,
                bytesPerSecond = 0L,
                status = FileTransferStatus.COMPLETED,
                stageLabel = if (verifiedSha) "Verified" else "Sent",
                verifiedSha256 = verifiedSha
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
                    verifiedSha256 = verifiedSha,
                    resumedFromBytes = progressMap[item.id]!!.resumedFromBytes,
                    completedAtEpochMs = System.currentTimeMillis(),
                    peerIp = target.ip,
                    peerPort = target.port,
                    peerFingerprint = target.fingerprint,
                    peerProtocol = scheme
                )
            )
            onEmit(SessionStatus.ACTIVE, null, true)
            return true
        } catch (e: PausedException) {
            throw e
        } catch (e: CancelledException) {
            throw e
        } catch (e: FileCancelledException) {
            throw e
        } catch (_: Exception) {
            fileSpeeds.remove(item.id)
            return false
        }
    }

    private fun uploadSingleChunkAttempt(
        targetIp: String,
        targetPort: Int,
        scheme: String,
        sessionId: String,
        item: SelectedTransferItem,
        token: String,
        chunkIndex: Int,
        chunkOffset: Long,
        chunkLength: Long,
        chunkSize: Long,
        totalChunks: Int,
        onDeltaBytes: (Long, Long, Long) -> Unit
    ): Boolean {
        val body = object : RequestBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = chunkLength

            override fun writeTo(sink: BufferedSink) {
                val uriStr = item.uriString ?: throw IOException("Missing URI for chunk upload")
                val uri = Uri.parse(uriStr)
                val settings = settingsProvider()
                val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
                var remaining = chunkLength
                var windowBytes = 0L
                var windowStart = System.currentTimeMillis()
                var lastEmit = windowStart
                var pendingDelta = 0L

                fun emitChunkProgress(bytesJustSent: Int, writeDurationMs: Long) {
                    windowBytes += bytesJustSent
                    pendingDelta += bytesJustSent
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 220L) {
                        val elapsed = (now - windowStart).coerceAtLeast(1L)
                        val bps = (windowBytes * 1000L) / elapsed
                        if (elapsed >= 1_000L) {
                            windowBytes = 0L
                            windowStart = now
                        }
                        onDeltaBytes(pendingDelta, bps, writeDurationMs)
                        pendingDelta = 0L
                        lastEmit = now
                    }
                }

                // Zero-FUSE Root positional range read when Root in Normal Mode is active
                val rootDirectPath = if (settings.useRootInNormalMode && rootManager != null) {
                    resolveDirectStoragePath(uri)?.takeIf { it.startsWith("/storage/emulated/0") || uri.scheme == "root" }
                } else if (uri.scheme == "root") {
                    uri.path
                } else null

                val usedFastChannel = if (rootDirectPath != null && rootManager != null) {
                    rootManager.openRootReadRangeStream(rootDirectPath, chunkOffset, chunkLength).use { stream ->
                        while (remaining > 0L) {
                            if (pauseRequested.get()) throw PausedException()
                            if (cancelRequested.get()) throw CancelledException()
                            if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = stream.read(buf, 0, toRead)
                            if (n <= 0) break
                            val wStart = System.currentTimeMillis()
                            sink.write(buf, 0, n)
                            val wMs = System.currentTimeMillis() - wStart
                            remaining -= n
                            emitChunkProgress(n, wMs)
                        }
                    }
                    true
                } else when (uri.scheme) {
                    "file" -> {
                        val f = uri.path?.let { java.io.File(it) }
                        if (f != null && f.canRead()) {
                            java.io.RandomAccessFile(f, "r").use { raf ->
                                raf.seek(chunkOffset)
                                while (remaining > 0L) {
                                    if (pauseRequested.get()) throw PausedException()
                                    if (cancelRequested.get()) throw CancelledException()
                                    if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
                                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                                    val n = raf.read(buf, 0, toRead)
                                    if (n <= 0) break
                                    val wStart = System.currentTimeMillis()
                                    sink.write(buf, 0, n)
                                    val wMs = System.currentTimeMillis() - wStart
                                    remaining -= n
                                    emitChunkProgress(n, wMs)
                                }
                            }
                            true
                        } else false
                    }
                    "content" -> {
                        runCatching {
                            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                                java.io.FileInputStream(pfd.fileDescriptor).use { fis ->
                                    val ch = fis.channel
                                    val bb = java.nio.ByteBuffer.wrap(buf)
                                    var pos = chunkOffset
                                    while (remaining > 0L) {
                                        if (pauseRequested.get()) throw PausedException()
                                        if (cancelRequested.get()) throw CancelledException()
                                        if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
                                        bb.clear()
                                        val limit = minOf(buf.size.toLong(), remaining).toInt()
                                        bb.limit(limit)
                                        val n = ch.read(bb, pos)
                                        if (n <= 0) break
                                        val wStart = System.currentTimeMillis()
                                        sink.write(buf, 0, n)
                                        val wMs = System.currentTimeMillis() - wStart
                                        pos += n
                                        remaining -= n
                                        emitChunkProgress(n, wMs)
                                    }
                                }
                                true
                            } ?: false
                        }.getOrDefault(false)
                    }
                    else -> false
                }

                if (!usedFastChannel) {
                    val isRootUri = uri.scheme == "root"
                    openItemStream(item, if (isRootUri) chunkOffset else 0L).use { stream ->
                        if (!isRootUri) skipFully(stream, chunkOffset)
                        while (remaining > 0L) {
                            if (pauseRequested.get()) throw PausedException()
                            if (cancelRequested.get()) throw CancelledException()
                            if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = stream.read(buf, 0, toRead)
                            if (n <= 0) break
                            val wStart = System.currentTimeMillis()
                            sink.write(buf, 0, n)
                            val wMs = System.currentTimeMillis() - wStart
                            remaining -= n
                            emitChunkProgress(n, wMs)
                        }
                    }
                }
                sink.flush()
                if (pendingDelta > 0L) {
                    onDeltaBytes(pendingDelta, 0L, 0L)
                }
            }
        }

        val url = buildString {
            append(scheme).append("://").append(targetIp).append(':').append(targetPort)
            append("/api/localsend/v2/upload-chunk")
            append("?sessionId=").append(urlEncode(sessionId))
            append("&fileId=").append(urlEncode(item.id))
            append("&token=").append(urlEncode(token))
            append("&chunkIndex=").append(chunkIndex)
            append("&offset=").append(chunkOffset)
            append("&chunkLength=").append(chunkLength)
            append("&chunkSize=").append(chunkSize)
            append("&totalChunks=").append(totalChunks)
        }

        val req = Request.Builder()
            .url(url)
            .header("Connection", "keep-alive")
            .post(body)
            .build()

        val call = client.newCall(req)
        activeCalls.add(call)
        return try {
            call.execute().use { resp -> resp.isSuccessful }
        } catch (e: PausedException) {
            throw e
        } catch (e: CancelledException) {
            throw e
        } catch (e: FileCancelledException) {
            throw e
        } catch (_: Exception) {
            if (pauseRequested.get()) throw PausedException()
            if (cancelRequested.get()) throw CancelledException()
            if (cancelledFileIds.contains(item.id)) throw FileCancelledException(item.id)
            false
        } finally {
            activeCalls.remove(call)
        }
    }

    /**
     * On-the-Fly Small-File Turbo Batching (<2 MB):
     * Streams dozens or hundreds of small files back-to-back over ONE persistent HTTP connection
     * without creating any temporary zip archive on disk.
     */
    private fun uploadSmallFileBatch(
        targetIp: String,
        targetPort: Int,
        targetAlias: String,
        targetFingerprint: String,
        scheme: String,
        sessionId: String,
        batch: List<SelectedTransferItem>,
        tokens: Map<String, String>,
        verifiedShaIds: Set<String>,
        progressMap: ConcurrentHashMap<String, FileProgressItem>,
        fileSpeeds: ConcurrentHashMap<String, Long>,
        speedKey: String,
        useRootZeroFuse: Boolean = false,
        onEmit: (SessionStatus, String?, Boolean) -> Unit,
        onFileCompleted: (CompletedTransferRecord) -> Unit
    ): Boolean {
        val streamedItems = mutableListOf<SelectedTransferItem>()

        // Check if this batch actually needs root (root:// URIs or protected paths) and can stream over ONE `su -mm` pipe!
        val eligibleBatch = batch.filter { !cancelledFileIds.contains(it.id) && tokens[it.id] != null }
        val batchRequiresRoot = eligibleBatch.any { item ->
            val u = item.uriString ?: return@any false
            if (u.startsWith("root:") || isProtectedRootPath(item.relativePath)) return@any true
            val uri = Uri.parse(u)
            val directPath = resolveDirectStoragePath(uri)
            if (directPath != null) {
                isProtectedRootPath(directPath) || !java.io.File(directPath).canRead()
            } else {
                false
            }
        }
        val resolvedRootPaths: List<Pair<SelectedTransferItem, String>>? = if (useRootZeroFuse && rootManager != null && eligibleBatch.isNotEmpty() && batchRequiresRoot) {
            val mapped = eligibleBatch.mapNotNull { it ->
                val uri = it.uriString?.let { s -> Uri.parse(s) } ?: return@mapNotNull null
                val p = resolveDirectStoragePath(uri)?.takeIf { path ->
                    path.startsWith("/storage/emulated/0") || path.startsWith("/data/") || uri.scheme == "root"
                } ?: return@mapNotNull null
                it to p
            }
            if (mapped.size == eligibleBatch.size) mapped else null
        } else null

        if (resolvedRootPaths != null) {
            TransferDiagnosticLog.log(
                "ROOT_IO",
                "Zero-FUSE single-pipe root batch streaming ${resolvedRootPaths.size} small files directly from /data/media/0"
            )
        }

        val body = object : RequestBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun writeTo(sink: BufferedSink) {
                val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
                var windowBytes = 0L
                var windowStart = System.currentTimeMillis()
                var lastEmit = windowStart

                if (resolvedRootPaths != null && rootManager != null) {
                    val pipeEntries = resolvedRootPaths.map { (item, path) -> path to item.size }
                    rootManager.openRootConcatenatedBatchStream(pipeEntries).use { pipe ->
                        for ((item, _) in resolvedRootPaths) {
                            if (pauseRequested.get()) throw PausedException()
                            if (cancelRequested.get()) throw CancelledException()
                            val token = tokens[item.id] ?: continue
                            val fileIdBytes = item.id.toByteArray(Charsets.UTF_8)
                            val tokenBytes = token.toByteArray(Charsets.UTF_8)

                            progressMap[item.id] = progressMap[item.id]!!.copy(
                                status = FileTransferStatus.TRANSFERRING,
                                stageLabel = "Zero-FUSE Stream"
                            )

                            sink.writeInt(fileIdBytes.size)
                            sink.write(fileIdBytes)
                            sink.writeInt(tokenBytes.size)
                            sink.write(tokenBytes)
                            sink.writeLong(item.size)

                            var written = 0L
                            while (written < item.size) {
                                if (pauseRequested.get()) throw PausedException()
                                if (cancelRequested.get()) throw CancelledException()
                                val toRead = minOf(buf.size.toLong(), item.size - written).toInt()
                                val n = pipe.read(buf, 0, toRead)
                                if (n <= 0) break
                                sink.write(buf, 0, n)
                                written += n
                                windowBytes += n
                            }
                            if (written < item.size) {
                                throw IOException("Unexpected EOF reading root batch file ${item.fileName} ($written/${item.size} bytes)")
                            }

                            streamedItems.add(item)
                            progressMap[item.id] = progressMap[item.id]!!.copy(
                                bytesTransferred = item.size,
                                status = FileTransferStatus.FINALIZING,
                                stageLabel = "Zero-FUSE Stream"
                            )

                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 160L) {
                                val elapsed = (now - windowStart).coerceAtLeast(1L)
                                val speed = (windowBytes * 1000L) / elapsed
                                if (elapsed >= 1_000L) {
                                    windowBytes = 0L
                                    windowStart = now
                                }
                                fileSpeeds[speedKey] = speed
                                onEmit(SessionStatus.ACTIVE, null, false)
                                lastEmit = now
                            }
                        }
                    }
                } else {
                    for (item in batch) {
                        if (pauseRequested.get()) throw PausedException()
                        if (cancelRequested.get()) throw CancelledException()
                        if (cancelledFileIds.contains(item.id)) continue
                        val token = tokens[item.id] ?: continue

                        val fileIdBytes = item.id.toByteArray(Charsets.UTF_8)
                        val tokenBytes = token.toByteArray(Charsets.UTF_8)

                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            status = FileTransferStatus.TRANSFERRING,
                            stageLabel = "Turbo Stream"
                        )

                        sink.writeInt(fileIdBytes.size)
                        sink.write(fileIdBytes)
                        sink.writeInt(tokenBytes.size)
                        sink.write(tokenBytes)
                        sink.writeLong(item.size)

                        var written = 0L
                        openItemStream(item, 0L).use { stream ->
                            while (written < item.size) {
                                if (pauseRequested.get()) throw PausedException()
                                if (cancelRequested.get()) throw CancelledException()
                                val toRead = minOf(buf.size.toLong(), item.size - written).toInt()
                                val n = stream.read(buf, 0, toRead)
                                if (n <= 0) break
                                sink.write(buf, 0, n)
                                written += n
                                windowBytes += n
                            }
                            if (written < item.size) {
                                throw IOException("Unexpected EOF reading ${item.fileName} ($written/${item.size} bytes)")
                            }
                        }

                        streamedItems.add(item)
                        progressMap[item.id] = progressMap[item.id]!!.copy(
                            bytesTransferred = item.size,
                            status = FileTransferStatus.FINALIZING,
                            stageLabel = "Turbo Stream"
                        )

                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 160L) {
                            val elapsed = (now - windowStart).coerceAtLeast(1L)
                            val speed = (windowBytes * 1000L) / elapsed
                            if (elapsed >= 1_000L) {
                                windowBytes = 0L
                                windowStart = now
                            }
                            fileSpeeds[speedKey] = speed
                            onEmit(SessionStatus.ACTIVE, null, false)
                            lastEmit = now
                        }
                    }
                }
                // Sentinel 0 = end of batch stream
                sink.writeInt(0)
                sink.flush()
            }
        }

        val url = "$scheme://$targetIp:$targetPort/api/localsend/v2/upload-batch?sessionId=${urlEncode(sessionId)}"
        val req = Request.Builder()
            .url(url)
            .header("Connection", "keep-alive")
            .post(body)
            .build()

        val call = client.newCall(req)
        activeCalls.add(call)
        return try {
            call.execute().use { resp ->
                fileSpeeds.remove(speedKey)
                if (!resp.isSuccessful) {
                    for (item in batch) {
                        if (progressMap[item.id]?.status != FileTransferStatus.COMPLETED) {
                            progressMap[item.id] = progressMap[item.id]!!.copy(
                                bytesTransferred = 0L,
                                status = FileTransferStatus.QUEUED,
                                stageLabel = null
                            )
                        }
                    }
                    return false
                }
                val now = System.currentTimeMillis()
                for (item in streamedItems) {
                    val itemVerified = item.id in verifiedShaIds
                    progressMap[item.id] = progressMap[item.id]!!.copy(
                        bytesTransferred = item.size,
                        bytesPerSecond = 0L,
                        status = FileTransferStatus.COMPLETED,
                        stageLabel = if (resolvedRootPaths != null) "Zero-FUSE Sent" else "Turbo Sent",
                        verifiedSha256 = itemVerified
                    )
                    onFileCompleted(
                        CompletedTransferRecord(
                            id = UUID.randomUUID().toString(),
                            direction = TransferDirection.SEND.name,
                            fileName = item.fileName,
                            relativePath = item.relativePath,
                            size = item.size,
                            mimeType = item.mimeType,
                            peerAlias = targetAlias,
                            savedUriOrPath = item.uriString,
                            verifiedSha256 = itemVerified,
                            resumedFromBytes = 0L,
                            completedAtEpochMs = now,
                            peerIp = targetIp,
                            peerPort = targetPort,
                            peerFingerprint = targetFingerprint,
                            peerProtocol = scheme
                        )
                    )
                }
                onEmit(SessionStatus.ACTIVE, null, true)
                true
            }
        } catch (e: PausedException) {
            fileSpeeds.remove(speedKey)
            throw e
        } catch (e: CancelledException) {
            fileSpeeds.remove(speedKey)
            throw e
        } catch (_: Exception) {
            fileSpeeds.remove(speedKey)
            for (item in batch) {
                if (progressMap[item.id]?.status != FileTransferStatus.COMPLETED) {
                    progressMap[item.id] = progressMap[item.id]!!.copy(
                        bytesTransferred = 0L,
                        status = FileTransferStatus.QUEUED,
                        stageLabel = null
                    )
                }
            }
            false
        } finally {
            activeCalls.remove(call)
        }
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
        private const val CHUNK_SIZE_DEFAULT_BYTES = 16L * 1024 * 1024       // 16 MB
        private const val SMALL_FILE_BATCH_THRESHOLD_BYTES = 2L * 1024 * 1024 // 2 MB
        private const val SMALL_FILE_BATCH_MIN_COUNT = 4
        private const val ROOT_BATCH_PREHASH_MAX_COUNT = 250
        private const val PARALLEL_QUICKHASH_MAX_FILES = 1500
    }
}

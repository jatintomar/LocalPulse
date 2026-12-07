package com.example.network

import com.example.data.FinalizationResult
import com.example.data.PartialStorageManager
import com.example.model.ActiveTransferSession
import com.example.model.AppSettings
import com.example.model.CompletedManifestEntry
import com.example.model.CompletedTransferRecord
import com.example.model.ConflictPolicy
import com.example.model.DiscoveredDevice
import com.example.model.FileMetaDto
import com.example.model.FileProgressItem
import com.example.model.FileTransferStatus
import com.example.model.RemoteBrowseResponseDto
import com.example.model.RemoteFileEntryDto
import com.example.model.SessionStatus
import com.example.model.TransferDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Two-Way Remote File Browser & Pull Client:
 * - Lists shared folders on a peer LocalPulse device (`/api/localsend/v2/browse`)
 * - Builds direct HTTP Range-capable LAN streaming URLs (`/api/localsend/v2/download`)
 * - Pulls selected files or entire remote folders straight into [PartialStorageManager]
 *   with byte-level resume (`Range: bytes=offset-`) and live throughput sparkline metrics.
 */
class RemoteBrowseClient(
    private val storage: PartialStorageManager,
    private val settingsProvider: () -> AppSettings
) {
    private val client: OkHttpClient = TlsCertManager.configureLanClient(
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(4, 45, TimeUnit.SECONDS))
            .retryOnConnectionFailure(true)
    ).build()

    private val browseAdapter = NetworkUtils.moshi.adapter(RemoteBrowseResponseDto::class.java)
    private val cancelPullRequested = AtomicBoolean(false)

    fun cancelActivePull() {
        cancelPullRequested.set(true)
    }

    fun buildStreamUrl(device: DiscoveredDevice, relativePath: String, pin: String?): String {
        val scheme = if (device.protocol.equals("https", ignoreCase = true)) "https" else "http"
        val pinQuery = if (!pin.isNullOrBlank()) "&pin=${urlEncode(pin)}" else ""
        return "$scheme://${device.ip}:${device.port}/api/localsend/v2/download?path=${urlEncode(relativePath)}$pinQuery"
    }

    suspend fun listDirectory(
        device: DiscoveredDevice,
        relativePath: String,
        pin: String?
    ): Result<RemoteBrowseResponseDto> = withContext(Dispatchers.IO) {
        runCatching {
            val scheme = if (device.protocol.equals("https", ignoreCase = true)) "https" else "http"
            val pinQuery = if (!pin.isNullOrBlank()) "&pin=${urlEncode(pin)}" else ""
            val url = "$scheme://${device.ip}:${device.port}/api/localsend/v2/browse?path=${urlEncode(relativePath)}$pinQuery"
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = when (resp.code) {
                        401 -> "PIN required by ${device.alias}"
                        403 -> "Remote browsing is disabled on ${device.alias}"
                        404 -> "Folder unavailable or peer needs All Files Access"
                        else -> "Remote browse failed (HTTP ${resp.code})"
                    }
                    throw IOException(errMsg)
                }
                browseAdapter.fromJson(body) ?: throw IOException("Malformed directory response")
            }
        }
    }

    suspend fun pullEntries(
        device: DiscoveredDevice,
        selectedEntries: List<RemoteFileEntryDto>,
        pin: String?,
        onSessionUpdate: (ActiveTransferSession) -> Unit,
        onFileCompleted: (CompletedTransferRecord) -> Unit
    ) = withContext(Dispatchers.IO) {
        cancelPullRequested.set(false)
        val settings = settingsProvider()
        val sessionId = UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()
        val scheme = if (device.protocol.equals("https", ignoreCase = true)) "https" else "http"

        val expandedFiles = mutableListOf<RemoteFileEntryDto>()
        suspend fun expandEntry(entry: RemoteFileEntryDto, depth: Int) {
            if (cancelPullRequested.get() || depth > 8 || expandedFiles.size >= 2_000) return
            if (!entry.isDirectory) {
                expandedFiles.add(entry)
                return
            }
            val listed = listDirectory(device, entry.relativePath, pin).getOrNull() ?: return
            for (child in listed.entries) {
                expandEntry(child, depth + 1)
            }
        }

        for (entry in selectedEntries) {
            expandEntry(entry, 0)
        }

        if (expandedFiles.isEmpty()) return@withContext

        val progressList = expandedFiles.map { entry ->
            FileProgressItem(
                fileId = entry.relativePath,
                fileName = entry.name,
                relativePath = entry.relativePath,
                size = entry.size,
                status = FileTransferStatus.QUEUED
            )
        }.toMutableList()
        val indexMap = progressList.withIndex().associate { it.value.fileId to it.index }

        val speedHistory = ArrayDeque<Long>(42)
        var peakBps = 0L
        var lastSampleMs = 0L

        fun emit(status: SessionStatus, liveBps: Long, banner: String?, completedAt: Long? = null) {
            if (liveBps > peakBps) peakBps = liveBps
            val now = System.currentTimeMillis()
            if (liveBps > 0L && now - lastSampleMs >= 300L) {
                if (speedHistory.size >= 40) speedHistory.removeFirst()
                speedHistory.addLast(liveBps)
                lastSampleMs = now
            }
            onSessionUpdate(
                ActiveTransferSession(
                    sessionId = sessionId,
                    direction = TransferDirection.RECEIVE,
                    peerAlias = device.alias,
                    peerIp = device.ip,
                    peerPort = device.port,
                    peerFingerprint = device.fingerprint,
                    peerProtocol = scheme,
                    status = status,
                    files = progressList.toList(),
                    bytesPerSecond = liveBps,
                    statusBanner = banner,
                    startedAtMs = startedAt,
                    completedAtMs = completedAt,
                    speedHistory = speedHistory.toList(),
                    peakBytesPerSecond = peakBps,
                    transportSummary = "Remote Pull"
                )
            )
        }

        emit(SessionStatus.ACTIVE, 0L, "Pulling ${expandedFiles.size} file(s) from ${device.alias}...")

        val manifestSnapshot = storage.loadCompletedManifestSnapshot()

        for (entry in expandedFiles) {
            if (cancelPullRequested.get() || !coroutineContext.isActive) break
            val idx = indexMap[entry.relativePath] ?: continue
            val meta = FileMetaDto(
                id = entry.relativePath,
                fileName = entry.name,
                size = entry.size,
                fileType = entry.mimeType,
                relativePath = entry.relativePath,
                lastModified = entry.lastModified
            )

            if (storage.shouldSkipByConflictPolicy(
                    fileMeta = meta,
                    policy = settings.conflictPolicy,
                    saveLocationMode = settings.saveLocationMode,
                    manifestSnapshot = manifestSnapshot,
                    isFolderOrMulti = expandedFiles.size > 1
                )
            ) {
                progressList[idx] = progressList[idx].copy(
                    bytesTransferred = entry.size,
                    status = FileTransferStatus.SKIPPED_COMPLETED,
                    stageLabel = "Skipped"
                )
                emit(SessionStatus.ACTIVE, 0L, null)
                continue
            }

            val (stagingKey, existingBytes) = storage.inspectOrPreparePartial(
                sessionId = sessionId,
                senderFingerprint = device.fingerprint.ifBlank { device.ip },
                senderAlias = device.alias,
                fileMeta = meta
            )
            val partFile = storage.partFileForKey(stagingKey)
            partFile.parentFile?.mkdirs()

            progressList[idx] = progressList[idx].copy(
                bytesTransferred = existingBytes,
                resumedFromBytes = existingBytes,
                status = FileTransferStatus.TRANSFERRING,
                stageLabel = if (existingBytes > 0L) "Resuming pull" else "Pulling"
            )
            emit(SessionStatus.ACTIVE, 0L, null)

            try {
                val url = buildStreamUrl(device, entry.relativePath, pin)
                val reqBuilder = Request.Builder().url(url).get()
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("Pull failed (HTTP ${resp.code})")
                    }
                    val actualOffset = if (resp.code == 206) existingBytes else 0L
                    val bodyStream = resp.body?.byteStream() ?: throw IOException("Empty pull stream")
                    val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
                    var writtenTotal = actualOffset
                    var windowBytes = 0L
                    var windowStart = System.currentTimeMillis()
                    var lastEmitMs = windowStart

                    RandomAccessFile(partFile, "rw").use { raf ->
                        raf.seek(actualOffset)
                        if (actualOffset == 0L) raf.setLength(0L)
                        while (true) {
                            if (cancelPullRequested.get() || !coroutineContext.isActive) {
                                throw CancellationException("Pull cancelled")
                            }
                            val n = bodyStream.read(buf)
                            if (n <= 0) break
                            raf.write(buf, 0, n)
                            writtenTotal += n
                            windowBytes += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= 180L) {
                                val elapsed = (now - windowStart).coerceAtLeast(1L)
                                val bps = (windowBytes * 1000L) / elapsed
                                if (elapsed >= 1_000L) {
                                    windowBytes = 0L
                                    windowStart = now
                                }
                                progressList[idx] = progressList[idx].copy(
                                    bytesTransferred = writtenTotal,
                                    bytesPerSecond = bps,
                                    status = FileTransferStatus.TRANSFERRING,
                                    stageLabel = "Pulling"
                                )
                                emit(SessionStatus.ACTIVE, bps, null)
                                lastEmitMs = now
                            }
                        }
                    }

                    storage.updatePartProgress(stagingKey, writtenTotal)
                    progressList[idx] = progressList[idx].copy(
                        bytesTransferred = writtenTotal,
                        bytesPerSecond = 0L,
                        status = FileTransferStatus.FINALIZING,
                        stageLabel = "Saving"
                    )
                    emit(SessionStatus.ACTIVE, 0L, null)

                    val finalized = storage.finalizePartFileWithVerify(
                        stagingKey = stagingKey,
                        fileName = entry.name,
                        relativePath = entry.relativePath,
                        mimeType = entry.mimeType,
                        saveLocationMode = settings.saveLocationMode,
                        customSafTreeUri = settings.saveTreeUri,
                        expectedSha256 = null,
                        alreadyVerified = false,
                        lastModified = entry.lastModified,
                        overwriteExisting = settings.conflictPolicy == ConflictPolicy.OVERWRITE_IF_NEWER
                    )
                    if (finalized is FinalizationResult.Success) {
                        val completedNow = System.currentTimeMillis()
                        progressList[idx] = progressList[idx].copy(
                            bytesTransferred = entry.size.coerceAtLeast(writtenTotal),
                            bytesPerSecond = 0L,
                            status = FileTransferStatus.COMPLETED,
                            stageLabel = "Saved",
                            savedLocation = finalized.savedLocation
                        )
                        storage.recordCompletedManifest(
                            CompletedManifestEntry(
                                fileName = entry.name,
                                relativePath = entry.relativePath,
                                size = entry.size.coerceAtLeast(writtenTotal),
                                lastModified = entry.lastModified,
                                verifiedSha256 = false,
                                savedLocation = finalized.savedLocation,
                                completedAtEpochMs = completedNow
                            )
                        )
                        onFileCompleted(
                            CompletedTransferRecord(
                                id = UUID.randomUUID().toString(),
                                direction = TransferDirection.RECEIVE.name,
                                fileName = entry.name,
                                relativePath = entry.relativePath,
                                size = entry.size.coerceAtLeast(writtenTotal),
                                mimeType = entry.mimeType,
                                peerAlias = device.alias,
                                savedUriOrPath = finalized.savedLocation,
                                verifiedSha256 = false,
                                resumedFromBytes = existingBytes,
                                completedAtEpochMs = completedNow
                            )
                        )
                        emit(SessionStatus.ACTIVE, 0L, null)
                    } else {
                        val detail = (finalized as? FinalizationResult.ChecksumMismatch)?.let {
                            "SHA-256 mismatch (expected ${it.expected.take(12)}, got ${it.actual.take(12)})"
                        } ?: "Finalization failed"
                        progressList[idx] = progressList[idx].copy(
                            bytesPerSecond = 0L,
                            status = FileTransferStatus.FAILED,
                            stageLabel = "Failed",
                            errorMessage = detail
                        )
                        emit(SessionStatus.ACTIVE, 0L, null)
                    }
                }
            } catch (_: CancellationException) {
                progressList[idx] = progressList[idx].copy(
                    bytesPerSecond = 0L,
                    status = FileTransferStatus.CANCELLED,
                    stageLabel = "Cancelled"
                )
                break
            } catch (e: Exception) {
                progressList[idx] = progressList[idx].copy(
                    bytesPerSecond = 0L,
                    status = FileTransferStatus.FAILED,
                    stageLabel = "Failed",
                    errorMessage = e.message ?: "Pull error"
                )
                emit(SessionStatus.ACTIVE, 0L, null)
            }
        }

        val finalStatus = when {
            cancelPullRequested.get() -> SessionStatus.CANCELLED
            progressList.any { it.status == FileTransferStatus.FAILED } -> SessionStatus.FAILED
            else -> SessionStatus.COMPLETED
        }
        val banner = when (finalStatus) {
            SessionStatus.CANCELLED -> "Remote pull cancelled"
            SessionStatus.FAILED -> "Some pulled files failed"
            else -> "Pulled ${progressList.count { it.status == FileTransferStatus.COMPLETED }} file(s) from ${device.alias}"
        }
        emit(finalStatus, 0L, banner, completedAt = System.currentTimeMillis())
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

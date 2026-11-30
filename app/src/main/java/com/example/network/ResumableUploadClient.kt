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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Resumable streaming upload engine for LocalPulse:
 * - Feature 1: Byte-level resume with `offset` query param, fresh stream re-open per retry, and HTTP 409 offset reconciliation.
 * - Feature 2: Folder resume (automatically skips files in receiver's `completedFiles` and starts partial files at `resumeOffsets[fileId]`).
 * - Feature 3: Persisted session checkpoints, exponential backoff with fast cancellation, and clean Pause / Resume controls.
 */
class ResumableUploadClient(
    private val context: Context,
    private val storage: PartialStorageManager,
    private val settingsProvider: () -> AppSettings
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val prepareReqAdapter = NetworkUtils.moshi.adapter(PrepareUploadRequestDto::class.java)
    private val prepareRespAdapter = NetworkUtils.moshi.adapter(PrepareUploadResponseDto::class.java)
    private val offsetErrAdapter = NetworkUtils.moshi.adapter(OffsetMismatchErrorDto::class.java)

    private val pauseRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var currentCall: okhttp3.Call? = null

    fun requestPause() {
        pauseRequested.set(true)
        currentCall?.cancel()
    }

    fun requestCancel() {
        cancelRequested.set(true)
        currentCall?.cancel()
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

        val settings = settingsProvider()
        val sessionId = existingSessionId ?: UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()

        val progressList = items.map { item ->
            FileProgressItem(
                fileId = item.id,
                fileName = item.fileName,
                relativePath = item.relativePath,
                size = item.size,
                status = FileTransferStatus.QUEUED
            )
        }.toMutableList()

        val hashCache = HashMap<String, String>()

        fun buildSession(
            status: SessionStatus,
            speed: Long = 0L,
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
            status = status,
            files = progressList.toList(),
            bytesPerSecond = speed,
            retryAttempt = retryAttempt,
            retryDelaySeconds = retryDelay,
            statusBanner = banner,
            startedAtMs = startedAt
        )

        fun persistCheckpoint(status: SessionStatus) {
            val allFinished = progressList.all {
                it.status == FileTransferStatus.COMPLETED || it.status == FileTransferStatus.SKIPPED_COMPLETED
            }
            if (allFinished || status == SessionStatus.CANCELLED) {
                storage.removeResumableSession(sessionId)
                return
            }
            val persistedFiles = items.mapIndexed { idx, item ->
                val p = progressList[idx]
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
                    sha256 = hashCache[item.id],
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
                    createdAtEpochMs = startedAt,
                    updatedAtEpochMs = System.currentTimeMillis(),
                    status = status.name,
                    files = persistedFiles
                )
            )
        }

        try {
            // 1. Optional SHA-256 pre-hash (enables receiver stale-partial detection & end-to-end verification)
            if (settings.verifySha256) {
                onSessionUpdate(buildSession(SessionStatus.PREPARING, banner = "Computing SHA-256 checksums..."))
                for (i in items.indices) {
                    ensureNotStopped()
                    val item = items[i]
                    progressList[i] = progressList[i].copy(status = FileTransferStatus.HASHING)
                    onSessionUpdate(buildSession(SessionStatus.PREPARING, banner = "Hashing ${item.fileName}..."))
                    val sha = computeItemSha256(item)
                    if (sha != null) hashCache[item.id] = sha
                    progressList[i] = progressList[i].copy(status = FileTransferStatus.QUEUED)
                }
            }

            // 2. Handshake: POST /api/localsend/v2/prepare-upload
            onSessionUpdate(buildSession(SessionStatus.WAITING_APPROVAL, banner = "Waiting for ${target.alias} to accept..."))

            val fileDtos = LinkedHashMap<String, FileMetaDto>()
            for (item in items) {
                fileDtos[item.id] = FileMetaDto(
                    id = item.id,
                    fileName = item.fileName,
                    size = item.size,
                    fileType = item.mimeType,
                    sha256 = hashCache[item.id],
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
                    protocol = "http",
                    resumableV1 = true
                ),
                files = fileDtos,
                sessionId = existingSessionId
            )

            val pinQuery = if (!pin.isNullOrBlank()) "?pin=${urlEncode(pin)}" else ""
            val prepareUrl = "http://${target.ip}:${target.port}/api/localsend/v2/prepare-upload$pinQuery"
            val prepareRequest = Request.Builder()
                .url(prepareUrl)
                .post(prepareReqAdapter.toJson(prepareBody).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val prepareResponse = executePrepare(prepareRequest)
                ?: run {
                    persistCheckpoint(SessionStatus.FAILED)
                    onSessionUpdate(buildSession(SessionStatus.FAILED, banner = "Could not connect to ${target.alias}"))
                    return@withContext
                }

            val negotiatedSessionId = prepareResponse.sessionId.ifBlank { sessionId }
            val completedSet = prepareResponse.completedFiles?.toSet().orEmpty()
            val resumeOffsets = prepareResponse.resumeOffsets.orEmpty()

            // Apply Feature 2 folder-resume skips & Feature 1 partial offsets immediately
            for (i in items.indices) {
                val item = items[i]
                when {
                    completedSet.contains(item.id) -> {
                        progressList[i] = progressList[i].copy(
                            bytesTransferred = item.size,
                            resumedFromBytes = item.size,
                            status = FileTransferStatus.SKIPPED_COMPLETED,
                            verifiedSha256 = true
                        )
                    }
                    (resumeOffsets[item.id] ?: 0L) > 0L -> {
                        val off = resumeOffsets[item.id]!!
                        progressList[i] = progressList[i].copy(
                            bytesTransferred = off,
                            resumedFromBytes = off,
                            status = FileTransferStatus.QUEUED
                        )
                    }
                }
            }

            persistCheckpoint(SessionStatus.ACTIVE)
            onSessionUpdate(buildSession(SessionStatus.ACTIVE))

            // 3. Stream each remaining file with byte-level resume, 409 reconciliation & exponential backoff
            for (i in items.indices) {
                ensureNotStopped()
                val item = items[i]
                if (progressList[i].status == FileTransferStatus.SKIPPED_COMPLETED ||
                    progressList[i].status == FileTransferStatus.COMPLETED
                ) {
                    continue
                }

                val token = prepareResponse.files[item.id] ?: continue
                var offset = resumeOffsets[item.id] ?: 0L
                var retryAttempt = 0
                var offsetAdjustments = 0
                val maxRetries = if (settings.autoRetryBackoff) 8 else 1

                while (true) {
                    ensureNotStopped()
                    progressList[i] = progressList[i].copy(
                        bytesTransferred = offset,
                        resumedFromBytes = maxOf(progressList[i].resumedFromBytes, offset),
                        status = FileTransferStatus.TRANSFERRING,
                        errorMessage = null
                    )
                    onSessionUpdate(
                        buildSession(
                            status = SessionStatus.ACTIVE,
                            banner = if (offset > 0L) {
                                "Resumed ${item.fileName} from ${NetworkUtils.formatBytes(offset)}"
                            } else null
                        )
                    )

                    val outcome = uploadSingleAttempt(
                        target = target,
                        sessionId = negotiatedSessionId,
                        item = item,
                        token = token,
                        offset = offset,
                        onProgress = { sentTotal, speed ->
                            progressList[i] = progressList[i].copy(
                                bytesTransferred = sentTotal,
                                status = FileTransferStatus.TRANSFERRING
                            )
                            onSessionUpdate(buildSession(SessionStatus.ACTIVE, speed = speed))
                        }
                    )

                    when (outcome) {
                        is UploadAttemptResult.Success -> {
                            progressList[i] = progressList[i].copy(
                                bytesTransferred = item.size,
                                status = FileTransferStatus.COMPLETED,
                                verifiedSha256 = outcome.verifiedSha256
                            )
                            persistCheckpoint(SessionStatus.ACTIVE)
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
                                    resumedFromBytes = progressList[i].resumedFromBytes,
                                    completedAtEpochMs = System.currentTimeMillis()
                                )
                            )
                            onSessionUpdate(buildSession(SessionStatus.ACTIVE))
                            break
                        }

                        is UploadAttemptResult.OffsetConflict -> {
                            // Feature 1: Receiver told us the exact byte count it already staged!
                            offset = outcome.receivedBytes.coerceIn(0L, item.size)
                            offsetAdjustments++
                            progressList[i] = progressList[i].copy(
                                bytesTransferred = offset,
                                resumedFromBytes = offset
                            )
                            persistCheckpoint(SessionStatus.ACTIVE)
                            if (offsetAdjustments > 6) {
                                progressList[i] = progressList[i].copy(
                                    status = FileTransferStatus.FAILED,
                                    errorMessage = "Repeated offset mismatch"
                                )
                                break
                            }
                            continue
                        }

                        is UploadAttemptResult.RetryableFailure -> {
                            ensureNotStopped()
                            offset = outcome.lastSentBytes.coerceAtLeast(offset)
                            retryAttempt++
                            if (retryAttempt > maxRetries) {
                                progressList[i] = progressList[i].copy(
                                    bytesTransferred = offset,
                                    status = FileTransferStatus.PAUSED,
                                    errorMessage = outcome.message
                                )
                                persistCheckpoint(SessionStatus.PAUSED)
                                onSessionUpdate(
                                    buildSession(
                                        SessionStatus.PAUSED,
                                        banner = "Paused after network drop — tap Resume when Wi-Fi returns"
                                    )
                                )
                                return@withContext
                            }

                            val delaySec = backoffSeconds(retryAttempt)
                            progressList[i] = progressList[i].copy(
                                bytesTransferred = offset,
                                status = FileTransferStatus.RETRYING,
                                errorMessage = "Reconnecting in ${delaySec}s (${retryAttempt}/$maxRetries)..."
                            )
                            persistCheckpoint(SessionStatus.RETRYING)

                            // Cancellable countdown (checks cancel/pause every 150ms for <200ms cancel latency)
                            for (secLeft in delaySec downTo 1) {
                                onSessionUpdate(
                                    buildSession(
                                        status = SessionStatus.RETRYING,
                                        retryAttempt = retryAttempt,
                                        retryDelay = secLeft,
                                        banner = "Network interrupted — retrying in ${secLeft}s (attempt $retryAttempt/$maxRetries)"
                                    )
                                )
                                val steps = 6
                                repeat(steps) {
                                    ensureNotStopped()
                                    delay(1000L / steps)
                                }
                            }
                        }

                        is UploadAttemptResult.FatalFailure -> {
                            progressList[i] = progressList[i].copy(
                                status = FileTransferStatus.FAILED,
                                errorMessage = outcome.message
                            )
                            persistCheckpoint(SessionStatus.FAILED)
                            onSessionUpdate(buildSession(SessionStatus.FAILED, banner = outcome.message))
                            return@withContext
                        }
                    }
                }
            }

            // All files processed
            val anyFailed = progressList.any { it.status == FileTransferStatus.FAILED }
            val finalStatus = if (anyFailed) SessionStatus.FAILED else SessionStatus.COMPLETED
            persistCheckpoint(finalStatus)
            onSessionUpdate(
                buildSession(
                    status = finalStatus,
                    banner = if (finalStatus == SessionStatus.COMPLETED) "All files sent successfully" else "Some files failed"
                )
            )
        } catch (_: PausedException) {
            for (idx in progressList.indices) {
                if (progressList[idx].status == FileTransferStatus.TRANSFERRING ||
                    progressList[idx].status == FileTransferStatus.RETRYING
                ) {
                    progressList[idx] = progressList[idx].copy(status = FileTransferStatus.PAUSED)
                }
            }
            persistCheckpoint(SessionStatus.PAUSED)
            onSessionUpdate(buildSession(SessionStatus.PAUSED, banner = "Transfer paused — checkpoint saved"))
        } catch (_: CancelledException) {
            notifyRemoteCancel(target, sessionId)
            for (idx in progressList.indices) {
                if (progressList[idx].status != FileTransferStatus.COMPLETED &&
                    progressList[idx].status != FileTransferStatus.SKIPPED_COMPLETED
                ) {
                    progressList[idx] = progressList[idx].copy(status = FileTransferStatus.CANCELLED)
                }
            }
            persistCheckpoint(SessionStatus.CANCELLED)
            onSessionUpdate(buildSession(SessionStatus.CANCELLED, banner = "Transfer cancelled"))
        } catch (e: CancellationException) {
            persistCheckpoint(SessionStatus.PAUSED)
            throw e
        } catch (e: Exception) {
            persistCheckpoint(SessionStatus.FAILED)
            onSessionUpdate(buildSession(SessionStatus.FAILED, banner = e.message ?: "Transfer error"))
        }
    }

    private fun executePrepare(request: Request): PrepareUploadResponseDto? {
        val call = client.newCall(request)
        currentCall = call
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string().orEmpty()
                    val msg = when (resp.code) {
                        401 -> "Invalid PIN required by receiver"
                        403 -> "Receiver declined the transfer"
                        409 -> "Receiver is busy with another session"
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
            currentCall = null
        }
    }

    private sealed class UploadAttemptResult {
        data class Success(val verifiedSha256: Boolean) : UploadAttemptResult()
        data class OffsetConflict(val receivedBytes: Long) : UploadAttemptResult()
        data class RetryableFailure(val lastSentBytes: Long, val message: String) : UploadAttemptResult()
        data class FatalFailure(val message: String) : UploadAttemptResult()
    }

    private suspend fun uploadSingleAttempt(
        target: DiscoveredDevice,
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
                openItemStream(item).use { rawStream ->
                    skipFully(rawStream, offset)
                    val buffer = ByteArray(128 * 1024)
                    var sentTotal = offset
                    var windowBytes = 0L
                    var windowStart = System.currentTimeMillis()
                    var lastEmit = windowStart

                    while (true) {
                        if (pauseRequested.get()) throw PausedException()
                        if (cancelRequested.get()) throw CancelledException()
                        val read = rawStream.read(buffer)
                        if (read <= 0) break
                        sink.write(buffer, 0, read)
                        sentTotal += read
                        latestSent = sentTotal
                        windowBytes += read

                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 180L) {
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
            append("http://").append(target.ip).append(':').append(target.port)
            append("/api/localsend/v2/upload")
            append("?sessionId=").append(urlEncode(sessionId))
            append("&fileId=").append(urlEncode(item.id))
            append("&token=").append(urlEncode(token))
            append("&offset=").append(offset)
        }

        val request = Request.Builder()
            .url(url)
            .post(body)
            .build()

        val call = client.newCall(request)
        currentCall = call
        return try {
            call.execute().use { resp ->
                val respBody = resp.body?.string().orEmpty()
                when {
                    resp.isSuccessful -> {
                        val verified = respBody.contains("\"verifiedSha256\":true")
                        UploadAttemptResult.Success(verifiedSha256 = verified)
                    }
                    resp.code == 409 -> {
                        val parsed = runCatching { offsetErrAdapter.fromJson(respBody) }.getOrNull()
                        if (parsed != null) {
                            UploadAttemptResult.OffsetConflict(parsed.receivedBytes)
                        } else {
                            UploadAttemptResult.RetryableFailure(latestSent, "Conflict (HTTP 409)")
                        }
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
        } catch (e: Exception) {
            if (pauseRequested.get()) throw PausedException()
            if (cancelRequested.get()) throw CancelledException()
            if (!coroutineContext.isActive) throw CancellationException("Upload cancelled")
            UploadAttemptResult.RetryableFailure(latestSent, e.message ?: "Network interrupted")
        } finally {
            currentCall = null
        }
    }

    private fun openItemStream(item: SelectedTransferItem): InputStream {
        if (item.textContent != null) {
            return ByteArrayInputStream(item.textContent.toByteArray(Charsets.UTF_8))
        }
        val uriStr = item.uriString ?: throw IOException("Source URI missing for ${item.fileName}")
        val uri = Uri.parse(uriStr)
        return context.contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot open file ${item.fileName} (permission may have expired)")
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(64 * 1024)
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

    private fun computeItemSha256(item: SelectedTransferItem): String? {
        if (item.textContent != null) {
            return NetworkUtils.computeSha256(item.textContent.toByteArray(Charsets.UTF_8))
        }
        val uriStr = item.uriString ?: return null
        return runCatching {
            NetworkUtils.computeSha256(context.contentResolver, Uri.parse(uriStr))
        }.getOrNull()
    }

    private fun notifyRemoteCancel(target: DiscoveredDevice, sessionId: String) {
        runCatching {
            val req = Request.Builder()
                .url("http://${target.ip}:${target.port}/api/localsend/v2/cancel?sessionId=${urlEncode(sessionId)}")
                .post("".toRequestBody(null))
                .build()
            client.newCall(req).execute().close()
        }
    }

    private suspend fun ensureNotStopped() {
        if (pauseRequested.get()) throw PausedException()
        if (cancelRequested.get()) throw CancelledException()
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
}

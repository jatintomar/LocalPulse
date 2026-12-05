package com.example.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import com.example.model.ConflictPolicy
import com.example.network.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

enum class ExternalCopyDirection {
    PHONE_TO_DRIVE,
    DRIVE_TO_PHONE
}

enum class ExternalCopyStatus {
    IDLE,
    SCANNING,
    COPYING,
    VERIFYING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class ExternalVolumeInfo(
    val id: String,
    val label: String,
    val rootPath: String?,
    val safTreeUri: String? = null,
    val totalBytes: Long = 0L,
    val freeBytes: Long = 0L,
    val isWritableDirectly: Boolean = false
)

data class ExternalCopyJobConfig(
    val direction: ExternalCopyDirection,
    val sourcePaths: List<String>,
    val sourceSafTreeUri: String? = null,
    val driveVolume: ExternalVolumeInfo,
    val phoneDestinationDir: File,
    val driveSubfolderName: String = "LocalPulse_Backup",
    val conflictPolicy: ConflictPolicy = ConflictPolicy.SKIP_IDENTICAL,
    val verifySha256: Boolean = true
)

data class ExternalCopyState(
    val status: ExternalCopyStatus = ExternalCopyStatus.IDLE,
    val direction: ExternalCopyDirection = ExternalCopyDirection.PHONE_TO_DRIVE,
    val driveLabel: String = "",
    val currentFileName: String = "",
    val statusBanner: String = "",
    val totalFiles: Int = 0,
    val completedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val verifiedFiles: Int = 0,
    val resumedFiles: Int = 0,
    val failedFiles: Int = 0,
    val totalBytes: Long = 0L,
    val transferredBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val peakBytesPerSecond: Long = 0L,
    val speedHistory: List<Float> = emptyList(),
    val startedAtMs: Long = 0L,
    val completedAtMs: Long? = null,
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (transferredBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        else if (totalFiles > 0) (completedFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
        else 0f

    val elapsedMs: Long
        get() {
            if (startedAtMs <= 0L) return 0L
            val end = completedAtMs ?: System.currentTimeMillis()
            return (end - startedAtMs).coerceAtLeast(0L)
        }

    val averageBytesPerSecond: Long
        get() {
            val sec = elapsedMs / 1000.0
            return if (sec > 0.25 && transferredBytes > 0L) (transferredBytes / sec).toLong() else bytesPerSecond
        }
}

/**
 * Direct USB-C SSD / Flash Drive / microSD Card Turbo Copy Engine:
 * - Detects mounted removable USB OTG & SD volumes via StorageManager + /storage scan
 * - Also supports SAF OpenDocumentTree URIs for universal non-root compatibility
 * - 1 MB buffered streaming I/O with byte-offset `.lp_otg_part` resume after cable bumps
 * - Delta Sync conflict rules (Skip Identical, Overwrite If Newer, Keep Both)
 * - Optional SHA-256 read-back verification + live speed sparkline telemetry
 */
class ExternalDriveTurboEngine(private val context: Context) {

    private val _state = MutableStateFlow(ExternalCopyState())
    val state: StateFlow<ExternalCopyState> = _state.asStateFlow()

    private val pauseRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    fun requestPause() {
        pauseRequested.set(true)
    }

    fun requestCancel() {
        cancelRequested.set(true)
    }

    fun resetState() {
        _state.value = ExternalCopyState()
    }

    fun detectRemovableVolumes(): List<ExternalVolumeInfo> {
        val found = LinkedHashMap<String, ExternalVolumeInfo>()
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager

        if (sm != null) {
            runCatching {
                sm.storageVolumes.forEach { vol ->
                    if (!vol.isRemovable) return@forEach
                    val dir: File? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        vol.directory
                    } else {
                        val uuid = vol.uuid
                        if (!uuid.isNullOrBlank()) File("/storage/$uuid") else null
                    }
                    val path = dir?.absolutePath
                    val label = runCatching { vol.getDescription(context) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: dir?.name
                        ?: "USB / SD Drive"
                    val (total, free) = statVolume(dir)
                    val writable = dir != null && dir.exists() && dir.canWrite()
                    val key = path ?: vol.uuid ?: label
                    found[key] = ExternalVolumeInfo(
                        id = key,
                        label = label,
                        rootPath = path,
                        totalBytes = total,
                        freeBytes = free,
                        isWritableDirectly = writable
                    )
                }
            }
        }

        // Fallback scan of /storage for mounted UUID volumes not reported with directory
        runCatching {
            File("/storage").listFiles()?.forEach { child ->
                val name = child.name
                if (name == "emulated" || name == "self" || name.startsWith(".")) return@forEach
                if (!child.isDirectory || !child.canRead()) return@forEach
                val abs = child.absolutePath
                if (!found.containsKey(abs)) {
                    val (total, free) = statVolume(child)
                    if (total > 0L) {
                        found[abs] = ExternalVolumeInfo(
                            id = abs,
                            label = "External Drive ($name)",
                            rootPath = abs,
                            totalBytes = total,
                            freeBytes = free,
                            isWritableDirectly = child.canWrite()
                        )
                    }
                }
            }
        }

        return found.values.toList()
    }

    private fun statVolume(dir: File?): Pair<Long, Long> {
        if (dir == null || !dir.exists()) return 0L to 0L
        return runCatching {
            val sf = StatFs(dir.absolutePath)
            sf.totalBytes to sf.availableBytes
        }.getOrDefault(0L to 0L)
    }

    private data class CopySourceItem(
        val relativePath: String,
        val fileName: String,
        val size: Long,
        val lastModified: Long,
        val mimeType: String,
        val localFile: File? = null,
        val contentUri: Uri? = null
    )

    suspend fun runCopyJob(config: ExternalCopyJobConfig) = withContext(Dispatchers.IO) {
        pauseRequested.set(false)
        cancelRequested.set(false)
        val startedAt = System.currentTimeMillis()
        val driveLabel = config.driveVolume.label

        _state.value = ExternalCopyState(
            status = ExternalCopyStatus.SCANNING,
            direction = config.direction,
            driveLabel = driveLabel,
            statusBanner = "Scanning source files & checking Delta Sync rules...",
            startedAtMs = startedAt
        )

        try {
            val items = collectSourceItems(config)
            if (items.isEmpty()) {
                _state.value = _state.value.copy(
                    status = ExternalCopyStatus.FAILED,
                    statusBanner = "No readable source files found",
                    errorMessage = "Pick at least one non-empty folder or grant storage/SAF access.",
                    completedAtMs = System.currentTimeMillis()
                )
                return@withContext
            }

            val totalBytes = items.sumOf { it.size.coerceAtLeast(0L) }
            var completedFiles = 0
            var skippedFiles = 0
            var verifiedFiles = 0
            var resumedFiles = 0
            var failedFiles = 0
            var transferredBytes = 0L

            var lastSampleTime = System.currentTimeMillis()
            var lastSampleBytes = 0L
            var currentBps = 0L
            var peakBps = 0L
            val speedSamples = ArrayList<Float>(42)

            fun pushProgress(
                status: ExternalCopyStatus,
                fileName: String,
                banner: String,
                inFlightBytes: Long = 0L,
                force: Boolean = false
            ) {
                val now = System.currentTimeMillis()
                val dt = now - lastSampleTime
                val totalNow = (transferredBytes + inFlightBytes).coerceAtMost(totalBytes)
                if (force || dt >= 280L) {
                    if (dt >= 250L) {
                        val delta = (totalNow - lastSampleBytes).coerceAtLeast(0L)
                        val instant = (delta * 1000L) / dt.coerceAtLeast(1L)
                        currentBps = if (currentBps == 0L) instant else ((currentBps * 6 + instant * 4) / 10)
                        if (currentBps > peakBps) peakBps = currentBps
                        speedSamples.add((currentBps / 1_048_576f).coerceAtLeast(0f))
                        if (speedSamples.size > 40) speedSamples.removeAt(0)
                        lastSampleTime = now
                        lastSampleBytes = totalNow
                    }
                    _state.value = ExternalCopyState(
                        status = status,
                        direction = config.direction,
                        driveLabel = driveLabel,
                        currentFileName = fileName,
                        statusBanner = banner,
                        totalFiles = items.size,
                        completedFiles = completedFiles,
                        skippedFiles = skippedFiles,
                        verifiedFiles = verifiedFiles,
                        resumedFiles = resumedFiles,
                        failedFiles = failedFiles,
                        totalBytes = totalBytes,
                        transferredBytes = totalNow,
                        bytesPerSecond = currentBps,
                        peakBytesPerSecond = peakBps,
                        speedHistory = speedSamples.toList(),
                        startedAtMs = startedAt
                    )
                }
            }

            val directDestRoot: File? = when (config.direction) {
                ExternalCopyDirection.PHONE_TO_DRIVE -> {
                    val p = config.driveVolume.rootPath
                    if (!p.isNullOrBlank() && config.driveVolume.isWritableDirectly) {
                        File(p, config.driveSubfolderName).apply { mkdirs() }
                    } else null
                }
                ExternalCopyDirection.DRIVE_TO_PHONE -> {
                    config.phoneDestinationDir.apply { mkdirs() }
                }
            }

            val safDestTreeUri: Uri? = if (directDestRoot == null &&
                config.direction == ExternalCopyDirection.PHONE_TO_DRIVE &&
                !config.driveVolume.safTreeUri.isNullOrBlank()
            ) {
                Uri.parse(config.driveVolume.safTreeUri)
            } else null

            if (directDestRoot == null && safDestTreeUri == null) {
                _state.value = _state.value.copy(
                    status = ExternalCopyStatus.FAILED,
                    statusBanner = "USB drive requires SAF folder permission",
                    errorMessage = "Tap 'Pick USB / SD Folder' to grant Android write access to your external drive.",
                    completedAtMs = System.currentTimeMillis()
                )
                return@withContext
            }

            val buffer = ByteArray(1024 * 1024) // 1 MB high-speed streaming buffer
            val safDirCache = HashMap<String, String>() // relative dir -> documentId

            for (item in items) {
                if (!isActive || cancelRequested.get()) {
                    _state.value = _state.value.copy(
                        status = ExternalCopyStatus.CANCELLED,
                        statusBanner = "USB copy cancelled — partial .lp_otg_part checkpoint kept",
                        completedAtMs = System.currentTimeMillis()
                    )
                    return@withContext
                }
                if (pauseRequested.get()) {
                    _state.value = _state.value.copy(
                        status = ExternalCopyStatus.PAUSED,
                        statusBanner = "Paused at ${NetworkUtils.formatBytes(transferredBytes)} — tap Resume to continue from exact byte",
                        completedAtMs = null
                    )
                    return@withContext
                }

                pushProgress(
                    status = ExternalCopyStatus.COPYING,
                    fileName = item.relativePath,
                    banner = "Copying ${item.fileName}...",
                    force = true
                )

                if (directDestRoot != null) {
                    val outcome = copyToDirectFile(
                        item = item,
                        destRoot = directDestRoot,
                        policy = config.conflictPolicy,
                        verifySha256 = config.verifySha256,
                        buffer = buffer,
                        onProgress = { inFlight, verifying ->
                            pushProgress(
                                status = if (verifying) ExternalCopyStatus.VERIFYING else ExternalCopyStatus.COPYING,
                                fileName = item.relativePath,
                                banner = if (verifying) "Verifying SHA-256: ${item.fileName}" else "Copying ${item.fileName}",
                                inFlightBytes = inFlight
                            )
                        }
                    )
                    when (outcome) {
                        FileCopyOutcome.SKIPPED -> {
                            skippedFiles++
                            completedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.COPIED_UNVERIFIED -> {
                            completedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.COPIED_VERIFIED -> {
                            completedFiles++
                            verifiedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.RESUMED_VERIFIED -> {
                            completedFiles++
                            verifiedFiles++
                            resumedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.RESUMED_UNVERIFIED -> {
                            completedFiles++
                            resumedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.PAUSED -> {
                            _state.value = _state.value.copy(
                                status = ExternalCopyStatus.PAUSED,
                                statusBanner = "Paused mid-file — exact byte offset saved on drive"
                            )
                            return@withContext
                        }
                        FileCopyOutcome.CANCELLED -> {
                            _state.value = _state.value.copy(
                                status = ExternalCopyStatus.CANCELLED,
                                statusBanner = "Cancelled — partial checkpoint kept for resume",
                                completedAtMs = System.currentTimeMillis()
                            )
                            return@withContext
                        }
                        FileCopyOutcome.FAILED -> {
                            failedFiles++
                        }
                    }
                } else if (safDestTreeUri != null) {
                    val outcome = copyToSafTree(
                        item = item,
                        treeUri = safDestTreeUri,
                        subfolderName = config.driveSubfolderName,
                        policy = config.conflictPolicy,
                        verifySha256 = config.verifySha256,
                        buffer = buffer,
                        dirCache = safDirCache,
                        onProgress = { inFlight, verifying ->
                            pushProgress(
                                status = if (verifying) ExternalCopyStatus.VERIFYING else ExternalCopyStatus.COPYING,
                                fileName = item.relativePath,
                                banner = if (verifying) "Verifying SHA-256: ${item.fileName}" else "Copying ${item.fileName}",
                                inFlightBytes = inFlight
                            )
                        }
                    )
                    when (outcome) {
                        FileCopyOutcome.SKIPPED -> {
                            skippedFiles++
                            completedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.COPIED_VERIFIED, FileCopyOutcome.RESUMED_VERIFIED -> {
                            completedFiles++
                            verifiedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.COPIED_UNVERIFIED, FileCopyOutcome.RESUMED_UNVERIFIED -> {
                            completedFiles++
                            transferredBytes += item.size
                        }
                        FileCopyOutcome.PAUSED -> {
                            _state.value = _state.value.copy(
                                status = ExternalCopyStatus.PAUSED,
                                statusBanner = "Paused — tap Resume to continue"
                            )
                            return@withContext
                        }
                        FileCopyOutcome.CANCELLED -> {
                            _state.value = _state.value.copy(
                                status = ExternalCopyStatus.CANCELLED,
                                statusBanner = "Copy cancelled",
                                completedAtMs = System.currentTimeMillis()
                            )
                            return@withContext
                        }
                        FileCopyOutcome.FAILED -> {
                            failedFiles++
                        }
                    }
                }
            }

            val doneAt = System.currentTimeMillis()
            val summary = buildString {
                append("Done: $completedFiles/${items.size} files")
                if (skippedFiles > 0) append(" • $skippedFiles skipped")
                if (verifiedFiles > 0) append(" • $verifiedFiles SHA-256 verified")
                if (resumedFiles > 0) append(" • $resumedFiles resumed")
                if (failedFiles > 0) append(" • $failedFiles failed")
            }
            _state.value = _state.value.copy(
                status = if (failedFiles > 0 && completedFiles == 0) ExternalCopyStatus.FAILED else ExternalCopyStatus.COMPLETED,
                completedFiles = completedFiles,
                skippedFiles = skippedFiles,
                verifiedFiles = verifiedFiles,
                resumedFiles = resumedFiles,
                failedFiles = failedFiles,
                transferredBytes = transferredBytes,
                statusBanner = summary,
                completedAtMs = doneAt
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                status = ExternalCopyStatus.FAILED,
                statusBanner = "USB copy interrupted — reconnect drive and tap Resume",
                errorMessage = e.message ?: "I/O error while accessing external drive",
                completedAtMs = System.currentTimeMillis()
            )
        }
    }

    private enum class FileCopyOutcome {
        SKIPPED,
        COPIED_VERIFIED,
        COPIED_UNVERIFIED,
        RESUMED_VERIFIED,
        RESUMED_UNVERIFIED,
        PAUSED,
        CANCELLED,
        FAILED
    }

    private fun copyToDirectFile(
        item: CopySourceItem,
        destRoot: File,
        policy: ConflictPolicy,
        verifySha256: Boolean,
        buffer: ByteArray,
        onProgress: (Long, Boolean) -> Unit
    ): FileCopyOutcome {
        val safeRel = item.relativePath.trimStart('/').replace("..", "_")
        var destFile = File(destRoot, safeRel)
        destFile.parentFile?.mkdirs()

        // Delta Sync Conflict Check
        if (destFile.exists()) {
            when (policy) {
                ConflictPolicy.SKIP_IDENTICAL -> {
                    val sameSize = destFile.length() == item.size
                    val sameTime = item.lastModified <= 0L ||
                        kotlin.math.abs(destFile.lastModified() - item.lastModified) <= 2_500L
                    if (sameSize && sameTime) return FileCopyOutcome.SKIPPED
                }
                ConflictPolicy.OVERWRITE_IF_NEWER -> {
                    val sameSize = destFile.length() == item.size
                    if (sameSize && item.lastModified > 0L && destFile.lastModified() >= item.lastModified - 2_500L) {
                        return FileCopyOutcome.SKIPPED
                    }
                }
                ConflictPolicy.KEEP_BOTH -> {
                    destFile = uniqueSiblingFile(destFile)
                }
            }
        }

        val partFile = File(destFile.parentFile, "${destFile.name}.lp_otg_part")
        var offset = if (partFile.exists() && partFile.length() in 1L until item.size) {
            partFile.length()
        } else {
            if (partFile.exists()) partFile.delete()
            0L
        }
        val wasResumed = offset > 0L

        val srcDigest = if (verifySha256 && !wasResumed) MessageDigest.getInstance("SHA-256") else null

        val writtenOk = runCatching {
            if (item.localFile != null && offset > 0L) {
                RandomAccessFile(item.localFile, "r").use { rafIn ->
                    rafIn.seek(offset)
                    FileOutputStream(partFile, true).use { fos ->
                        var copied = offset
                        while (true) {
                            if (cancelRequested.get()) return FileCopyOutcome.CANCELLED
                            if (pauseRequested.get()) return FileCopyOutcome.PAUSED
                            val read = rafIn.read(buffer)
                            if (read <= 0) break
                            fos.write(buffer, 0, read)
                            copied += read
                            onProgress(copied, false)
                        }
                        fos.flush()
                        runCatching { fos.fd.sync() }
                    }
                }
            } else {
                openSourceStream(item).use { input ->
                    if (offset > 0L) {
                        skipFully(input, offset)
                    }
                    FileOutputStream(partFile, offset > 0L).use { fos ->
                        var copied = offset
                        while (true) {
                            if (cancelRequested.get()) return FileCopyOutcome.CANCELLED
                            if (pauseRequested.get()) return FileCopyOutcome.PAUSED
                            val read = input.read(buffer)
                            if (read <= 0) break
                            fos.write(buffer, 0, read)
                            srcDigest?.update(buffer, 0, read)
                            copied += read
                            onProgress(copied, false)
                        }
                        fos.flush()
                        runCatching { fos.fd.sync() }
                    }
                }
            }
            true
        }.getOrDefault(false)

        if (!writtenOk) return FileCopyOutcome.FAILED

        // SHA-256 Verification before committing final file
        if (verifySha256) {
            onProgress(item.size, true)
            val expectedHash = if (srcDigest != null) {
                bytesToHex(srcDigest.digest())
            } else {
                computeStreamSha256(openSourceStream(item), buffer)
            }
            val actualHash = computeFileSha256(partFile, buffer)
            if (expectedHash != actualHash) {
                partFile.delete()
                return FileCopyOutcome.FAILED
            }
        }

        if (destFile.exists()) destFile.delete()
        val committed = partFile.renameTo(destFile) || run {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
            true
        }
        if (!committed) return FileCopyOutcome.FAILED

        if (item.lastModified > 0L) {
            runCatching { destFile.setLastModified(item.lastModified) }
        }

        return when {
            wasResumed && verifySha256 -> FileCopyOutcome.RESUMED_VERIFIED
            wasResumed -> FileCopyOutcome.RESUMED_UNVERIFIED
            verifySha256 -> FileCopyOutcome.COPIED_VERIFIED
            else -> FileCopyOutcome.COPIED_UNVERIFIED
        }
    }

    private fun copyToSafTree(
        item: CopySourceItem,
        treeUri: Uri,
        subfolderName: String,
        policy: ConflictPolicy,
        verifySha256: Boolean,
        buffer: ByteArray,
        dirCache: MutableMap<String, String>,
        onProgress: (Long, Boolean) -> Unit
    ): FileCopyOutcome {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val cleanRel = item.relativePath.trimStart('/')
        val segments = (listOf(subfolderName) + cleanRel.split('/').filter { it.isNotBlank() && it != ".." })
        val dirSegments = segments.dropLast(1)
        val rawFileName = segments.lastOrNull() ?: item.fileName

        var parentDocId = rootDocId
        var accumPath = ""
        for (seg in dirSegments) {
            accumPath = if (accumPath.isEmpty()) seg else "$accumPath/$seg"
            val cached = dirCache[accumPath]
            parentDocId = if (cached != null) {
                cached
            } else {
                val found = findChildDocument(treeUri, parentDocId, seg)?.first
                val resolvedId = found ?: run {
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
                    val created = DocumentsContract.createDocument(
                        resolver,
                        parentUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        seg
                    ) ?: return FileCopyOutcome.FAILED
                    DocumentsContract.getDocumentId(created)
                }
                dirCache[accumPath] = resolvedId
                resolvedId
            }
        }

        val existing = findChildDocument(treeUri, parentDocId, rawFileName)
        var targetName = rawFileName
        if (existing != null) {
            val (existId, existSize, existMtime) = existing
            when (policy) {
                ConflictPolicy.SKIP_IDENTICAL -> {
                    val sameSize = existSize == item.size
                    val sameTime = item.lastModified <= 0L || existMtime <= 0L ||
                        kotlin.math.abs(existMtime - item.lastModified) <= 2_500L
                    if (sameSize && sameTime) return FileCopyOutcome.SKIPPED
                    runCatching {
                        DocumentsContract.deleteDocument(
                            resolver,
                            DocumentsContract.buildDocumentUriUsingTree(treeUri, existId)
                        )
                    }
                }
                ConflictPolicy.OVERWRITE_IF_NEWER -> {
                    if (existSize == item.size && item.lastModified > 0L && existMtime >= item.lastModified - 2_500L) {
                        return FileCopyOutcome.SKIPPED
                    }
                    runCatching {
                        DocumentsContract.deleteDocument(
                            resolver,
                            DocumentsContract.buildDocumentUriUsingTree(treeUri, existId)
                        )
                    }
                }
                ConflictPolicy.KEEP_BOTH -> {
                    val dot = rawFileName.lastIndexOf('.')
                    val stamp = System.currentTimeMillis() % 10_000
                    targetName = if (dot > 0) {
                        "${rawFileName.substring(0, dot)}_$stamp${rawFileName.substring(dot)}"
                    } else {
                        "${rawFileName}_$stamp"
                    }
                }
            }
        }

        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val createdUri = DocumentsContract.createDocument(
            resolver,
            parentUri,
            item.mimeType.ifBlank { "application/octet-stream" },
            targetName
        ) ?: return FileCopyOutcome.FAILED

        val srcDigest = if (verifySha256) MessageDigest.getInstance("SHA-256") else null
        val ok = runCatching {
            openSourceStream(item).use { input ->
                resolver.openOutputStream(createdUri, "w")?.use { out ->
                    var copied = 0L
                    while (true) {
                        if (cancelRequested.get()) return FileCopyOutcome.CANCELLED
                        if (pauseRequested.get()) return FileCopyOutcome.PAUSED
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        srcDigest?.update(buffer, 0, read)
                        copied += read
                        onProgress(copied, false)
                    }
                    out.flush()
                } ?: throw IOException("Unable to open SAF output stream")
            }
            true
        }.getOrDefault(false)

        if (!ok) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            return FileCopyOutcome.FAILED
        }

        if (verifySha256 && srcDigest != null) {
            onProgress(item.size, true)
            val expected = bytesToHex(srcDigest.digest())
            val actual = resolver.openInputStream(createdUri)?.use { computeStreamSha256(it, buffer) }
            if (actual != expected) {
                runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
                return FileCopyOutcome.FAILED
            }
            return FileCopyOutcome.COPIED_VERIFIED
        }

        return FileCopyOutcome.COPIED_UNVERIFIED
    }

    private fun findChildDocument(
        treeUri: Uri,
        parentDocId: String,
        displayName: String
    ): Triple<String, Long, Long>? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
                if (name == displayName) {
                    return Triple(
                        cursor.getString(0),
                        cursor.getLong(2),
                        cursor.getLong(3)
                    )
                }
            }
        }
        return null
    }

    private fun collectSourceItems(config: ExternalCopyJobConfig): List<CopySourceItem> {
        val out = mutableListOf<CopySourceItem>()
        if (config.direction == ExternalCopyDirection.DRIVE_TO_PHONE && !config.sourceSafTreeUri.isNullOrBlank()) {
            val treeUri = Uri.parse(config.sourceSafTreeUri)
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            walkSafTree(treeUri, rootId, "", out, maxFiles = 25_000)
            return out
        }

        val roots = if (config.direction == ExternalCopyDirection.DRIVE_TO_PHONE && config.sourcePaths.isEmpty()) {
            listOfNotNull(config.driveVolume.rootPath)
        } else {
            config.sourcePaths
        }

        roots.forEach { raw ->
            if (raw.startsWith("content://")) {
                val treeUri = Uri.parse(raw)
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                walkSafTree(treeUri, rootId, "", out, maxFiles = 25_000)
            } else {
                val f = File(raw)
                if (f.exists()) {
                    if (f.isFile) {
                        out.add(
                            CopySourceItem(
                                relativePath = f.name,
                                fileName = f.name,
                                size = f.length(),
                                lastModified = f.lastModified(),
                                mimeType = guessMimeType(f.name),
                                localFile = f
                            )
                        )
                    } else if (f.isDirectory) {
                        val basePrefix = f.name
                        walkLocalDir(f, basePrefix, out, maxFiles = 25_000)
                    }
                }
            }
        }
        return out
    }

    private fun walkLocalDir(
        dir: File,
        prefix: String,
        out: MutableList<CopySourceItem>,
        maxFiles: Int
    ) {
        if (out.size >= maxFiles) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= maxFiles) return
            if (child.name.endsWith(".lp_otg_part")) continue
            if (child.isDirectory) {
                walkLocalDir(child, "$prefix/${child.name}", out, maxFiles)
            } else if (child.isFile && child.canRead()) {
                out.add(
                    CopySourceItem(
                        relativePath = "$prefix/${child.name}",
                        fileName = child.name,
                        size = child.length(),
                        lastModified = child.lastModified(),
                        mimeType = guessMimeType(child.name),
                        localFile = child
                    )
                )
            }
        }
    }

    private fun walkSafTree(
        treeUri: Uri,
        parentDocId: String,
        prefix: String,
        out: MutableList<CopySourceItem>,
        maxFiles: Int
    ) {
        if (out.size >= maxFiles) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext() && out.size < maxFiles) {
                val docId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2) ?: "application/octet-stream"
                val size = cursor.getLong(3)
                val mtime = cursor.getLong(4)
                val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walkSafTree(treeUri, docId, rel, out, maxFiles)
                } else if (!name.endsWith(".lp_otg_part")) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(
                        CopySourceItem(
                            relativePath = rel,
                            fileName = name,
                            size = size.coerceAtLeast(0L),
                            lastModified = mtime,
                            mimeType = mime,
                            contentUri = docUri
                        )
                    )
                }
            }
        }
    }

    private fun openSourceStream(item: CopySourceItem): InputStream {
        return when {
            item.localFile != null -> FileInputStream(item.localFile)
            item.contentUri != null -> context.contentResolver.openInputStream(item.contentUri)
                ?: throw IOException("Cannot read ${item.fileName}")
            else -> throw IOException("Missing source handle for ${item.fileName}")
        }
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped <= 0L) {
                if (input.read() < 0) break
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }

    private fun computeFileSha256(file: File, buffer: ByteArray): String =
        FileInputStream(file).use { computeStreamSha256(it, buffer) }

    private fun computeStreamSha256(input: InputStream, buffer: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        input.use { stream ->
            while (true) {
                val r = stream.read(buffer)
                if (r <= 0) break
                digest.update(buffer, 0, r)
            }
        }
        return bytesToHex(digest.digest())
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    private fun uniqueSiblingFile(file: File): File {
        if (!file.exists()) return file
        val name = file.name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var idx = 1
        while (idx < 10_000) {
            val candidate = File(file.parentFile, "${base}_($idx)$ext")
            if (!candidate.exists()) return candidate
            idx++
        }
        return File(file.parentFile, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isBlank()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}

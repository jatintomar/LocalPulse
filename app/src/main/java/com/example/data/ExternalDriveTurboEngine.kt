package com.example.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.util.Base64
import android.webkit.MimeTypeMap
import com.example.model.ConflictPolicy
import com.example.network.NetworkUtils
import com.example.root.RootTurboManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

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
    val isWritableDirectly: Boolean = false,
    val zeroFusePath: String? = null
)

data class ExternalCopyJobConfig(
    val direction: ExternalCopyDirection,
    val sourcePaths: List<String>,
    val sourceSafTreeUri: String? = null,
    val driveVolume: ExternalVolumeInfo,
    val phoneDestinationDir: File,
    val driveSubfolderName: String = "LocalPulse_Backup",
    val conflictPolicy: ConflictPolicy = ConflictPolicy.SKIP_IDENTICAL,
    val verifySha256: Boolean = false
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
 * - Zero-FUSE Root Kernel Fast Path (`/data/media/0` <-> `/mnt/media_rw/<UUID>`) with native kernel
 *   `cp` (`copy_file_range`/`sendfile`) + USB block queue tuning + sequential pendrive-friendly I/O
 * - Non-root Zero-Copy `FileChannel.transferTo()` (4 MB chunks) + SAF fallback
 * - Resumable `.lp_otg_part` checkpoints, Delta Sync, and optional native/stream SHA-256 verification
 */
class ExternalDriveTurboEngine(
    private val context: Context,
    private val rootManager: RootTurboManager? = null
) {

    companion object {
        private const val IO_BUFFER_BYTES = 4 * 1024 * 1024 // 4 MB aligned buffer
        private const val ZERO_COPY_CHUNK_BYTES = 4L * 1024L * 1024L
        private const val RESUME_BLOCK_BYTES = 4L * 1024L * 1024L
        private const val ROOT_SMALL_BATCH_THRESHOLD = 16L * 1024L * 1024L
        private const val ROOT_BATCH_MAX_FILES = 350
        private const val ROOT_BATCH_MAX_BYTES = 64L * 1024L * 1024L
    }

    private val _state = MutableStateFlow(ExternalCopyState())
    val state: StateFlow<ExternalCopyState> = _state.asStateFlow()

    private val pauseRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val activeRootProcess = AtomicReference<Process?>(null)
    private val safCollisionSeq = AtomicInteger(0)

    fun requestPause() {
        pauseRequested.set(true)
        runCatching { activeRootProcess.get()?.destroy() }
    }

    fun requestCancel() {
        cancelRequested.set(true)
        runCatching { activeRootProcess.get()?.destroyForcibly() }
    }

    fun resetState() {
        _state.value = ExternalCopyState()
    }

    suspend fun detectRemovableVolumes(): List<ExternalVolumeInfo> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, ExternalVolumeInfo>()
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager

        // Map UUID -> /mnt/media_rw/<UUID> when root is available
        val rootMediaRwMap = resolveRootMediaRwMounts()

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
                    val uuid = vol.uuid ?: dir?.name
                    val zeroFuse = uuid?.let { rootMediaRwMap[it.uppercase()] }
                    val label = runCatching { vol.getDescription(context) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: dir?.name
                        ?: "USB / SD Drive"
                    val (total, free) = statVolume(dir)
                    val writable = (dir != null && dir.exists() && dir.canWrite()) || zeroFuse != null
                    val key = path ?: uuid ?: label
                    found[key] = ExternalVolumeInfo(
                        id = key,
                        label = label,
                        rootPath = path,
                        totalBytes = total,
                        freeBytes = free,
                        isWritableDirectly = writable,
                        zeroFusePath = zeroFuse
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
                    val zeroFuse = rootMediaRwMap[name.uppercase()]
                    if (total > 0L || zeroFuse != null) {
                        found[abs] = ExternalVolumeInfo(
                            id = abs,
                            label = "External Drive ($name)",
                            rootPath = abs,
                            totalBytes = total,
                            freeBytes = free,
                            isWritableDirectly = child.canWrite() || zeroFuse != null,
                            zeroFusePath = zeroFuse
                        )
                    }
                }
            }
        }

        found.values.toList()
    }

    private suspend fun resolveRootMediaRwMounts(): Map<String, String> {
        val rm = rootManager ?: return emptyMap()
        if (!rm.checkRootAccessFast()) return emptyMap()
        val out = rm.runRootCommand(
            "grep ' /mnt/media_rw/' /proc/mounts 2>/dev/null | awk '{print \$2}'",
            timeoutSeconds = 5
        ).stdout
        val map = HashMap<String, String>()
        out.lineSequence().forEach { raw ->
            val mnt = raw.trim().trimEnd('/')
            if (mnt.startsWith("/mnt/media_rw/")) {
                val uuid = mnt.substringAfterLast('/')
                if (uuid.isNotBlank() && uuid != "emulated") {
                    map[uuid.uppercase()] = mnt
                }
            }
        }
        return map
    }

    /**
     * Optimizes the USB block device queue in sysfs for maximum sequential pendrive/SSD throughput:
     * raises `read_ahead_kb` to 2048 KB, `nr_requests` to 256, aligns `max_sectors_kb` up to 1024 KB,
     * and sets `mq-deadline` / `none` scheduler so large writes don't fragment into tiny USB packets.
     */
    private suspend fun tuneUsbBlockDeviceForMount(zeroFuseMountPath: String) {
        val rm = rootManager ?: return
        val mntQ = rm.shellQuote(zeroFuseMountPath)
        val cmd = """
            DEV=${'$'}(awk -v m=$mntQ '$2 == m {print $1; exit}' /proc/mounts 2>/dev/null)
            [ -n "${'$'}DEV" ] || exit 0
            BASE=${'$'}(basename "${'$'}DEV" | sed -E 's/p?[0-9]+$//')
            Q="/sys/block/${'$'}BASE/queue"
            [ -d "${'$'}Q" ] || exit 0
            echo 2048 > "${'$'}Q/read_ahead_kb" 2>/dev/null || true
            echo 256 > "${'$'}Q/nr_requests" 2>/dev/null || true
            HW_MAX=${'$'}(cat "${'$'}Q/max_hw_sectors_kb" 2>/dev/null || echo 512)
            TARGET=1024
            if [ "${'$'}HW_MAX" -gt 0 ] 2>/dev/null && [ "${'$'}HW_MAX" -lt "${'$'}TARGET" ]; then TARGET="${'$'}HW_MAX"; fi
            echo "${'$'}TARGET" > "${'$'}Q/max_sectors_kb" 2>/dev/null || true
            if grep -q 'mq-deadline' "${'$'}Q/scheduler" 2>/dev/null; then
                echo mq-deadline > "${'$'}Q/scheduler" 2>/dev/null || true
            elif grep -q 'none' "${'$'}Q/scheduler" 2>/dev/null; then
                echo none > "${'$'}Q/scheduler" 2>/dev/null || true
            fi
        """.trimIndent()
        rm.runRootCommand(cmd, timeoutSeconds = 5)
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
        val contentUri: Uri? = null,
        val rootPath: String? = null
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
            statusBanner = "Scanning source files & preparing Zero-FUSE I/O...",
            startedAtMs = startedAt
        )

        val rm = rootManager
        val rootAvailable = rm != null && rm.checkRootAccessFast()
        val resolvedZeroFuseDrive: String? = if (rootAvailable) {
            config.driveVolume.zeroFusePath ?: run {
                val rp = config.driveVolume.rootPath
                if (!rp.isNullOrBlank() && rp.startsWith("/storage/")) {
                    val uuid = rp.removePrefix("/storage/").substringBefore('/')
                    val candidate = "/mnt/media_rw/$uuid"
                    val exists = rm.runRootCommand("[ -d ${rm.shellQuote(candidate)} ] && echo OK", timeoutSeconds = 4)
                        .stdout.trim() == "OK"
                    if (exists) candidate else null
                } else null
            }
        } else null

        val useZeroFuseRoot = rootAvailable &&
            resolvedZeroFuseDrive != null &&
            config.sourceSafTreeUri.isNullOrBlank() &&
            config.sourcePaths.none { it.startsWith("content://") }

        val boostSession = if (useZeroFuseRoot && rm != null) {
            tuneUsbBlockDeviceForMount(resolvedZeroFuseDrive!!)
            rm.boostTransferProcessPriority()
        } else null

        try {
            val items = if (useZeroFuseRoot && rm != null && resolvedZeroFuseDrive != null) {
                collectSourceItemsRootZeroFuse(config, rm, resolvedZeroFuseDrive)
            } else {
                collectSourceItems(config)
            }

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

            // ZERO-FUSE KERNEL-NATIVE ROOT FAST PATH (bypasses Android MediaProvider FUSE 100%)
            if (useZeroFuseRoot && rm != null && resolvedZeroFuseDrive != null) {
                val destRootPath = when (config.direction) {
                    ExternalCopyDirection.PHONE_TO_DRIVE ->
                        "${resolvedZeroFuseDrive.trimEnd('/')}/${config.driveSubfolderName.trim('/')}"
                    ExternalCopyDirection.DRIVE_TO_PHONE ->
                        rm.toRootStoragePath(config.phoneDestinationDir.absolutePath)
                }
                val isDestExternal = config.direction == ExternalCopyDirection.PHONE_TO_DRIVE
                rm.runRootCommand("mkdir -p ${rm.shellQuote(destRootPath)}", timeoutSeconds = 8)

                // Pre-scan destination metadata in ONE fast root command for instant Delta Sync!
                val dstMeta = HashMap<String, Pair<Long, Long>>()
                if (config.conflictPolicy != ConflictPolicy.KEEP_BOTH) {
                    val scanOut = rm.runRootCommand(
                        "cd ${rm.shellQuote(destRootPath)} && find . -type f ! -name '*.lp_otg_part' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true",
                        timeoutSeconds = 60
                    ).stdout
                    scanOut.lineSequence().forEach { line ->
                        val p1 = line.indexOf('|')
                        if (p1 <= 0) return@forEach
                        val p2 = line.indexOf('|', p1 + 1)
                        if (p2 <= p1 + 1) return@forEach
                        val sz = line.substring(0, p1).toLongOrNull() ?: return@forEach
                        val mt = line.substring(p1 + 1, p2).toLongOrNull() ?: return@forEach
                        val rel = line.substring(p2 + 1).removePrefix("./")
                        if (rel.isNotBlank()) dstMeta[rel] = sz to mt
                    }
                }

                // Separate skipped items, small-file batch candidates (when verifySha256 == false), and streamed items
                val pendingSmall = mutableListOf<CopySourceItem>()
                val pendingLarge = mutableListOf<CopySourceItem>()

                for (item in items) {
                    val safeRel = item.relativePath.trimStart('/').replace("..", "_")
                    val existing = dstMeta[safeRel]
                    val shouldSkip = existing != null && when (config.conflictPolicy) {
                        ConflictPolicy.SKIP_IDENTICAL -> {
                            val sameSize = existing.first == item.size
                            val itemSec = item.lastModified / 1000L
                            val sameTime = itemSec <= 0L || abs(existing.second - itemSec) <= 3L
                            sameSize && sameTime
                        }
                        ConflictPolicy.OVERWRITE_IF_NEWER -> {
                            val itemSec = item.lastModified / 1000L
                            existing.first == item.size && itemSec > 0L && existing.second >= itemSec - 3L
                        }
                        ConflictPolicy.KEEP_BOTH -> false
                    }
                    if (shouldSkip) {
                        skippedFiles++
                        completedFiles++
                        transferredBytes += item.size
                    } else if (!config.verifySha256 &&
                        config.conflictPolicy != ConflictPolicy.KEEP_BOTH &&
                        item.size <= ROOT_SMALL_BATCH_THRESHOLD &&
                        item.rootPath != null
                    ) {
                        pendingSmall.add(item)
                    } else {
                        pendingLarge.add(item)
                    }
                }

                if (skippedFiles > 0) {
                    pushProgress(
                        status = ExternalCopyStatus.COPYING,
                        fileName = "Delta Sync",
                        banner = "Zero-FUSE Kernel Copy • Skipped $skippedFiles identical file(s)",
                        force = true
                    )
                }

                // 1) Sequential Zero-FUSE tar batching for small files (avoids per-file su spawn & FAT/exFAT thrashing)
                if (pendingSmall.isNotEmpty()) {
                    // Group by common parent root so relative paths land cleanly under destRootPath
                    val batches = mutableListOf<List<CopySourceItem>>()
                    var curBatch = mutableListOf<CopySourceItem>()
                    var curBytes = 0L
                    for (it in pendingSmall) {
                        curBatch.add(it)
                        curBytes += it.size
                        if (curBatch.size >= ROOT_BATCH_MAX_FILES || curBytes >= ROOT_BATCH_MAX_BYTES) {
                            batches.add(curBatch)
                            curBatch = mutableListOf()
                            curBytes = 0L
                        }
                    }
                    if (curBatch.isNotEmpty()) batches.add(curBatch)

                    for (batch in batches) {
                        if (!isActive || cancelRequested.get()) {
                            _state.value = _state.value.copy(
                                status = ExternalCopyStatus.CANCELLED,
                                statusBanner = "USB copy cancelled — Delta Sync preserves copied files",
                                completedAtMs = System.currentTimeMillis()
                            )
                            return@withContext
                        }
                        if (pauseRequested.get()) {
                            _state.value = _state.value.copy(
                                status = ExternalCopyStatus.PAUSED,
                                statusBanner = "Paused at ${NetworkUtils.formatBytes(transferredBytes)} — tap Resume to continue",
                                completedAtMs = null
                            )
                            return@withContext
                        }

                        val batchBytes = batch.sumOf { it.size }
                        pushProgress(
                            status = ExternalCopyStatus.COPYING,
                            fileName = batch.first().relativePath,
                            banner = "Zero-FUSE Batch (${batch.size} files)...",
                            force = true
                        )

                        val ok = copySmallBatchZeroFuse(
                            rm = rm,
                            batch = batch,
                            destRootPath = destRootPath,
                            isDestExternal = isDestExternal
                        )
                        if (ok) {
                            completedFiles += batch.size
                            transferredBytes += batchBytes
                        } else {
                            // Fall back to per-file kernel copy if any path had special characters
                            for (single in batch) {
                                pendingLarge.add(single)
                            }
                        }
                        pushProgress(
                            status = ExternalCopyStatus.COPYING,
                            fileName = batch.last().relativePath,
                            banner = "Zero-FUSE Kernel Copy • ${completedFiles}/${items.size} files",
                            force = true
                        )
                    }
                }

                // 2) Sequential Kernel-Native `cp` / resumable `dd` for large files (zero JVM buffer copies!)
                for (item in pendingLarge) {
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
                            statusBanner = "Paused at ${NetworkUtils.formatBytes(transferredBytes)} — tap Resume to continue",
                            completedAtMs = null
                        )
                        return@withContext
                    }

                    pushProgress(
                        status = ExternalCopyStatus.COPYING,
                        fileName = item.relativePath,
                        banner = "Zero-FUSE Kernel Copy: ${item.fileName}",
                        force = true
                    )

                    val outcome = copyToZeroFuseRootFile(
                        rm = rm,
                        item = item,
                        destRootPath = destRootPath,
                        policy = config.conflictPolicy,
                        verifySha256 = config.verifySha256,
                        isDestExternal = isDestExternal,
                        onProgress = { inFlight, verifying ->
                            pushProgress(
                                status = if (verifying) ExternalCopyStatus.VERIFYING else ExternalCopyStatus.COPYING,
                                fileName = item.relativePath,
                                banner = if (verifying) "Verifying SHA-256 (native): ${item.fileName}"
                                else "Zero-FUSE Kernel Copy: ${item.fileName}",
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
                                statusBanner = "Paused mid-file — exact checkpoint saved on drive"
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
                }

                // Single clean flush at the end of the job so pendrive doesn't stall between files
                pushProgress(
                    status = ExternalCopyStatus.COPYING,
                    fileName = "Flushing USB write cache...",
                    banner = "Finalizing USB drive write cache (sync)...",
                    force = true
                )
                rm.runRootCommand("sync", timeoutSeconds = 60)
                if (!isDestExternal) {
                    val destQ = rm.shellQuote(destRootPath)
                    rm.runRootCommand(
                        """
                        chown -R 1023:1023 $destQ >/dev/null 2>&1 || chown -R media_rw:media_rw $destQ >/dev/null 2>&1 || true
                        find $destQ -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 $destQ >/dev/null 2>&1 || true
                        find $destQ -type f -exec chmod 0660 {} + 2>/dev/null || true
                        restorecon -RF $destQ >/dev/null 2>&1 || chcon -R u:object_r:media_rw_data_file:s0 $destQ >/dev/null 2>&1 || true
                        """.trimIndent(),
                        timeoutSeconds = 40
                    )
                    rm.scanRestoredPathsWithMediaStore(listOf(destRootPath))
                }

                val doneAt = System.currentTimeMillis()
                val summary = buildString {
                    append("Done (Zero-FUSE): $completedFiles/${items.size} files")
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
                return@withContext
            }

            // NON-ROOT DIRECT ZERO-COPY / SAF FALLBACK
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

            val buffer = ByteArray(IO_BUFFER_BYTES) // 4 MB high-speed streaming buffer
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
        } finally {
            activeRootProcess.set(null)
            if (boostSession != null && rm != null) {
                runCatching { rm.restoreTransferProcessPriority(boostSession) }
            }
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

    /**
     * Collects source files using Zero-FUSE root paths (`/data/media/0` and `/mnt/media_rw/<UUID>`)
     * in a single fast `find -exec stat` pass.
     */
    private suspend fun collectSourceItemsRootZeroFuse(
        config: ExternalCopyJobConfig,
        rm: RootTurboManager,
        zeroFuseDriveRoot: String
    ): List<CopySourceItem> {
        val out = mutableListOf<CopySourceItem>()
        val isFullDriveRoot = config.direction == ExternalCopyDirection.DRIVE_TO_PHONE && config.sourcePaths.isEmpty()
        val roots = if (isFullDriveRoot) {
            listOf(zeroFuseDriveRoot)
        } else {
            config.sourcePaths.map { raw ->
                val mapped = rm.toRootStoragePath(raw)
                val volRoot = config.driveVolume.rootPath
                if (!volRoot.isNullOrBlank() && mapped.startsWith(volRoot)) {
                    zeroFuseDriveRoot.trimEnd('/') + mapped.removePrefix(volRoot.trimEnd('/'))
                } else {
                    mapped
                }
            }
        }

        for (root in roots) {
            val cleanRoot = root.trimEnd('/')
            val rootQ = rm.shellQuote(cleanRoot)
            val baseName = cleanRoot.substringAfterLast('/').ifBlank { "Root" }
            val probe = rm.runRootCommand(
                "if [ -f $rootQ ]; then stat -c 'F|%s|%Y' $rootQ 2>/dev/null; elif [ -d $rootQ ]; then echo 'D'; fi",
                timeoutSeconds = 8
            ).stdout.trim()

            if (probe.startsWith("F|")) {
                val parts = probe.split('|')
                val sz = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                val mtSec = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                out.add(
                    CopySourceItem(
                        relativePath = baseName,
                        fileName = baseName,
                        size = sz,
                        lastModified = mtSec * 1000L,
                        mimeType = guessMimeType(baseName),
                        rootPath = cleanRoot
                    )
                )
            } else if (probe == "D") {
                val scan = rm.runRootCommand(
                    "cd $rootQ && find . -type f ! -name '*.lp_otg_part' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true",
                    timeoutSeconds = 90
                ).stdout
                scan.lineSequence().forEach { line ->
                    if (out.size >= 40_000) return@forEach
                    val p1 = line.indexOf('|')
                    if (p1 <= 0) return@forEach
                    val p2 = line.indexOf('|', p1 + 1)
                    if (p2 <= p1 + 1) return@forEach
                    val sz = line.substring(0, p1).toLongOrNull() ?: return@forEach
                    val mtSec = line.substring(p1 + 1, p2).toLongOrNull() ?: return@forEach
                    val rel = line.substring(p2 + 1).removePrefix("./")
                    if (rel.isBlank() || rel.contains('\n') || rel.contains('\r')) return@forEach
                    val fileName = rel.substringAfterLast('/')
                    val itemRelPath = if (isFullDriveRoot) rel else "$baseName/$rel"
                    out.add(
                        CopySourceItem(
                            relativePath = itemRelPath,
                            fileName = fileName,
                            size = sz,
                            lastModified = mtSec * 1000L,
                            mimeType = guessMimeType(fileName),
                            rootPath = "$cleanRoot/$rel"
                        )
                    )
                }
            }
        }
        return out
    }

    /**
     * Copies a batch of small files sequentially in a single root shell script without spawning
     * a new `su` process per file, preserving directory layout and timestamps.
     */
    private suspend fun copySmallBatchZeroFuse(
        rm: RootTurboManager,
        batch: List<CopySourceItem>,
        destRootPath: String,
        isDestExternal: Boolean
    ): Boolean {
        val sb = StringBuilder()
        val createdDirs = HashSet<String>()
        for (item in batch) {
            val src = item.rootPath ?: return false
            val safeRel = item.relativePath.trimStart('/').replace("..", "_")
            val dst = "${destRootPath.trimEnd('/')}/$safeRel"
            val parent = dst.substringBeforeLast('/')
            if (createdDirs.add(parent)) {
                sb.append("mkdir -p ").append(rm.shellQuote(parent)).append('\n')
            }
            val dstQ = rm.shellQuote(dst)
            val srcQ = rm.shellQuote(src)
            // cp -f uses kernel copy_file_range/sendfile in Android toybox!
            sb.append("cp -f ").append(srcQ).append(' ').append(dstQ).append(" || exit 1\n")
            if (!isDestExternal) {
                sb.append("touch -r ").append(srcQ).append(' ').append(dstQ).append(" 2>/dev/null || true\n")
            }
        }
        val b64 = Base64.encodeToString(sb.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val tmpScript = "/data/local/tmp/lp_otg_batch_${android.os.Process.myPid()}_${System.nanoTime()}.sh"
        val tmpQ = rm.shellQuote(tmpScript)
        val res = rm.runRootCommand(
            "printf '%s' ${rm.shellQuote(b64)} | base64 -d > $tmpQ && sh $tmpQ; RC=\$?; rm -f $tmpQ; exit \$RC",
            timeoutSeconds = 300
        )
        return res.exitCode == 0
    }

    /**
     * Copies a single file directly in kernel space via root Zero-FUSE (`/data/media/0` <-> `/mnt/media_rw/<UUID>`):
     * - Fresh copy uses native `cp -f` (Linux `copy_file_range`/`sendfile` — ZERO JVM heap copies!)
     * - Resumed copy aligns to 4 MB boundary and uses `dd bs=4194304 skip=N seek=N conv=notrunc`
     * - Streams live `P|<bytes>` progress every 300 ms from the SAME shell so speed & % update smoothly!
     */
    private suspend fun copyToZeroFuseRootFile(
        rm: RootTurboManager,
        item: CopySourceItem,
        destRootPath: String,
        policy: ConflictPolicy,
        verifySha256: Boolean,
        isDestExternal: Boolean,
        onProgress: (Long, Boolean) -> Unit
    ): FileCopyOutcome {
        val srcPath = item.rootPath ?: item.localFile?.let { rm.toRootStoragePath(it.absolutePath) }
            ?: return FileCopyOutcome.FAILED
        val safeRel = item.relativePath.trimStart('/').replace("..", "_")
        var destPath = "${destRootPath.trimEnd('/')}/$safeRel"
        val parentDir = destPath.substringBeforeLast('/')

        if (policy == ConflictPolicy.KEEP_BOTH) {
            val probe = rm.runRootCommand("[ -e ${rm.shellQuote(destPath)} ] && echo EX", timeoutSeconds = 4).stdout.trim()
            if (probe == "EX") {
                val name = destPath.substringAfterLast('/')
                val dot = name.lastIndexOf('.')
                val stamp = System.currentTimeMillis() % 100_000
                val unique = if (dot > 0) "${name.substring(0, dot)}_$stamp${name.substring(dot)}" else "${name}_$stamp"
                destPath = "$parentDir/$unique"
            }
        }

        val partPath = "$destPath.lp_otg_part"
        val partQ = rm.shellQuote(partPath)
        val srcQ = rm.shellQuote(srcPath)
        val dstQ = rm.shellQuote(destPath)
        val parentQ = rm.shellQuote(parentDir)

        // Check if partial checkpoint exists for resumable dd
        val partSize = rm.runRootCommand(
            "if [ -f $partQ ]; then stat -c %s $partQ 2>/dev/null || echo 0; else echo 0; fi",
            timeoutSeconds = 4
        ).stdout.trim().toLongOrNull() ?: 0L

        val resumeBlocks = if (partSize in RESUME_BLOCK_BYTES until item.size) {
            partSize / RESUME_BLOCK_BYTES
        } else 0L
        val wasResumed = resumeBlocks > 0L

        val prepCmd = if (wasResumed) {
            val alignedBytes = resumeBlocks * RESUME_BLOCK_BYTES
            "truncate -s $alignedBytes $partQ 2>/dev/null || true"
        } else {
            "rm -f $partQ"
        }
        val copyExecCmd = if (wasResumed) {
            "dd if=$srcQ of=$partQ bs=$RESUME_BLOCK_BYTES skip=$resumeBlocks seek=$resumeBlocks conv=notrunc 2>/dev/null"
        } else {
            "cp -f $srcQ $partQ 2>/dev/null"
        }

        val script = """
            mkdir -p $parentQ || exit 2
            $prepCmd
            CP_PID=""
            trap 'if [ -n "${'$'}CP_PID" ]; then pkill -TERM -P "${'$'}CP_PID" 2>/dev/null || true; kill -TERM "${'$'}CP_PID" 2>/dev/null || true; fi; exit 130' TERM INT
            $copyExecCmd &
            CP_PID=${'$'}!
            while kill -0 "${'$'}CP_PID" 2>/dev/null; do
                SZ=${'$'}(stat -c %s $partQ 2>/dev/null || echo 0)
                echo "P|${'$'}SZ"
                sleep 0.3
            done
            wait "${'$'}CP_PID"
            EC=${'$'}?
            FINAL_SZ=${'$'}(stat -c %s $partQ 2>/dev/null || echo 0)
            echo "D|${'$'}EC|${'$'}FINAL_SZ"
            exit ${'$'}EC
        """.trimIndent()

        var copyExitCode = -1
        var finalObservedSize = -1L
        val proc = rm.buildRootProcess(script).redirectErrorStream(true).start()
        activeRootProcess.set(proc)
        try {
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                while (true) {
                    if (cancelRequested.get()) {
                        proc.destroyForcibly()
                        return FileCopyOutcome.CANCELLED
                    }
                    if (pauseRequested.get()) {
                        proc.destroy()
                        return FileCopyOutcome.PAUSED
                    }
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("P|") -> {
                            val bytes = line.substring(2).trim().toLongOrNull() ?: 0L
                            onProgress(bytes.coerceAtMost(item.size), false)
                        }
                        line.startsWith("D|") -> {
                            val parts = line.split('|')
                            copyExitCode = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: -1
                            val finalSz = parts.getOrNull(2)?.trim()?.toLongOrNull()
                            if (finalSz != null) {
                                finalObservedSize = finalSz
                                onProgress(finalSz.coerceAtMost(item.size), false)
                            }
                        }
                    }
                }
            }
            val waitCode = proc.waitFor()
            if (copyExitCode < 0) copyExitCode = waitCode
        } catch (_: IOException) {
            if (cancelRequested.get()) return FileCopyOutcome.CANCELLED
            if (pauseRequested.get()) return FileCopyOutcome.PAUSED
            return FileCopyOutcome.FAILED
        } finally {
            activeRootProcess.compareAndSet(proc, null)
            runCatching { proc.destroy() }
        }

        if (cancelRequested.get()) return FileCopyOutcome.CANCELLED
        if (pauseRequested.get()) return FileCopyOutcome.PAUSED
        if (copyExitCode != 0) return FileCopyOutcome.FAILED
        if (item.size > 0L && finalObservedSize != item.size) {
            rm.runRootCommand("rm -f $partQ", timeoutSeconds = 5)
            return FileCopyOutcome.FAILED
        }

        // Optional hardware-accelerated native SHA-256 verification
        if (verifySha256) {
            onProgress(item.size, true)
            val srcHash = rm.computeRootSha256(srcPath)
            val dstHash = rm.computeRootSha256(partPath)
            if (srcHash == null || dstHash == null || srcHash != dstHash) {
                rm.runRootCommand("rm -f $partQ", timeoutSeconds = 5)
                return FileCopyOutcome.FAILED
            }
        }

        val commitRes = rm.runRootCommand(
            "mv -f $partQ $dstQ && (touch -r $srcQ $dstQ 2>/dev/null || true)",
            timeoutSeconds = 12
        )
        if (commitRes.exitCode != 0) return FileCopyOutcome.FAILED

        if (!isDestExternal) {
            rm.runRootCommand(
                "chown 1023:1023 $dstQ >/dev/null 2>&1 || chown media_rw:media_rw $dstQ >/dev/null 2>&1 || true; chmod 0660 $dstQ >/dev/null 2>&1 || true; restorecon $dstQ >/dev/null 2>&1 || true",
                timeoutSeconds = 5
            )
        }

        return when {
            wasResumed && verifySha256 -> FileCopyOutcome.RESUMED_VERIFIED
            wasResumed -> FileCopyOutcome.RESUMED_UNVERIFIED
            verifySha256 -> FileCopyOutcome.COPIED_VERIFIED
            else -> FileCopyOutcome.COPIED_UNVERIFIED
        }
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
                        abs(destFile.lastModified() - item.lastModified) <= 2_500L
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
            // Zero-Copy FileChannel.transferTo fast path when copying local file without inline hashing
            if (item.localFile != null && !verifySha256) {
                FileInputStream(item.localFile).channel.use { inCh ->
                    RandomAccessFile(partFile, "rw").channel.use { outCh ->
                        if (offset > 0L) {
                            inCh.position(offset)
                            outCh.position(offset)
                        } else {
                            outCh.truncate(0L)
                        }
                        var copied = offset
                        val total = item.size
                        while (copied < total) {
                            if (cancelRequested.get()) return FileCopyOutcome.CANCELLED
                            if (pauseRequested.get()) return FileCopyOutcome.PAUSED
                            val chunk = minOf(ZERO_COPY_CHUNK_BYTES, total - copied)
                            val transferred = inCh.transferTo(copied, chunk, outCh)
                            if (transferred <= 0L) {
                                throw IOException("Short transferTo ($copied/$total bytes)")
                            }
                            copied += transferred
                            onProgress(copied, false)
                        }
                    }
                }
            } else if (item.localFile != null && offset > 0L) {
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
                    }
                }
            }
            if (item.size > 0L && partFile.length() != item.size) {
                throw IOException("Incomplete copy (${partFile.length()}/${item.size} bytes)")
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
                        abs(existMtime - item.lastModified) <= 2_500L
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
                    val stamp = "${System.currentTimeMillis() % 100_000}_${safCollisionSeq.incrementAndGet()}"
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
        var abortedOutcome: FileCopyOutcome? = null
        val ok = runCatching {
            openSourceStream(item).use { input ->
                resolver.openOutputStream(createdUri, "w")?.use { out ->
                    var copied = 0L
                    while (true) {
                        if (cancelRequested.get()) {
                            abortedOutcome = FileCopyOutcome.CANCELLED
                            break
                        }
                        if (pauseRequested.get()) {
                            abortedOutcome = FileCopyOutcome.PAUSED
                            break
                        }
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
            abortedOutcome == null
        }.getOrDefault(false)

        if (abortedOutcome != null) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            return abortedOutcome!!
        }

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

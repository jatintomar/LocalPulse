package com.example.data

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

enum class StorageMediaCategory(val label: String) {
    VIDEOS("Videos"),
    PHOTOS("Photos"),
    ARCHIVES("Archives & Backups"),
    APKS("APKs"),
    DOCS("Documents"),
    AUDIO("Audio"),
    OTHER("Other")
}

data class StorageCategoryStat(
    val category: StorageMediaCategory,
    val totalBytes: Long,
    val fileCount: Int
)

data class StorageFolderStat(
    val path: String,
    val name: String,
    val totalBytes: Long,
    val fileCount: Int,
    val shareOfRoot: Float
)

data class LargeFileItem(
    val path: String,
    val name: String,
    val parentName: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val category: StorageMediaCategory
)

data class DuplicateFileItem(
    val path: String,
    val name: String,
    val folderPath: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val isSuggestedOriginal: Boolean
)

data class DuplicateGroup(
    val sha256: String,
    val fileSizeBytes: Long,
    val files: List<DuplicateFileItem>
) {
    val reclaimableBytes: Long
        get() = if (files.size > 1) fileSizeBytes * (files.size - 1) else 0L
}

data class StorageXRayState(
    val isScanning: Boolean = false,
    val stageLabel: String = "",
    val scannedFiles: Int = 0,
    val scannedBytes: Long = 0L,
    val volumeTotalBytes: Long = 0L,
    val volumeFreeBytes: Long = 0L,
    val currentRootPath: String = "",
    val categories: List<StorageCategoryStat> = emptyList(),
    val folders: List<StorageFolderStat> = emptyList(),
    val largestFiles: List<LargeFileItem> = emptyList(),
    val duplicateGroups: List<DuplicateGroup> = emptyList(),
    val totalReclaimableDuplicateBytes: Long = 0L,
    val totalDuplicateExtraFiles: Int = 0,
    val lastScanCompletedAtMs: Long? = null,
    val errorMessage: String? = null
)

/**
 * Non-Root Storage X-Ray & 3-Stage Exact Duplicate File Scanner:
 * 1) Fast visual folder-size & media-category breakdown across internal storage
 * 2) 3-Stage Exact Duplicate Engine (Exact Size -> 64 KB Head+Tail Quick Hash -> Full SHA-256)
 *    guarantees 100% byte-for-byte identical detection before offering safe cleanup.
 */
class StorageAnalyzerEngine(private val context: Context) {

    private val _state = MutableStateFlow(StorageXRayState())
    val state: StateFlow<StorageXRayState> = _state.asStateFlow()

    @Suppress("DEPRECATION")
    fun defaultStorageRoot(): File = Environment.getExternalStorageDirectory()

    suspend fun runFullScan(rootDir: File = defaultStorageRoot()) = withContext(Dispatchers.IO) {
        val sf = runCatching { StatFs(rootDir.absolutePath) }.getOrNull()
        val volumeTotal = sf?.totalBytes ?: 0L
        val volumeFree = sf?.availableBytes ?: 0L

        _state.value = StorageXRayState(
            isScanning = true,
            stageLabel = "Stage 1/3: Mapping folders & file sizes...",
            volumeTotalBytes = volumeTotal,
            volumeFreeBytes = volumeFree,
            currentRootPath = rootDir.absolutePath
        )

        try {
            val categoryBytes = HashMap<StorageMediaCategory, Long>()
            val categoryCounts = HashMap<StorageMediaCategory, Int>()
            val topFolderBytes = HashMap<String, Long>()
            val topFolderCounts = HashMap<String, Int>()
            val sizeBuckets = HashMap<Long, MutableList<File>>()
            val topLargeCandidates = ArrayList<LargeFileItem>(64)

            var scannedFiles = 0
            var scannedBytes = 0L
            var lastUiPush = System.currentTimeMillis()

            val topChildren = rootDir.listFiles().orEmpty()
            for (entry in topChildren) {
                if (!isActive) return@withContext
                val name = entry.name
                if (name.startsWith(".") && name != ".LocalPulse") continue

                if (entry.isFile && entry.canRead()) {
                    val sz = entry.length()
                    val cat = classifyFile(name)
                    scannedFiles++
                    scannedBytes += sz
                    categoryBytes[cat] = (categoryBytes[cat] ?: 0L) + sz
                    categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1
                    topFolderBytes[rootDir.absolutePath] = (topFolderBytes[rootDir.absolutePath] ?: 0L) + sz
                    topFolderCounts[rootDir.absolutePath] = (topFolderCounts[rootDir.absolutePath] ?: 0) + 1
                    if (sz >= 4_096L) {
                        sizeBuckets.getOrPut(sz) { mutableListOf() }.add(entry)
                    }
                    if (sz >= 20L * 1024L * 1024L) {
                        topLargeCandidates.add(
                            LargeFileItem(
                                path = entry.absolutePath,
                                name = name,
                                parentName = rootDir.name,
                                sizeBytes = sz,
                                lastModified = entry.lastModified(),
                                category = cat
                            )
                        )
                    }
                } else if (entry.isDirectory && entry.canRead()) {
                    val folderKey = entry.absolutePath
                    var folderBytes = 0L
                    var folderFiles = 0

                    val stack = ArrayDeque<File>()
                    stack.add(entry)
                    while (stack.isNotEmpty() && isActive) {
                        val current = stack.removeLast()
                        // Skip unreadable Android/data or Android/obb on non-root Android 11+
                        if (current.name == "data" && current.parentFile?.name == "Android") continue
                        if (current.name == ".thumbnails" || current.name == ".Trash") continue
                        val list = current.listFiles() ?: continue
                        for (child in list) {
                            if (child.isDirectory) {
                                if (!child.name.startsWith(".")) {
                                    stack.add(child)
                                }
                            } else if (child.isFile && child.canRead()) {
                                val sz = child.length()
                                val cat = classifyFile(child.name)
                                scannedFiles++
                                scannedBytes += sz
                                folderBytes += sz
                                folderFiles++
                                categoryBytes[cat] = (categoryBytes[cat] ?: 0L) + sz
                                categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1
                                if (sz >= 4_096L) {
                                    sizeBuckets.getOrPut(sz) { mutableListOf() }.add(child)
                                }
                                if (sz >= 20L * 1024L * 1024L) {
                                    topLargeCandidates.add(
                                        LargeFileItem(
                                            path = child.absolutePath,
                                            name = child.name,
                                            parentName = child.parentFile?.name ?: name,
                                            sizeBytes = sz,
                                            lastModified = child.lastModified(),
                                            category = cat
                                        )
                                    )
                                }
                            }
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastUiPush >= 260L) {
                            lastUiPush = now
                            _state.value = _state.value.copy(
                                scannedFiles = scannedFiles,
                                scannedBytes = scannedBytes,
                                stageLabel = "Stage 1/3: Scanning ${entry.name} ($scannedFiles files)..."
                            )
                        }
                    }

                    if (folderFiles > 0) {
                        topFolderBytes[folderKey] = folderBytes
                        topFolderCounts[folderKey] = folderFiles
                    }
                }
            }

            val categories = StorageMediaCategory.entries.mapNotNull { cat ->
                val bytes = categoryBytes[cat] ?: 0L
                val cnt = categoryCounts[cat] ?: 0
                if (cnt > 0) StorageCategoryStat(cat, bytes, cnt) else null
            }.sortedByDescending { it.totalBytes }

            val denom = scannedBytes.coerceAtLeast(1L).toFloat()
            val folders = topFolderBytes.entries.map { (path, bytes) ->
                val f = File(path)
                StorageFolderStat(
                    path = path,
                    name = if (path == rootDir.absolutePath) "Root Files" else f.name,
                    totalBytes = bytes,
                    fileCount = topFolderCounts[path] ?: 0,
                    shareOfRoot = (bytes.toFloat() / denom).coerceIn(0f, 1f)
                )
            }.sortedByDescending { it.totalBytes }

            val largestFiles = topLargeCandidates
                .sortedByDescending { it.sizeBytes }
                .take(30)

            // Stage 2: Fast 64 KB Head + 64 KB Tail Quick-Hash on Same-Size Candidates
            val sameSizeBuckets = sizeBuckets.values.filter { it.size >= 2 }
            _state.value = _state.value.copy(
                scannedFiles = scannedFiles,
                scannedBytes = scannedBytes,
                categories = categories,
                folders = folders,
                largestFiles = largestFiles,
                stageLabel = "Stage 2/3: Quick head+tail hashing ${sameSizeBuckets.sumOf { it.size }} same-size candidates..."
            )

            val quickBuckets = HashMap<String, MutableList<File>>()
            val headTailBuf = ByteArray(64 * 1024)
            var quickProcessed = 0
            for (bucket in sameSizeBuckets) {
                if (!isActive) return@withContext
                for (file in bucket) {
                    val qh = computeQuickHeadTailHash(file, headTailBuf) ?: continue
                    quickBuckets.getOrPut("${file.length()}:$qh") { mutableListOf() }.add(file)
                    quickProcessed++
                }
            }

            // Stage 3: Exact Full-File SHA-256 Verification
            val quickMatches = quickBuckets.values.filter { it.size >= 2 }
            val fullCandidateCount = quickMatches.sumOf { it.size }
            _state.value = _state.value.copy(
                stageLabel = "Stage 3/3: Full SHA-256 verifying $fullCandidateCount candidate duplicates..."
            )

            val exactGroups = mutableListOf<DuplicateGroup>()
            val shaBuffer = ByteArray(512 * 1024)
            for (bucket in quickMatches) {
                if (!isActive) return@withContext
                val bySha = HashMap<String, MutableList<File>>()
                for (file in bucket) {
                    val sha = computeFullSha256(file, shaBuffer) ?: continue
                    bySha.getOrPut(sha) { mutableListOf() }.add(file)
                }
                bySha.forEach { (sha, dupFiles) ->
                    if (dupFiles.size >= 2) {
                        val sorted = dupFiles.sortedWith(
                            compareBy<File> { it.lastModified() }.thenBy { it.absolutePath.length }
                        )
                        val items = sorted.mapIndexed { idx, f ->
                            val parentRel = f.parentFile?.absolutePath
                                ?.removePrefix(rootDir.absolutePath)
                                ?.trimStart('/')
                                ?.ifBlank { "Internal Storage" }
                                ?: "Internal Storage"
                            DuplicateFileItem(
                                path = f.absolutePath,
                                name = f.name,
                                folderPath = parentRel,
                                sizeBytes = f.length(),
                                lastModified = f.lastModified(),
                                isSuggestedOriginal = idx == 0
                            )
                        }
                        exactGroups.add(
                            DuplicateGroup(
                                sha256 = sha,
                                fileSizeBytes = sorted.first().length(),
                                files = items
                            )
                        )
                    }
                }
            }

            exactGroups.sortByDescending { it.reclaimableBytes }
            val totalReclaimable = exactGroups.sumOf { it.reclaimableBytes }
            val extraCount = exactGroups.sumOf { (it.files.size - 1).coerceAtLeast(0) }

            _state.value = StorageXRayState(
                isScanning = false,
                stageLabel = "Scan complete",
                scannedFiles = scannedFiles,
                scannedBytes = scannedBytes,
                volumeTotalBytes = volumeTotal,
                volumeFreeBytes = volumeFree,
                currentRootPath = rootDir.absolutePath,
                categories = categories,
                folders = folders,
                largestFiles = largestFiles,
                duplicateGroups = exactGroups,
                totalReclaimableDuplicateBytes = totalReclaimable,
                totalDuplicateExtraFiles = extraCount,
                lastScanCompletedAtMs = System.currentTimeMillis()
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isScanning = false,
                stageLabel = "Scan failed",
                errorMessage = e.message ?: "Unable to scan storage"
            )
        }
    }

    suspend fun deleteFiles(paths: List<String>): Pair<Int, Long> = withContext(Dispatchers.IO) {
        var deletedCount = 0
        var freedBytes = 0L
        val deletedPaths = mutableListOf<String>()

        paths.forEach { path ->
            val file = File(path)
            if (file.exists() && file.isFile) {
                val sz = file.length()
                if (file.delete()) {
                    deletedCount++
                    freedBytes += sz
                    deletedPaths.add(path)
                }
            }
        }

        if (deletedPaths.isNotEmpty()) {
            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    deletedPaths.toTypedArray(),
                    null,
                    null
                )
            }
            // Immediately prune deleted files from current state without waiting for a full rescan
            val deletedSet = deletedPaths.toHashSet()
            val cur = _state.value
            val updatedGroups = cur.duplicateGroups.mapNotNull { group ->
                val remaining = group.files.filterNot { deletedSet.contains(it.path) }
                if (remaining.size >= 2) {
                    group.copy(
                        files = remaining.mapIndexed { idx, item ->
                            item.copy(isSuggestedOriginal = idx == 0)
                        }
                    )
                } else null
            }
            val updatedLarge = cur.largestFiles.filterNot { deletedSet.contains(it.path) }
            _state.value = cur.copy(
                duplicateGroups = updatedGroups,
                largestFiles = updatedLarge,
                totalReclaimableDuplicateBytes = updatedGroups.sumOf { it.reclaimableBytes },
                totalDuplicateExtraFiles = updatedGroups.sumOf { (it.files.size - 1).coerceAtLeast(0) },
                volumeFreeBytes = cur.volumeFreeBytes + freedBytes
            )
        }

        deletedCount to freedBytes
    }

    private fun computeQuickHeadTailHash(file: File, buf: ByteArray): String? = runCatching {
        val len = file.length()
        val md = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { raf ->
            val headRead = raf.read(buf, 0, minOf(buf.size.toLong(), len).toInt())
            if (headRead > 0) md.update(buf, 0, headRead)
            if (len > buf.size) {
                val tailStart = (len - buf.size).coerceAtLeast(0L)
                raf.seek(tailStart)
                val tailRead = raf.read(buf, 0, buf.size)
                if (tailRead > 0) md.update(buf, 0, tailRead)
            }
        }
        bytesToHex(md.digest())
    }.getOrNull()

    private fun computeFullSha256(file: File, buf: ByteArray): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
        }
        bytesToHex(md.digest())
    }.getOrNull()

    private fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    private fun classifyFile(fileName: String): StorageMediaCategory {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v", "ts" -> StorageMediaCategory.VIDEOS
            "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "dng", "raw", "bmp" -> StorageMediaCategory.PHOTOS
            "zip", "tar", "gz", "zst", "7z", "rar", "xz", "bz2", "tgz", "img", "iso" -> StorageMediaCategory.ARCHIVES
            "apk", "apks", "xapk", "aab" -> StorageMediaCategory.APKS
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "md", "epub", "json", "xml" -> StorageMediaCategory.DOCS
            "mp3", "m4a", "wav", "flac", "ogg", "opus", "aac", "amr" -> StorageMediaCategory.AUDIO
            else -> StorageMediaCategory.OTHER
        }
    }
}

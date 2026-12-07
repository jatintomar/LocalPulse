package com.example.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.system.Os
import com.example.model.CompletedManifestEntry
import com.example.model.CompletedTransferRecord
import com.example.model.ConflictPolicy
import com.example.model.FileMetaDto
import com.example.model.PartialStagingMeta
import com.example.model.PersistedSessionRecord
import com.example.model.PersistedStoreEnvelope
import com.example.model.SaveLocationMode
import com.example.network.NetworkUtils
import com.example.network.NetworkUtils.toHexString
import com.example.network.TlsCertManager
import com.example.root.RootTurboManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs

sealed class FinalizationResult {
    data class Success(val savedLocation: String, val verifiedSha256: Boolean) : FinalizationResult()
    data class ChecksumMismatch(val expected: String, val actual: String) : FinalizationResult()
}

data class ManifestKey(
    val fileName: String,
    val relativePath: String?,
    val size: Long
)

/**
 * Manages:
 * 1) App-private `.part` staging files + `.meta.json` sidecars (Byte-level resume)
 * 2) Stale-partial validation (size + lastModified + quickHash/sha256) & scalable folder-level completed manifest lookup
 * 3) Single-pass verify-while-copy finalization (512 KB buffers) to Downloads, Downloads/LocalPulse, or SAF Tree
 *    (plus optional zero-FUSE `su -mm` direct write when Root Method is enabled in Normal Mode)
 * 4) Free storage (`StatFs`) pre-checks & persistent disk storage of resumable sessions and transfer history
 */
class PartialStorageManager(
    private val context: Context,
    private val rootManager: RootTurboManager? = null,
    private val useRootWriteProvider: () -> Boolean = { false }
) {

    private val lock = ReentrantLock()
    private val partialsDir: File = File(context.filesDir, "partials").apply { mkdirs() }
    private val storeFile: File = File(context.filesDir, "transfer_store.json")
    private val manifestFile: File = File(context.filesDir, "completed_manifest.jsonl")

    private val metaAdapter = NetworkUtils.moshi.adapter(PartialStagingMeta::class.java)
    private val envelopeAdapter = NetworkUtils.moshi.adapter(PersistedStoreEnvelope::class.java)
    private val manifestEntryAdapter = NetworkUtils.moshi.adapter(CompletedManifestEntry::class.java)

    private var cachedManifest: MutableMap<ManifestKey, CompletedManifestEntry>? = null
    private var manifestLineCount: Int = 0

    fun getAvailableStorageBytes(): Long {
        return runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes
        }.getOrDefault(Long.MAX_VALUE)
    }

    fun stagingKeyFor(senderFingerprint: String, fileMeta: FileMetaDto): String {
        val logicalName = NetworkUtils.sanitizeRelativePath(fileMeta.relativePath)
            ?: NetworkUtils.sanitizeFileName(fileMeta.fileName)
        return NetworkUtils.deterministicId(senderFingerprint, logicalName, fileMeta.id)
    }

    fun partFileForKey(stagingKey: String): File = File(partialsDir, "$stagingKey.part")
    fun metaFileForKey(stagingKey: String): File = File(partialsDir, "$stagingKey.meta.json")

    /**
     * Inspects existing `.part` file for an incoming file.
     * - If `.part` exists AND matches expected size, fileName, relativePath, quickHash/sha256, and lastModified,
     *   returns the exact received byte count so the sender can resume at that offset.
     * - If the file changed (stale partial), deletes the stale `.part` + `.meta.json` and returns 0L.
     */
    fun inspectOrPreparePartial(
        sessionId: String,
        senderFingerprint: String,
        senderAlias: String,
        fileMeta: FileMetaDto
    ): Pair<String, Long> = lock.withLock {
        val key = stagingKeyFor(senderFingerprint, fileMeta)
        val partFile = partFileForKey(key)
        val metaFile = metaFileForKey(key)

        if (partFile.exists() && metaFile.exists()) {
            val existingMeta = runCatching { metaAdapter.fromJson(metaFile.readText()) }.getOrNull()
            val actualLen = partFile.length()
            val matches = existingMeta != null &&
                existingMeta.totalSize == fileMeta.size &&
                existingMeta.fileName == fileMeta.fileName &&
                existingMeta.relativePath == fileMeta.relativePath &&
                (fileMeta.sha256 == null || existingMeta.sha256 == null || existingMeta.sha256 == fileMeta.sha256) &&
                (fileMeta.quickHash == null || existingMeta.quickHash == null || existingMeta.quickHash == fileMeta.quickHash) &&
                (fileMeta.lastModified == null || existingMeta.lastModified == null || abs(existingMeta.lastModified - fileMeta.lastModified) <= 2_000L) &&
                actualLen in 0..fileMeta.size

            if (matches) {
                val updated = existingMeta!!.copy(
                    sessionId = sessionId,
                    senderAlias = senderAlias,
                    receivedBytes = actualLen,
                    sha256 = fileMeta.sha256 ?: existingMeta.sha256,
                    quickHash = fileMeta.quickHash ?: existingMeta.quickHash,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                writeMetaAtomically(metaFile, updated)
                return key to actualLen
            } else {
                partFile.delete()
                metaFile.delete()
            }
        } else if (partFile.exists()) {
            partFile.delete()
        }

        val freshMeta = PartialStagingMeta(
            stagingKey = key,
            sessionId = sessionId,
            senderFingerprint = senderFingerprint,
            senderAlias = senderAlias,
            fileId = fileMeta.id,
            fileName = fileMeta.fileName,
            relativePath = fileMeta.relativePath,
            mimeType = fileMeta.fileType,
            totalSize = fileMeta.size,
            receivedBytes = 0L,
            sha256 = fileMeta.sha256,
            quickHash = fileMeta.quickHash,
            lastModified = fileMeta.lastModified,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        writeMetaAtomically(metaFile, freshMeta)
        return key to 0L
    }

    /**
     * Returns an O(1)-lookup snapshot of completed received files across sessions (up to 50,000 files),
     * unaffected by the 200-item UI history cap or "Clear History".
     */
    fun loadCompletedManifestSnapshot(): Map<ManifestKey, CompletedManifestEntry> = lock.withLock {
        ensureManifestLoadedLocked().toMap()
    }

    fun recordCompletedManifest(entry: CompletedManifestEntry) = lock.withLock {
        val map = ensureManifestLoadedLocked()
        val safeName = NetworkUtils.sanitizeFileName(entry.fileName)
        val cleanRel = NetworkUtils.sanitizeRelativePath(entry.relativePath)
        val normalized = entry.copy(fileName = safeName, relativePath = cleanRel)
        val key = ManifestKey(fileName = safeName, relativePath = cleanRel, size = normalized.size)
        map[key] = normalized
        runCatching {
            manifestFile.appendText(manifestEntryAdapter.toJson(normalized) + "\n")
            manifestLineCount++
            if (manifestLineCount > MAX_MANIFEST_LINES) {
                compactManifestLocked(map)
            }
        }
    }

    /**
     * Checks if a file from a folder/multi-file session was already received with matching path, size,
     * metadata/hash, and still exists at its saved destination so Folder Resume skips already-sent files
     * even after clearing the selection tray and starting over.
     */
    fun isAlreadyCompletedForSender(
        fileMeta: FileMetaDto,
        manifestSnapshot: Map<ManifestKey, CompletedManifestEntry>
    ): Boolean {
        val targetRel = NetworkUtils.sanitizeRelativePath(fileMeta.relativePath)
        val targetName = NetworkUtils.sanitizeFileName(fileMeta.fileName)
        val entry = manifestSnapshot[ManifestKey(targetName, targetRel, fileMeta.size)] ?: return false

        val ageMs = System.currentTimeMillis() - entry.completedAtEpochMs
        if (ageMs > MANIFEST_MAX_AGE_MS) return false

        if (fileMeta.lastModified != null && entry.lastModified != null &&
            abs(fileMeta.lastModified - entry.lastModified) > 2_000L
        ) {
            return false
        }
        if (fileMeta.quickHash != null && entry.quickHash != null &&
            fileMeta.quickHash != entry.quickHash
        ) {
            return false
        }
        if (fileMeta.sha256 != null) {
            if (entry.sha256 != null && !fileMeta.sha256.equals(entry.sha256, ignoreCase = true)) {
                return false
            }
            if (entry.sha256 == null && !entry.verifiedSha256) {
                return false
            }
        }

        // Verify file wasn't manually deleted from destination
        val savedLoc = entry.savedLocation
        if (!savedLoc.isNullOrBlank()) {
            if (savedLoc.startsWith("/")) {
                val dest = File(savedLoc)
                if (!dest.exists() || dest.length() != fileMeta.size) return false
            } else if (savedLoc.startsWith("content://media/")) {
                val stillExists = runCatching {
                    context.contentResolver.query(
                        Uri.parse(savedLoc),
                        arrayOf(MediaStore.MediaColumns._ID),
                        null,
                        null,
                        null
                    )?.use { it.moveToFirst() } ?: false
                }.getOrDefault(true)
                if (!stillExists) return false
            }
        }
        return true
    }

    /**
     * Evaluates Smart Delta Sync & Conflict Rules against both the completed manifest and actual destination files.
     * Returns `true` when the incoming file should be skipped without transferring.
     */
    @Suppress("DEPRECATION")
    fun shouldSkipByConflictPolicy(
        fileMeta: FileMetaDto,
        policy: ConflictPolicy,
        saveLocationMode: SaveLocationMode,
        manifestSnapshot: Map<ManifestKey, CompletedManifestEntry>,
        isFolderOrMulti: Boolean
    ): Boolean {
        if (policy == ConflictPolicy.KEEP_BOTH) return false

        // 1. Check completed manifest first
        if (isAlreadyCompletedForSender(fileMeta, manifestSnapshot)) {
            if (policy == ConflictPolicy.SKIP_IDENTICAL) return true
            if (policy == ConflictPolicy.OVERWRITE_IF_NEWER) return true
        }

        // 2. Direct destination check (Downloads / Downloads/LocalPulse when readable)
        if (saveLocationMode != SaveLocationMode.CUSTOM_SAF) {
            val safeName = NetworkUtils.sanitizeFileName(fileMeta.fileName)
            val cleanRel = NetworkUtils.sanitizeRelativePath(fileMeta.relativePath)
            val subDirs = cleanRel?.substringBeforeLast('/', "")
                ?.split('/')
                ?.filter { it.isNotBlank() }
                ?: emptyList()
            val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            var dir = if (saveLocationMode == SaveLocationMode.DOWNLOADS_LOCALPULSE) {
                File(publicDownloads, "LocalPulse")
            } else {
                publicDownloads
            }
            for (sub in subDirs) {
                dir = File(dir, sub)
            }
            val destFile = File(dir, safeName)
            if (destFile.exists() && destFile.isFile) {
                val destSize = destFile.length()
                val destMtime = destFile.lastModified()
                val incomingMtime = fileMeta.lastModified
                when (policy) {
                    ConflictPolicy.SKIP_IDENTICAL -> {
                        val sizeMatch = destSize == fileMeta.size
                        val timeMatch = incomingMtime == null || incomingMtime <= 0L ||
                            destMtime <= 0L || abs(destMtime - incomingMtime) <= 2_000L
                        if (sizeMatch && timeMatch) return true
                    }
                    ConflictPolicy.OVERWRITE_IF_NEWER -> {
                        if (incomingMtime != null && incomingMtime > 0L && destMtime > 0L) {
                            if (destMtime >= incomingMtime - 2_000L && destSize == fileMeta.size) {
                                return true
                            }
                            if (destMtime > incomingMtime + 2_000L) {
                                return true
                            }
                        } else if (destSize == fileMeta.size) {
                            return true
                        }
                    }
                    ConflictPolicy.KEEP_BOTH -> return false
                }
            }
        }
        return false
    }

    /**
     * Locates an existing readable destination file matching [fileMeta] (in Downloads/LocalPulse
     * or via the completed manifest) so Sub-Chunk Delta Block Deduplication can reuse unchanged blocks.
     */
    @Suppress("DEPRECATION")
    fun findExistingDestinationFile(
        fileMeta: FileMetaDto,
        saveLocationMode: SaveLocationMode
    ): File? {
        val safeName = NetworkUtils.sanitizeFileName(fileMeta.fileName)
        val cleanRel = NetworkUtils.sanitizeRelativePath(fileMeta.relativePath)

        if (saveLocationMode != SaveLocationMode.CUSTOM_SAF) {
            val subDirs = cleanRel?.substringBeforeLast('/', "")
                ?.split('/')
                ?.filter { it.isNotBlank() }
                ?: emptyList()
            val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            var dir = if (saveLocationMode == SaveLocationMode.DOWNLOADS_LOCALPULSE) {
                File(publicDownloads, "LocalPulse")
            } else {
                publicDownloads
            }
            for (sub in subDirs) {
                dir = File(dir, sub)
            }
            val direct = File(dir, safeName)
            if (direct.exists() && direct.isFile && direct.canRead() && direct.length() > 0L) {
                return direct
            }
        }

        // Fallback: check completed manifest for any previous saved path matching fileName + relativePath
        val snapshot = loadCompletedManifestSnapshot()
        val match = snapshot.values
            .filter { it.fileName == safeName && it.relativePath == cleanRel && !it.savedLocation.isNullOrBlank() }
            .maxByOrNull { it.completedAtEpochMs }
        val loc = match?.savedLocation
        if (loc != null && loc.startsWith("/")) {
            val f = File(loc)
            if (f.exists() && f.isFile && f.canRead() && f.length() > 0L) return f
        }
        return null
    }

    fun getCompletedChunks(stagingKey: String): Pair<Long?, List<Int>> = lock.withLock {
        val metaFile = metaFileForKey(stagingKey)
        if (!metaFile.exists()) return null to emptyList()
        val meta = runCatching { metaAdapter.fromJson(metaFile.readText()) }.getOrNull() ?: return null to emptyList()
        meta.chunkSizeBytes to (meta.completedChunks ?: emptyList())
    }

    fun recordCompletedChunk(
        stagingKey: String,
        chunkIndex: Int,
        chunkSizeBytes: Long,
        receivedBytesTotal: Long
    ) = lock.withLock {
        val metaFile = metaFileForKey(stagingKey)
        if (!metaFile.exists()) return
        val existing = runCatching { metaAdapter.fromJson(metaFile.readText()) }.getOrNull() ?: return
        val merged = LinkedHashSet(existing.completedChunks.orEmpty()).apply { add(chunkIndex) }.toList().sorted()
        writeMetaAtomically(
            metaFile,
            existing.copy(
                receivedBytes = receivedBytesTotal.coerceAtMost(existing.totalSize),
                chunkSizeBytes = chunkSizeBytes,
                completedChunks = merged,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    private fun ensureManifestLoadedLocked(): MutableMap<ManifestKey, CompletedManifestEntry> {
        cachedManifest?.let { return it }
        val map = LinkedHashMap<ManifestKey, CompletedManifestEntry>()
        var lines = 0
        if (manifestFile.exists()) {
            runCatching {
                manifestFile.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    lines++
                    val parsed = runCatching { manifestEntryAdapter.fromJson(line) }.getOrNull() ?: return@forEachLine
                    val safeName = NetworkUtils.sanitizeFileName(parsed.fileName)
                    val cleanRel = NetworkUtils.sanitizeRelativePath(parsed.relativePath)
                    val key = ManifestKey(safeName, cleanRel, parsed.size)
                    map[key] = parsed.copy(fileName = safeName, relativePath = cleanRel)
                }
            }
        } else {
            // Seed from existing receive history on upgrade so previously completed folder transfers remain resumable
            val envelope = loadEnvelopeLocked()
            envelope.history.filter { it.direction == "RECEIVE" }.forEach { rec ->
                val safeName = NetworkUtils.sanitizeFileName(rec.fileName)
                val cleanRel = NetworkUtils.sanitizeRelativePath(rec.relativePath)
                val entry = CompletedManifestEntry(
                    fileName = safeName,
                    relativePath = cleanRel,
                    size = rec.size,
                    verifiedSha256 = rec.verifiedSha256,
                    savedLocation = rec.savedUriOrPath,
                    completedAtEpochMs = rec.completedAtEpochMs
                )
                map[ManifestKey(safeName, cleanRel, rec.size)] = entry
            }
            if (map.isNotEmpty()) {
                compactManifestLocked(map)
                lines = map.size
            }
        }
        manifestLineCount = lines
        cachedManifest = map
        return map
    }

    private fun compactManifestLocked(map: MutableMap<ManifestKey, CompletedManifestEntry>) {
        val kept = if (map.size > MAX_MANIFEST_ENTRIES) {
            map.values.sortedByDescending { it.completedAtEpochMs }.take(MAX_MANIFEST_ENTRIES)
        } else {
            map.values.toList()
        }
        map.clear()
        val tmp = File(manifestFile.parentFile, "${manifestFile.name}.tmp")
        tmp.bufferedWriter().use { writer ->
            for (entry in kept) {
                val key = ManifestKey(entry.fileName, entry.relativePath, entry.size)
                map[key] = entry
                writer.write(manifestEntryAdapter.toJson(entry))
                writer.newLine()
            }
        }
        if (!tmp.renameTo(manifestFile)) {
            manifestFile.writeText(tmp.readText())
            tmp.delete()
        }
        manifestLineCount = map.size
    }

    fun getCurrentPartBytes(stagingKey: String): Long = lock.withLock {
        val partFile = partFileForKey(stagingKey)
        if (partFile.exists()) partFile.length() else 0L
    }

    fun updatePartProgress(stagingKey: String, receivedBytes: Long) = lock.withLock {
        val metaFile = metaFileForKey(stagingKey)
        if (!metaFile.exists()) return
        val existing = runCatching { metaAdapter.fromJson(metaFile.readText()) }.getOrNull() ?: return
        writeMetaAtomically(
            metaFile,
            existing.copy(
                receivedBytes = receivedBytes,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    fun discardPartial(stagingKey: String) = lock.withLock {
        partFileForKey(stagingKey).delete()
        metaFileForKey(stagingKey).delete()
    }

    fun listActivePartials(): List<PartialStagingMeta> = lock.withLock {
        val files = partialsDir.listFiles { _, name -> name.endsWith(".meta.json") } ?: return emptyList()
        files.mapNotNull { metaFile ->
            val meta = runCatching { metaAdapter.fromJson(metaFile.readText()) }.getOrNull() ?: return@mapNotNull null
            val partFile = partFileForKey(meta.stagingKey)
            val actualBytes = if (partFile.exists()) partFile.length() else 0L
            if (actualBytes <= 0L) null else meta.copy(receivedBytes = actualBytes)
        }.sortedByDescending { it.updatedAtEpochMs }
    }

    fun totalStagedPartialBytes(): Long = lock.withLock {
        partialsDir.listFiles()?.filter { it.name.endsWith(".part") }?.sumOf { it.length() } ?: 0L
    }

    fun clearAllPartials(): Int = lock.withLock {
        var count = 0
        partialsDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part")) count++
            file.delete()
        }
        count
    }

    /**
     * Single-Pass Verify-While-Copy Finalization:
     * Streams `.part` ONCE in 512 KB chunks into the target destination (`Downloads`,
     * `Downloads/LocalPulse`, or custom SAF DocumentTree) while simultaneously updating SHA-256
     * (if `expectedSha256 != null && !alreadyVerified`) and preserving original `lastModified` timestamps.
     * - On checksum mismatch: deletes the written destination file and `.part` cleanly!
     * - On success: removes `.part` and `.meta.json` only after destination flush completes.
     */
    fun finalizePartFileWithVerify(
        stagingKey: String,
        fileName: String,
        relativePath: String?,
        mimeType: String,
        saveLocationMode: SaveLocationMode,
        customSafTreeUri: String?,
        expectedSha256: String?,
        alreadyVerified: Boolean,
        lastModified: Long? = null,
        overwriteExisting: Boolean = false
    ): FinalizationResult {
        val partFile = partFileForKey(stagingKey)
        require(partFile.exists()) { "Staging part file missing for $stagingKey" }

        val safeName = NetworkUtils.sanitizeFileName(fileName)
        val cleanRel = NetworkUtils.sanitizeRelativePath(relativePath)
        val subDirs = cleanRel?.substringBeforeLast('/', "")
            ?.split('/')
            ?.filter { it.isNotBlank() }
            ?: emptyList()

        val needsDigest = !alreadyVerified && !expectedSha256.isNullOrBlank()
        val digest = if (needsDigest) MessageDigest.getInstance("SHA-256") else null

        val useLocalPulseSubfolder = saveLocationMode == SaveLocationMode.DOWNLOADS_LOCALPULSE
        var cleanupDestOnMismatch: (() -> Unit)? = null

        val needsRootSpecial = subDirs.firstOrNull().equals("Android", ignoreCase = true) &&
            (subDirs.getOrNull(1).equals("data", ignoreCase = true) || subDirs.getOrNull(1).equals("obb", ignoreCase = true))

        fun trySaveViaRoot(): FinalizationResult? {
            if (saveLocationMode == SaveLocationMode.CUSTOM_SAF || rootManager == null || !useRootWriteProvider()) {
                return null
            }
            if (needsDigest && expectedSha256 != null) {
                val actualSha = NetworkUtils.computeSha256(partFile)
                if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                    discardPartial(stagingKey)
                    return FinalizationResult.ChecksumMismatch(expected = expectedSha256, actual = actualSha)
                }
            }
            val rootDownloadBase = if (useLocalPulseSubfolder) {
                "/data/media/0/Download/LocalPulse"
            } else {
                "/data/media/0/Download"
            }
            val targetDirPath = if (subDirs.isEmpty()) {
                rootDownloadBase
            } else {
                "$rootDownloadBase/${subDirs.joinToString("/")}"
            }
            val savedViaRoot = rootManager.writeFileAsRoot(
                srcFile = partFile,
                targetDirPath = targetDirPath,
                fileName = safeName,
                lastModifiedMs = lastModified,
                overwriteExisting = overwriteExisting
            ) ?: return null

            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(savedViaRoot),
                    arrayOf(mimeType.ifBlank { "application/octet-stream" }),
                    null
                )
            }
            lock.withLock {
                partFile.delete()
                metaFileForKey(stagingKey).delete()
            }
            return FinalizationResult.Success(
                savedLocation = savedViaRoot,
                verifiedSha256 = needsDigest || alreadyVerified
            )
        }

        val hasAllFilesAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
        if (needsRootSpecial && !hasAllFilesAccess) {
            trySaveViaRoot()?.let { return it }
        }

        val savedLocation = if (saveLocationMode == SaveLocationMode.CUSTOM_SAF && !customSafTreeUri.isNullOrBlank()) {
            runCatching {
                val (loc, cleaner) = copyPartToSafTree(
                    partFile = partFile,
                    treeUri = Uri.parse(customSafTreeUri),
                    subDirs = subDirs,
                    fileName = safeName,
                    mimeType = mimeType,
                    digest = digest,
                    lastModified = lastModified
                )
                cleanupDestOnMismatch = cleaner
                loc
            }.getOrElse {
                digest?.reset()
                val (loc, cleaner) = copyPartToDownloads(
                    partFile = partFile,
                    subDirs = subDirs,
                    fileName = safeName,
                    mimeType = mimeType,
                    includeLocalPulseFolder = false,
                    digest = digest,
                    lastModified = lastModified,
                    overwriteExisting = overwriteExisting
                )
                cleanupDestOnMismatch = cleaner
                loc
            }
        } else {
            try {
                val (loc, cleaner) = copyPartToDownloads(
                    partFile = partFile,
                    subDirs = subDirs,
                    fileName = safeName,
                    mimeType = mimeType,
                    includeLocalPulseFolder = useLocalPulseSubfolder,
                    digest = digest,
                    lastModified = lastModified,
                    overwriteExisting = overwriteExisting
                )
                cleanupDestOnMismatch = cleaner
                loc
            } catch (normalErr: Exception) {
                trySaveViaRoot()?.let { return it }
                throw normalErr
            }
        }

        val finalVerified = if (needsDigest && digest != null) {
            val actualSha = digest.digest().toHexString()
            if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                runCatching { cleanupDestOnMismatch?.invoke() }
                discardPartial(stagingKey)
                return FinalizationResult.ChecksumMismatch(expected = expectedSha256!!, actual = actualSha)
            }
            true
        } else {
            alreadyVerified
        }

        lock.withLock {
            partFile.delete()
            metaFileForKey(stagingKey).delete()
        }
        return FinalizationResult.Success(savedLocation = savedLocation, verifiedSha256 = finalVerified)
    }

    private fun copyStreamWithOptionalDigest(
        partFile: File,
        output: OutputStream,
        digest: MessageDigest?
    ) {
        FileInputStream(partFile).use { input ->
            val buffer = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                digest?.update(buffer, 0, read)
            }
            output.flush()
        }
    }

    private fun copyPartToSafTree(
        partFile: File,
        treeUri: Uri,
        subDirs: List<String>,
        fileName: String,
        mimeType: String,
        digest: MessageDigest?,
        lastModified: Long?
    ): Pair<String, () -> Unit> {
        val resolver = context.contentResolver
        var currentParentDocId = DocumentsContract.getTreeDocumentId(treeUri)

        for (dirName in subDirs) {
            val existingChild = findChildDocumentId(treeUri, currentParentDocId, dirName)
            currentParentDocId = existingChild ?: run {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentParentDocId)
                val created = DocumentsContract.createDocument(
                    resolver,
                    parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    dirName
                ) ?: throw IllegalStateException("Failed to create SAF directory $dirName")
                DocumentsContract.getDocumentId(created)
            }
        }

        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentParentDocId)
        val createdUri = DocumentsContract.createDocument(
            resolver,
            parentUri,
            mimeType.ifBlank { "application/octet-stream" },
            fileName
        ) ?: throw IllegalStateException("Failed to create SAF file $fileName")

        try {
            resolver.openOutputStream(createdUri, "w")?.use { output ->
                copyStreamWithOptionalDigest(partFile, output, digest)
            } ?: throw IllegalStateException("Unable to open SAF output stream for $createdUri")
            applyTimestampToContentUri(createdUri, lastModified)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            throw e
        }

        val cleaner = {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            Unit
        }
        return createdUri.toString() to cleaner
    }

    private fun findChildDocumentId(treeUri: Uri, parentDocId: String, targetName: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        return runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0)
                    val name = cursor.getString(1)
                    val mime = cursor.getString(2)
                    if (name == targetName && mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        return@use docId
                    }
                }
                null
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun copyPartToDownloads(
        partFile: File,
        subDirs: List<String>,
        fileName: String,
        mimeType: String,
        includeLocalPulseFolder: Boolean,
        digest: MessageDigest?,
        lastModified: Long?,
        overwriteExisting: Boolean = false
    ): Pair<String, () -> Unit> {
        val safeMime = mimeType.ifBlank { "application/octet-stream" }
        val hasAllFilesAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

        if (hasAllFilesAccess) {
            val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            var baseTarget = if (includeLocalPulseFolder) File(publicDownloads, "LocalPulse") else publicDownloads
            baseTarget.mkdirs()
            val createdSubDirs = mutableListOf<File>()
            for (sub in subDirs) {
                baseTarget = File(baseTarget, sub)
                baseTarget.mkdirs()
                createdSubDirs.add(baseTarget)
            }
            val destFile = if (overwriteExisting) File(baseTarget, fileName) else resolveUniqueFile(baseTarget, fileName)
            try {
                FileOutputStream(destFile).use { output ->
                    copyStreamWithOptionalDigest(partFile, output, digest)
                }
                if (lastModified != null && lastModified > 0L) {
                    runCatching { destFile.setLastModified(lastModified) }
                    for (subDir in createdSubDirs.asReversed()) {
                        runCatching { subDir.setLastModified(lastModified) }
                    }
                }
                runCatching {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(destFile.absolutePath),
                        arrayOf(safeMime),
                        null
                    )
                }
                val cleaner = {
                    runCatching { destFile.delete() }
                    Unit
                }
                return destFile.absolutePath to cleaner
            } catch (e: Exception) {
                runCatching { destFile.delete() }
                // Fall through to MediaStore if direct write failed
            }
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPathBuilder = StringBuilder(Environment.DIRECTORY_DOWNLOADS)
            if (includeLocalPulseFolder) {
                relPathBuilder.append("/LocalPulse")
            }
            if (subDirs.isNotEmpty()) {
                relPathBuilder.append("/").append(subDirs.joinToString("/"))
            }
            val tsSeconds = lastModified?.takeIf { it > 0L }?.div(1000L)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, safeMime)
                put(MediaStore.Downloads.RELATIVE_PATH, relPathBuilder.toString())
                if (tsSeconds != null) {
                    put(MediaStore.Downloads.DATE_MODIFIED, tsSeconds)
                    put(MediaStore.Downloads.DATE_ADDED, tsSeconds)
                }
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed for $fileName")

            try {
                resolver.openOutputStream(itemUri)?.use { output ->
                    copyStreamWithOptionalDigest(partFile, output, digest)
                } ?: throw IllegalStateException("MediaStore openOutputStream failed")

                applyTimestampToContentUri(itemUri, lastModified)

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                    if (tsSeconds != null) {
                        put(MediaStore.Downloads.DATE_MODIFIED, tsSeconds)
                    }
                }
                resolver.update(itemUri, doneValues, null, null)
                val cleaner = {
                    runCatching { resolver.delete(itemUri, null, null) }
                    Unit
                }
                itemUri.toString() to cleaner
            } catch (e: Exception) {
                resolver.delete(itemUri, null, null)
                throw e
            }
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            var targetDir = if (includeLocalPulseFolder) File(baseDir, "LocalPulse") else baseDir
            val createdSubDirs = mutableListOf<File>()
            for (sub in subDirs) {
                targetDir = File(targetDir, sub)
                createdSubDirs.add(targetDir)
            }
            targetDir.mkdirs()
            val destFile = if (overwriteExisting) File(targetDir, fileName) else resolveUniqueFile(targetDir, fileName)
            try {
                FileOutputStream(destFile).use { output ->
                    copyStreamWithOptionalDigest(partFile, output, digest)
                }
                if (lastModified != null && lastModified > 0L) {
                    runCatching { destFile.setLastModified(lastModified) }
                    for (subDir in createdSubDirs.asReversed()) {
                        runCatching { subDir.setLastModified(lastModified) }
                    }
                }
            } catch (e: Exception) {
                destFile.delete()
                throw e
            }
            val cleaner = {
                runCatching { destFile.delete() }
                Unit
            }
            destFile.absolutePath to cleaner
        }
    }

    private fun applyTimestampToContentUri(uri: Uri, lastModifiedMs: Long?) {
        if (lastModifiedMs == null || lastModifiedMs <= 0L) return
        val updated = runCatching {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val fdPath = "/proc/self/fd/${pfd.fd}"
                val targetPath = runCatching { Os.readlink(fdPath) }.getOrNull()
                if (!targetPath.isNullOrBlank() &&
                    targetPath.startsWith("/") &&
                    !targetPath.endsWith(" (deleted)")
                ) {
                    File(targetPath).setLastModified(lastModifiedMs)
                } else {
                    File(fdPath).setLastModified(lastModifiedMs)
                }
            } ?: false
        }.getOrDefault(false)

        if (!updated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            runCatching {
                val docId = DocumentsContract.getDocumentId(uri)
                if (docId.startsWith("primary:")) {
                    val rel = docId.removePrefix("primary:")
                    val localFile = File(Environment.getExternalStorageDirectory(), rel)
                    if (localFile.exists()) {
                        localFile.setLastModified(lastModifiedMs)
                    }
                }
            }
        }
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var idx = 1
        while (candidate.exists()) {
            candidate = File(dir, "$stem ($idx)$ext")
            idx++
        }
        return candidate
    }

    // --- Disk-Persisted Resumable Sessions & Transfer History ---

    fun loadStore(): PersistedStoreEnvelope = lock.withLock {
        loadEnvelopeLocked()
    }

    fun upsertResumableSession(record: PersistedSessionRecord) = lock.withLock {
        val current = loadEnvelopeLocked()
        val updated = current.resumableSessions
            .filterNot { it.sessionId == record.sessionId }
            .plus(record)
            .sortedByDescending { it.updatedAtEpochMs }
            .take(40)
        saveEnvelopeLocked(current.copy(resumableSessions = updated))
    }

    fun removeResumableSession(sessionId: String) = lock.withLock {
        val current = loadEnvelopeLocked()
        val updated = current.resumableSessions.filterNot { it.sessionId == sessionId }
        saveEnvelopeLocked(current.copy(resumableSessions = updated))
    }

    fun appendHistory(record: CompletedTransferRecord) = lock.withLock {
        val current = loadEnvelopeLocked()
        val updated = listOf(record) + current.history.filterNot { it.id == record.id }
        saveEnvelopeLocked(current.copy(history = updated.take(200)))
    }

    fun clearHistory() = lock.withLock {
        val current = loadEnvelopeLocked()
        saveEnvelopeLocked(current.copy(history = emptyList()))
    }

    private fun loadEnvelopeLocked(): PersistedStoreEnvelope {
        if (!storeFile.exists()) return PersistedStoreEnvelope()
        return runCatching {
            envelopeAdapter.fromJson(storeFile.readText()) ?: PersistedStoreEnvelope()
        }.getOrDefault(PersistedStoreEnvelope())
    }

    private fun saveEnvelopeLocked(envelope: PersistedStoreEnvelope) {
        val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
        tmp.writeText(envelopeAdapter.toJson(envelope))
        if (!tmp.renameTo(storeFile)) {
            storeFile.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun writeMetaAtomically(target: File, meta: PartialStagingMeta) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(metaAdapter.toJson(meta))
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    companion object {
        private const val MAX_MANIFEST_ENTRIES = 50_000
        private const val MAX_MANIFEST_LINES = 60_000
        private const val MANIFEST_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
    }
}

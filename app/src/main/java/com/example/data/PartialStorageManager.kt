package com.example.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.model.CompletedTransferRecord
import com.example.model.FileMetaDto
import com.example.model.PartialStagingMeta
import com.example.model.PersistedSessionRecord
import com.example.model.PersistedStoreEnvelope
import com.example.model.SaveLocationMode
import com.example.network.NetworkUtils
import com.example.network.NetworkUtils.toHexString
import com.example.network.TlsCertManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

sealed class FinalizationResult {
    data class Success(val savedLocation: String, val verifiedSha256: Boolean) : FinalizationResult()
    data class ChecksumMismatch(val expected: String, val actual: String) : FinalizationResult()
}

/**
 * Manages:
 * 1) App-private `.part` staging files + `.meta.json` sidecars (Byte-level resume)
 * 2) Stale-partial validation (size + lastModified + quickHash/sha256) & folder-level completed manifest lookup
 * 3) Single-pass verify-while-copy finalization (512 KB buffers) to Downloads, Downloads/LocalPulse, or SAF Tree
 * 4) Free storage (`StatFs`) pre-checks & persistent disk storage of resumable sessions and transfer history
 */
class PartialStorageManager(private val context: Context) {

    private val lock = ReentrantLock()
    private val partialsDir: File = File(context.filesDir, "partials").apply { mkdirs() }
    private val storeFile: File = File(context.filesDir, "transfer_store.json")

    private val metaAdapter = NetworkUtils.moshi.adapter(PartialStagingMeta::class.java)
    private val envelopeAdapter = NetworkUtils.moshi.adapter(PersistedStoreEnvelope::class.java)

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
                (fileMeta.lastModified == null || existingMeta.lastModified == null || existingMeta.lastModified == fileMeta.lastModified) &&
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
     * Checks if a file from a folder/multi-file session was already completed recently
     * with identical (relativePath or fileName, size) so Folder Resume can skip re-sending it.
     */
    fun isAlreadyCompletedForSender(senderAlias: String, fileMeta: FileMetaDto): Boolean = lock.withLock {
        val envelope = loadEnvelopeLocked()
        val targetRel = NetworkUtils.sanitizeRelativePath(fileMeta.relativePath)
        val targetName = NetworkUtils.sanitizeFileName(fileMeta.fileName)
        envelope.history.any { rec ->
            rec.direction == "RECEIVE" &&
                rec.size == fileMeta.size &&
                rec.fileName == targetName &&
                rec.relativePath == targetRel &&
                (fileMeta.sha256 == null || rec.verifiedSha256) &&
                (System.currentTimeMillis() - rec.completedAtEpochMs) < 7L * 24 * 60 * 60 * 1000
        }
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
     * (if `expectedSha256 != null && !alreadyVerified`).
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
        alreadyVerified: Boolean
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

        val savedLocation = if (saveLocationMode == SaveLocationMode.CUSTOM_SAF && !customSafTreeUri.isNullOrBlank()) {
            runCatching {
                val (loc, cleaner) = copyPartToSafTree(
                    partFile = partFile,
                    treeUri = Uri.parse(customSafTreeUri),
                    subDirs = subDirs,
                    fileName = safeName,
                    mimeType = mimeType,
                    digest = digest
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
                    digest = digest
                )
                cleanupDestOnMismatch = cleaner
                loc
            }
        } else {
            val (loc, cleaner) = copyPartToDownloads(
                partFile = partFile,
                subDirs = subDirs,
                fileName = safeName,
                mimeType = mimeType,
                includeLocalPulseFolder = useLocalPulseSubfolder,
                digest = digest
            )
            cleanupDestOnMismatch = cleaner
            loc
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
        digest: MessageDigest?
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

    private fun copyPartToDownloads(
        partFile: File,
        subDirs: List<String>,
        fileName: String,
        mimeType: String,
        includeLocalPulseFolder: Boolean,
        digest: MessageDigest?
    ): Pair<String, () -> Unit> {
        val safeMime = mimeType.ifBlank { "application/octet-stream" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPathBuilder = StringBuilder(Environment.DIRECTORY_DOWNLOADS)
            if (includeLocalPulseFolder) {
                relPathBuilder.append("/LocalPulse")
            }
            if (subDirs.isNotEmpty()) {
                relPathBuilder.append("/").append(subDirs.joinToString("/"))
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, safeMime)
                put(MediaStore.Downloads.RELATIVE_PATH, relPathBuilder.toString())
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed for $fileName")

            try {
                resolver.openOutputStream(itemUri)?.use { output ->
                    copyStreamWithOptionalDigest(partFile, output, digest)
                } ?: throw IllegalStateException("MediaStore openOutputStream failed")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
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
            for (sub in subDirs) {
                targetDir = File(targetDir, sub)
            }
            targetDir.mkdirs()
            val destFile = resolveUniqueFile(targetDir, fileName)
            try {
                FileOutputStream(destFile).use { output ->
                    copyStreamWithOptionalDigest(partFile, output, digest)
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
}

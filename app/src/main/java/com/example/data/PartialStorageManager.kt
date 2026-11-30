package com.example.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.model.CompletedTransferRecord
import com.example.model.FileMetaDto
import com.example.model.PartialStagingMeta
import com.example.model.PersistedSessionRecord
import com.example.model.PersistedStoreEnvelope
import com.example.network.NetworkUtils
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Manages:
 * 1) App-private `.part` staging files + `.meta.json` sidecars (Feature 1: Byte-level resume)
 * 2) Stale-partial validation & folder-level completed manifest lookup (Feature 2: Folder resume)
 * 3) Atomic copy-on-completion to SAF DocumentTree or MediaStore Downloads/LocalPulse
 * 4) Persistent disk storage of resumable sessions and transfer history (Feature 3)
 */
class PartialStorageManager(private val context: Context) {

    private val lock = ReentrantLock()
    private val partialsDir: File = File(context.filesDir, "partials").apply { mkdirs() }
    private val storeFile: File = File(context.filesDir, "transfer_store.json")

    private val metaAdapter = NetworkUtils.moshi.adapter(PartialStagingMeta::class.java)
    private val envelopeAdapter = NetworkUtils.moshi.adapter(PersistedStoreEnvelope::class.java)

    fun stagingKeyFor(senderFingerprint: String, fileMeta: FileMetaDto): String {
        val logicalName = NetworkUtils.sanitizeRelativePath(fileMeta.relativePath)
            ?: NetworkUtils.sanitizeFileName(fileMeta.fileName)
        return NetworkUtils.deterministicId(senderFingerprint, logicalName, fileMeta.id)
    }

    fun partFileForKey(stagingKey: String): File = File(partialsDir, "$stagingKey.part")
    fun metaFileForKey(stagingKey: String): File = File(partialsDir, "$stagingKey.meta.json")

    /**
     * Inspects existing `.part` file for an incoming file.
     * - If `.part` exists AND matches expected size, fileName, relativePath, and sha256 (when present),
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
                (fileMeta.lastModified == null || existingMeta.lastModified == null || existingMeta.lastModified == fileMeta.lastModified) &&
                actualLen in 0..fileMeta.size

            if (matches) {
                val updated = existingMeta!!.copy(
                    sessionId = sessionId,
                    senderAlias = senderAlias,
                    receivedBytes = actualLen,
                    sha256 = fileMeta.sha256 ?: existingMeta.sha256,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                writeMetaAtomically(metaFile, updated)
                return key to actualLen
            } else {
                // Source file modified or corrupt sidecar -> discard stale partial cleanly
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
            lastModified = fileMeta.lastModified,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        writeMetaAtomically(metaFile, freshMeta)
        return key to 0L
    }

    /**
     * Checks if a file from a folder/multi-file session was already completed recently
     * with identical (relativePath or fileName, size, sha256) so Feature 2 can skip re-sending it.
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
     * Atomically copies verified `.part` file into the final destination:
     * - Custom SAF DocumentTree (if configured), preserving nested relativePath directories
     * - Otherwise MediaStore.Downloads (`Downloads/LocalPulse/<subfolders>`) on Android 10+ (zero permissions)
     * - Or app-external Downloads on API 24-28
     * Deletes `.part` and `.meta.json` only after copy succeeds and flushes.
     */
    fun finalizePartFile(
        stagingKey: String,
        fileName: String,
        relativePath: String?,
        mimeType: String,
        customSafTreeUri: String?
    ): String {
        val partFile = partFileForKey(stagingKey)
        require(partFile.exists()) { "Staging part file missing for $stagingKey" }

        val safeName = NetworkUtils.sanitizeFileName(fileName)
        val cleanRel = NetworkUtils.sanitizeRelativePath(relativePath)
        val subDirs = cleanRel?.substringBeforeLast('/', "")
            ?.split('/')
            ?.filter { it.isNotBlank() }
            ?: emptyList()

        val savedLocation = if (!customSafTreeUri.isNullOrBlank()) {
            runCatching {
                copyPartToSafTree(partFile, Uri.parse(customSafTreeUri), subDirs, safeName, mimeType)
            }.getOrElse {
                copyPartToDownloads(partFile, subDirs, safeName, mimeType)
            }
        } else {
            copyPartToDownloads(partFile, subDirs, safeName, mimeType)
        }

        // Only remove staging artifacts after destination copy succeeded
        lock.withLock {
            partFile.delete()
            metaFileForKey(stagingKey).delete()
        }
        return savedLocation
    }

    private fun copyPartToSafTree(
        partFile: File,
        treeUri: Uri,
        subDirs: List<String>,
        fileName: String,
        mimeType: String
    ): String {
        val resolver = context.contentResolver
        var currentParentDocId = DocumentsContract.getTreeDocumentId(treeUri)

        // Ensure nested folder hierarchy exists inside SAF tree (Feature 2)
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

        resolver.openOutputStream(createdUri, "w")?.use { output ->
            FileInputStream(partFile).use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        } ?: throw IllegalStateException("Unable to open SAF output stream for $createdUri")

        return createdUri.toString()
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
        mimeType: String
    ): String {
        val safeMime = mimeType.ifBlank { "application/octet-stream" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPathBuilder = StringBuilder(Environment.DIRECTORY_DOWNLOADS)
                .append("/LocalPulse")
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
                    FileInputStream(partFile).use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                    }
                } ?: throw IllegalStateException("MediaStore openOutputStream failed")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(itemUri, doneValues, null, null)
                itemUri.toString()
            } catch (e: Exception) {
                resolver.delete(itemUri, null, null)
                throw e
            }
        } else {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            var targetDir = File(baseDir, "LocalPulse")
            for (sub in subDirs) {
                targetDir = File(targetDir, sub)
            }
            targetDir.mkdirs()
            val destFile = resolveUniqueFile(targetDir, fileName)
            FileInputStream(partFile).use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            destFile.absolutePath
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

    // --- Feature 3: Disk-Persisted Resumable Sessions & Transfer History ---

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

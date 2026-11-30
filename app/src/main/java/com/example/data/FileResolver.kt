package com.example.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.model.SelectedTransferItem
import com.example.network.NetworkUtils

/**
 * Resolves URIs from Android Photo Picker, SAF OpenMultipleDocuments, and SAF OpenDocumentTree
 * (recursively preserving folder relative paths for Feature 2: Folder Resume).
 */
class FileResolver(private val context: Context) {

    fun takePersistableReadPermissionIfPossible(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    fun resolveSingleUri(uri: Uri): SelectedTransferItem? {
        takePersistableReadPermissionIfPossible(uri)
        val resolver = context.contentResolver
        var displayName = "file_${System.currentTimeMillis()}"
        var size = -1L
        var lastModified: Long? = null

        resolver.query(
            uri,
            arrayOf(
                OpenableColumns.DISPLAY_NAME,
                OpenableColumns.SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    displayName = cursor.getString(nameIdx)
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx)
                }
                if (modIdx >= 0 && !cursor.isNull(modIdx)) {
                    lastModified = cursor.getLong(modIdx)
                }
            }
        }

        if (size < 0L) {
            size = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
            }.getOrDefault(0L)
        }

        val mimeType = resolver.getType(uri) ?: "application/octet-stream"
        val safeName = NetworkUtils.sanitizeFileName(displayName)
        val deterministicId = NetworkUtils.deterministicId(
            safeName,
            size.toString(),
            (lastModified ?: 0L).toString(),
            uri.toString()
        )

        return SelectedTransferItem(
            id = deterministicId,
            fileName = safeName,
            relativePath = null,
            size = size.coerceAtLeast(0L),
            mimeType = mimeType,
            uriString = uri.toString(),
            lastModified = lastModified
        )
    }

    /**
     * Recursively resolves a SAF folder tree (from OpenDocumentTree) into SelectedTransferItem entries
     * with deterministic IDs and preserved relative paths (e.g., "Vacation/Day1/photo.jpg").
     */
    fun resolveFolderTree(treeUri: Uri): List<SelectedTransferItem> {
        takePersistableReadPermissionIfPossible(treeUri)
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return emptyList()

        val rootName = queryDocumentDisplayName(treeUri, rootDocId)
            ?.let { NetworkUtils.sanitizeFileName(it) }
            ?: "Folder"

        val results = mutableListOf<SelectedTransferItem>()
        traverseDirectory(
            treeUri = treeUri,
            parentDocId = rootDocId,
            currentRelativeDir = rootName,
            out = results,
            maxFiles = 2000
        )
        return results
    }

    fun resolveTreeDisplayName(treeUri: Uri): String {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return "Custom Folder"
        return queryDocumentDisplayName(treeUri, rootDocId) ?: "Custom Folder"
    }

    private fun queryDocumentDisplayName(treeUri: Uri, docId: String): String? {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun traverseDirectory(
        treeUri: Uri,
        parentDocId: String,
        currentRelativeDir: String,
        out: MutableList<SelectedTransferItem>,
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

        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext() && out.size < maxFiles) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                    val rawName = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else "item"
                    val safeName = NetworkUtils.sanitizeFileName(rawName)
                    val mime = if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) {
                        cursor.getString(mimeIdx)
                    } else {
                        "application/octet-stream"
                    }

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        traverseDirectory(
                            treeUri = treeUri,
                            parentDocId = docId,
                            currentRelativeDir = "$currentRelativeDir/$safeName",
                            out = out,
                            maxFiles = maxFiles
                        )
                    } else {
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        val lastMod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else null
                        val relPath = "$currentRelativeDir/$safeName"
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        // Deterministic ID keyed by relativePath + size + lastModified so Folder Resume matches cleanly
                        val deterministicId = NetworkUtils.deterministicId(
                            relPath,
                            size.toString(),
                            (lastMod ?: 0L).toString()
                        )
                        out.add(
                            SelectedTransferItem(
                                id = deterministicId,
                                fileName = safeName,
                                relativePath = relPath,
                                size = size.coerceAtLeast(0L),
                                mimeType = mime,
                                uriString = fileUri.toString(),
                                lastModified = lastMod
                            )
                        )
                    }
                }
            }
        }
    }

    fun createTextItem(text: String): SelectedTransferItem {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val previewName = "note_${System.currentTimeMillis() % 100000}.txt"
        val id = NetworkUtils.deterministicId("text", NetworkUtils.computeSha256(bytes))
        return SelectedTransferItem(
            id = id,
            fileName = previewName,
            relativePath = null,
            size = bytes.size.toLong(),
            mimeType = "text/plain",
            uriString = null,
            textContent = text,
            lastModified = System.currentTimeMillis()
        )
    }
}

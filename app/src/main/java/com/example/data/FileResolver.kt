package com.example.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.example.model.SelectedTransferItem
import com.example.network.NetworkUtils
import java.io.File
import java.util.Locale

/**
 * Resolves URIs from Android Photo Picker, SAF OpenMultipleDocuments, SAF OpenDocumentTree,
 * and direct local filesystem directories (e.g. complete Download/ folder when All Files Access
 * is granted on Android 11+, bypassing SAF's root Download restriction).
 */
class FileResolver(private val context: Context) {

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    @Suppress("DEPRECATION")
    fun getDownloadsDirectory(): File =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    @Suppress("DEPRECATION")
    fun getStorageRootDirectory(): File =
        Environment.getExternalStorageDirectory()

    fun takePersistableReadPermissionIfPossible(uri: Uri) {
        if (uri.scheme != "content") return
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    fun resolveSingleUri(uri: Uri): SelectedTransferItem? {
        takePersistableReadPermissionIfPossible(uri)
        if (uri.scheme == "file") {
            val file = uri.path?.let { File(it) } ?: return null
            if (!file.exists() || !file.isFile) return null
            val safeName = NetworkUtils.sanitizeFileName(file.name)
            val mime = guessMimeType(safeName)
            val size = file.length().coerceAtLeast(0L)
            val lastMod = file.lastModified()
            val deterministicId = NetworkUtils.deterministicId(safeName, size.toString(), lastMod.toString(), file.absolutePath)
            return SelectedTransferItem(
                id = deterministicId,
                fileName = safeName,
                relativePath = null,
                size = size,
                mimeType = mime,
                uriString = Uri.fromFile(file).toString(),
                lastModified = lastMod
            )
        }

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

        val mimeType = resolver.getType(uri) ?: guessMimeType(displayName)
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
     * Recursively resolves a local filesystem directory (such as the complete `Download` folder)
     * preserving full nested relative paths (`Download/1DMP/...`, `Download/Blackbook/...`)
     * with deterministic IDs for seamless Folder Resume.
     */
    fun resolveLocalDirectory(directory: File, maxFiles: Int = 5000): List<SelectedTransferItem> {
        if (!directory.exists() || !directory.isDirectory) return emptyList()
        val rootName = NetworkUtils.sanitizeFileName(directory.name.ifBlank { "Folder" })
        val results = mutableListOf<SelectedTransferItem>()
        traverseLocalDirectory(
            dir = directory,
            currentRelativeDir = rootName,
            out = results,
            maxFiles = maxFiles
        )
        return results
    }

    private fun traverseLocalDirectory(
        dir: File,
        currentRelativeDir: String,
        out: MutableList<SelectedTransferItem>,
        maxFiles: Int
    ) {
        if (out.size >= maxFiles) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        // Deterministic ordering: folders first then files alphabetically
        val sorted = children.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
        for (child in sorted) {
            if (out.size >= maxFiles) break
            if (!child.canRead()) continue
            val safeName = NetworkUtils.sanitizeFileName(child.name)
            if (child.isDirectory) {
                // Skip hidden Android system trash/cache folders
                if (child.name == ".trashed" || child.name == ".thumbnails") continue
                traverseLocalDirectory(
                    dir = child,
                    currentRelativeDir = "$currentRelativeDir/$safeName",
                    out = out,
                    maxFiles = maxFiles
                )
            } else if (child.isFile) {
                val size = child.length().coerceAtLeast(0L)
                val lastMod = child.lastModified()
                val relPath = "$currentRelativeDir/$safeName"
                val deterministicId = NetworkUtils.deterministicId(
                    relPath,
                    size.toString(),
                    lastMod.toString()
                )
                out.add(
                    SelectedTransferItem(
                        id = deterministicId,
                        fileName = safeName,
                        relativePath = relPath,
                        size = size,
                        mimeType = guessMimeType(safeName),
                        uriString = Uri.fromFile(child).toString(),
                        lastModified = lastMod
                    )
                )
            }
        }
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
            maxFiles = 5000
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
                        guessMimeType(safeName)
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

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isBlank()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}

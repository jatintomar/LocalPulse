package com.example.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.example.model.SelectedTransferItem
import com.example.network.NetworkUtils
import com.example.root.RootTurboManager
import java.io.File
import java.util.Locale

data class SendableApkAppItem(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val apkPath: String,
    val apkSizeBytes: Long,
    val isSystemApp: Boolean,
    val lastUpdatedMs: Long
)

/**
 * Resolves URIs from Android Photo Picker, Share Sheet (`ACTION_SEND`/`ACTION_SEND_MULTIPLE`),
 * SAF OpenMultipleDocuments, SAF OpenDocumentTree, and direct local filesystem directories/files
 * (including `su -mm` root traversal for protected folders like `Android/data` and `/data/data`
 * when Root Method is enabled in Normal Mode).
 */
class FileResolver(
    private val context: Context,
    private val rootManager: RootTurboManager? = null
) {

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

    /**
     * Resolves any incoming shared URI (file or folder — `file://`, SAF tree, document directory,
     * MediaStore, or FileProvider `content://`) safely without throwing on strict providers.
     */
    fun resolveSharedUri(uri: Uri, maxFiles: Int = 10_000): List<SelectedTransferItem> {
        takePersistableReadPermissionIfPossible(uri)

        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = uri.path?.let { File(it) } ?: return emptyList()
            if (!file.exists()) return emptyList()
            return if (file.isDirectory) {
                resolveLocalDirectory(file, maxFiles)
            } else if (file.isFile) {
                listOfNotNull(resolveLocalFile(file))
            } else {
                emptyList()
            }
        }

        if (uri.scheme.equals("content", ignoreCase = true)) {
            if (runCatching { DocumentsContract.isTreeUri(uri) }.getOrDefault(false)) {
                val treeItems = resolveFolderTree(uri, maxFiles)
                if (treeItems.isNotEmpty()) return treeItems
            }

            // Try mapping externalstorage primary document or /storage/emulated/0 path directly when All Files Access is granted
            mapContentUriToLocalFile(uri)?.let { localFile ->
                if (localFile.exists() && localFile.canRead()) {
                    if (localFile.isDirectory) {
                        val dirItems = resolveLocalDirectory(localFile, maxFiles)
                        if (dirItems.isNotEmpty()) return dirItems
                    } else if (localFile.isFile) {
                        resolveLocalFile(localFile)?.let { return listOf(it) }
                    }
                }
            }

            // Detect content:// directory URIs (DocumentsContract or third-party file managers)
            val mime = queryMimeTypeSafe(uri)
            if (isDirectoryMimeType(mime)) {
                val docItems = resolveDocumentDirectoryUri(uri, maxFiles)
                if (docItems.isNotEmpty()) return docItems
            }

            return listOfNotNull(resolveSingleUri(uri))
        }

        return emptyList()
    }

    fun resolveLocalFile(file: File): SelectedTransferItem? {
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        val safeName = NetworkUtils.sanitizeFileName(file.name)
        val mime = guessMimeType(safeName)
        val size = file.length().coerceAtLeast(0L)
        val lastMod = file.lastModified()
        val deterministicId = NetworkUtils.deterministicId(
            safeName,
            size.toString(),
            lastMod.toString(),
            file.absolutePath
        )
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

    fun resolveSingleUri(uri: Uri): SelectedTransferItem? {
        takePersistableReadPermissionIfPossible(uri)
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = uri.path?.let { File(it) } ?: return null
            return resolveLocalFile(file)
        }

        val resolver = context.contentResolver
        var displayName: String? = null
        var size = -1L
        var lastModified: Long? = null

        // Try full projection first; fallback to OpenableColumns-only because strict FileProviders reject COLUMN_LAST_MODIFIED
        val queriedFull = runCatching {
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
                        val v = cursor.getLong(modIdx)
                        if (v > 0L) lastModified = v
                    }
                    true
                } else {
                    false
                }
            } ?: false
        }.getOrDefault(false)

        if (!queriedFull) {
            runCatching {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx)
                        }
                    }
                }
            }
        }

        // Fallback timestamp lookup from MediaStore DATE_MODIFIED (stored in seconds)
        if (lastModified == null) {
            lastModified = runCatching {
                resolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.DATE_MODIFIED),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            val sec = cursor.getLong(idx)
                            if (sec > 0L) sec * 1000L else null
                        } else null
                    } else null
                }
            }.getOrNull()
        }

        if (size < 0L) {
            size = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            }.getOrDefault(-1L)
        }
        if (size < 0L) {
            size = 0L
        }

        val fallbackSegment = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
            ?.takeIf { it.isNotBlank() }
        val resolvedName = displayName?.takeIf { it.isNotBlank() }
            ?: fallbackSegment
            ?: "file_${System.currentTimeMillis()}"

        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: guessMimeType(resolvedName)

        // Verify URI is actually readable before adding to queue
        val canOpen = runCatching {
            resolver.openInputStream(uri)?.use { true } ?: false
        }.getOrDefault(false)
        if (!canOpen) return null

        val safeName = NetworkUtils.sanitizeFileName(resolvedName)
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
     * Resolves a mixed batch of local folders and individual files selected in the multi-select browser.
     * When [useRootFallback] is enabled, protected directories (`Android/data`, `Android/obb`, `/data/data`)
     * and large files (>256 KB) can be resolved via `root://` URIs for zero-FUSE root streaming.
     */
    suspend fun resolveLocalEntries(
        entries: List<File>,
        maxFiles: Int = 10_000,
        useRootFallback: Boolean = false
    ): List<SelectedTransferItem> {
        if (entries.isEmpty()) return emptyList()
        val results = mutableListOf<SelectedTransferItem>()
        val seenPaths = HashSet<String>()
        for (entry in entries) {
            if (results.size >= maxFiles) break
            val canonical = runCatching { entry.canonicalPath }.getOrDefault(entry.absolutePath)
            if (!seenPaths.add(canonical)) continue

            val absPath = entry.absolutePath
            val isProtectedOrUnreadable = !entry.exists() ||
                !entry.canRead() ||
                absPath.contains("/Android/data") ||
                absPath.contains("/Android/obb") ||
                absPath.startsWith("/data/")

            if (useRootFallback && rootManager != null && isProtectedOrUnreadable) {
                val remaining = (maxFiles - results.size).coerceAtLeast(1)
                val rootFiles = rootManager.listRootTreeFiles(absPath, maxFiles = remaining)
                for (rf in rootFiles) {
                    if (results.size >= maxFiles) break
                    val safeName = NetworkUtils.sanitizeFileName(File(rf.path).name)
                    val rel = if (rf.name.contains('/')) NetworkUtils.sanitizeRelativePath(rf.name) else null
                    val rootUri = Uri.Builder().scheme("root").path(rf.path).build().toString()
                    val deterministicId = NetworkUtils.deterministicId(
                        rel ?: safeName,
                        rf.size.toString(),
                        rf.lastModifiedMs.toString(),
                        rf.path
                    )
                    results.add(
                        SelectedTransferItem(
                            id = deterministicId,
                            fileName = safeName,
                            relativePath = rel,
                            size = rf.size,
                            mimeType = guessMimeType(safeName),
                            uriString = rootUri,
                            lastModified = rf.lastModifiedMs.takeIf { it > 0L }
                        )
                    )
                }
                continue
            }

            if (!entry.exists() || !entry.canRead()) continue
            if (entry.isDirectory) {
                val rootName = NetworkUtils.sanitizeFileName(entry.name.ifBlank { "Folder" })
                traverseLocalDirectory(
                    dir = entry,
                    currentRelativeDir = rootName,
                    out = results,
                    maxFiles = maxFiles,
                    useRootFallback = useRootFallback
                )
            } else if (entry.isFile) {
                val size = entry.length().coerceAtLeast(0L)
                val needsRootForFile = isProtectedPathForRoot(absPath) || !entry.canRead()
                if (useRootFallback && rootManager != null && needsRootForFile) {
                    val safeName = NetworkUtils.sanitizeFileName(entry.name)
                    val rootPath = rootManager.toRootStoragePath(entry.absolutePath)
                    val rootUri = Uri.Builder().scheme("root").path(rootPath).build().toString()
                    val lastMod = entry.lastModified()
                    val id = NetworkUtils.deterministicId(safeName, size.toString(), lastMod.toString(), rootPath)
                    results.add(
                        SelectedTransferItem(
                            id = id,
                            fileName = safeName,
                            relativePath = null,
                            size = size,
                            mimeType = guessMimeType(safeName),
                            uriString = rootUri,
                            lastModified = lastMod
                        )
                    )
                } else {
                    resolveLocalFile(entry)?.let { results.add(it) }
                }
            }
        }
        return results
    }

    private fun isProtectedPathForRoot(absPath: String): Boolean {
        val norm = absPath.replace('\\', '/')
        return norm.contains("/Android/data", ignoreCase = true) ||
            norm.contains("/Android/obb", ignoreCase = true) ||
            norm.startsWith("/data/")
    }

    /**
     * Recursively resolves a local filesystem directory (such as the complete `Download` folder)
     * preserving full nested relative paths (`Download/1DMP/...`, `Download/Blackbook/...`)
     * with deterministic IDs for seamless Folder Resume.
     */
    fun resolveLocalDirectory(directory: File, maxFiles: Int = 10_000): List<SelectedTransferItem> {
        if (!directory.exists() || !directory.isDirectory) return emptyList()
        val rootName = NetworkUtils.sanitizeFileName(directory.name.ifBlank { "Folder" })
        val results = mutableListOf<SelectedTransferItem>()
        traverseLocalDirectorySync(
            dir = directory,
            currentRelativeDir = rootName,
            out = results,
            maxFiles = maxFiles
        )
        return results
    }

    private suspend fun traverseLocalDirectory(
        dir: File,
        currentRelativeDir: String,
        out: MutableList<SelectedTransferItem>,
        maxFiles: Int,
        useRootFallback: Boolean
    ) {
        if (out.size >= maxFiles) return
        val children = runCatching { dir.listFiles() }.getOrNull()
        if (children == null) {
            if (useRootFallback && rootManager != null) {
                val rootFiles = rootManager.listRootTreeFiles(dir.absolutePath, maxFiles = maxFiles - out.size)
                val parentPrefix = dir.name.ifBlank { "Folder" }
                for (rf in rootFiles) {
                    if (out.size >= maxFiles) break
                    val sub = rf.name.removePrefix("$parentPrefix/").trimStart('/')
                    val safeName = NetworkUtils.sanitizeFileName(File(rf.path).name)
                    val relPath = NetworkUtils.sanitizeRelativePath("$currentRelativeDir/$sub") ?: "$currentRelativeDir/$safeName"
                    val rootUri = Uri.Builder().scheme("root").path(rf.path).build().toString()
                    out.add(
                        SelectedTransferItem(
                            id = NetworkUtils.deterministicId(relPath, rf.size.toString(), rf.lastModifiedMs.toString()),
                            fileName = safeName,
                            relativePath = relPath,
                            size = rf.size,
                            mimeType = guessMimeType(safeName),
                            uriString = rootUri,
                            lastModified = rf.lastModifiedMs.takeIf { it > 0L }
                        )
                    )
                }
            }
            return
        }

        val sorted = children.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
        for (child in sorted) {
            if (out.size >= maxFiles) break
            val safeName = NetworkUtils.sanitizeFileName(child.name)
            if (child.isDirectory) {
                if (child.name == ".trashed" || child.name == ".thumbnails") continue
                val isProtectedChild = !child.canRead() ||
                    child.absolutePath.endsWith("/Android/data") ||
                    child.absolutePath.endsWith("/Android/obb")
                if (isProtectedChild && useRootFallback && rootManager != null) {
                    val rootFiles = rootManager.listRootTreeFiles(child.absolutePath, maxFiles = maxFiles - out.size)
                    val prefix = child.name
                    for (rf in rootFiles) {
                        if (out.size >= maxFiles) break
                        val sub = rf.name.removePrefix("$prefix/").trimStart('/')
                        val fName = NetworkUtils.sanitizeFileName(File(rf.path).name)
                        val relPath = NetworkUtils.sanitizeRelativePath("$currentRelativeDir/$safeName/$sub")
                            ?: "$currentRelativeDir/$safeName/$fName"
                        val rootUri = Uri.Builder().scheme("root").path(rf.path).build().toString()
                        out.add(
                            SelectedTransferItem(
                                id = NetworkUtils.deterministicId(relPath, rf.size.toString(), rf.lastModifiedMs.toString()),
                                fileName = fName,
                                relativePath = relPath,
                                size = rf.size,
                                mimeType = guessMimeType(fName),
                                uriString = rootUri,
                                lastModified = rf.lastModifiedMs.takeIf { it > 0L }
                            )
                        )
                    }
                } else if (child.canRead()) {
                    traverseLocalDirectory(
                        dir = child,
                        currentRelativeDir = "$currentRelativeDir/$safeName",
                        out = out,
                        maxFiles = maxFiles,
                        useRootFallback = useRootFallback
                    )
                }
            } else if (child.isFile) {
                if (!child.canRead() && (!useRootFallback || rootManager == null)) continue
                val size = child.length().coerceAtLeast(0L)
                val lastMod = child.lastModified()
                val relPath = "$currentRelativeDir/$safeName"
                val useRootUri = useRootFallback && rootManager != null && (!child.canRead() || isProtectedPathForRoot(child.absolutePath))
                val uriStr = if (useRootUri) {
                    val rootPath = rootManager!!.toRootStoragePath(child.absolutePath)
                    Uri.Builder().scheme("root").path(rootPath).build().toString()
                } else {
                    Uri.fromFile(child).toString()
                }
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
                        uriString = uriStr,
                        lastModified = lastMod
                    )
                )
            }
        }
    }

    private fun traverseLocalDirectorySync(
        dir: File,
        currentRelativeDir: String,
        out: MutableList<SelectedTransferItem>,
        maxFiles: Int
    ) {
        if (out.size >= maxFiles) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        val sorted = children.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
        for (child in sorted) {
            if (out.size >= maxFiles) break
            if (!child.canRead()) continue
            val safeName = NetworkUtils.sanitizeFileName(child.name)
            if (child.isDirectory) {
                if (child.name == ".trashed" || child.name == ".thumbnails") continue
                traverseLocalDirectorySync(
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

    companion object {
        private const val ROOT_ZERO_FUSE_MIN_BYTES = 256L * 1024L
    }

    /**
     * Recursively resolves a SAF folder tree (from OpenDocumentTree) into SelectedTransferItem entries
     * with deterministic IDs and preserved relative paths (e.g., "Vacation/Day1/photo.jpg").
     */
    fun resolveFolderTree(treeUri: Uri, maxFiles: Int = 10_000): List<SelectedTransferItem> {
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
            maxFiles = maxFiles
        )
        return results
    }

    private fun resolveDocumentDirectoryUri(dirUri: Uri, maxFiles: Int = 10_000): List<SelectedTransferItem> {
        val authority = dirUri.authority ?: return emptyList()
        if (!runCatching { DocumentsContract.isDocumentUri(context, dirUri) }.getOrDefault(false)) {
            return emptyList()
        }
        val docId = runCatching { DocumentsContract.getDocumentId(dirUri) }.getOrNull() ?: return emptyList()
        val rootName = runCatching {
            context.contentResolver.query(
                dirUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
        }.getOrNull()?.let { NetworkUtils.sanitizeFileName(it) } ?: "Folder"

        val out = mutableListOf<SelectedTransferItem>()
        traverseDocumentDirectory(authority, docId, rootName, out, maxFiles)
        return out
    }

    private fun traverseDocumentDirectory(
        authority: String,
        parentDocId: String,
        currentRelativeDir: String,
        out: MutableList<SelectedTransferItem>,
        maxFiles: Int
    ) {
        if (out.size >= maxFiles) return
        val childrenUri = DocumentsContract.buildChildDocumentsUri(authority, parentDocId)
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

                    if (isDirectoryMimeType(mime)) {
                        traverseDocumentDirectory(authority, docId, "$currentRelativeDir/$safeName", out, maxFiles)
                    } else {
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        val lastMod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else null
                        val relPath = "$currentRelativeDir/$safeName"
                        val fileUri = DocumentsContract.buildDocumentUri(authority, docId)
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

    private fun queryMimeTypeSafe(uri: Uri): String? {
        val fromResolver = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (!fromResolver.isNullOrBlank()) return fromResolver
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun isDirectoryMimeType(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        return mime.equals(DocumentsContract.Document.MIME_TYPE_DIR, ignoreCase = true) ||
            mime.equals("inode/directory", ignoreCase = true) ||
            mime.equals("resource/folder", ignoreCase = true)
    }

    private fun mapContentUriToLocalFile(uri: Uri): File? {
        if (!hasAllFilesAccess()) return null
        if (uri.authority == "com.android.externalstorage.documents") {
            val docId = runCatching {
                if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.getDocumentId(uri) else null
            }.getOrNull() ?: runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            if (docId != null && docId.startsWith("primary:")) {
                val rel = docId.removePrefix("primary:").trimStart('/')
                return if (rel.isEmpty()) getStorageRootDirectory() else File(getStorageRootDirectory(), rel)
            }
        }
        val path = uri.path ?: return null
        val emulatedMarker = "/storage/emulated/0"
        val idx = path.indexOf(emulatedMarker)
        if (idx >= 0) {
            return File(path.substring(idx))
        }
        return null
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

    /**
     * Lists installed applications whose base `.apk` installer is readable via standard Android
     * `PackageManager` (no root required). Uses `ACTION_MAIN` + `CATEGORY_LAUNCHER` queries
     * alongside `getInstalledApplications` so all launchable user & system apps are visible.
     */
    @Suppress("DEPRECATION")
    fun listSendableInstalledApks(): List<SendableApkAppItem> {
        val pm = context.packageManager
        val discoveredPackages = LinkedHashSet<String>()

        runCatching {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                pm.queryIntentActivities(launcherIntent, 0)
            }
            for (resolveInfo in activities) {
                val pkg = resolveInfo.activityInfo?.packageName
                if (!pkg.isNullOrBlank()) {
                    discoveredPackages.add(pkg)
                }
            }
        }

        runCatching {
            val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getInstalledApplications(0)
            }
            for (appInfo in apps) {
                val pkg = appInfo.packageName
                if (!pkg.isNullOrBlank()) {
                    discoveredPackages.add(pkg)
                }
            }
        }

        val items = mutableListOf<SendableApkAppItem>()
        for (pkg in discoveredPackages) {
            runCatching {
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    pm.getPackageInfo(pkg, 0)
                }
                val appInfo = pkgInfo.applicationInfo ?: return@runCatching
                val apkPath = (appInfo.publicSourceDir?.takeIf { it.isNotBlank() } ?: appInfo.sourceDir)
                    ?.takeIf { it.isNotBlank() } ?: return@runCatching
                val apkFile = File(apkPath)
                if (!apkFile.exists() || !apkFile.isFile || !apkFile.canRead()) return@runCatching
                val apkSize = apkFile.length().coerceAtLeast(0L)
                if (apkSize <= 0L) return@runCatching

                val rawLabel = runCatching { pm.getApplicationLabel(appInfo).toString().trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: pkg.substringAfterLast('.')

                val versionName = pkgInfo.versionName?.trim()?.takeIf { it.isNotBlank() } ?: "1.0"
                val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pkgInfo.longVersionCode
                } else {
                    pkgInfo.versionCode.toLong()
                }
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

                items.add(
                    SendableApkAppItem(
                        packageName = pkg,
                        label = rawLabel,
                        versionName = versionName,
                        versionCode = versionCode,
                        apkPath = apkFile.absolutePath,
                        apkSizeBytes = apkSize,
                        isSystemApp = isSystem,
                        lastUpdatedMs = pkgInfo.lastUpdateTime.takeIf { it > 0L } ?: apkFile.lastModified()
                    )
                )
            }
        }

        return items.sortedWith(
            compareBy<SendableApkAppItem> { it.isSystemApp }
                .thenBy { it.label.lowercase(Locale.US) }
                .thenBy { it.packageName.lowercase(Locale.US) }
        )
    }

    /**
     * Converts selected installed apps into `SelectedTransferItem` entries with clean
     * `<AppName>_v<Version>.apk` filenames and standard `file://` URIs pointing to the
     * world-readable base APK installer.
     */
    fun resolveApkAppItems(apps: List<SendableApkAppItem>): List<SelectedTransferItem> {
        if (apps.isEmpty()) return emptyList()
        val out = mutableListOf<SelectedTransferItem>()
        for (app in apps) {
            val apkFile = File(app.apkPath)
            if (!apkFile.exists() || !apkFile.isFile || !apkFile.canRead()) continue
            val cleanLabel = app.label
                .replace(Regex("[^A-Za-z0-9._\\- ]"), "")
                .trim()
                .replace(Regex("\\s+"), "_")
                .ifBlank { app.packageName }
            val cleanVer = app.versionName
                .replace(Regex("[^A-Za-z0-9._\\-]"), "_")
                .trim('_')
                .ifBlank { app.versionCode.toString() }
            val fileName = NetworkUtils.sanitizeFileName("${cleanLabel}_v${cleanVer}.apk")
            val size = apkFile.length().coerceAtLeast(app.apkSizeBytes)
            val lastMod = app.lastUpdatedMs.takeIf { it > 0L } ?: apkFile.lastModified()
            val deterministicId = NetworkUtils.deterministicId(
                "apk",
                app.packageName,
                app.versionCode.toString(),
                size.toString(),
                apkFile.absolutePath
            )
            out.add(
                SelectedTransferItem(
                    id = deterministicId,
                    fileName = fileName,
                    relativePath = null,
                    size = size,
                    mimeType = "application/vnd.android.package-archive",
                    uriString = Uri.fromFile(apkFile).toString(),
                    lastModified = lastMod
                )
            )
        }
        return out
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isBlank()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}

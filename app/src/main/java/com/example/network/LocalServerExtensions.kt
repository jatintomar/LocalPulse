package com.example.network

import android.os.Environment
import android.webkit.MimeTypeMap
import com.example.model.AppSettings
import com.example.model.BenchmarkSinkResponseDto
import com.example.model.RemoteBrowseResponseDto
import com.example.model.RemoteFileEntryDto
import com.example.model.SimpleErrorDto
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Modular server handlers for:
 * 1) Zero-disk LAN Link Benchmark (`/benchmark/sink` & `/benchmark/source`)
 * 2) Two-Way Remote File Browser & HTTP Range Streaming (`/browse` & `/download`)
 * 3) Streaming HTTP Chunked-Encoding InputStream adapter for Small-File Turbo Batching
 */
internal object LocalServerExtensions {

    private val browseAdapter = NetworkUtils.moshi.adapter(RemoteBrowseResponseDto::class.java)
    private val benchAdapter = NetworkUtils.moshi.adapter(BenchmarkSinkResponseDto::class.java)
    private val simpleErrAdapter = NetworkUtils.moshi.adapter(SimpleErrorDto::class.java)

    // Shared immutable zero-allocation pattern buffer for memory-to-memory benchmark source
    private val benchmarkPatternBuffer: ByteArray by lazy {
        ByteArray(TlsCertManager.STREAM_BUFFER_BYTES) { idx -> (idx * 31 + 17).toByte() }
    }

    fun handleBenchmarkSink(
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        keepAlive: Boolean,
        readAsciiLine: (InputStream) -> String?,
        writeJson: (OutputStream, Int, String, String, Boolean) -> Unit
    ): Boolean {
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull()
        val canKeepAlive = keepAlive && (isChunked || contentLength != null)
        val discard = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
        val startNs = System.nanoTime()
        var totalRead = 0L

        if (isChunked) {
            val chunkStream = HttpChunkedInputStream(input, readAsciiLine)
            while (true) {
                val n = chunkStream.read(discard)
                if (n <= 0) break
                totalRead += n
            }
        } else if (contentLength != null) {
            var remaining = contentLength.coerceAtLeast(0L)
            while (remaining > 0L) {
                val toRead = minOf(discard.size.toLong(), remaining).toInt()
                val n = input.read(discard, 0, toRead)
                if (n <= 0) break
                totalRead += n
                remaining -= n
            }
        } else {
            while (true) {
                val n = input.read(discard)
                if (n <= 0) break
                totalRead += n
            }
        }

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val resp = BenchmarkSinkResponseDto(bytesReceived = totalRead, elapsedMs = elapsedMs)
        writeJson(output, 200, "OK", benchAdapter.toJson(resp), canKeepAlive)
        return canKeepAlive
    }

    fun handleBenchmarkSource(
        output: OutputStream,
        queryParams: Map<String, String>,
        keepAlive: Boolean
    ): Boolean {
        val requestedBytes = (queryParams["bytes"]?.toLongOrNull() ?: (64L * 1024L * 1024L))
            .coerceIn(1024L * 1024L, 256L * 1024L * 1024L)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: ").append(requestedBytes).append("\r\n")
            append("Cache-Control: no-store\r\n")
            if (keepAlive) {
                append("Connection: keep-alive\r\n\r\n")
            } else {
                append("Connection: close\r\n\r\n")
            }
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        var remaining = requestedBytes
        val buf = benchmarkPatternBuffer
        while (remaining > 0L) {
            val toWrite = minOf(buf.size.toLong(), remaining).toInt()
            output.write(buf, 0, toWrite)
            remaining -= toWrite
        }
        output.flush()
        return keepAlive
    }

    @Suppress("DEPRECATION")
    fun handleRemoteBrowse(
        output: OutputStream,
        queryParams: Map<String, String>,
        settings: AppSettings,
        keepAlive: Boolean,
        writeJson: (OutputStream, Int, String, String, Boolean) -> Unit
    ) {
        if (!settings.allowRemoteBrowse) {
            writeJson(
                output,
                403,
                "Forbidden",
                simpleErrAdapter.toJson(SimpleErrorDto("Remote browsing is disabled on ${settings.alias}")),
                keepAlive
            )
            return
        }
        if (!verifyPin(settings, queryParams)) {
            writeJson(
                output,
                401,
                "Unauthorized",
                simpleErrAdapter.toJson(SimpleErrorDto("Invalid PIN")),
                keepAlive
            )
            return
        }

        val storageRoot = Environment.getExternalStorageDirectory()
        val rawPath = queryParams["path"].orEmpty().trim().trimStart('/').trimEnd('/')

        if (rawPath.isEmpty()) {
            val quickEntries = mutableListOf<RemoteFileEntryDto>()
            val preferredDirs = listOf(
                "Download/LocalPulse" to "LocalPulse",
                "Download" to "Download",
                "DCIM" to "DCIM",
                "Documents" to "Documents",
                "Pictures" to "Pictures",
                "Movies" to "Movies",
                "Music" to "Music"
            )
            val seen = HashSet<String>()
            for ((rel, label) in preferredDirs) {
                val f = File(storageRoot, rel)
                if (f.exists() && f.isDirectory && f.canRead()) {
                    seen.add(rel.lowercase(Locale.US))
                    quickEntries.add(
                        RemoteFileEntryDto(
                            name = label,
                            relativePath = rel,
                            isDirectory = true,
                            size = 0L,
                            lastModified = f.lastModified(),
                            mimeType = "inode/directory",
                            childCount = f.listFiles()?.count { !it.name.startsWith(".") }
                        )
                    )
                }
            }
            storageRoot.listFiles()
                ?.filter { it.isDirectory && it.canRead() && !it.name.startsWith(".") && it.name != "Android" }
                ?.sortedBy { it.name.lowercase(Locale.US) }
                ?.forEach { dir ->
                    if (seen.add(dir.name.lowercase(Locale.US))) {
                        quickEntries.add(
                            RemoteFileEntryDto(
                                name = dir.name,
                                relativePath = dir.name,
                                isDirectory = true,
                                size = 0L,
                                lastModified = dir.lastModified(),
                                mimeType = "inode/directory",
                                childCount = dir.listFiles()?.count { !it.name.startsWith(".") }
                            )
                        )
                    }
                }
            val resp = RemoteBrowseResponseDto(
                deviceAlias = settings.alias,
                currentPath = "",
                parentPath = null,
                entries = quickEntries
            )
            writeJson(output, 200, "OK", browseAdapter.toJson(resp), keepAlive)
            return
        }

        val target = resolveSafeStorageFile(storageRoot, rawPath)
        if (target == null || !target.exists() || !target.isDirectory || !target.canRead()) {
            writeJson(
                output,
                404,
                "Not Found",
                simpleErrAdapter.toJson(SimpleErrorDto("Directory unavailable or requires storage permission on ${settings.alias}")),
                keepAlive
            )
            return
        }

        val children = target.listFiles()
            ?.filter { !it.name.startsWith(".") && it.canRead() }
            ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
            ?.take(1_500)
            ?.map { child ->
                val childRel = "$rawPath/${child.name}"
                RemoteFileEntryDto(
                    name = child.name,
                    relativePath = childRel,
                    isDirectory = child.isDirectory,
                    size = if (child.isFile) child.length() else 0L,
                    lastModified = child.lastModified(),
                    mimeType = if (child.isDirectory) "inode/directory" else guessMimeType(child.name),
                    childCount = if (child.isDirectory) child.listFiles()?.count { !it.name.startsWith(".") } else null
                )
            }
            .orEmpty()

        val parentPath = if (rawPath.contains('/')) rawPath.substringBeforeLast('/') else ""
        val resp = RemoteBrowseResponseDto(
            deviceAlias = settings.alias,
            currentPath = rawPath,
            parentPath = parentPath,
            entries = children
        )
        writeJson(output, 200, "OK", browseAdapter.toJson(resp), keepAlive)
    }

    @Suppress("DEPRECATION")
    fun handleRemoteDownload(
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        settings: AppSettings,
        keepAlive: Boolean,
        writeJson: (OutputStream, Int, String, String, Boolean) -> Unit
    ): Boolean {
        if (!settings.allowRemoteBrowse) {
            writeJson(output, 403, "Forbidden", simpleErrAdapter.toJson(SimpleErrorDto("Remote download disabled")), keepAlive)
            return keepAlive
        }
        if (!verifyPin(settings, queryParams)) {
            writeJson(output, 401, "Unauthorized", simpleErrAdapter.toJson(SimpleErrorDto("Invalid PIN")), keepAlive)
            return keepAlive
        }

        val rawPath = queryParams["path"].orEmpty().trim().trimStart('/')
        val storageRoot = Environment.getExternalStorageDirectory()
        val file = resolveSafeStorageFile(storageRoot, rawPath)
        if (file == null || !file.exists() || !file.isFile || !file.canRead()) {
            writeJson(output, 404, "Not Found", simpleErrAdapter.toJson(SimpleErrorDto("File not found")), keepAlive)
            return keepAlive
        }

        val totalSize = file.length()
        val mime = guessMimeType(file.name)
        val rangeHeader = headers["range"]
        var rangeStart = 0L
        var rangeEnd = (totalSize - 1L).coerceAtLeast(0L)
        var isPartial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true) && totalSize > 0L) {
            val spec = rangeHeader.substringAfter('=').substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startStr = spec.substring(0, dash).trim()
                val endStr = spec.substring(dash + 1).trim()
                val parsedStart = startStr.toLongOrNull()
                val parsedEnd = endStr.toLongOrNull()
                if (parsedStart != null) {
                    rangeStart = parsedStart.coerceIn(0L, totalSize - 1L)
                    rangeEnd = (parsedEnd ?: (totalSize - 1L)).coerceIn(rangeStart, totalSize - 1L)
                    isPartial = true
                } else if (parsedEnd != null && parsedEnd > 0L) {
                    rangeStart = (totalSize - parsedEnd).coerceAtLeast(0L)
                    rangeEnd = totalSize - 1L
                    isPartial = true
                }
            }
        }

        val contentLength = if (totalSize == 0L) 0L else (rangeEnd - rangeStart + 1L)
        val safeFilename = file.name.replace("\"", "_")
        val header = buildString {
            if (isPartial) {
                append("HTTP/1.1 206 Partial Content\r\n")
                append("Content-Range: bytes ").append(rangeStart).append('-').append(rangeEnd)
                    .append('/').append(totalSize).append("\r\n")
            } else {
                append("HTTP/1.1 200 OK\r\n")
            }
            append("Content-Type: ").append(mime).append("\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: ").append(contentLength).append("\r\n")
            append("Content-Disposition: inline; filename=\"").append(safeFilename).append("\"\r\n")
            if (keepAlive) {
                append("Connection: keep-alive\r\n\r\n")
            } else {
                append("Connection: close\r\n\r\n")
            }
        }
        output.write(header.toByteArray(Charsets.US_ASCII))

        if (contentLength > 0L) {
            val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(rangeStart)
                var remaining = contentLength
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = raf.read(buf, 0, toRead)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    remaining -= n
                }
            }
        }
        output.flush()
        return keepAlive
    }

    private fun verifyPin(settings: AppSettings, queryParams: Map<String, String>): Boolean {
        val required = settings.pin.trim()
        if (required.isEmpty()) return true
        return queryParams["pin"]?.trim().orEmpty() == required
    }

    private fun resolveSafeStorageFile(root: File, relativePath: String): File? {
        val clean = NetworkUtils.sanitizeRelativePath(relativePath) ?: return null
        return runCatching {
            val rootCanonical = root.canonicalPath
            val candidate = File(root, clean).canonicalFile
            if (candidate.path == rootCanonical || candidate.path.startsWith("$rootCanonical/")) {
                candidate
            } else {
                null
            }
        }.getOrNull()
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: when (ext) {
                "apk" -> "application/vnd.android.package-archive"
                "mkv" -> "video/x-matroska"
                "mp4" -> "video/mp4"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "pdf" -> "application/pdf"
                "zip" -> "application/zip"
                "tar" -> "application/x-tar"
                "txt", "log", "md" -> "text/plain"
                else -> "application/octet-stream"
            }
    }
}

/**
 * Decodes an HTTP/1.1 `Transfer-Encoding: chunked` body lazily as a standard [InputStream],
 * enabling zero-temp-disk streaming of batched small files over a single persistent socket.
 */
internal class HttpChunkedInputStream(
    private val raw: InputStream,
    private val readAsciiLine: (InputStream) -> String?
) : InputStream() {
    private var chunkRemaining: Long = 0L
    private var eof: Boolean = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n <= 0) -1 else (one[0].toInt() and 0xFF)
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (eof || len <= 0) return -1
        if (chunkRemaining <= 0L) {
            if (!advanceNextChunk()) return -1
        }
        val toRead = minOf(len.toLong(), chunkRemaining).toInt()
        val n = raw.read(b, off, toRead)
        if (n <= 0) {
            eof = true
            return -1
        }
        chunkRemaining -= n
        if (chunkRemaining == 0L) {
            // consume trailing CRLF after chunk payload
            readAsciiLine(raw)
        }
        return n
    }

    private fun advanceNextChunk(): Boolean {
        val sizeLine = readAsciiLine(raw)?.trim()
        if (sizeLine.isNullOrEmpty()) {
            eof = true
            return false
        }
        val size = sizeLine.substringBefore(';').trim().toLongOrNull(16) ?: 0L
        if (size <= 0L) {
            // consume optional trailers until blank line
            while (true) {
                val trailer = readAsciiLine(raw) ?: break
                if (trailer.isEmpty()) break
            }
            eof = true
            return false
        }
        chunkRemaining = size
        return true
    }
}

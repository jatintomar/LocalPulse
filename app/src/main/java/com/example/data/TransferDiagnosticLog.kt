package com.example.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticLogEntry(
    val timestampMs: Long,
    val category: String,
    val message: String,
    val isError: Boolean = false
) {
    fun formatLine(): String {
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val lvl = if (isError) "ERR" else "INF"
        return "[${fmt.format(Date(timestampMs))}] [$lvl/$category] $message"
    }
}

/**
 * Thread-safe diagnostic transfer logger storing an in-memory ring buffer (400 events)
 * and a rolling local log file for troubleshooting multipath weights, delta block savings,
 * root FUSE bypass, permissions/AppOps restores, and transfer retries.
 */
object TransferDiagnosticLog {
    private const val MAX_MEMORY_ENTRIES = 400
    private const val MAX_DISK_BYTES = 256L * 1024L

    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticLogEntry>(MAX_MEMORY_ENTRIES + 8)
    private var logFile: File? = null

    private val _entries = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticLogEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            val f = File(context.applicationContext.filesDir, "localpulse_diagnostic.log")
            logFile = f
            if (buffer.isEmpty() && f.exists()) {
                runCatching {
                    val lines = f.readLines().takeLast(120)
                    val now = System.currentTimeMillis()
                    lines.forEach { line ->
                        if (line.isNotBlank()) {
                            buffer.addLast(
                                DiagnosticLogEntry(
                                    timestampMs = now,
                                    category = "LOG",
                                    message = line,
                                    isError = line.contains("[ERR/")
                                )
                            )
                        }
                    }
                    _entries.value = buffer.toList()
                }
            }
        }
    }

    fun log(category: String, message: String, isError: Boolean = false) {
        val entry = DiagnosticLogEntry(
            timestampMs = System.currentTimeMillis(),
            category = category.uppercase(Locale.US),
            message = message,
            isError = isError
        )
        val snapshot: List<DiagnosticLogEntry>
        val targetFile: File?
        synchronized(lock) {
            if (buffer.size >= MAX_MEMORY_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            snapshot = buffer.toList()
            targetFile = logFile
        }
        _entries.value = snapshot

        if (targetFile != null) {
            runCatching {
                synchronized(lock) {
                    if (targetFile.exists() && targetFile.length() > MAX_DISK_BYTES) {
                        val tail = targetFile.readLines().takeLast(200).joinToString("\n") + "\n"
                        targetFile.writeText(tail)
                    }
                    targetFile.appendText(entry.formatLine() + "\n")
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            runCatching { logFile?.writeText("") }
        }
        _entries.value = emptyList()
    }

    fun buildExportText(headerInfo: String = ""): String {
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val items = synchronized(lock) { buffer.toList() }
        return buildString {
            appendLine("=== LocalPulse Diagnostic Transfer Log ===")
            appendLine("Generated: $nowStr")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
            if (headerInfo.isNotBlank()) {
                appendLine(headerInfo)
            }
            appendLine("Entries: ${items.size}")
            appendLine("------------------------------------------")
            if (items.isEmpty()) {
                appendLine("(No diagnostic events recorded yet)")
            } else {
                items.forEach { appendLine(it.formatLine()) }
            }
        }
    }

    /**
     * Exports the diagnostic log to `Downloads/LocalPulse/localpulse_log_<timestamp>.txt`
     * and returns `(savedDisplayPath, shareableUri)`.
     */
    @Suppress("DEPRECATION")
    fun exportToDownloads(context: Context, headerInfo: String = ""): Pair<String?, Uri?> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "localpulse_diagnostic_$stamp.txt"
        val content = buildExportText(headerInfo)
        val bytes = content.toByteArray(Charsets.UTF_8)

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LocalPulse")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@runCatching null to null
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                "Downloads/LocalPulse/$fileName" to uri
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "LocalPulse"
                ).apply { mkdirs() }
                val outFile = File(dir, fileName)
                outFile.writeBytes(bytes)
                outFile.absolutePath to Uri.fromFile(outFile)
            }
        }.getOrDefault(null to null)
    }
}

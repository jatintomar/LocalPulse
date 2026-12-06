package com.example.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.model.ActiveTransferSession
import com.example.model.CompletedTransferRecord
import com.example.model.FileTransferStatus
import com.example.network.NetworkUtils
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ReceiptFormat(
    val ext: String,
    val mimeType: String,
    val label: String
) {
    TXT("txt", "text/plain", "Summary (.txt)"),
    JSON("json", "application/json", "Manifest (.json)")
}

object TransferReceiptExporter {

    private fun isoTime(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return fmt.format(Date(epochMs))
    }

    private fun fileStamp(): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return fmt.format(Date())
    }

    fun buildSessionReceipt(session: ActiveTransferSession, format: ReceiptFormat): String {
        return when (format) {
            ReceiptFormat.TXT -> buildSessionText(session)
            ReceiptFormat.JSON -> buildSessionJson(session)
        }
    }

    fun buildHistoryReceipt(records: List<CompletedTransferRecord>, format: ReceiptFormat): String {
        return when (format) {
            ReceiptFormat.TXT -> buildHistoryText(records)
            ReceiptFormat.JSON -> buildHistoryJson(records)
        }
    }

    private fun buildSessionText(session: ActiveTransferSession): String = buildString {
        val elapsedSec = (session.elapsedMs / 1000L).coerceAtLeast(1L)
        appendLine("====================================================")
        appendLine("LocalPulse Transfer Receipt")
        appendLine("====================================================")
        appendLine("Session ID   : ${session.sessionId}")
        appendLine("Direction    : ${session.direction.name}")
        appendLine("Status       : ${session.status.name}")
        appendLine("Peer         : ${session.peerAlias} (${session.peerProtocol.uppercase()} ${session.peerIp}:${session.peerPort})")
        appendLine("Started      : ${isoTime(session.startedAtMs)}")
        appendLine("Completed    : ${isoTime(session.completedAtMs ?: System.currentTimeMillis())}")
        appendLine("Duration     : ${elapsedSec}s")
        appendLine("Total Data   : ${NetworkUtils.formatBytes(session.transferredBytes)} / ${NetworkUtils.formatBytes(session.totalBytes)}")
        appendLine("Avg Speed    : ${NetworkUtils.formatSpeed(session.averageBytesPerSecond)}")
        if (session.peakBytesPerSecond > 0L) {
            appendLine("Peak Speed   : ${NetworkUtils.formatSpeed(session.peakBytesPerSecond)}")
        }
        appendLine("Files        : ${session.completedCount}/${session.files.size} done | ${session.verifiedCount} SHA-256 verified | ${session.resumedFilesCount} resumed | ${session.skippedCount} skipped")
        if (!session.transportSummary.isNullOrBlank()) {
            appendLine("Transport    : ${session.transportSummary}")
        }
        appendLine("----------------------------------------------------")
        appendLine("FILE MANIFEST (${session.files.size} entries)")
        appendLine("----------------------------------------------------")
        session.files.forEachIndexed { idx, file ->
            val path = file.relativePath?.takeIf { it.isNotBlank() } ?: file.fileName
            val flags = buildList {
                add(file.status.name)
                if (file.verifiedSha256) add("SHA-256 OK")
                if (file.resumedFromBytes > 0L) add("RESUMED@${NetworkUtils.formatBytes(file.resumedFromBytes)}")
            }.joinToString(", ")
            appendLine("${idx + 1}. $path  [${NetworkUtils.formatBytes(file.size)}]  ($flags)")
            if (!file.errorMessage.isNullOrBlank()) {
                appendLine("   Error: ${file.errorMessage}")
            }
        }
    }

    private fun buildSessionJson(session: ActiveTransferSession): String = buildString {
        appendLine("{")
        appendLine("  \"app\": \"LocalPulse\",")
        appendLine("  \"receiptType\": \"session\",")
        appendLine("  \"generatedAt\": \"${isoTime(System.currentTimeMillis())}\",")
        appendLine("  \"sessionId\": \"${esc(session.sessionId)}\",")
        appendLine("  \"direction\": \"${session.direction.name}\",")
        appendLine("  \"status\": \"${session.status.name}\",")
        appendLine("  \"peer\": {")
        appendLine("    \"alias\": \"${esc(session.peerAlias)}\",")
        appendLine("    \"ip\": \"${esc(session.peerIp)}\",")
        appendLine("    \"port\": ${session.peerPort},")
        appendLine("    \"protocol\": \"${esc(session.peerProtocol)}\"")
        appendLine("  },")
        appendLine("  \"metrics\": {")
        appendLine("    \"startedAtMs\": ${session.startedAtMs},")
        appendLine("    \"completedAtMs\": ${session.completedAtMs ?: System.currentTimeMillis()},")
        appendLine("    \"elapsedMs\": ${session.elapsedMs},")
        appendLine("    \"totalBytes\": ${session.totalBytes},")
        appendLine("    \"transferredBytes\": ${session.transferredBytes},")
        appendLine("    \"averageBytesPerSecond\": ${session.averageBytesPerSecond},")
        appendLine("    \"peakBytesPerSecond\": ${session.peakBytesPerSecond},")
        appendLine("    \"completedCount\": ${session.completedCount},")
        appendLine("    \"verifiedSha256Count\": ${session.verifiedCount},")
        appendLine("    \"resumedCount\": ${session.resumedFilesCount},")
        appendLine("    \"skippedCount\": ${session.skippedCount}")
        appendLine("  },")
        appendLine("  \"files\": [")
        session.files.forEachIndexed { idx, f ->
            val comma = if (idx < session.files.lastIndex) "," else ""
            appendLine("    {")
            appendLine("      \"fileName\": \"${esc(f.fileName)}\",")
            appendLine("      \"relativePath\": ${jsonNullable(f.relativePath)},")
            appendLine("      \"sizeBytes\": ${f.size},")
            appendLine("      \"transferredBytes\": ${f.bytesTransferred},")
            appendLine("      \"resumedFromBytes\": ${f.resumedFromBytes},")
            appendLine("      \"status\": \"${f.status.name}\",")
            appendLine("      \"verifiedSha256\": ${f.verifiedSha256},")
            appendLine("      \"savedLocation\": ${jsonNullable(f.savedLocation)},")
            appendLine("      \"error\": ${jsonNullable(f.errorMessage)}")
            appendLine("    }$comma")
        }
        appendLine("  ]")
        appendLine("}")
    }

    private fun buildHistoryText(records: List<CompletedTransferRecord>): String = buildString {
        val totalBytes = records.filter { !it.failed }.sumOf { it.size.coerceAtLeast(0L) }
        val verifiedCount = records.count { it.verifiedSha256 && !it.failed }
        val failedCount = records.count { it.failed }
        val deltaSaved = records.sumOf { it.deltaBytesSaved.coerceAtLeast(0L) }

        appendLine("====================================================")
        appendLine("LocalPulse Transfer History Manifest")
        appendLine("====================================================")
        appendLine("Exported     : ${isoTime(System.currentTimeMillis())}")
        appendLine("Entries      : ${records.size} total | ${records.size - failedCount} succeeded | $failedCount failed")
        appendLine("Total Moved  : ${NetworkUtils.formatBytes(totalBytes)}")
        appendLine("SHA-256 OK   : $verifiedCount file(s)")
        if (deltaSaved > 0L) {
            appendLine("Delta Saved  : ${NetworkUtils.formatBytes(deltaSaved)}")
        }
        appendLine("----------------------------------------------------")
        records.forEachIndexed { idx, rec ->
            val path = rec.relativePath?.takeIf { it.isNotBlank() } ?: rec.fileName
            val status = when {
                rec.failed -> "FAILED"
                rec.verifiedSha256 -> "SHA-256 VERIFIED"
                else -> "COMPLETED"
            }
            appendLine("${idx + 1}. [${rec.direction}] $path (${NetworkUtils.formatBytes(rec.size)}) • ${rec.peerAlias} • ${isoTime(rec.completedAtEpochMs)} • $status")
            if (!rec.errorMessage.isNullOrBlank()) {
                appendLine("   Error: ${rec.errorMessage}")
            }
        }
    }

    private fun buildHistoryJson(records: List<CompletedTransferRecord>): String = buildString {
        val totalBytes = records.filter { !it.failed }.sumOf { it.size.coerceAtLeast(0L) }
        val verifiedCount = records.count { it.verifiedSha256 && !it.failed }
        val failedCount = records.count { it.failed }
        val deltaSaved = records.sumOf { it.deltaBytesSaved.coerceAtLeast(0L) }

        appendLine("{")
        appendLine("  \"app\": \"LocalPulse\",")
        appendLine("  \"receiptType\": \"history\",")
        appendLine("  \"generatedAt\": \"${isoTime(System.currentTimeMillis())}\",")
        appendLine("  \"summary\": {")
        appendLine("    \"totalEntries\": ${records.size},")
        appendLine("    \"succeededCount\": ${records.size - failedCount},")
        appendLine("    \"failedCount\": $failedCount,")
        appendLine("    \"verifiedSha256Count\": $verifiedCount,")
        appendLine("    \"totalBytesMoved\": $totalBytes,")
        appendLine("    \"deltaBytesSaved\": $deltaSaved")
        appendLine("  },")
        appendLine("  \"records\": [")
        records.forEachIndexed { idx, rec ->
            val comma = if (idx < records.lastIndex) "," else ""
            appendLine("    {")
            appendLine("      \"id\": \"${esc(rec.id)}\",")
            appendLine("      \"direction\": \"${esc(rec.direction)}\",")
            appendLine("      \"fileName\": \"${esc(rec.fileName)}\",")
            appendLine("      \"relativePath\": ${jsonNullable(rec.relativePath)},")
            appendLine("      \"sizeBytes\": ${rec.size},")
            appendLine("      \"peerAlias\": \"${esc(rec.peerAlias)}\",")
            appendLine("      \"peerIp\": ${jsonNullable(rec.peerIp)},")
            appendLine("      \"verifiedSha256\": ${rec.verifiedSha256},")
            appendLine("      \"resumedFromBytes\": ${rec.resumedFromBytes},")
            appendLine("      \"deltaBytesSaved\": ${rec.deltaBytesSaved},")
            appendLine("      \"failed\": ${rec.failed},")
            appendLine("      \"error\": ${jsonNullable(rec.errorMessage)},")
            appendLine("      \"completedAtEpochMs\": ${rec.completedAtEpochMs}")
            appendLine("    }$comma")
        }
        appendLine("  ]")
        appendLine("}")
    }

    fun saveToDownloads(
        context: Context,
        baseName: String,
        format: ReceiptFormat,
        content: String
    ): Result<String> = runCatching {
        val cleanBase = baseName.replace(Regex("[^A-Za-z0-9_-]"), "_").take(32).ifBlank { "LocalPulse_Receipt" }
        val fileName = "${cleanBase}_${fileStamp()}.${format.ext}"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, format.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LocalPulse/Receipts")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create receipt in Downloads")
            resolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: throw IllegalStateException("Could not open receipt output stream")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Downloads/LocalPulse/Receipts/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "LocalPulse/Receipts"
            )
            dir.mkdirs()
            val outFile = File(dir, fileName)
            outFile.writeText(content, Charsets.UTF_8)
            outFile.absolutePath
        }
    }

    fun createShareIntent(
        context: Context,
        baseName: String,
        format: ReceiptFormat,
        content: String
    ): Intent {
        val receiptsDir = File(context.cacheDir, "receipts").apply { mkdirs() }
        val cleanBase = baseName.replace(Regex("[^A-Za-z0-9_-]"), "_").take(32).ifBlank { "LocalPulse_Receipt" }
        val file = File(receiptsDir, "${cleanBase}_${fileStamp()}.${format.ext}")
        file.writeText(content, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "LocalPulse Transfer Receipt (${file.name})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun esc(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
    }

    private fun jsonNullable(value: String?): String {
        return if (value == null) "null" else "\"${esc(value)}\""
    }
}

package com.example.model

import com.squareup.moshi.JsonClass

enum class ThemeMode {
    SYSTEM, LIGHT, DARK
}

enum class ColorPalettePreset(
    val displayName: String,
    val subtitle: String,
    val isLightOnly: Boolean = false
) {
    CYBER_MINT("Cyber Slate & Mint", "Deep teal-slate dark · mint pulse"),
    OBSIDIAN_COBALT("Obsidian & Cobalt", "Charcoal dark · electric cobalt"),
    CRISP_LIGHT("Crisp Light", "Daylight neutral · deep teal accent", isLightOnly = true),
    NORDIC_GLACIER("Nordic Glacier & Emerald", "Calm arctic dark · emerald & sky blue"),
    CARBON_COPPER("Carbon & Copper Pulse", "Industrial charcoal · teal & copper"),
    WARM_PAPER("Warm Paper & Slate Teal", "Soft daylight · deep teal & royal blue", isLightOnly = true)
}

enum class SaveLocationMode {
    DOWNLOADS_ROOT,
    DOWNLOADS_LOCALPULSE,
    CUSTOM_SAF
}

enum class ConflictPolicy(val label: String, val shortLabel: String) {
    SKIP_IDENTICAL("Skip identical files (Delta Sync)", "Skip identical"),
    OVERWRITE_IF_NEWER("Overwrite only if newer", "Overwrite newer"),
    KEEP_BOTH("Keep both (rename duplicates)", "Keep both")
}

enum class TransferDirection {
    SEND, RECEIVE
}

enum class FileTransferStatus {
    QUEUED,
    HASHING,
    TRANSFERRING,
    PAUSED,
    RETRYING,
    FINALIZING,
    COMPLETED,
    SKIPPED_COMPLETED,
    FAILED,
    CANCELLED
}

enum class SessionStatus {
    PREPARING,
    WAITING_APPROVAL,
    ACTIVE,
    PAUSED,
    RETRYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

/**
 * LocalSend v2 compatible device announcement / info payload.
 */
@JsonClass(generateAdapter = true)
data class DeviceInfoDto(
    val alias: String,
    val version: String = "2.1",
    val deviceModel: String? = null,
    val deviceType: String = "mobile",
    val fingerprint: String,
    val port: Int = 53317,
    val protocol: String = "http",
    val download: Boolean = false,
    val announce: Boolean? = null,
    val resumableV1: Boolean = true,
    val supportsChunkedUpload: Boolean = true,
    val supportsBatchStream: Boolean = true,
    val supportsRemoteBrowse: Boolean = true,
    val supportsBenchmark: Boolean = true,
    val supportsDeltaBlocks: Boolean = true,
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
    val freeStorageBytes: Long? = null,
    val totalStorageBytes: Long? = null
)

/**
 * LocalSend v2 compatible file descriptor with folder relativePath, quickHash fast-start & resume support.
 */
@JsonClass(generateAdapter = true)
data class FileMetaDto(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String = "application/octet-stream",
    val sha256: String? = null,
    val quickHash: String? = null,
    val preview: String? = null,
    val relativePath: String? = null,
    val lastModified: Long? = null
)

@JsonClass(generateAdapter = true)
data class PrepareUploadRequestDto(
    val info: DeviceInfoDto,
    val files: Map<String, FileMetaDto>,
    val sessionId: String? = null,
    val conflictPolicy: String? = null
)

/**
 * LocalSend v2 response extended with optional byte-level, chunk-level & folder-level resume maps.
 * Fully backward-compatible with standard LocalSend v2 peers (unknown fields are ignored).
 */
@JsonClass(generateAdapter = true)
data class PrepareUploadResponseDto(
    val sessionId: String,
    val files: Map<String, String>,
    val resumeOffsets: Map<String, Long>? = null,
    val completedFiles: List<String>? = null,
    val supportsChunkedUpload: Boolean = false,
    val supportsBatchStream: Boolean = false,
    val supportsDeltaBlocks: Boolean = false,
    val completedChunks: Map<String, List<Int>>? = null,
    val chunkSizeBytes: Long? = null
)

@JsonClass(generateAdapter = true)
data class DeltaManifestResponseDto(
    val available: Boolean,
    val blockSize: Int = 524288,
    val existingSize: Long = 0L,
    val blockHashes: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DeltaApplyResultDto(
    val status: String,
    val copiedBlocks: Int = 0,
    val uploadedBlocks: Int = 0,
    val savedBytes: Long = 0L,
    val verifiedSha256: Boolean = false
)

@JsonClass(generateAdapter = true)
data class OffsetMismatchErrorDto(
    val message: String,
    val receivedBytes: Long,
    val expectedOffset: Long
)

@JsonClass(generateAdapter = true)
data class ResumeStatusResponseDto(
    val sessionId: String,
    val resumeOffsets: Map<String, Long>,
    val completedFiles: List<String>
)

@JsonClass(generateAdapter = true)
data class SimpleErrorDto(
    val message: String
)

/**
 * Sidecar metadata stored next to every `.part` file in app-private staging directory.
 */
@JsonClass(generateAdapter = true)
data class PartialStagingMeta(
    val stagingKey: String,
    val sessionId: String,
    val senderFingerprint: String,
    val senderAlias: String,
    val fileId: String,
    val fileName: String,
    val relativePath: String?,
    val mimeType: String,
    val totalSize: Long,
    val receivedBytes: Long,
    val sha256: String?,
    val quickHash: String? = null,
    val lastModified: Long?,
    val updatedAtEpochMs: Long,
    val chunkSizeBytes: Long? = null,
    val completedChunks: List<Int>? = null
)

@JsonClass(generateAdapter = true)
data class RemoteFileEntryDto(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val size: Long = 0L,
    val lastModified: Long = 0L,
    val mimeType: String = "application/octet-stream",
    val childCount: Int? = null
)

@JsonClass(generateAdapter = true)
data class RemoteBrowseResponseDto(
    val deviceAlias: String,
    val currentPath: String,
    val parentPath: String?,
    val entries: List<RemoteFileEntryDto>
)

@JsonClass(generateAdapter = true)
data class BenchmarkSinkResponseDto(
    val bytesReceived: Long,
    val elapsedMs: Long
)

/**
 * Persisted outbound or inbound transfer session surviving network drops and app restarts.
 */
@JsonClass(generateAdapter = true)
data class PersistedFileEntry(
    val fileId: String,
    val fileName: String,
    val relativePath: String?,
    val mimeType: String,
    val size: Long,
    val bytesTransferred: Long,
    val status: String,
    val uriString: String? = null,
    val textContent: String? = null,
    val sha256: String? = null,
    val quickHash: String? = null,
    val lastModified: Long? = null,
    val savedDestination: String? = null,
    val verifiedSha256: Boolean = false
)

@JsonClass(generateAdapter = true)
data class PersistedSessionRecord(
    val sessionId: String,
    val direction: String,
    val peerAlias: String,
    val peerIp: String,
    val peerPort: Int,
    val peerFingerprint: String,
    val peerProtocol: String = "http",
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val status: String,
    val files: List<PersistedFileEntry>
)

@JsonClass(generateAdapter = true)
data class CompletedTransferRecord(
    val id: String,
    val direction: String,
    val fileName: String,
    val relativePath: String?,
    val size: Long,
    val mimeType: String,
    val peerAlias: String,
    val savedUriOrPath: String?,
    val verifiedSha256: Boolean,
    val resumedFromBytes: Long,
    val completedAtEpochMs: Long,
    val failed: Boolean = false,
    val errorMessage: String? = null,
    val peerIp: String? = null,
    val peerPort: Int? = null,
    val peerFingerprint: String? = null,
    val peerProtocol: String? = null,
    val deltaBytesSaved: Long = 0L
)

@JsonClass(generateAdapter = true)
data class PersistedStoreEnvelope(
    val resumableSessions: List<PersistedSessionRecord> = emptyList(),
    val history: List<CompletedTransferRecord> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CompletedManifestEntry(
    val fileName: String,
    val relativePath: String? = null,
    val size: Long,
    val lastModified: Long? = null,
    val quickHash: String? = null,
    val sha256: String? = null,
    val verifiedSha256: Boolean = false,
    val savedLocation: String? = null,
    val completedAtEpochMs: Long
)

@JsonClass(generateAdapter = true)
data class CompletedManifestStore(
    val entries: List<CompletedManifestEntry> = emptyList()
)

// In-memory UI models

data class DiscoveredDevice(
    val alias: String,
    val ip: String,
    val port: Int,
    val fingerprint: String,
    val deviceModel: String?,
    val deviceType: String,
    val protocol: String = "http",
    val supportsResume: Boolean = true,
    val isManual: Boolean = false,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
    val freeStorageBytes: Long? = null,
    val totalStorageBytes: Long? = null
)

data class SelectedTransferItem(
    val id: String,
    val fileName: String,
    val relativePath: String? = null,
    val size: Long,
    val mimeType: String,
    val uriString: String? = null,
    val textContent: String? = null,
    val lastModified: Long? = null
)

data class FileProgressItem(
    val fileId: String,
    val fileName: String,
    val relativePath: String? = null,
    val size: Long,
    val bytesTransferred: Long = 0L,
    val resumedFromBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val stageLabel: String? = null,
    val status: FileTransferStatus = FileTransferStatus.QUEUED,
    val verifiedSha256: Boolean = false,
    val errorMessage: String? = null,
    val savedLocation: String? = null
)

data class ActiveTransferSession(
    val sessionId: String,
    val direction: TransferDirection,
    val peerAlias: String,
    val peerIp: String,
    val peerPort: Int,
    val peerFingerprint: String,
    val peerProtocol: String = "http",
    val status: SessionStatus,
    val files: List<FileProgressItem>,
    val bytesPerSecond: Long = 0L,
    val retryAttempt: Int = 0,
    val retryDelaySeconds: Int = 0,
    val statusBanner: String? = null,
    val startedAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long? = null,
    val speedHistory: List<Long> = emptyList(),
    val peakBytesPerSecond: Long = 0L,
    val transportSummary: String? = null,
    val primaryLinkSpeedBps: Long = 0L,
    val secondaryLinkSpeedBps: Long = 0L,
    val primaryLinkLabel: String? = null,
    val secondaryLinkLabel: String? = null
) {
    private val nonCancelledFiles: List<FileProgressItem>
        get() {
            val active = files.filter { it.status != FileTransferStatus.CANCELLED }
            return active.ifEmpty { files }
        }

    val totalBytes: Long get() = nonCancelledFiles.sumOf { it.size.coerceAtLeast(0L) }
    val transferredBytes: Long get() = nonCancelledFiles.sumOf {
        when (it.status) {
            FileTransferStatus.COMPLETED, FileTransferStatus.SKIPPED_COMPLETED -> it.size
            else -> it.bytesTransferred.coerceAtMost(it.size)
        }
    }
    val progressFraction: Float get() = if (totalBytes <= 0L) {
        val done = nonCancelledFiles.count {
            it.status == FileTransferStatus.COMPLETED || it.status == FileTransferStatus.SKIPPED_COMPLETED
        }
        if (nonCancelledFiles.isEmpty()) 0f else done.toFloat() / nonCancelledFiles.size.toFloat()
    } else {
        (transferredBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    }
    val completedCount: Int get() = files.count {
        it.status == FileTransferStatus.COMPLETED || it.status == FileTransferStatus.SKIPPED_COMPLETED
    }
    val verifiedCount: Int get() = files.count {
        (it.status == FileTransferStatus.COMPLETED || it.status == FileTransferStatus.SKIPPED_COMPLETED) &&
            it.verifiedSha256
    }
    val cancelledCount: Int get() = files.count { it.status == FileTransferStatus.CANCELLED }
    val activeStreamCount: Int get() = files.count {
        it.status == FileTransferStatus.TRANSFERRING
    }
    val skippedCount: Int get() = files.count { it.status == FileTransferStatus.SKIPPED_COMPLETED }
    val resumedFilesCount: Int get() = files.count {
        it.resumedFromBytes > 0L && it.status != FileTransferStatus.SKIPPED_COMPLETED
    }
    val elapsedMs: Long get() = ((completedAtMs ?: System.currentTimeMillis()) - startedAtMs).coerceAtLeast(1L)
    val averageBytesPerSecond: Long get() = if (transferredBytes <= 0L) 0L else (transferredBytes * 1000L) / elapsedMs
}

data class PendingIncomingRequest(
    val sessionId: String,
    val senderAlias: String,
    val senderIp: String,
    val senderModel: String?,
    val senderFingerprint: String,
    val files: List<FileMetaDto>,
    val resumableFileCount: Int,
    val resumableBytes: Long,
    val alreadyCompletedCount: Int,
    val requiresPin: Boolean,
    val availableStorageBytes: Long = 0L,
    val requiredStorageBytes: Long = 0L,
    val lowStorageWarning: Boolean = false
)

data class AppSettings(
    val alias: String = "Pulse Device",
    val fingerprint: String = "",
    val port: Int = 53317,
    val quickSave: Boolean = false,
    val pin: String = "",
    val saveLocationMode: SaveLocationMode = SaveLocationMode.DOWNLOADS_LOCALPULSE,
    val saveTreeUri: String? = null,
    val saveFolderDisplayName: String = "Downloads/LocalPulse",
    val verifySha256: Boolean = true,
    val autoRetryBackoff: Boolean = true,
    val httpsEnabled: Boolean = false,
    val maxParallelStreams: Int = 3,
    val rootTurboEnabled: Boolean = false,
    val useRootInNormalMode: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val colorPalette: ColorPalettePreset = ColorPalettePreset.CYBER_MINT,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.SKIP_IDENTICAL,
    val chunkedLargeFilesEnabled: Boolean = true,
    val smallFileBatchEnabled: Boolean = true,
    val dualPathMultipathEnabled: Boolean = true,
    val allowRemoteBrowse: Boolean = true,
    val trustedFingerprints: Set<String> = emptySet(),
    val thermalGuardEnabled: Boolean = true,
    val thermalPauseTempC: Int = 43,
    val excludeRulesEnabled: Boolean = true,
    val excludePatterns: String = ".thumbnails, Cache, cache, code_cache, *.tmp, *.part, *.log, .DS_Store, Thumbs.db"
)

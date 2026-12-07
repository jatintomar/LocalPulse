package com.example.root

import android.content.Context
import android.media.MediaScannerConnection
import android.os.SystemClock
import android.util.Base64
import com.example.network.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class ExternalUsbDrive(
    val id: String,
    val label: String,
    val mountPath: String,
    val fsType: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val isFat32: Boolean,
    val blockDevice: String = "",
    val publicVolumeId: String? = null
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
    val usedFraction: Float
        get() = if (totalBytes > 0L) (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
}

data class UsbSnapshotStorageEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

data class ExternalBackupSnapshot(
    val id: String,
    val name: String,
    val deviceName: String,
    val snapshotPath: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val totalBytes: Long,
    val storageEntries: List<UsbSnapshotStorageEntry> = emptyList(),
    val hasWhatsAppMedia: Boolean = false,
    val whatsAppMediaBytes: Long = 0L,
    val hasAndroidData: Boolean = false,
    val androidDataBytes: Long = 0L,
    val apps: List<AppSsaidBackupRecord> = emptyList()
)

data class ExternalUsbCloneOptions(
    val snapshotName: String = "",
    val includeInternalStorage: Boolean = true,
    val selectedStoragePaths: List<String> = emptyList(),
    val includeAndroidDataAndObb: Boolean = false,
    val includeWhatsAppFull: Boolean = true,
    val selectedApps: List<InstalledAppSsaidInfo> = emptyList(),
    val appBackupOptions: AppSsaidBackupOptions = AppSsaidBackupOptions(compressArchives = false),
    val skipExistingDeltaSync: Boolean = true
) {
    val hasAnythingSelected: Boolean
        get() = includeInternalStorage ||
            selectedStoragePaths.isNotEmpty() ||
            includeAndroidDataAndObb ||
            includeWhatsAppFull ||
            selectedApps.isNotEmpty()
}

data class ExternalUsbRestoreSelection(
    val snapshotPath: String,
    val snapshotName: String,
    val selectedStorageNames: List<String> = emptyList(),
    val restoreAndroidDataAndObb: Boolean = false,
    val restoreWhatsAppMedia: Boolean = false,
    val selectedApps: List<AppSsaidBackupRecord> = emptyList(),
    val appRestoreOptions: AppSsaidRestoreOptions = AppSsaidRestoreOptions(),
    val skipExistingDeltaSync: Boolean = true
) {
    val hasAnythingSelected: Boolean
        get() = selectedStorageNames.isNotEmpty() ||
            restoreAndroidDataAndObb ||
            restoreWhatsAppMedia ||
            selectedApps.isNotEmpty()
}

data class ExternalUsbTransferState(
    val isRunning: Boolean = false,
    val isRestoring: Boolean = false,
    val driveLabel: String = "",
    val phaseLabel: String = "",
    val currentItemLabel: String = "",
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val completedItems: Int = 0,
    val totalItems: Int = 0,
    val skippedFilesCount: Int = 0,
    val skippedBytesSaved: Long = 0L,
    val ssaidModifiedRequiresReboot: Boolean = false,
    val recentLogs: List<String> = emptyList(),
    val lastSummary: String? = null,
    val lastError: String? = null
) {
    val progressFraction: Float
        get() = when {
            totalBytes > 0L -> (bytesTransferred.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            totalItems > 0 -> (completedItems.toFloat() / totalItems.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Root-powered Zero-FUSE External USB SSD / Pendrive Backup & Selective Restore Engine.
 *
 * Operates directly on `/mnt/media_rw/<UUID>` (bypassing Android FUSE/SAF overhead) so USB 3.2
 * SSDs and pendrives achieve full native sequential and small-file speeds with Delta Sync,
 * whole-device cloning, per-app + SSAID backup, and selective restore on any rooted phone.
 */
class ExternalUsbBackupEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootManager: RootTurboManager,
    private val appBackupManager: RootAppSsaidBackupManager
) {
    companion object {
        const val BACKUPS_FOLDER_NAME = "LocalPulse_Backups"
        private const val SMALL_FILE_BATCH_LIMIT_BYTES = 16L * 1024L * 1024L
        private const val BATCH_MAX_FILES = 650
        private const val BATCH_MAX_BYTES = 96L * 1024L * 1024L
        private const val LARGE_COPY_BUF_BYTES = 4 * 1024 * 1024
        private val EXCLUDED_INTERNAL_TOP_DIRS = setOf("Android", "LocalPulse", ".thumbnails", ".Trash", ".recycle")
    }

    private val _state = MutableStateFlow(ExternalUsbTransferState())
    val state: StateFlow<ExternalUsbTransferState> = _state.asStateFlow()

    private var activeJob: Job? = null
    @Volatile
    private var cancelled = false

    private fun appendLog(line: String, phase: String? = null) {
        _state.update { cur ->
            cur.copy(
                phaseLabel = phase ?: cur.phaseLabel,
                currentItemLabel = line,
                recentLogs = (cur.recentLogs + line).takeLast(40)
            )
        }
    }

    /**
     * Detects all mounted external USB OTG SSDs, pendrives, and removable SD drives directly
     * via `/proc/mounts` + `sm list-volumes public` + `df -Pk`, preferring Zero-FUSE `/mnt/media_rw/<UUID>`.
     */
    suspend fun detectConnectedUsbDrives(): List<ExternalUsbDrive> = withContext(Dispatchers.IO) {
        val script = """
            sm list-volumes public 2>/dev/null | while read -r line; do
                echo "SM|${'$'}line"
            done
            grep -E ' /mnt/media_rw/| /storage/[0-9A-Za-z._-]+ ' /proc/mounts 2>/dev/null | while read -r dev mnt fstype rest; do
                case "${'$'}mnt" in
                    /storage/emulated*|/storage/self*|/mnt/media_rw/emulated*) continue ;;
                esac
                [ -d "${'$'}mnt" ] || continue
                DF_LINE=${'$'}(df -Pk "${'$'}mnt" 2>/dev/null | tail -n 1)
                TOT_KB=${'$'}(echo "${'$'}DF_LINE" | awk '{print $2}')
                FREE_KB=${'$'}(echo "${'$'}DF_LINE" | awk '{print $4}')
                echo "MNT|${'$'}dev|${'$'}mnt|${'$'}fstype|${'$'}{TOT_KB:-0}|${'$'}{FREE_KB:-0}"
            done
        """.trimIndent()

        val res = rootManager.runRootCommand(script, timeoutSeconds = 12)
        if (res.stdout.isBlank()) return@withContext emptyList()

        // Map UUID -> publicVolumeId (e.g. public:8,1) from `sm list-volumes public`
        val uuidToVolId = mutableMapOf<String, String>()
        res.stdout.lineSequence().filter { it.startsWith("SM|") }.forEach { line ->
            val parts = line.removePrefix("SM|").trim().split(Regex("\\s+"))
            // Format: public:8,1 mounted 1234-ABCD
            if (parts.size >= 3 && parts[1] == "mounted") {
                uuidToVolId[parts[2].uppercase(Locale.US)] = parts[0]
            }
        }

        val byId = LinkedHashMap<String, ExternalUsbDrive>()
        res.stdout.lineSequence().filter { it.startsWith("MNT|") }.forEach { line ->
            val parts = line.split('|')
            if (parts.size < 6) return@forEach
            val blockDev = parts[1].trim()
            val mnt = parts[2].trim().trimEnd('/')
            val fs = parts[3].trim().lowercase(Locale.US)
            val totalBytes = (parts[4].trim().toLongOrNull() ?: 0L) * 1024L
            val freeBytes = (parts[5].trim().toLongOrNull() ?: 0L) * 1024L
            if (totalBytes <= 0L) return@forEach

            val uuid = mnt.substringAfterLast('/')
            if (uuid.isBlank() || uuid == "emulated" || uuid == "self") return@forEach

            val isDirectZeroFuse = mnt.startsWith("/mnt/media_rw/")
            val isFat32 = fs == "vfat" || fs == "msdos" || fs == "fat32"
            val fsPretty = when {
                fs.contains("exfat") -> "exFAT"
                isFat32 -> "FAT32"
                fs.contains("ext4") -> "ext4"
                fs.contains("ntfs") || fs == "fuseblk" -> "NTFS"
                fs.contains("f2fs") -> "F2FS"
                else -> fs.uppercase(Locale.US)
            }
            val label = "USB Drive $uuid ($fsPretty)"
            val candidate = ExternalUsbDrive(
                id = uuid.uppercase(Locale.US),
                label = label,
                mountPath = mnt,
                fsType = fsPretty,
                totalBytes = totalBytes,
                freeBytes = freeBytes,
                isFat32 = isFat32,
                blockDevice = blockDev,
                publicVolumeId = uuidToVolId[uuid.uppercase(Locale.US)]
            )
            val existing = byId[candidate.id]
            // Prefer direct Zero-FUSE /mnt/media_rw/<UUID> over FUSE /storage/<UUID>
            if (existing == null || (isDirectZeroFuse && !existing.mountPath.startsWith("/mnt/media_rw/"))) {
                byId[candidate.id] = candidate
            }
        }

        byId.values.toList()
    }

    /**
     * Flushes all kernel buffers (`sync`) and safely unmounts the external USB drive.
     */
    suspend fun safeEjectDrive(drive: ExternalUsbDrive): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val mntQ = rootManager.shellQuote(drive.mountPath)
        val volCmd = drive.publicVolumeId?.let { volId ->
            "sm unmount ${rootManager.shellQuote(volId)} 2>/dev/null || "
        } ?: ""
        val script = """
            sync
            ${volCmd}umount $mntQ 2>/dev/null || umount -l $mntQ 2>/dev/null || true
            if grep -Fq " ${drive.mountPath} " /proc/mounts 2>/dev/null; then
                echo "EJECT_BUSY"
            else
                echo "EJECT_OK"
            fi
        """.trimIndent()
        val res = rootManager.runRootCommand(script, timeoutSeconds = 20)
        if (res.stdout.contains("EJECT_OK")) {
            true to "Safely ejected ${drive.label} — you can unplug it now"
        } else {
            false to "Drive is busy — wait a moment after flushing and try Eject again"
        }
    }

    /**
     * Lists all LocalPulse snapshots stored under `<drive.mountPath>/LocalPulse_Backups/`,
     * including their top-level storage folders/files, WhatsApp Media, Android/data, and backed-up apps.
     */
    suspend fun scanSnapshotsOnDrive(drive: ExternalUsbDrive): List<ExternalBackupSnapshot> = withContext(Dispatchers.IO) {
        val baseDir = "${drive.mountPath.trimEnd('/')}/$BACKUPS_FOLDER_NAME"
        val baseQ = rootManager.shellQuote(baseDir)

        val script = """
            [ -d $baseQ ] || exit 0
            for snap in $baseQ/*; do
                [ -d "${'$'}snap" ] || continue
                NAME=${'$'}(basename "${'$'}snap")
                TOT_KB=${'$'}(du -sk "${'$'}snap" 2>/dev/null | awk '{print $1}')
                META_B64=""
                if [ -f "${'$'}snap/snapshot.json" ]; then
                    META_B64=${'$'}(base64 "${'$'}snap/snapshot.json" 2>/dev/null | tr -d '\n\r')
                fi
                WA_KB=0
                if [ -d "${'$'}snap/whatsapp_media" ] && [ -n "${'$'}(ls -A "${'$'}snap/whatsapp_media" 2>/dev/null)" ]; then
                    WA_KB=${'$'}(du -sk "${'$'}snap/whatsapp_media" 2>/dev/null | awk '{print $1}')
                fi
                if [ -d "${'$'}snap/whatsapp_business_media" ] && [ -n "${'$'}(ls -A "${'$'}snap/whatsapp_business_media" 2>/dev/null)" ]; then
                    WAB_KB=${'$'}(du -sk "${'$'}snap/whatsapp_business_media" 2>/dev/null | awk '{print $1}')
                    WA_KB=${'$'}((${'$'}{WA_KB:-0} + ${'$'}{WAB_KB:-0}))
                fi
                AD_KB=0
                if [ -d "${'$'}snap/android_data" ] && [ -n "${'$'}(ls -A "${'$'}snap/android_data" 2>/dev/null)" ]; then
                    AD_KB=${'$'}(du -sk "${'$'}snap/android_data" 2>/dev/null | awk '{print $1}')
                fi
                echo "SNAP|${'$'}NAME|${'$'}snap|${'$'}{TOT_KB:-0}|${'$'}{WA_KB:-0}|${'$'}{AD_KB:-0}|${'$'}META_B64"
                if [ -d "${'$'}snap/storage" ]; then
                    for item in "${'$'}snap/storage"/*; do
                        [ -e "${'$'}item" ] || continue
                        INAME=${'$'}(basename "${'$'}item")
                        ISDIR=${'$'}([ -d "${'$'}item" ] && echo 1 || echo 0)
                        IKB=${'$'}(du -sk "${'$'}item" 2>/dev/null | awk '{print $1}')
                        echo "STG|${'$'}NAME|${'$'}INAME|${'$'}ISDIR|${'$'}{IKB:-0}"
                    done
                fi
            done
        """.trimIndent()

        val res = rootManager.runRootCommand(script, timeoutSeconds = 30)
        if (res.stdout.isBlank()) return@withContext emptyList()

        data class RawSnap(
            val name: String,
            val path: String,
            val totalBytes: Long,
            val waBytes: Long,
            val adBytes: Long,
            val metaB64: String
        )

        val rawSnaps = mutableListOf<RawSnap>()
        val storageBySnap = mutableMapOf<String, MutableList<UsbSnapshotStorageEntry>>()

        res.stdout.lineSequence().forEach { line ->
            when {
                line.startsWith("SNAP|") -> {
                    val p = line.split('|', limit = 7)
                    if (p.size >= 7) {
                        rawSnaps.add(
                            RawSnap(
                                name = p[1].trim(),
                                path = p[2].trim(),
                                totalBytes = (p[3].trim().toLongOrNull() ?: 0L) * 1024L,
                                waBytes = (p[4].trim().toLongOrNull() ?: 0L) * 1024L,
                                adBytes = (p[5].trim().toLongOrNull() ?: 0L) * 1024L,
                                metaB64 = p[6].trim()
                            )
                        )
                    }
                }
                line.startsWith("STG|") -> {
                    val p = line.split('|', limit = 5)
                    if (p.size >= 5) {
                        val snapName = p[1].trim()
                        val itemName = p[2].trim()
                        val isDir = p[3].trim() == "1"
                        val szBytes = (p[4].trim().toLongOrNull() ?: 0L) * 1024L
                        if (itemName.isNotBlank()) {
                            storageBySnap.getOrPut(snapName) { mutableListOf() }.add(
                                UsbSnapshotStorageEntry(
                                    name = itemName,
                                    relativePath = itemName,
                                    isDirectory = isDir,
                                    sizeBytes = szBytes
                                )
                            )
                        }
                    }
                }
            }
        }

        val snapshots = mutableListOf<ExternalBackupSnapshot>()
        for (raw in rawSnaps) {
            var deviceName = raw.name
            var createdAt = 0L
            var updatedAt = 0L
            if (raw.metaB64.isNotEmpty()) {
                runCatching {
                    val jsonStr = String(Base64.decode(raw.metaB64, Base64.DEFAULT), Charsets.UTF_8)
                    val obj = JSONObject(jsonStr)
                    obj.optString("deviceName").takeIf { it.isNotBlank() }?.let { deviceName = it }
                    createdAt = obj.optLong("createdAtMs", 0L)
                    updatedAt = obj.optLong("updatedAtMs", createdAt)
                }
            }
            val apps = appBackupManager.listBackupsInDirectory("${raw.path}/apps")
            val storageEntries = storageBySnap[raw.name].orEmpty().sortedByDescending { it.sizeBytes }
            snapshots.add(
                ExternalBackupSnapshot(
                    id = raw.path,
                    name = raw.name,
                    deviceName = deviceName,
                    snapshotPath = raw.path,
                    createdAtMs = createdAt,
                    updatedAtMs = updatedAt,
                    totalBytes = raw.totalBytes,
                    storageEntries = storageEntries,
                    hasWhatsAppMedia = raw.waBytes > 0L,
                    whatsAppMediaBytes = raw.waBytes,
                    hasAndroidData = raw.adBytes > 0L,
                    androidDataBytes = raw.adBytes,
                    apps = apps
                )
            )
        }

        snapshots.sortedByDescending { it.updatedAtMs }
    }

    /**
     * Clones / backs up selected device storage, WhatsApp, Android/data+OBB, and selected apps
     * (APKs + `/data/data` + external data + SSAID) directly to the connected External USB SSD/Pendrive
     * using parallel Zero-FUSE workers and incremental Delta Sync.
     */
    fun startBackupToUsb(
        drive: ExternalUsbDrive,
        deviceName: String,
        options: ExternalUsbCloneOptions,
        onFinished: (Boolean, String) -> Unit
    ) {
        if (!options.hasAnythingSelected) return
        cancelled = false
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            val safeName = sanitizeSnapshotName(
                options.snapshotName.ifBlank { deviceName.ifBlank { NetworkUtils.getDeviceModel() } }
            )
            val snapshotDir = "${drive.mountPath.trimEnd('/')}/$BACKUPS_FOLDER_NAME/$safeName"
            val snapQ = rootManager.shellQuote(snapshotDir)

            _state.value = ExternalUsbTransferState(
                isRunning = true,
                isRestoring = false,
                driveLabel = drive.label,
                phaseLabel = "Preparing USB SSD Snapshot...",
                currentItemLabel = "Target: $BACKUPS_FOLDER_NAME/$safeName",
                recentLogs = listOf("⚡ Zero-FUSE USB Backup → ${drive.label} ($safeName)")
            )

            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
            tuneUsbBlockDevice(drive)
            val bytesTransferred = AtomicLong(0L)
            val skippedFilesTotal = AtomicInteger(0)
            val skippedBytesTotal = AtomicLong(0L)
            var lastSpeedMarkMs = SystemClock.elapsedRealtime()
            var lastSpeedMarkBytes = 0L

            fun reportBytes(delta: Long) {
                val nowTotal = bytesTransferred.addAndGet(delta)
                val nowMs = SystemClock.elapsedRealtime()
                val dt = nowMs - lastSpeedMarkMs
                if (dt >= 350L) {
                    val bps = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                    lastSpeedMarkMs = nowMs
                    lastSpeedMarkBytes = nowTotal
                    _state.update { it.copy(bytesTransferred = nowTotal, bytesPerSecond = bps) }
                }
            }

            try {
                val mkRes = rootManager.runRootCommand("mkdir -p $snapQ/storage $snapQ/apps && echo MK_OK", timeoutSeconds = 12)
                if (!mkRes.stdout.contains("MK_OK")) {
                    throw IllegalStateException("Cannot write to ${drive.mountPath} — check if drive is read-only or disconnected")
                }

                // 1) Gather all storage copy tasks (Internal Storage / Picked Folders + WhatsApp Media + Android/data & OBB)
                val copyTasks = mutableListOf<CopyDirTask>()

                if (options.selectedStoragePaths.isNotEmpty()) {
                    for (rawPath in options.selectedStoragePaths) {
                        val rootSrc = rootManager.toRootStoragePath(rawPath)
                        val relUnderRoot = rootSrc.removePrefix("/data/media/0/").trimStart('/')
                        val destSub = if (relUnderRoot.isNotEmpty() && !relUnderRoot.startsWith("/")) {
                            "$snapshotDir/storage/$relUnderRoot"
                        } else {
                            "$snapshotDir/storage/${rootSrc.substringAfterLast('/')}"
                        }
                        copyTasks.add(CopyDirTask(rootSrc, destSub, emptyList(), "Folder: ${rootSrc.substringAfterLast('/')}"))
                    }
                } else if (options.includeInternalStorage) {
                    val topEntries = rootManager.listRootDirectory("/data/media/0")
                        .filter { !EXCLUDED_INTERNAL_TOP_DIRS.contains(it.name) && !it.name.startsWith(".") }
                    for (entry in topEntries) {
                        copyTasks.add(
                            CopyDirTask(
                                srcPath = "/data/media/0/${entry.name}",
                                dstPath = "$snapshotDir/storage/${entry.name}",
                                excludes = emptyList(),
                                label = entry.name
                            )
                        )
                    }
                }

                if (options.includeWhatsAppFull) {
                    val waSrc = rootManager.runRootCommand(
                        "if [ -d '/data/media/0/Android/media/com.whatsapp/WhatsApp' ]; then echo '/data/media/0/Android/media/com.whatsapp/WhatsApp'; elif [ -d '/data/media/0/WhatsApp' ]; then echo '/data/media/0/WhatsApp'; fi",
                        timeoutSeconds = 6
                    ).stdout.trim()
                    if (waSrc.isNotEmpty()) {
                        copyTasks.add(
                            CopyDirTask(
                                srcPath = waSrc,
                                dstPath = "$snapshotDir/whatsapp_media",
                                excludes = emptyList(),
                                label = "WhatsApp Media"
                            )
                        )
                    }
                    val waBizSrc = rootManager.runRootCommand(
                        "if [ -d '/data/media/0/Android/media/com.whatsapp.w4b/WhatsApp Business' ]; then echo '/data/media/0/Android/media/com.whatsapp.w4b/WhatsApp Business'; elif [ -d '/data/media/0/WhatsApp Business' ]; then echo '/data/media/0/WhatsApp Business'; fi",
                        timeoutSeconds = 6
                    ).stdout.trim()
                    if (waBizSrc.isNotEmpty()) {
                        copyTasks.add(
                            CopyDirTask(
                                srcPath = waBizSrc,
                                dstPath = "$snapshotDir/whatsapp_business_media",
                                excludes = emptyList(),
                                label = "WhatsApp Business Media"
                            )
                        )
                    }
                }

                if (options.includeAndroidDataAndObb) {
                    copyTasks.add(
                        CopyDirTask(
                            srcPath = "/data/media/0/Android/data",
                            dstPath = "$snapshotDir/android_data/data",
                            excludes = listOf("cache"),
                            label = "Android/data"
                        )
                    )
                    copyTasks.add(
                        CopyDirTask(
                            srcPath = "/data/media/0/Android/obb",
                            dstPath = "$snapshotDir/android_data/obb",
                            excludes = emptyList(),
                            label = "Android/obb"
                        )
                    )
                }

                // Ensure WhatsApp / WhatsApp Business apps themselves are included if includeWhatsAppFull is checked and installed
                val appsToBackup = LinkedHashMap<String, InstalledAppSsaidInfo>()
                options.selectedApps.forEach { appsToBackup[it.packageName] = it }
                if (options.includeWhatsAppFull) {
                    val missingWaPkgs = listOf("com.whatsapp", "com.whatsapp.w4b").filter { !appsToBackup.containsKey(it) }
                    if (missingWaPkgs.isNotEmpty()) {
                        appBackupManager.listInstalledAppsWithSsaid()
                            .filter { it.packageName in missingWaPkgs }
                            .forEach { appsToBackup[it.packageName] = it }
                    }
                }

                val totalUnits = copyTasks.size + appsToBackup.size
                val completedUnits = AtomicInteger(0)
                _state.update { it.copy(totalItems = totalUnits.coerceAtLeast(1)) }

                // 2) Execute storage & media copy tasks with Delta Sync + parallel workers
                for (task in copyTasks) {
                    if (cancelled || !isActive) throw CancellationException("Cancelled")
                    appendLog("Syncing ${task.label} → USB SSD...", phase = "Copying ${task.label}")
                    val res = copyPathWithDeltaParallel(
                        srcPath = task.srcPath,
                        dstPath = task.dstPath,
                        excludes = task.excludes,
                        skipExisting = options.skipExistingDeltaSync,
                        isExternalDst = true,
                        maxSingleFileBytes = if (drive.isFat32) 4_294_967_295L else Long.MAX_VALUE,
                        onBytes = ::reportBytes
                    )
                    skippedFilesTotal.addAndGet(res.skippedFiles)
                    skippedBytesTotal.addAndGet(res.skippedBytes)
                    val done = completedUnits.incrementAndGet()
                    _state.update {
                        it.copy(
                            completedItems = done,
                            skippedFilesCount = skippedFilesTotal.get(),
                            skippedBytesSaved = skippedBytesTotal.get()
                        )
                    }
                    val skipNote = if (res.skippedFiles > 0) " (skipped ${res.skippedFiles} unchanged)" else ""
                    appendLog("✓ ${task.label}: copied ${res.copiedFiles} file(s)$skipNote")
                }

                // 3) Backup selected apps in parallel (3× workers) straight into `<snapshotDir>/apps/<pkg>/`
                if (appsToBackup.isNotEmpty()) {
                    val liveSsaidMap = if (options.appBackupOptions.includeSsaid) {
                        appBackupManager.readAllAppSsaids()
                    } else emptyMap()
                    val appList = appsToBackup.values.toList()
                    appendLog("Backing up ${appList.size} app(s) + SSAID → USB SSD (3× parallel workers)...", phase = "Backing up Apps + SSAID")
                    val pool = Semaphore(3)
                    coroutineScope {
                        appList.map { app ->
                            async(Dispatchers.IO) {
                                pool.withPermit {
                                    if (cancelled || !isActive) throw CancellationException("Cancelled")
                                    val (ok, delta) = appBackupManager.backupSingleAppTurbo(
                                        app = app,
                                        options = options.appBackupOptions,
                                        destBaseRoot = "$snapshotDir/apps",
                                        liveSsaidMap = liveSsaidMap,
                                        isExternalFs = true,
                                        onDetailLog = { appendLog(it) }
                                    )
                                    reportBytes(delta.copiedBytes)
                                    skippedFilesTotal.addAndGet(delta.skippedFiles)
                                    skippedBytesTotal.addAndGet(delta.skippedBytes)
                                    val done = completedUnits.incrementAndGet()
                                    _state.update {
                                        it.copy(
                                            completedItems = done,
                                            skippedFilesCount = skippedFilesTotal.get(),
                                            skippedBytesSaved = skippedBytesTotal.get()
                                        )
                                    }
                                    val skipNote = if (delta.skippedFiles > 0) " • skipped ${delta.skippedFiles} unchanged" else ""
                                    appendLog(if (ok) "✓ App backed up: ${app.label}$skipNote" else "✗ Failed app: ${app.label}")
                                }
                            }
                        }.awaitAll()
                    }
                }

                // 4) Write snapshot.json & single kernel sync to flush USB SSD buffers cleanly!
                val nowMs = System.currentTimeMillis()
                val snapMeta = JSONObject().apply {
                    put("name", safeName)
                    put("deviceName", deviceName.ifBlank { NetworkUtils.getDeviceModel() })
                    put("createdAtMs", nowMs)
                    put("updatedAtMs", nowMs)
                    put("appCount", appsToBackup.size)
                }.toString(2)
                val metaB64 = Base64.encodeToString(snapMeta.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                appendLog("Flushing USB SSD cache (sync)...", phase = "Finalizing USB Drive")
                rootManager.runRootCommand(
                    "echo ${rootManager.shellQuote(metaB64)} | base64 -d > $snapQ/snapshot.json && sync",
                    timeoutSeconds = 45
                )

                val totalCopied = bytesTransferred.get()
                val skippedFiles = skippedFilesTotal.get()
                val skippedBytes = skippedBytesTotal.get()
                val skipNote = if (skippedFiles > 0) " • Delta Sync skipped $skippedFiles unchanged (${NetworkUtils.formatBytes(skippedBytes)})" else ""
                val summary = "USB Backup complete (${NetworkUtils.formatBytes(totalCopied)} written$skipNote) → ${drive.label}"
                _state.update {
                    it.copy(
                        isRunning = false,
                        phaseLabel = "Completed",
                        currentItemLabel = summary,
                        bytesTransferred = totalCopied,
                        totalBytes = totalCopied,
                        bytesPerSecond = 0L,
                        completedItems = totalUnits.coerceAtLeast(1),
                        totalItems = totalUnits.coerceAtLeast(1),
                        lastSummary = summary,
                        lastError = null
                    )
                }
                onFinished(true, summary)
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        phaseLabel = "Cancelled",
                        bytesPerSecond = 0L,
                        lastError = "Cancelled by user"
                    )
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "USB backup failed"
                _state.update {
                    it.copy(
                        isRunning = false,
                        phaseLabel = "Error",
                        bytesPerSecond = 0L,
                        lastError = msg,
                        currentItemLabel = msg
                    )
                }
                appendLog("✗ $msg")
                onFinished(false, msg)
            } finally {
                runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
            }
        }
    }

    /**
     * Selectively restores ONLY the chosen storage folders/files, WhatsApp Media, Android/data & OBB,
     * and selected apps (APKs + `/data/data` + external data + exact SSAID) from the USB SSD/Pendrive
     * back onto this phone via Zero-FUSE parallel workers.
     */
    fun startSelectiveRestoreFromUsb(
        drive: ExternalUsbDrive,
        selection: ExternalUsbRestoreSelection,
        onFinished: (Boolean, String) -> Unit
    ) {
        if (!selection.hasAnythingSelected) return
        cancelled = false
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            val snapDir = selection.snapshotPath.trimEnd('/')
            _state.value = ExternalUsbTransferState(
                isRunning = true,
                isRestoring = true,
                driveLabel = drive.label,
                phaseLabel = "Preparing Selective Restore...",
                currentItemLabel = "From ${selection.snapshotName}",
                recentLogs = listOf("⚡ Zero-FUSE Selective Restore ← ${drive.label} (${selection.snapshotName})")
            )

            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
            tuneUsbBlockDevice(drive)
            val bytesTransferred = AtomicLong(0L)
            val skippedFilesTotal = AtomicInteger(0)
            val skippedBytesTotal = AtomicLong(0L)
            var lastSpeedMarkMs = SystemClock.elapsedRealtime()
            var lastSpeedMarkBytes = 0L

            fun reportBytes(delta: Long) {
                val nowTotal = bytesTransferred.addAndGet(delta)
                val nowMs = SystemClock.elapsedRealtime()
                val dt = nowMs - lastSpeedMarkMs
                if (dt >= 350L) {
                    val bps = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                    lastSpeedMarkMs = nowMs
                    lastSpeedMarkBytes = nowTotal
                    _state.update { it.copy(bytesTransferred = nowTotal, bytesPerSecond = bps) }
                }
            }

            try {
                val restoreTasks = mutableListOf<CopyDirTask>()
                val pathsToFixPermissions = mutableListOf<String>()

                for (name in selection.selectedStorageNames) {
                    val cleanName = name.trim().trim('/')
                    if (cleanName.isBlank() || cleanName.contains("..")) continue
                    val dst = "/data/media/0/$cleanName"
                    restoreTasks.add(
                        CopyDirTask(
                            srcPath = "$snapDir/storage/$cleanName",
                            dstPath = dst,
                            excludes = emptyList(),
                            label = cleanName
                        )
                    )
                    pathsToFixPermissions.add(dst)
                }

                if (selection.restoreWhatsAppMedia) {
                    val waDst = "/data/media/0/Android/media/com.whatsapp/WhatsApp"
                    restoreTasks.add(
                        CopyDirTask(
                            srcPath = "$snapDir/whatsapp_media",
                            dstPath = waDst,
                            excludes = emptyList(),
                            label = "WhatsApp Media"
                        )
                    )
                    pathsToFixPermissions.add("/data/media/0/Android/media/com.whatsapp")

                    val waBizSrcCheck = rootManager.runRootCommand(
                        "if [ -d ${rootManager.shellQuote("$snapDir/whatsapp_business_media")} ]; then echo YES; fi",
                        timeoutSeconds = 6
                    ).stdout
                    if (waBizSrcCheck.contains("YES")) {
                        val waBizDst = "/data/media/0/Android/media/com.whatsapp.w4b/WhatsApp Business"
                        restoreTasks.add(
                            CopyDirTask(
                                srcPath = "$snapDir/whatsapp_business_media",
                                dstPath = waBizDst,
                                excludes = emptyList(),
                                label = "WhatsApp Business Media"
                            )
                        )
                        pathsToFixPermissions.add("/data/media/0/Android/media/com.whatsapp.w4b")
                    }
                }

                if (selection.restoreAndroidDataAndObb) {
                    restoreTasks.add(
                        CopyDirTask(
                            srcPath = "$snapDir/android_data/data",
                            dstPath = "/data/media/0/Android/data",
                            excludes = emptyList(),
                            label = "Android/data"
                        )
                    )
                    restoreTasks.add(
                        CopyDirTask(
                            srcPath = "$snapDir/android_data/obb",
                            dstPath = "/data/media/0/Android/obb",
                            excludes = emptyList(),
                            label = "Android/obb"
                        )
                    )
                    pathsToFixPermissions.add("/data/media/0/Android/data")
                    pathsToFixPermissions.add("/data/media/0/Android/obb")
                }

                val totalUnits = restoreTasks.size + selection.selectedApps.size
                val completedUnits = AtomicInteger(0)
                _state.update { it.copy(totalItems = totalUnits.coerceAtLeast(1)) }

                // 1) Restore selected Apps + Data + SSAID FIRST so new UIDs exist before Android/{data,obb,media} permission repair!
                var appsOk = 0
                var appsFailed = 0
                var ssaidCount = 0
                if (selection.selectedApps.isNotEmpty()) {
                    appendLog("Restoring ${selection.selectedApps.size} app(s) + SSAID (3× parallel workers)...", phase = "Restoring Apps + SSAID")
                    val (okCnt, failCnt, ssaidCnt) = appBackupManager.restoreAppsBatchTurbo(
                        backups = selection.selectedApps,
                        options = selection.appRestoreOptions
                    ) { completed, _, label, logLine ->
                        completedUnits.set(completed)
                        _state.update {
                            it.copy(
                                completedItems = completed,
                                currentItemLabel = "Restoring $label..."
                            )
                        }
                        if (!logLine.isNullOrBlank()) appendLog(logLine)
                    }
                    appsOk = okCnt
                    appsFailed = failCnt
                    ssaidCount = ssaidCnt
                    completedUnits.set(selection.selectedApps.size)
                }

                if (selection.restoreWhatsAppMedia || selection.restoreAndroidDataAndObb) {
                    rootManager.runRootCommand(
                        "am force-stop com.whatsapp >/dev/null 2>&1 || true; am force-stop com.whatsapp.w4b >/dev/null 2>&1 || true",
                        timeoutSeconds = 6
                    )
                }

                // 2) Restore selected storage folders/files + WhatsApp Media + Android/data & OBB
                for (task in restoreTasks) {
                    if (cancelled || !isActive) throw CancellationException("Cancelled")
                    appendLog("Restoring ${task.label} ← USB SSD...", phase = "Restoring ${task.label}")
                    val res = copyPathWithDeltaParallel(
                        srcPath = task.srcPath,
                        dstPath = task.dstPath,
                        excludes = task.excludes,
                        skipExisting = selection.skipExistingDeltaSync,
                        isExternalDst = false,
                        onBytes = ::reportBytes
                    )
                    skippedFilesTotal.addAndGet(res.skippedFiles)
                    skippedBytesTotal.addAndGet(res.skippedBytes)
                    val done = completedUnits.incrementAndGet()
                    _state.update {
                        it.copy(
                            completedItems = done,
                            skippedFilesCount = skippedFilesTotal.get(),
                            skippedBytesSaved = skippedBytesTotal.get()
                        )
                    }
                    val skipNote = if (res.skippedFiles > 0) " (skipped ${res.skippedFiles} already present)" else ""
                    appendLog("✓ Restored ${task.label}: ${res.copiedFiles} file(s)$skipNote")
                }

                // Fix media_rw ownership, POSIX 2770/0660 group-write bits, Android/data/obb/media UIDs & MediaStore index
                if (pathsToFixPermissions.isNotEmpty()) {
                    appendLog("Fixing storage permissions (2770/0660), UIDs & MediaStore index...", phase = "Applying Permissions")
                    val relPaths = pathsToFixPermissions.map {
                        it.removePrefix("/data/media/0/").removePrefix("/storage/emulated/0/").trimStart('/')
                    }
                    rootManager.repairInternalStoragePermissions(relativePaths = relPaths, baseRoot = "/data/media/0")
                    rootManager.scanRestoredPathsWithMediaStore(pathsToFixPermissions)
                }

                rootManager.runRootCommand("sync", timeoutSeconds = 20)

                val totalRestored = bytesTransferred.get()
                val skippedFiles = skippedFilesTotal.get()
                val summary = buildString {
                    append("Selective Restore complete")
                    if (totalRestored > 0L) append(" (${NetworkUtils.formatBytes(totalRestored)})")
                    if (selection.selectedApps.isNotEmpty()) append(" • $appsOk/${selection.selectedApps.size} app(s)")
                    if (ssaidCount > 0) append(" • $ssaidCount SSAID(s) (reboot to activate)")
                    if (skippedFiles > 0) append(" • skipped $skippedFiles existing")
                    if (appsFailed > 0) append(" • $appsFailed failed")
                }
                _state.update {
                    it.copy(
                        isRunning = false,
                        phaseLabel = "Restore Complete",
                        currentItemLabel = summary,
                        bytesTransferred = totalRestored,
                        totalBytes = totalRestored,
                        bytesPerSecond = 0L,
                        completedItems = totalUnits.coerceAtLeast(1),
                        totalItems = totalUnits.coerceAtLeast(1),
                        ssaidModifiedRequiresReboot = it.ssaidModifiedRequiresReboot || ssaidCount > 0,
                        lastSummary = summary,
                        lastError = if (appsFailed > 0) "$appsFailed app(s) failed to restore" else null
                    )
                }
                onFinished(appsFailed == 0, summary)
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        phaseLabel = "Cancelled",
                        bytesPerSecond = 0L,
                        lastError = "Cancelled by user"
                    )
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Selective restore failed"
                _state.update {
                    it.copy(
                        isRunning = false,
                        phaseLabel = "Error",
                        bytesPerSecond = 0L,
                        lastError = msg,
                        currentItemLabel = msg
                    )
                }
                appendLog("✗ $msg")
                onFinished(false, msg)
            } finally {
                runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
            }
        }
    }

    fun cancelActiveTransfer() {
        cancelled = true
        activeJob?.cancel()
        activeJob = null
        _state.update {
            it.copy(
                isRunning = false,
                phaseLabel = "Cancelled",
                bytesPerSecond = 0L
            )
        }
    }

    private data class CopyDirTask(
        val srcPath: String,
        val dstPath: String,
        val excludes: List<String>,
        val label: String
    )

    private data class CopyStats(
        val copiedFiles: Int = 0,
        val copiedBytes: Long = 0L,
        val skippedFiles: Int = 0,
        val skippedBytes: Long = 0L
    )

    /**
     * Copies a single file or entire directory tree with Delta Sync + 3× parallel Zero-FUSE workers:
     * - Small/medium files (≤16 MB) are tar-batched directly across Zero-FUSE pipes.
     * - Large files (>16 MB) are streamed with live byte progress so speed and % update smoothly.
     */
    private suspend fun copyPathWithDeltaParallel(
        srcPath: String,
        dstPath: String,
        excludes: List<String>,
        skipExisting: Boolean,
        isExternalDst: Boolean,
        maxSingleFileBytes: Long = Long.MAX_VALUE,
        onBytes: (Long) -> Unit
    ): CopyStats = withContext(Dispatchers.IO) {
        val srcQ = rootManager.shellQuote(srcPath)
        val dstQ = rootManager.shellQuote(dstPath)

        // Check whether srcPath is a single file or directory
        val typeCheck = rootManager.runRootCommand(
            "if [ -f $srcQ ]; then stat -c 'FILE|%s|%Y' $srcQ 2>/dev/null; elif [ -d $srcQ ]; then echo 'DIR'; else echo 'MISSING'; fi",
            timeoutSeconds = 8
        ).stdout.trim()

        if (typeCheck.startsWith("MISSING") || typeCheck.isBlank()) {
            return@withContext CopyStats()
        }

        if (typeCheck.startsWith("FILE|")) {
            val parts = typeCheck.split('|')
            val sz = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            val mt = parts.getOrNull(2)?.toLongOrNull() ?: 0L
            if (sz > maxSingleFileBytes) {
                throw IllegalStateException(
                    "File '${srcPath.substringAfterLast('/')}' (${NetworkUtils.formatBytes(sz)}) exceeds FAT32's 4 GB limit. Format drive as exFAT or ext4."
                )
            }
            if (skipExisting) {
                val dstCheck = rootManager.runRootCommand(
                    "if [ -f $dstQ ]; then stat -c '%s|%Y' $dstQ 2>/dev/null; fi",
                    timeoutSeconds = 6
                ).stdout.trim()
                val dp = dstCheck.split('|')
                val dsz = dp.getOrNull(0)?.toLongOrNull()
                val dmt = dp.getOrNull(1)?.toLongOrNull()
                if (dsz != null && dmt != null && isFileUnchanged(sz, mt, dsz to dmt)) {
                    return@withContext CopyStats(skippedFiles = 1, skippedBytes = sz)
                }
            }
            streamSingleLargeFileRoot(srcPath, dstPath, onBytes)
            return@withContext CopyStats(copiedFiles = 1, copiedBytes = sz)
        }

        // Directory copy with Delta Sync scan
        val findExcludes = excludes.joinToString(" ") { ex -> "! -path './$ex/*' ! -path './$ex'" }
        val srcScan = rootManager.runRootCommand(
            "cd $srcQ && find . -type f ! -name '*.lp_part' $findExcludes -exec stat -c '%s|%Y|%n' {} + 2>/dev/null",
            timeoutSeconds = 90
        )
        if (srcScan.exitCode != 0 && srcScan.stdout.isBlank()) {
            throw IllegalStateException("Failed scanning $srcPath (exit ${srcScan.exitCode})")
        }
        if (srcScan.stdout.isBlank()) return@withContext CopyStats()

        val dstMap = HashMap<String, Pair<Long, Long>>()
        if (skipExisting) {
            val dstScan = rootManager.runRootCommand(
                "if [ -d $dstQ ]; then cd $dstQ && find . -type f ! -name '*.lp_part' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true; fi",
                timeoutSeconds = 90
            )
            dstScan.stdout.lineSequence().forEach { line ->
                val p1 = line.indexOf('|')
                if (p1 <= 0) return@forEach
                val p2 = line.indexOf('|', p1 + 1)
                if (p2 <= p1 + 1) return@forEach
                val sz = line.substring(0, p1).toLongOrNull() ?: return@forEach
                val mt = line.substring(p1 + 1, p2).toLongOrNull() ?: return@forEach
                val rel = line.substring(p2 + 1).removePrefix("./")
                if (rel.isNotBlank()) dstMap[rel] = sz to mt
            }
        }

        val smallFiles = mutableListOf<Pair<String, Long>>()
        val largeFiles = mutableListOf<Pair<String, Long>>()
        var skippedCount = 0
        var skippedBytes = 0L

        srcScan.stdout.lineSequence().forEach { line ->
            val p1 = line.indexOf('|')
            if (p1 <= 0) return@forEach
            val p2 = line.indexOf('|', p1 + 1)
            if (p2 <= p1 + 1) return@forEach
            val sz = line.substring(0, p1).toLongOrNull() ?: return@forEach
            val mt = line.substring(p1 + 1, p2).toLongOrNull() ?: return@forEach
            val rel = line.substring(p2 + 1).removePrefix("./")
            if (rel.isBlank() || rel.contains('\n') || rel.contains('\r')) return@forEach

            if (sz > maxSingleFileBytes) {
                throw IllegalStateException(
                    "File '${rel.substringAfterLast('/')}' (${NetworkUtils.formatBytes(sz)}) exceeds FAT32's 4 GB limit. Format drive as exFAT or ext4."
                )
            }
            if (skipExisting && isFileUnchanged(sz, mt, dstMap[rel])) {
                skippedCount++
                skippedBytes += sz
            } else if (sz > SMALL_FILE_BATCH_LIMIT_BYTES) {
                largeFiles.add(rel to sz)
            } else {
                smallFiles.add(rel to sz)
            }
        }

        if (smallFiles.isEmpty() && largeFiles.isEmpty()) {
            return@withContext CopyStats(skippedFiles = skippedCount, skippedBytes = skippedBytes)
        }

        rootManager.runRootCommand("mkdir -p $dstQ", timeoutSeconds = 8)
        val copiedFiles = AtomicInteger(0)
        val copiedBytes = AtomicLong(0L)
        val tarFlags = if (isExternalDst) "xf" else "xpf"

        // Partition small files into batches and run 3 parallel workers
        val batches = mutableListOf<Pair<List<String>, Long>>()
        var curList = mutableListOf<String>()
        var curBytes = 0L
        for ((rel, sz) in smallFiles) {
            curList.add(rel)
            curBytes += sz
            if (curList.size >= BATCH_MAX_FILES || curBytes >= BATCH_MAX_BYTES) {
                batches.add(curList to curBytes)
                curList = mutableListOf()
                curBytes = 0L
            }
        }
        if (curList.isNotEmpty()) batches.add(curList to curBytes)

        val batchQueue = ConcurrentLinkedQueue<Pair<Int, Pair<List<String>, Long>>>()
        batches.forEachIndexed { idx, b -> batchQueue.add(idx to b) }

        // Sequential stream when writing to USB flash/pendrive prevents FAT/exFAT lock contention & FTL thrashing
        val batchWorkers = if (isExternalDst) 1 else minOf(2, batches.size)
        if (batches.isNotEmpty()) {
            coroutineScope {
                (0 until batchWorkers).map {
                    async(Dispatchers.IO) {
                        while (!cancelled) {
                            val item = batchQueue.poll() ?: break
                            val (idx, pair) = item
                            val (paths, batchByteSize) = pair
                            val listPath = "/data/local/tmp/lp_usb_${android.os.Process.myPid()}_${idx}_${System.nanoTime()}.txt"
                            val listQ = rootManager.shellQuote(listPath)
                            val b64 = Base64.encodeToString(paths.joinToString("\n").toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                            val cmd = """
                                printf '%s' ${rootManager.shellQuote(b64)} | base64 -d > $listQ || { rm -f $listQ; exit 1; }
                                (cd $srcQ && tar -cf - -T $listQ) | tar -$tarFlags - -C $dstQ
                                EC=${'$'}?
                                rm -f $listQ
                                exit ${'$'}EC
                            """.trimIndent()
                            val res = rootManager.runRootCommand(cmd, timeoutSeconds = 240)
                            if (res.exitCode != 0 && !cancelled) {
                                throw IllegalStateException("USB root batch copy failed (exit ${res.exitCode})")
                            }
                            copiedFiles.addAndGet(paths.size)
                            copiedBytes.addAndGet(batchByteSize)
                            onBytes(batchByteSize)
                        }
                    }
                }.awaitAll()
            }
        }

        // Stream large files (>16 MB) sequentially using 100% kernel-native `cp` (zero JVM pipe copies & zero pendrive seek thrashing)
        if (largeFiles.isNotEmpty()) {
            for ((rel, sz) in largeFiles) {
                if (cancelled) break
                streamSingleLargeFileRoot("$srcPath/$rel", "$dstPath/$rel", onBytes)
                copiedFiles.incrementAndGet()
                copiedBytes.addAndGet(sz)
            }
        }

        CopyStats(
            copiedFiles = copiedFiles.get(),
            copiedBytes = copiedBytes.get(),
            skippedFiles = skippedCount,
            skippedBytes = skippedBytes
        )
    }

    /**
     * Optimizes the USB block device queue in sysfs for maximum sequential pendrive/SSD throughput.
     */
    private suspend fun tuneUsbBlockDevice(drive: ExternalUsbDrive) {
        val mntQ = rootManager.shellQuote(drive.mountPath)
        val blockHintQ = rootManager.shellQuote(drive.blockDevice)
        val cmd = """
            DEV=$blockHintQ
            if [ -z "${'$'}DEV" ]; then
                DEV=${'$'}(awk -v m=$mntQ '$2 == m {print $1; exit}' /proc/mounts 2>/dev/null)
            fi
            [ -n "${'$'}DEV" ] || exit 0
            BASE=${'$'}(basename "${'$'}DEV" | sed -E 's/p?[0-9]+$//')
            Q="/sys/block/${'$'}BASE/queue"
            [ -d "${'$'}Q" ] || exit 0
            echo 2048 > "${'$'}Q/read_ahead_kb" 2>/dev/null || true
            echo 256 > "${'$'}Q/nr_requests" 2>/dev/null || true
            HW_MAX=${'$'}(cat "${'$'}Q/max_hw_sectors_kb" 2>/dev/null || echo 512)
            TARGET=1024
            if [ "${'$'}HW_MAX" -gt 0 ] 2>/dev/null && [ "${'$'}HW_MAX" -lt "${'$'}TARGET" ]; then TARGET="${'$'}HW_MAX"; fi
            echo "${'$'}TARGET" > "${'$'}Q/max_sectors_kb" 2>/dev/null || true
            if grep -q 'mq-deadline' "${'$'}Q/scheduler" 2>/dev/null; then
                echo mq-deadline > "${'$'}Q/scheduler" 2>/dev/null || true
            elif grep -q 'none' "${'$'}Q/scheduler" 2>/dev/null; then
                echo none > "${'$'}Q/scheduler" 2>/dev/null || true
            fi
        """.trimIndent()
        rootManager.runRootCommand(cmd, timeoutSeconds = 5)
    }

    /**
     * Copies a large file directly in kernel space via native `cp -f` (`copy_file_range`/`sendfile`)
     * inside a single root process with live `P|<bytes>` progress ticks (ZERO JVM buffer copies).
     */
    private fun streamSingleLargeFileRoot(
        srcFile: String,
        dstFile: String,
        onBytes: (Long) -> Unit
    ) {
        val parentDir = dstFile.substringBeforeLast('/')
        val srcQ = rootManager.shellQuote(srcFile)
        val dstQ = rootManager.shellQuote(dstFile)
        val parentQ = rootManager.shellQuote(parentDir)
        val script = """
            mkdir -p $parentQ || exit 2
            CP_PID=""
            trap 'if [ -n "${'$'}CP_PID" ]; then kill -TERM "${'$'}CP_PID" 2>/dev/null; fi; exit 130' TERM INT
            cp -f $srcQ $dstQ 2>/dev/null &
            CP_PID=${'$'}!
            while kill -0 "${'$'}CP_PID" 2>/dev/null; do
                SZ=${'$'}(stat -c %s $dstQ 2>/dev/null || echo 0)
                echo "P|${'$'}SZ"
                sleep 0.3
            done
            wait "${'$'}CP_PID"
            EC=${'$'}?
            if [ ${'$'}EC -eq 0 ]; then
                touch -r $srcQ $dstQ 2>/dev/null || true
            fi
            FINAL_SZ=${'$'}(stat -c %s $dstQ 2>/dev/null || echo 0)
            echo "D|${'$'}EC|${'$'}FINAL_SZ"
            exit ${'$'}EC
        """.trimIndent()

        val proc = rootManager.buildRootProcess(script).redirectErrorStream(true).start()
        var lastReported = 0L
        try {
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                while (true) {
                    if (cancelled) {
                        proc.destroyForcibly()
                        throw CancellationException("Cancelled")
                    }
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("P|") -> {
                            val sz = line.substring(2).trim().toLongOrNull() ?: 0L
                            val delta = (sz - lastReported).coerceAtLeast(0L)
                            if (delta > 0L) {
                                lastReported = sz
                                onBytes(delta)
                            }
                        }
                        line.startsWith("D|") -> {
                            val parts = line.split('|')
                            val finalSz = parts.getOrNull(2)?.trim()?.toLongOrNull() ?: lastReported
                            val delta = (finalSz - lastReported).coerceAtLeast(0L)
                            if (delta > 0L) {
                                lastReported = finalSz
                                onBytes(delta)
                            }
                        }
                    }
                }
            }
        } finally {
            val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            runCatching { proc.destroy() }
            if (exitCode != 0 && !cancelled) {
                throw IllegalStateException("USB root file copy failed ($exitCode) for $srcFile")
            }
        }
    }

    private fun isFileUnchanged(
        srcSize: Long,
        srcMtimeSec: Long,
        dst: Pair<Long, Long>?
    ): Boolean {
        if (dst == null) return false
        val (dstSize, dstMtime) = dst
        if (dstSize != srcSize) return false
        if (abs(dstMtime - srcMtimeSec) <= 2L) return true
        if (srcSize > 0L && srcMtimeSec > 0L && dstMtime >= srcMtimeSec - 2L) return true
        return false
    }

    private fun sanitizeSnapshotName(raw: String): String {
        val clean = raw.trim().replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").replace(Regex("\\s+"), "_")
        return clean.take(48).ifBlank { "Phone_Backup" }
    }
}

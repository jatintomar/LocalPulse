package com.example.data

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.model.ConflictPolicy
import com.example.model.DiscoveredDevice
import com.example.model.SelectedTransferItem
import com.example.network.NetworkUtils
import com.example.service.FolderSyncWorker
import com.squareup.moshi.JsonClass
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class SyncedFileStamp(
    val size: Long,
    val lastModified: Long
)

@JsonClass(generateAdapter = true)
data class SyncProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val sourcePaths: List<String>,
    val sourceLabels: List<String>,
    val targetAlias: String,
    val targetFingerprint: String,
    val targetIp: String,
    val targetPort: Int,
    val targetProtocol: String = "http",
    val pin: String? = null,
    val conflictPolicyName: String = ConflictPolicy.SKIP_IDENTICAL.name,
    val autoSyncChargingWifi: Boolean = false,
    val lastSyncedAtMs: Long? = null,
    val lastSyncedFiles: Int = 0,
    val lastSyncedBytes: Long = 0L,
    val syncedManifest: Map<String, SyncedFileStamp> = emptyMap()
) {
    val conflictPolicy: ConflictPolicy
        get() = runCatching { ConflictPolicy.valueOf(conflictPolicyName) }
            .getOrDefault(ConflictPolicy.SKIP_IDENTICAL)
}

@JsonClass(generateAdapter = true)
data class SyncProfileEnvelope(
    val profiles: List<SyncProfile> = emptyList()
)

data class SyncDiffPreview(
    val profileId: String,
    val isScanning: Boolean = false,
    val totalFiles: Int = 0,
    val pendingFiles: Int = 0,
    val pendingBytes: Long = 0L,
    val skippedFiles: Int = 0,
    val peerOnline: Boolean = false,
    val resolvedPeerIp: String? = null,
    val statusText: String = ""
)

class SyncProfileStore(private val context: Context) {

    private val lock = Any()
    private val storeFile: File = File(context.filesDir, "localpulse_sync_profiles.json")
    private val envelopeAdapter = NetworkUtils.moshi.adapter(SyncProfileEnvelope::class.java)

    fun loadProfiles(): List<SyncProfile> = synchronized(lock) {
        if (!storeFile.exists()) return emptyList()
        runCatching {
            envelopeAdapter.fromJson(storeFile.readText())?.profiles ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun saveProfile(profile: SyncProfile): List<SyncProfile> = synchronized(lock) {
        val current = loadProfiles().toMutableList()
        val idx = current.indexOfFirst { it.id == profile.id }
        if (idx >= 0) {
            current[idx] = profile
        } else {
            current.add(0, profile)
        }
        persistLocked(current)
        syncWorkSchedule(context, current)
        current
    }

    fun deleteProfile(profileId: String): List<SyncProfile> = synchronized(lock) {
        val updated = loadProfiles().filterNot { it.id == profileId }
        persistLocked(updated)
        syncWorkSchedule(context, updated)
        updated
    }

    fun recordSyncResult(
        profileId: String,
        sentFileCount: Int,
        sentBytes: Long,
        mergedManifest: Map<String, SyncedFileStamp>,
        resolvedIp: String? = null
    ): List<SyncProfile> = synchronized(lock) {
        val current = loadProfiles().toMutableList()
        val idx = current.indexOfFirst { it.id == profileId }
        if (idx >= 0) {
            val old = current[idx]
            current[idx] = old.copy(
                targetIp = resolvedIp?.takeIf { it.isNotBlank() } ?: old.targetIp,
                lastSyncedAtMs = System.currentTimeMillis(),
                lastSyncedFiles = sentFileCount,
                lastSyncedBytes = sentBytes,
                syncedManifest = mergedManifest
            )
            persistLocked(current)
        }
        current
    }

    private fun persistLocked(profiles: List<SyncProfile>) {
        val tmp = File(context.filesDir, "localpulse_sync_profiles.json.tmp")
        tmp.writeText(envelopeAdapter.toJson(SyncProfileEnvelope(profiles)))
        if (!tmp.renameTo(storeFile)) {
            tmp.copyTo(storeFile, overwrite = true)
            tmp.delete()
        }
    }

    suspend fun resolveProfileSourceItems(
        profile: SyncProfile,
        fileResolver: FileResolver,
        useRootFallback: Boolean = false
    ): List<SelectedTransferItem> {
        val result = mutableListOf<SelectedTransferItem>()
        val seenIds = HashSet<String>()
        profile.sourcePaths.forEach { rawPath ->
            val items = if (rawPath.startsWith("content://")) {
                fileResolver.resolveFolderTree(Uri.parse(rawPath), maxFiles = 15_000)
            } else {
                val file = File(rawPath)
                if (file.exists()) {
                    fileResolver.resolveLocalEntries(
                        entries = listOf(file),
                        maxFiles = 15_000,
                        useRootFallback = useRootFallback
                    )
                } else {
                    emptyList()
                }
            }
            items.forEach { item ->
                if (seenIds.add(item.id)) {
                    result.add(item)
                }
            }
        }
        return result
    }

    fun filterPendingItems(
        allItems: List<SelectedTransferItem>,
        profile: SyncProfile
    ): Pair<List<SelectedTransferItem>, Int> {
        val policy = profile.conflictPolicy
        if (policy == ConflictPolicy.KEEP_BOTH || profile.syncedManifest.isEmpty()) {
            return allItems to 0
        }
        val pending = mutableListOf<SelectedTransferItem>()
        var skipped = 0
        for (item in allItems) {
            val key = item.relativePath?.takeIf { it.isNotBlank() } ?: item.fileName
            val prev = profile.syncedManifest[key]
            val itemMtime = item.lastModified ?: 0L
            val shouldSkip = when (policy) {
                ConflictPolicy.KEEP_BOTH -> false
                ConflictPolicy.SKIP_IDENTICAL -> {
                    prev != null && prev.size == item.size &&
                        (prev.lastModified <= 0L || itemMtime <= 0L ||
                            kotlin.math.abs(prev.lastModified - itemMtime) <= 2_000L)
                }
                ConflictPolicy.OVERWRITE_IF_NEWER -> {
                    prev != null && prev.size == item.size &&
                        (itemMtime <= 0L || prev.lastModified >= itemMtime - 2_000L)
                }
            }
            if (shouldSkip) {
                skipped++
            } else {
                pending.add(item)
            }
        }
        return pending to skipped
    }

    suspend fun computeDiffPreview(
        profile: SyncProfile,
        fileResolver: FileResolver,
        liveDevices: List<DiscoveredDevice>,
        useRootFallback: Boolean = false
    ): SyncDiffPreview {
        val allItems = resolveProfileSourceItems(profile, fileResolver, useRootFallback)
        val (pending, skipped) = filterPendingItems(allItems, profile)
        val pendingBytes = pending.sumOf { it.size.coerceAtLeast(0L) }
        val livePeer = liveDevices.firstOrNull {
            (profile.targetFingerprint.isNotBlank() && it.fingerprint == profile.targetFingerprint) ||
                it.ip == profile.targetIp
        }
        val statusText = when {
            allItems.isEmpty() -> "No readable files found in source folders"
            pending.isEmpty() -> "Up to date ($skipped file(s) already synced)"
            else -> "${pending.size} new/changed file(s) • ${NetworkUtils.formatBytes(pendingBytes)}" +
                if (skipped > 0) " ($skipped skipped)" else ""
        }
        return SyncDiffPreview(
            profileId = profile.id,
            isScanning = false,
            totalFiles = allItems.size,
            pendingFiles = pending.size,
            pendingBytes = pendingBytes,
            skippedFiles = skipped,
            peerOnline = livePeer != null,
            resolvedPeerIp = livePeer?.ip ?: profile.targetIp,
            statusText = statusText
        )
    }

    companion object {
        const val UNIQUE_SYNC_WORK_NAME = "localpulse_auto_folder_sync"

        fun syncWorkSchedule(context: Context, profiles: List<SyncProfile>) {
            val wm = WorkManager.getInstance(context.applicationContext)
            val hasAuto = profiles.any { it.autoSyncChargingWifi }
            if (!hasAuto) {
                wm.cancelUniqueWork(UNIQUE_SYNC_WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresCharging(true)
                .build()
            val work = PeriodicWorkRequestBuilder<FolderSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                UNIQUE_SYNC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                work
            )
        }
    }
}

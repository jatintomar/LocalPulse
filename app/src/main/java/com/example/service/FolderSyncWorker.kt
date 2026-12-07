package com.example.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.FileResolver
import com.example.data.PartialStorageManager
import com.example.data.SettingsStore
import com.example.data.SyncProfileStore
import com.example.data.SyncedFileStamp
import com.example.model.DiscoveredDevice
import com.example.model.SessionStatus
import com.example.network.NetworkUtils
import com.example.network.ResumableUploadClient
import com.example.network.TlsCertManager
import com.example.root.RootTurboManager
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Background WorkManager worker that runs saved Folder Sync Profiles marked
 * `autoSyncChargingWifi = true` whenever the device is charging on unmetered Wi-Fi.
 */
class FolderSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val profileStore = SyncProfileStore(applicationContext)
        val enabledProfiles = profileStore.loadProfiles().filter { it.autoSyncChargingWifi }
        if (enabledProfiles.isEmpty()) return Result.success()

        val settingsStore = SettingsStore(applicationContext)
        val settings = settingsStore.ensureInitialized()
        val rootManager = RootTurboManager(applicationContext)
        val storage = PartialStorageManager(
            context = applicationContext,
            rootManager = rootManager,
            useRootWriteProvider = { settings.useRootInNormalMode }
        )
        val fileResolver = FileResolver(applicationContext, rootManager)
        val uploadClient = ResumableUploadClient(
            context = applicationContext,
            storage = storage,
            settingsProvider = { settings },
            rootManager = rootManager
        )

        val probeClient = TlsCertManager.configureLanClient(
            OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
        ).build()

        var totalSyncedFiles = 0
        var totalSyncedBytes = 0L
        var syncedProfilesCount = 0

        for (profile in enabledProfiles) {
            val scheme = if (profile.targetProtocol.equals("https", ignoreCase = true)) "https" else "http"
            val probeUrl = "$scheme://${profile.targetIp}:${profile.targetPort}/api/localsend/v2/info"
            val peerReachable = runCatching {
                probeClient.newCall(Request.Builder().url(probeUrl).get().build()).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (!peerReachable) continue

            val allItems = profileStore.resolveProfileSourceItems(
                profile = profile,
                fileResolver = fileResolver,
                useRootFallback = settings.useRootInNormalMode
            )
            val (pendingItems, _) = profileStore.filterPendingItems(allItems, profile)
            if (pendingItems.isEmpty()) continue

            val target = DiscoveredDevice(
                alias = profile.targetAlias,
                ip = profile.targetIp,
                port = profile.targetPort,
                fingerprint = profile.targetFingerprint,
                deviceModel = null,
                deviceType = "mobile",
                protocol = profile.targetProtocol,
                supportsResume = true,
                isManual = true
            )

            var finalStatus = SessionStatus.FAILED
            val completedManifest = profile.syncedManifest.toMutableMap()
            var profileSentCount = 0
            var profileSentBytes = 0L
            val completedKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

            uploadClient.sendItems(
                target = target,
                items = pendingItems,
                pin = profile.pin,
                existingSessionId = null,
                onSessionUpdate = { session ->
                    finalStatus = session.status
                },
                onFileCompleted = { record ->
                    storage.appendHistory(record)
                    profileSentCount++
                    profileSentBytes += record.size
                    val key = record.relativePath?.takeIf { it.isNotBlank() } ?: record.fileName
                    completedKeys.add(key)
                }
            )

            if (finalStatus == SessionStatus.COMPLETED) {
                pendingItems.forEach { item ->
                    val key = item.relativePath?.takeIf { it.isNotBlank() } ?: item.fileName
                    if (completedKeys.contains(key)) {
                        completedManifest[key] = SyncedFileStamp(item.size, item.lastModified ?: 0L)
                    }
                }
                profileStore.recordSyncResult(
                    profileId = profile.id,
                    sentFileCount = profileSentCount,
                    sentBytes = profileSentBytes,
                    mergedManifest = completedManifest
                )
                totalSyncedFiles += profileSentCount
                totalSyncedBytes += profileSentBytes
                syncedProfilesCount++
            }
        }

        if (syncedProfilesCount > 0 && totalSyncedFiles > 0) {
            postQuietCompletionNotification(
                title = "LocalPulse Auto-Sync Complete",
                body = "Synced $totalSyncedFiles new file(s) (${NetworkUtils.formatBytes(totalSyncedBytes)}) across $syncedProfilesCount preset(s)"
            )
        }

        return Result.success()
    }

    private fun postQuietCompletionNotification(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val channelId = "localpulse_auto_sync"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                channelId,
                "Folder Auto-Sync",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(applicationContext).notify(9204, notif)
        }
    }
}

package com.example.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.network.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Byte-accurate transfer progress payload rendered into the ongoing Foreground Service notification.
 */
data class TransferNotificationProgress(
    val title: String,
    val currentFileName: String? = null,
    val statusDetail: String? = null,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val completedFiles: Int = 0,
    val totalFiles: Int = 0,
    val isSending: Boolean = true,
    val canPause: Boolean = false,
    val canResume: Boolean = false,
    val activeLinkLabel: String? = null,
    val indeterminate: Boolean = false,
    val targetTab: String? = null
) {
    val progressPromille: Int
        get() = if (totalBytes > 0L) {
            ((transferredBytes.coerceIn(0L, totalBytes) * 1000L) / totalBytes).toInt().coerceIn(0, 1000)
        } else if (totalFiles > 0) {
            ((completedFiles.coerceIn(0, totalFiles) * 1000L) / totalFiles).toInt().coerceIn(0, 1000)
        } else {
            0
        }

    val progressPercent: Int
        get() = (progressPromille / 10).coerceIn(0, 100)
}

/**
 * Snapshot of the active Foreground Service screen-off protection and notification progress state.
 */
data class ForegroundServiceState(
    val isRunning: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val startedAtElapsedMs: Long = 0L,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val progressPercent: Int = 0,
    val lastError: String? = null
)

/**
 * Production-grade Android `dataSync` Foreground Service engineered for long screen-off LAN transfers:
 * - Creates a dedicated silent `NotificationChannel` on Android O+ (API 26+) so frequent byte-progress
 *   updates never buzz, vibrate, or wake the screen.
 * - Renders an ongoing notification (`setOngoing(true)`) with a smooth 1000-step progress bar,
 *   exact transferred/total bytes, throughput speed, ETA, file counter, and Pause/Cancel actions.
 * - Acquires and periodically renews a rolling `PARTIAL_WAKE_LOCK` + low-latency `WifiLock`.
 * - Overrides `onTimeout(startId, fgsType)` for Android 15+ (API 35+) 6-hour `dataSync` compliance.
 */
class TransferForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var renewalJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownService()
                return START_NOT_STICKY
            }

            ACTION_PAUSE_TRANSFER -> {
                onPauseRequested?.invoke()
                return START_NOT_STICKY
            }

            ACTION_RESUME_TRANSFER -> {
                onResumeRequested?.invoke()
                return START_NOT_STICKY
            }

            ACTION_CANCEL_TRANSFER -> {
                onCancelRequested?.invoke()
                shutdownService()
                return START_NOT_STICKY
            }

            else -> {
                val payload = TransferNotificationProgress(
                    title = intent?.getStringExtra(EXTRA_TITLE)
                        ?: getString(R.string.notification_transfer_title),
                    currentFileName = intent?.getStringExtra(EXTRA_FILE_NAME),
                    statusDetail = intent?.getStringExtra(EXTRA_STATUS_DETAIL),
                    transferredBytes = intent?.getLongExtra(EXTRA_TRANSFERRED_BYTES, 0L) ?: 0L,
                    totalBytes = intent?.getLongExtra(EXTRA_TOTAL_BYTES, 0L) ?: 0L,
                    bytesPerSecond = intent?.getLongExtra(EXTRA_SPEED_BPS, 0L) ?: 0L,
                    completedFiles = intent?.getIntExtra(EXTRA_COMPLETED_FILES, 0) ?: 0,
                    totalFiles = intent?.getIntExtra(EXTRA_TOTAL_FILES, 0) ?: 0,
                    isSending = intent?.getBooleanExtra(EXTRA_IS_SENDING, true) ?: true,
                    canPause = intent?.getBooleanExtra(EXTRA_CAN_PAUSE, false) ?: false,
                    canResume = intent?.getBooleanExtra(EXTRA_CAN_RESUME, false) ?: false,
                    activeLinkLabel = intent?.getStringExtra(EXTRA_ACTIVE_LINK),
                    indeterminate = intent?.getBooleanExtra(EXTRA_INDETERMINATE, false) ?: false,
                    targetTab = intent?.getStringExtra(EXTRA_TARGET_TAB)
                )

                ensureNotificationChannel(this)
                acquireOrRenewLocks()
                startWakeLockRenewalLoop()

                val notification = buildProgressNotification(payload)
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
                publishState(
                    isRunning = true,
                    transferredBytes = payload.transferredBytes,
                    totalBytes = payload.totalBytes,
                    progressPercent = payload.progressPercent,
                    lastError = null
                )
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ (API 35+) callback invoked when a `dataSync` foreground service approaches
     * the OS runtime limit (6 hours in a 24-hour window). Pauses & checkpoints transfers gracefully.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        onServiceTimeout?.invoke()
        shutdownService(errorMessage = "Foreground sync limit reached — transfer paused & checkpoint saved")
    }

    override fun onDestroy() {
        releaseLocks()
        renewalJob?.cancel()
        serviceScope.cancel()
        if (activeInstance === this) {
            activeInstance = null
        }
        publishState(
            isRunning = false,
            transferredBytes = 0L,
            totalBytes = 0L,
            progressPercent = 0,
            lastError = _serviceState.value.lastError
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    internal fun updateProgressInPlace(payload: TransferNotificationProgress) {
        acquireOrRenewLocks()
        publishState(
            isRunning = true,
            transferredBytes = payload.transferredBytes,
            totalBytes = payload.totalBytes,
            progressPercent = payload.progressPercent,
            lastError = null
        )

        if (!canPostNotifications(this)) return
        ensureNotificationChannel(this)
        val notification = buildProgressNotification(payload)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIFICATION_ID, notification)
    }

    private fun shutdownService(errorMessage: String? = null) {
        renewalJob?.cancel()
        renewalJob = null
        releaseLocks()
        publishState(
            isRunning = false,
            transferredBytes = 0L,
            totalBytes = 0L,
            progressPercent = 0,
            lastError = errorMessage
        )
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireOrRenewLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (wakeLock == null) {
                wakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "LocalPulse::TransferWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(WAKELOCK_WINDOW_MS)
        }

        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(lockMode, "LocalPulse::TransferWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld != true) {
                wifiLock?.acquire()
            }
        }
    }

    private fun startWakeLockRenewalLoop() {
        if (renewalJob?.isActive == true) return
        renewalJob = serviceScope.launch {
            while (isActive) {
                delay(WAKELOCK_RENEWAL_INTERVAL_MS)
                if (_serviceState.value.isRunning) {
                    acquireOrRenewLocks()
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun publishState(
        isRunning: Boolean,
        transferredBytes: Long,
        totalBytes: Long,
        progressPercent: Int,
        lastError: String?
    ) {
        val current = _serviceState.value
        _serviceState.value = ForegroundServiceState(
            isRunning = isRunning,
            wakeLockHeld = isRunning && (wakeLock?.isHeld == true),
            wifiLockHeld = isRunning && (wifiLock?.isHeld == true),
            startedAtElapsedMs = when {
                !isRunning -> 0L
                current.startedAtElapsedMs > 0L -> current.startedAtElapsedMs
                else -> SystemClock.elapsedRealtime()
            },
            transferredBytes = transferredBytes,
            totalBytes = totalBytes,
            progressPercent = progressPercent,
            lastError = lastError
        )
    }

    private fun buildProgressNotification(payload: TransferNotificationProgress): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!payload.targetTab.isNullOrBlank()) {
                putExtra(EXTRA_TARGET_TAB, payload.targetTab)
            }
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, TransferForegroundService::class.java).apply {
            action = ACTION_CANCEL_TRANSFER
        }
        val cancelPending = PendingIntent.getService(
            this,
            1,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isIndeterminate = payload.indeterminate || (payload.totalBytes <= 0L && payload.totalFiles <= 0)
        val titleText = if (!isIndeterminate) {
            "${payload.title} (${payload.progressPercent}%)"
        } else {
            payload.title
        }

        val byteLine = if (payload.totalBytes > 0L) {
            "${NetworkUtils.formatBytes(payload.transferredBytes)} / ${NetworkUtils.formatBytes(payload.totalBytes)}"
        } else {
            "${payload.completedFiles}/${payload.totalFiles} files"
        }

        val remainingBytes = (payload.totalBytes - payload.transferredBytes).coerceAtLeast(0L)
        val linkTag = payload.activeLinkLabel?.takeIf { it.isNotBlank() }
        val speedAndEta = buildString {
            if (payload.bytesPerSecond > 0L) {
                append(NetworkUtils.formatSpeed(payload.bytesPerSecond))
                if (remainingBytes > 0L) {
                    append(" • ETA ").append(NetworkUtils.formatEta(remainingBytes, payload.bytesPerSecond))
                }
            }
            if (linkTag != null) {
                if (isNotEmpty()) append(" • ")
                append(linkTag)
            }
        }.ifBlank { null }

        val compactText = buildString {
            if (payload.bytesPerSecond > 0L) {
                append(NetworkUtils.formatSpeed(payload.bytesPerSecond))
                if (remainingBytes > 0L) {
                    append(" • ").append(NetworkUtils.formatBytes(remainingBytes)).append(" left")
                    append(" • ETA ").append(NetworkUtils.formatEta(remainingBytes, payload.bytesPerSecond))
                } else {
                    append(" • ").append(byteLine)
                }
            } else {
                append(payload.statusDetail ?: byteLine)
                if (payload.totalFiles > 1) {
                    append(" • ").append(payload.completedFiles).append('/').append(payload.totalFiles)
                }
            }
        }

        val expandedText = buildString {
            if (linkTag != null) {
                append("Link: ").append(linkTag).append('\n')
            }
            if (!payload.currentFileName.isNullOrBlank()) {
                append(payload.currentFileName).append('\n')
            }
            append(byteLine)
            if (remainingBytes > 0L && payload.totalBytes > 0L) {
                append(" (").append(NetworkUtils.formatBytes(remainingBytes)).append(" remaining)")
            }
            if (payload.totalFiles > 0) {
                append(" • ").append(payload.completedFiles).append('/').append(payload.totalFiles).append(" files")
            }
            if (speedAndEta != null) {
                append('\n').append(speedAndEta)
            }
            if (!payload.statusDetail.isNullOrBlank()) {
                append('\n').append(payload.statusDetail)
            }
        }

        val smallIcon = if (payload.isSending) {
            android.R.drawable.stat_sys_upload
        } else {
            android.R.drawable.stat_sys_download
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(titleText)
            .setContentText(compactText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openPending)

        if (speedAndEta != null) {
            builder.setSubText(speedAndEta)
        }

        if (isIndeterminate) {
            builder.setProgress(0, 0, true)
        } else {
            // 1000-step scale keeps the notification bar moving smoothly on multi-GB files
            builder.setProgress(PROGRESS_MAX_SCALE, payload.progressPromille, false)
        }

        if (payload.canResume) {
            val resumeIntent = Intent(this, TransferForegroundService::class.java).apply {
                action = ACTION_RESUME_TRANSFER
            }
            val resumePending = PendingIntent.getService(
                this,
                3,
                resumeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_media_play,
                getString(R.string.notification_action_resume),
                resumePending
            )
        } else if (payload.canPause) {
            val pauseIntent = Intent(this, TransferForegroundService::class.java).apply {
                action = ACTION_PAUSE_TRANSFER
            }
            val pausePending = PendingIntent.getService(
                this,
                2,
                pauseIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.notification_action_pause),
                pausePending
            )
        }

        builder.addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            getString(R.string.notification_action_cancel),
            cancelPending
        )

        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "localpulse_transfer_channel"
        private const val NOTIFICATION_ID = 53317
        private const val PROGRESS_MAX_SCALE = 1000

        private const val ACTION_START_OR_UPDATE = "com.example.action.TRANSFER_UPDATE"
        private const val ACTION_STOP = "com.example.action.TRANSFER_STOP"
        private const val ACTION_PAUSE_TRANSFER = "com.example.action.TRANSFER_PAUSE"
        private const val ACTION_RESUME_TRANSFER = "com.example.action.TRANSFER_RESUME"
        private const val ACTION_CANCEL_TRANSFER = "com.example.action.TRANSFER_CANCEL"

        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_FILE_NAME = "extra_file_name"
        private const val EXTRA_STATUS_DETAIL = "extra_status_detail"
        private const val EXTRA_TRANSFERRED_BYTES = "extra_transferred_bytes"
        private const val EXTRA_TOTAL_BYTES = "extra_total_bytes"
        private const val EXTRA_SPEED_BPS = "extra_speed_bps"
        private const val EXTRA_COMPLETED_FILES = "extra_completed_files"
        private const val EXTRA_TOTAL_FILES = "extra_total_files"
        private const val EXTRA_IS_SENDING = "extra_is_sending"
        private const val EXTRA_CAN_PAUSE = "extra_can_pause"
        private const val EXTRA_CAN_RESUME = "extra_can_resume"
        private const val EXTRA_ACTIVE_LINK = "extra_active_link"
        private const val EXTRA_INDETERMINATE = "extra_indeterminate"
        const val EXTRA_TARGET_TAB = "extra_target_tab"

        private const val WAKELOCK_WINDOW_MS = 30L * 60L * 1000L // 30 minutes rolling window
        private const val WAKELOCK_RENEWAL_INTERVAL_MS = 15L * 60L * 1000L // Renew every 15 minutes
        private const val MIN_UPDATE_INTERVAL_MS = 500L

        private val _serviceState = MutableStateFlow(ForegroundServiceState())
        val serviceState: StateFlow<ForegroundServiceState> = _serviceState.asStateFlow()

        @Volatile
        private var activeInstance: TransferForegroundService? = null

        @Volatile
        private var lastUpdateElapsedMs: Long = 0L

        @Volatile
        private var lastTitle: String = ""

        @Volatile
        private var lastPromille: Int = -1

        @Volatile
        private var lastCanPause: Boolean = false

        @Volatile
        private var lastCanResume: Boolean = false

        @Volatile
        var onPauseRequested: (() -> Unit)? = null

        @Volatile
        var onResumeRequested: (() -> Unit)? = null

        @Volatile
        var onCancelRequested: (() -> Unit)? = null

        @Volatile
        var onServiceTimeout: (() -> Unit)? = null

        /**
         * Creates the silent low-importance NotificationChannel required on Android O+ (API 26+).
         */
        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_transfer_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_channel_transfer_desc)
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(channel)
            }
        }

        private fun canPostNotifications(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        /**
         * Starts the Foreground Service with an ongoing progress notification if not already running,
         * or updates the byte-progress bar in-place as bytes are transferred (throttled safely so
         * Android NotificationManager never drops updates).
         */
        fun startOrUpdate(
            context: Context,
            progress: TransferNotificationProgress,
            forceUpdate: Boolean = false
        ) {
            val now = SystemClock.elapsedRealtime()
            val instance = activeInstance
            val promille = progress.progressPromille
            val stateChanged = progress.title != lastTitle ||
                progress.canPause != lastCanPause ||
                progress.canResume != lastCanResume
            val meaningfulDelta = kotlin.math.abs(promille - lastPromille) >= 5

            if (instance != null && _serviceState.value.isRunning) {
                if (!forceUpdate && !stateChanged && !meaningfulDelta && (now - lastUpdateElapsedMs) < MIN_UPDATE_INTERVAL_MS) {
                    return
                }
                if (!forceUpdate && !stateChanged && (now - lastUpdateElapsedMs) < 300L) {
                    return
                }
                lastUpdateElapsedMs = now
                lastTitle = progress.title
                lastPromille = promille
                lastCanPause = progress.canPause
                lastCanResume = progress.canResume
                instance.updateProgressInPlace(progress)
                return
            }

            ensureNotificationChannel(context)
            lastUpdateElapsedMs = now
            lastTitle = progress.title
            lastPromille = promille
            lastCanPause = progress.canPause
            lastCanResume = progress.canResume

            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, progress.title)
                putExtra(EXTRA_FILE_NAME, progress.currentFileName)
                putExtra(EXTRA_STATUS_DETAIL, progress.statusDetail)
                putExtra(EXTRA_TRANSFERRED_BYTES, progress.transferredBytes)
                putExtra(EXTRA_TOTAL_BYTES, progress.totalBytes)
                putExtra(EXTRA_SPEED_BPS, progress.bytesPerSecond)
                putExtra(EXTRA_COMPLETED_FILES, progress.completedFiles)
                putExtra(EXTRA_TOTAL_FILES, progress.totalFiles)
                putExtra(EXTRA_IS_SENDING, progress.isSending)
                putExtra(EXTRA_CAN_PAUSE, progress.canPause)
                putExtra(EXTRA_CAN_RESUME, progress.canResume)
                putExtra(EXTRA_ACTIVE_LINK, progress.activeLinkLabel)
                putExtra(EXTRA_INDETERMINATE, progress.indeterminate)
                putExtra(EXTRA_TARGET_TAB, progress.targetTab)
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    "Background foreground-service start blocked by OS"
                } else {
                    e.message ?: "Unable to start foreground service"
                }
                _serviceState.value = _serviceState.value.copy(lastError = msg)
            }
        }

        fun stop(context: Context) {
            lastUpdateElapsedMs = 0L
            lastTitle = ""
            lastPromille = -1
            if (activeInstance == null && !_serviceState.value.isRunning) return
            runCatching {
                val intent = Intent(context, TransferForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            }
        }
    }
}

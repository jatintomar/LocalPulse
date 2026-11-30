package com.example.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.R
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
 * Snapshot of the active Foreground Service screen-off protection state.
 */
data class ForegroundServiceState(
    val isRunning: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val startedAtElapsedMs: Long = 0L,
    val lastError: String? = null
)

/**
 * Production-grade Android `dataSync` Foreground Service engineered for long screen-off LAN transfers:
 * - Acquires and periodically renews a non-reference-counted `PARTIAL_WAKE_LOCK` (30-min rolling window)
 *   so CPU streaming continues uninterrupted across multi-hour screen-off transfers without risking leaks.
 * - Acquires a `WifiLock` (`WIFI_MODE_FULL_LOW_LATENCY` on API 29+, `WIFI_MODE_FULL_HIGH_PERF` on API 24-28)
 *   to keep the Wi-Fi radio awake and high-throughput when the screen locks.
 * - Throttles ongoing notification updates (>= 750ms) and updates in-place via `NotificationManager.notify`
 *   instead of repeatedly invoking `startForegroundService()`.
 * - Exposes Pause (checkpoint-preserving) and Cancel actions right from the notification shade.
 * - Overrides `onTimeout(startId, fgsType)` for Android 15+ (API 35+) 6-hour `dataSync` compliance,
 *   gracefully pausing and checkpointing active transfers before stopping cleanly.
 */
class TransferForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var renewalJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownService()
                return START_NOT_STICKY
            }

            ACTION_PAUSE_TRANSFER -> {
                onPauseRequested?.invoke()
                shutdownService()
                return START_NOT_STICKY
            }

            ACTION_CANCEL_TRANSFER -> {
                onCancelRequested?.invoke()
                shutdownService()
                return START_NOT_STICKY
            }

            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE)
                    ?: getString(R.string.notification_transfer_title)
                val subtitle = intent?.getStringExtra(EXTRA_SUBTITLE)
                    ?: "Transferring over local Wi-Fi..."
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1
                val canPause = intent?.getBooleanExtra(EXTRA_CAN_PAUSE, false) ?: false

                acquireOrRenewLocks()
                startWakeLockRenewalLoop()

                val notification = buildNotification(
                    title = title,
                    subtitle = subtitle,
                    progress = progress,
                    canPause = canPause
                )

                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
                publishState(isRunning = true, lastError = null)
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
        publishState(isRunning = false, lastError = _serviceState.value.lastError)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    internal fun updateNotificationInPlace(
        title: String,
        subtitle: String,
        progress: Int,
        canPause: Boolean
    ) {
        acquireOrRenewLocks()
        val notification = buildNotification(title, subtitle, progress, canPause)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIFICATION_ID, notification)
    }

    private fun shutdownService(errorMessage: String? = null) {
        renewalJob?.cancel()
        renewalJob = null
        releaseLocks()
        publishState(isRunning = false, lastError = errorMessage)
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
            // Rolling 30-minute window resets safely because referenceCounting is false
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

        publishState(isRunning = true, lastError = null)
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

    private fun publishState(isRunning: Boolean, lastError: String?) {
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
            lastError = lastError
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_transfer_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_transfer_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        title: String,
        subtitle: String,
        progress: Int,
        canPause: Boolean
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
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

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openPending)

        if (canPause) {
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

        if (progress in 0..100) {
            builder.setProgress(100, progress, false)
        } else {
            builder.setProgress(0, 0, true)
        }

        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "localpulse_transfer_channel"
        private const val NOTIFICATION_ID = 53317

        private const val ACTION_START_OR_UPDATE = "com.example.action.TRANSFER_UPDATE"
        private const val ACTION_STOP = "com.example.action.TRANSFER_STOP"
        private const val ACTION_PAUSE_TRANSFER = "com.example.action.TRANSFER_PAUSE"
        private const val ACTION_CANCEL_TRANSFER = "com.example.action.TRANSFER_CANCEL"

        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_SUBTITLE = "extra_subtitle"
        private const val EXTRA_PROGRESS = "extra_progress"
        private const val EXTRA_CAN_PAUSE = "extra_can_pause"

        private const val WAKELOCK_WINDOW_MS = 30L * 60L * 1000L // 30 minutes rolling window
        private const val WAKELOCK_RENEWAL_INTERVAL_MS = 15L * 60L * 1000L // Renew every 15 minutes
        private const val MIN_UPDATE_INTERVAL_MS = 750L

        private val _serviceState = MutableStateFlow(ForegroundServiceState())
        val serviceState: StateFlow<ForegroundServiceState> = _serviceState.asStateFlow()

        @Volatile
        private var activeInstance: TransferForegroundService? = null

        @Volatile
        private var lastUpdateElapsedMs: Long = 0L

        @Volatile
        private var lastTitle: String = ""

        @Volatile
        private var lastCanPause: Boolean = false

        @Volatile
        var onPauseRequested: (() -> Unit)? = null

        @Volatile
        var onCancelRequested: (() -> Unit)? = null

        @Volatile
        var onServiceTimeout: (() -> Unit)? = null

        /**
         * Starts the foreground service if not already running, or updates the notification
         * in-place with rate-limiting (>= 750ms) to avoid Android NotificationManager throttling.
         */
        fun startOrUpdate(
            context: Context,
            title: String,
            subtitle: String,
            progressPercent: Int,
            canPause: Boolean = false,
            forceUpdate: Boolean = false
        ) {
            val now = SystemClock.elapsedRealtime()
            val instance = activeInstance
            val stateChanged = title != lastTitle || canPause != lastCanPause

            if (instance != null && _serviceState.value.isRunning) {
                if (!forceUpdate && !stateChanged && (now - lastUpdateElapsedMs) < MIN_UPDATE_INTERVAL_MS) {
                    return
                }
                lastUpdateElapsedMs = now
                lastTitle = title
                lastCanPause = canPause
                instance.updateNotificationInPlace(title, subtitle, progressPercent, canPause)
                return
            }

            lastUpdateElapsedMs = now
            lastTitle = title
            lastCanPause = canPause

            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_PROGRESS, progressPercent)
                putExtra(EXTRA_CAN_PAUSE, canPause)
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

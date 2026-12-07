package com.example.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ThermalLevel(val label: String) {
    COOL("Cool"),
    WARM("Warm"),
    HOT("Hot")
}

data class DeviceHealthSnapshot(
    val batteryPercent: Int = -1,
    val batteryTempC: Float = 0f,
    val isCharging: Boolean = false,
    val wifiConnected: Boolean = false,
    val wifiLinkMbps: Int = 0,
    val wifiBandLabel: String = "Offline",
    val wifiStandardLabel: String = "",
    val usbLinkLabel: String = "Not plugged",
    val isUsbHighSpeed: Boolean = false,
    val freeStorageBytes: Long = 0L,
    val totalStorageBytes: Long = 0L,
    val thermalGuardThresholdC: Int = 43
) {
    val thermalLevel: ThermalLevel
        get() = when {
            batteryTempC >= thermalGuardThresholdC.toFloat() -> ThermalLevel.HOT
            batteryTempC >= (thermalGuardThresholdC - 4).coerceAtLeast(37).toFloat() -> ThermalLevel.WARM
            else -> ThermalLevel.COOL
        }

    val wifiSummary: String
        get() = when {
            !wifiConnected -> "Wi-Fi Off"
            wifiLinkMbps > 0 && wifiStandardLabel.isNotBlank() -> "$wifiStandardLabel • $wifiBandLabel • $wifiLinkMbps Mbps"
            wifiLinkMbps > 0 -> "$wifiBandLabel • $wifiLinkMbps Mbps"
            else -> wifiBandLabel
        }
}

enum class ActiveJobTargetTab {
    RECEIVE,
    SEND,
    TRANSFERS,
    ROOT
}

data class ActiveJobBanner(
    val title: String,
    val detail: String? = null,
    val currentFileName: String? = null,
    val progressFraction: Float = 0f,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val completedItems: Int = 0,
    val totalItems: Int = 0,
    val isSending: Boolean = true,
    val canPause: Boolean = false,
    val canResume: Boolean = false,
    val isPaused: Boolean = false,
    val activeLinkLabel: String? = null,
    val indeterminate: Boolean = false,
    val targetTab: ActiveJobTargetTab = ActiveJobTargetTab.SEND
) {
    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)

    val remainingBytes: Long
        get() = (totalBytes - transferredBytes).coerceAtLeast(0L)
}

/**
 * Real-hardware Android telemetry monitor:
 * - Battery temperature (°C), level (%), and charging state via `ACTION_BATTERY_CHANGED`
 * - Negotiated Wi-Fi link speed (Mbps), band (2.4/5/6 GHz), and standard (Wi-Fi 4/5/6/7)
 * - Live USB negotiated link speed synced from USB gadget/cable state
 * - Internal storage free/total bytes via `StatFs`
 */
class DeviceHealthMonitor(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val _health = MutableStateFlow(DeviceHealthSnapshot())
    val health: StateFlow<DeviceHealthSnapshot> = _health.asStateFlow()

    private var batteryReceiver: BroadcastReceiver? = null
    private var pollJob: Job? = null

    fun start() {
        if (batteryReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                applyBatteryIntent(intent)
            }
        }
        batteryReceiver = receiver
        val sticky = runCatching {
            context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        sticky?.let { applyBatteryIntent(it) }

        refreshLinkAndStorage()
        pollJob?.cancel()
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(4_000L)
                refreshLinkAndStorage()
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        batteryReceiver?.let { r -> runCatching { context.unregisterReceiver(r) } }
        batteryReceiver = null
    }

    fun updateThermalThreshold(thresholdC: Int) {
        _health.update { it.copy(thermalGuardThresholdC = thresholdC.coerceIn(38, 50)) }
    }

    fun updateUsbLinkInfo(
        usbPlugged: Boolean,
        negotiatedLabel: String?,
        isSuperSpeed: Boolean?,
        hasUsbTetherIp: Boolean
    ) {
        val label = when {
            !negotiatedLabel.isNullOrBlank() -> negotiatedLabel
            hasUsbTetherIp -> "USB Tether Active"
            usbPlugged -> "USB Connected"
            else -> "Not plugged"
        }
        val highSpeed = isSuperSpeed == true ||
            label.contains("3.", ignoreCase = true) ||
            label.contains("Gbps", ignoreCase = true)
        _health.update {
            it.copy(
                usbLinkLabel = label,
                isUsbHighSpeed = highSpeed
            )
        }
    }

    fun refreshNow() {
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        sticky?.let { applyBatteryIntent(it) }
        refreshLinkAndStorage()
    }

    private fun applyBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) ((level * 100) / scale).coerceIn(0, 100) else -1
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val tempC = if (tempTenths > 0) tempTenths / 10f else 0f
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        _health.update {
            it.copy(
                batteryPercent = pct,
                batteryTempC = tempC,
                isCharging = charging
            )
        }
    }

    private fun refreshLinkAndStorage() {
        val (wifiConnected, linkMbps, bandLabel, standardLabel) = readWifiInfo()
        val (freeBytes, totalBytes) = readInternalStorage()
        _health.update {
            it.copy(
                wifiConnected = wifiConnected,
                wifiLinkMbps = linkMbps,
                wifiBandLabel = bandLabel,
                wifiStandardLabel = standardLabel,
                freeStorageBytes = freeBytes,
                totalStorageBytes = totalBytes
            )
        }
    }

    private data class WifiStats(
        val connected: Boolean,
        val linkMbps: Int,
        val band: String,
        val standard: String
    )

    @Suppress("DEPRECATION")
    private fun readWifiInfo(): WifiStats {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
            val hasWifiTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

            val transportInfo: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                caps?.transportInfo as? WifiInfo
            } else null

            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val info = transportInfo ?: wm?.connectionInfo

            val linkMbps = info?.linkSpeed?.takeIf { it > 0 } ?: 0
            val freqMhz = info?.frequency?.takeIf { it > 0 } ?: 0
            val connected = hasWifiTransport || linkMbps > 0

            val band = when {
                freqMhz >= 5925 -> "6 GHz"
                freqMhz >= 4900 -> "5 GHz"
                freqMhz >= 2400 -> "2.4 GHz"
                connected -> "Wi-Fi"
                else -> "Offline"
            }

            val standard = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && info != null) {
                when (info.wifiStandard) {
                    8 -> "Wi-Fi 7" // ScanResult.WIFI_STANDARD_11BE
                    6 -> "Wi-Fi 6" // ScanResult.WIFI_STANDARD_11AX
                    5 -> "Wi-Fi 5" // ScanResult.WIFI_STANDARD_11AC
                    4 -> "Wi-Fi 4" // ScanResult.WIFI_STANDARD_11N
                    else -> ""
                }
            } else ""

            WifiStats(connected, linkMbps, band, standard)
        }.getOrDefault(WifiStats(false, 0, "Offline", ""))
    }

    @Suppress("DEPRECATION")
    private fun readInternalStorage(): Pair<Long, Long> {
        return runCatching {
            val dir = Environment.getExternalStorageDirectory()
            val sf = StatFs(dir.absolutePath)
            sf.availableBytes to sf.totalBytes
        }.getOrDefault(0L to 0L)
    }
}

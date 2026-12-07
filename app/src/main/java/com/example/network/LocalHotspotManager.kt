package com.example.network

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.NetworkInterface
import java.net.URLEncoder

data class LocalHotspotState(
    val isStarting: Boolean = false,
    val isActive: Boolean = false,
    val isJoiningHotspot: Boolean = false,
    val ssid: String = "",
    val passphrase: String = "",
    val hostIp: String = "",
    val joinedHotspotSsid: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

data class ParsedHotspotQr(
    val ssid: String,
    val passphrase: String,
    val ip: String,
    val port: Int,
    val proto: String,
    val pin: String
)

/**
 * One-Scan 5 GHz SoftAP (`LocalOnlyHotspot`) QR Auto-Pairing Manager:
 *
 * - Receiver (New Phone): Starts an ad-hoc routerless `LocalOnlyHotspot` via `WifiManager`,
 *   discovers its local SoftAP IPv4 address (`192.168.43.1` / `192.168.x.1`), and encodes
 *   `localpulse://hotspot?ssid=...&pass=...&ip=...&port=...&proto=...&pin=...` into QR.
 * - Sender (Old Phone): Scans that QR, joins the receiver's SoftAP automatically via
 *   `WifiNetworkSpecifier` (Android 10+) or `WifiConfiguration` (Android 7-9), and pairs immediately.
 */
class LocalHotspotManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager: ConnectivityManager? =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var joinedNetworkCallback: ConnectivityManager.NetworkCallback? = null

    private val _state = MutableStateFlow(LocalHotspotState())
    val state: StateFlow<LocalHotspotState> = _state.asStateFlow()

    fun hasHotspotPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun startLocalHotspot() {
        val wm = wifiManager
        if (wm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            _state.update {
                it.copy(
                    isStarting = false,
                    errorMessage = "Local Hotspot requires Android 8.0+ with Wi-Fi hardware."
                )
            }
            return
        }
        if (!hasHotspotPermission()) {
            _state.update {
                it.copy(
                    isStarting = false,
                    errorMessage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        "Grant Nearby Wi-Fi permission to start 5 GHz Hotspot QR."
                    } else {
                        "Grant Location permission to start 5 GHz Hotspot QR."
                    }
                )
            }
            return
        }
        if (hotspotReservation != null && _state.value.isActive) {
            refreshHotspotIp()
            return
        }

        _state.update {
            it.copy(
                isStarting = true,
                errorMessage = null,
                statusMessage = "Starting routerless Wi-Fi Hotspot..."
            )
        }

        runCatching {
            wm.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                        if (reservation == null) {
                            _state.update {
                                it.copy(
                                    isStarting = false,
                                    errorMessage = "System returned empty hotspot reservation"
                                )
                            }
                            return
                        }
                        hotspotReservation = reservation

                        var ssid = ""
                        var pass = ""
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val softAp = reservation.softApConfiguration
                            ssid = softAp.wifiSsid?.toString()?.trim('"').orEmpty()
                            pass = softAp.passphrase.orEmpty()
                        }
                        if (ssid.isBlank()) {
                            val cfg = reservation.wifiConfiguration
                            ssid = cfg?.SSID?.trim('"').orEmpty()
                            pass = cfg?.preSharedKey.orEmpty()
                        }

                        scope.launch(Dispatchers.IO) {
                            // Give netd a short moment to assign the AP interface IP
                            var apIp = ""
                            repeat(6) {
                                apIp = findBestHotspotLocalIp()
                                if (apIp.isNotBlank()) return@repeat
                                delay(250L)
                            }
                            _state.update {
                                it.copy(
                                    isStarting = false,
                                    isActive = true,
                                    ssid = ssid,
                                    passphrase = pass,
                                    hostIp = apIp,
                                    statusMessage = "Hotspot ready ($ssid) — scan QR from old phone",
                                    errorMessage = null
                                )
                            }
                        }
                    }

                    override fun onStopped() {
                        hotspotReservation = null
                        _state.update {
                            it.copy(
                                isStarting = false,
                                isActive = false,
                                statusMessage = "Hotspot stopped"
                            )
                        }
                    }

                    override fun onFailed(reason: Int) {
                        hotspotReservation = null
                        val reasonMsg = when (reason) {
                            ERROR_NO_CHANNEL -> "No Wi-Fi channel available (turn off VPN/Wi-Fi tethering first)"
                            ERROR_TETHERING_DISALLOWED -> "Hotspot disallowed by carrier or device policy"
                            ERROR_INCOMPATIBLE_MODE -> "Turn off regular Mobile Hotspot first, then retry"
                            else -> "Could not start Local Hotspot (code $reason)"
                        }
                        _state.update {
                            it.copy(
                                isStarting = false,
                                isActive = false,
                                errorMessage = reasonMsg
                            )
                        }
                    }
                },
                Handler(Looper.getMainLooper())
            )
        }.onFailure { err ->
            _state.update {
                it.copy(
                    isStarting = false,
                    errorMessage = err.message ?: "Failed to start Local Hotspot"
                )
            }
        }
    }

    fun stopLocalHotspot() {
        runCatching { hotspotReservation?.close() }
        hotspotReservation = null
        _state.update {
            it.copy(
                isStarting = false,
                isActive = false,
                ssid = "",
                passphrase = "",
                hostIp = "",
                statusMessage = null
            )
        }
    }

    fun refreshHotspotIp() {
        scope.launch(Dispatchers.IO) {
            val ip = findBestHotspotLocalIp()
            if (ip.isNotBlank()) {
                _state.update { it.copy(hostIp = ip) }
            }
        }
    }

    fun buildHotspotQrUri(port: Int, httpsEnabled: Boolean, pin: String): String {
        val st = _state.value
        val proto = if (httpsEnabled) "https" else "http"
        val ip = st.hostIp.ifBlank { findBestHotspotLocalIp() }.ifBlank { "192.168.43.1" }
        return buildString {
            append("localpulse://hotspot?ssid=").append(URLEncoder.encode(st.ssid, "UTF-8"))
            append("&pass=").append(URLEncoder.encode(st.passphrase, "UTF-8"))
            append("&ip=").append(URLEncoder.encode(ip, "UTF-8"))
            append("&port=").append(port)
            append("&proto=").append(proto)
            if (pin.isNotBlank()) {
                append("&pin=").append(URLEncoder.encode(pin.trim(), "UTF-8"))
            }
        }
    }

    fun parseHotspotQr(rawInput: String): ParsedHotspotQr? {
        val trimmed = rawInput.trim()
        if (trimmed.startsWith("localpulse://hotspot", ignoreCase = true)) {
            return runCatching {
                val uri = Uri.parse(trimmed)
                val ssid = uri.getQueryParameter("ssid").orEmpty()
                val pass = uri.getQueryParameter("pass").orEmpty()
                val ip = uri.getQueryParameter("ip").orEmpty().ifBlank { "192.168.43.1" }
                val port = uri.getQueryParameter("port")?.toIntOrNull() ?: 53317
                val proto = uri.getQueryParameter("proto").orEmpty().ifBlank { "https" }
                val pin = uri.getQueryParameter("pin").orEmpty()
                if (ssid.isBlank()) null else ParsedHotspotQr(ssid, pass, ip, port, proto, pin)
            }.getOrNull()
        }
        if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
            val ssid = Regex("S:([^;]+)").find(trimmed)?.groupValues?.getOrNull(1).orEmpty()
            val pass = Regex("P:([^;]+)").find(trimmed)?.groupValues?.getOrNull(1).orEmpty()
            if (ssid.isNotBlank()) {
                return ParsedHotspotQr(ssid, pass, "192.168.43.1", 53317, "https", "")
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun joinHotspotAndConnect(
        parsed: ParsedHotspotQr,
        onConnectedToAp: (connectUri: String) -> Unit,
        onFailed: (String) -> Unit
    ) {
        val cm = connectivityManager
        val wm = wifiManager
        if (cm == null || wm == null) {
            onFailed("Wi-Fi service unavailable")
            return
        }

        _state.update {
            it.copy(
                isJoiningHotspot = true,
                statusMessage = "Joining ${parsed.ssid}...",
                errorMessage = null
            )
        }

        val connectUri = buildString {
            append("localpulse://connect?ip=").append(URLEncoder.encode(parsed.ip, "UTF-8"))
            append("&port=").append(parsed.port)
            append("&proto=").append(parsed.proto)
            if (parsed.pin.isNotBlank()) {
                append("&pin=").append(URLEncoder.encode(parsed.pin, "UTF-8"))
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            releaseJoinedNetwork()
            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(parsed.ssid)
                .apply {
                    if (parsed.passphrase.isNotBlank()) {
                        setWpa2Passphrase(parsed.passphrase)
                    }
                }
                .build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()

            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runCatching { cm.bindProcessToNetwork(network) }
                    _state.update {
                        it.copy(
                            isJoiningHotspot = false,
                            joinedHotspotSsid = parsed.ssid,
                            statusMessage = "Connected to ${parsed.ssid}"
                        )
                    }
                    scope.launch(Dispatchers.Main) {
                        delay(450L)
                        onConnectedToAp(connectUri)
                    }
                }

                override fun onUnavailable() {
                    _state.update {
                        it.copy(
                            isJoiningHotspot = false,
                            errorMessage = "Could not join ${parsed.ssid} — approve system Wi-Fi prompt"
                        )
                    }
                    scope.launch(Dispatchers.Main) {
                        onFailed("Could not join ${parsed.ssid}")
                    }
                }

                override fun onLost(network: Network) {
                    runCatching { cm.bindProcessToNetwork(null) }
                    _state.update { it.copy(joinedHotspotSsid = null) }
                }
            }
            joinedNetworkCallback = cb
            runCatching {
                cm.requestNetwork(request, cb, 20_000)
            }.onFailure { err ->
                _state.update { it.copy(isJoiningHotspot = false, errorMessage = err.message) }
                onFailed(err.message ?: "Hotspot join error")
            }
        } else {
            // Android 7-9 fallback via WifiConfiguration
            scope.launch(Dispatchers.IO) {
                val cfg = WifiConfiguration().apply {
                    SSID = "\"${parsed.ssid}\""
                    if (parsed.passphrase.isNotBlank()) {
                        preSharedKey = "\"${parsed.passphrase}\""
                    } else {
                        allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                    }
                }
                val netId = wm.addNetwork(cfg)
                if (netId == -1) {
                    _state.update { it.copy(isJoiningHotspot = false, errorMessage = "Failed to add Wi-Fi config") }
                    launch(Dispatchers.Main) { onFailed("Failed to join ${parsed.ssid}") }
                    return@launch
                }
                wm.disconnect()
                wm.enableNetwork(netId, true)
                wm.reconnect()
                delay(2200L)
                _state.update {
                    it.copy(
                        isJoiningHotspot = false,
                        joinedHotspotSsid = parsed.ssid,
                        statusMessage = "Connected to ${parsed.ssid}"
                    )
                }
                launch(Dispatchers.Main) { onConnectedToAp(connectUri) }
            }
        }
    }

    fun releaseJoinedNetwork() {
        val cm = connectivityManager ?: return
        runCatching { cm.bindProcessToNetwork(null) }
        joinedNetworkCallback?.let { cb ->
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        joinedNetworkCallback = null
    }

    fun release() {
        releaseJoinedNetwork()
        stopLocalHotspot()
    }

    private fun findBestHotspotLocalIp(): String {
        val candidates = mutableListOf<Pair<String, String>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                for (addr in iface.inetAddresses) {
                    val host = addr.hostAddress ?: continue
                    if (addr is java.net.Inet4Address && !host.startsWith("127.")) {
                        candidates.add(name to host)
                    }
                }
            }
        }
        // Prefer SoftAP interface names (`ap*`, `swlan*`, `wlan1`) or standard Android hotspot ranges (`192.168.43.*`, `192.168.*.1`)
        return candidates.firstOrNull { (n, ip) ->
            (n.startsWith("ap") || n.contains("swlan") || n == "wlan1" || ip.startsWith("192.168.43."))
        }?.second
            ?: candidates.firstOrNull { (_, ip) -> ip.endsWith(".1") && ip.startsWith("192.168.") }?.second
            ?: candidates.firstOrNull()?.second
            ?: ""
    }
}

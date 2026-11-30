package com.example.network

import android.content.Context
import android.net.wifi.WifiManager
import com.example.model.AppSettings
import com.example.model.DeviceInfoDto
import com.example.model.DiscoveredDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * LocalSend v2 compatible LAN discovery over UDP Multicast (224.0.0.167:53317)
 * plus HTTP peer probing for manual IP:Port connections.
 */
class LanDiscoveryManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsProvider: () -> AppSettings
) {
    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val dtoAdapter = NetworkUtils.moshi.adapter(DeviceInfoDto::class.java)
    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .build()

    private var listenerJob: Job? = null
    private var announceJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var multicastSocket: MulticastSocket? = null

    fun start() {
        if (listenerJob?.isActive == true) return
        _isScanning.value = true

        acquireMulticastLock()

        listenerJob = scope.launch(Dispatchers.IO) {
            var socket: MulticastSocket? = null
            try {
                socket = MulticastSocket(null).apply {
                    reuseAddress = true
                    soTimeout = 1500
                    bind(InetSocketAddress(MULTICAST_PORT))
                }
                val group = InetAddress.getByName(MULTICAST_GROUP)
                runCatching { socket.joinGroup(group) }
                multicastSocket = socket

                val buffer = ByteArray(8192)
                while (isActive) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress ?: continue
                        val json = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                        val info = runCatching { dtoAdapter.fromJson(json) }.getOrNull() ?: continue
                        val self = settingsProvider()
                        if (info.fingerprint == self.fingerprint) continue

                        upsertDevice(
                            DiscoveredDevice(
                                alias = info.alias,
                                ip = senderIp,
                                port = info.port,
                                fingerprint = info.fingerprint,
                                deviceModel = info.deviceModel,
                                deviceType = info.deviceType,
                                protocol = info.protocol,
                                supportsResume = info.resumableV1,
                                isManual = false,
                                lastSeenMs = System.currentTimeMillis()
                            )
                        )

                        // Reply with our own presence if peer announced itself
                        if (info.announce == true) {
                            scope.launch(Dispatchers.IO) {
                                replyDirectRegister(senderIp, info.port)
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        pruneStaleDevices()
                    } catch (_: Exception) {
                        if (!isActive) break
                        delay(500)
                    }
                }
            } catch (_: Exception) {
                // Multicast unavailable on this interface/emulator; manual IP connect still works
            } finally {
                runCatching { socket?.close() }
                multicastSocket = null
            }
        }

        announceJob = scope.launch(Dispatchers.IO) {
            delay(300)
            while (isActive) {
                sendMulticastAnnouncement(announce = true)
                delay(6_000)
            }
        }
    }

    fun stop() {
        _isScanning.value = false
        listenerJob?.cancel()
        announceJob?.cancel()
        listenerJob = null
        announceJob = null
        runCatching { multicastSocket?.close() }
        multicastSocket = null
        releaseMulticastLock()
    }

    fun triggerImmediateScan() {
        scope.launch(Dispatchers.IO) {
            sendMulticastAnnouncement(announce = true)
            delay(800)
            sendMulticastAnnouncement(announce = true)
        }
    }

    fun registerIncomingPeer(info: DeviceInfoDto, ip: String) {
        val self = settingsProvider()
        if (info.fingerprint == self.fingerprint && ip != "127.0.0.1") return
        upsertDevice(
            DiscoveredDevice(
                alias = info.alias,
                ip = ip,
                port = info.port,
                fingerprint = info.fingerprint,
                deviceModel = info.deviceModel,
                deviceType = info.deviceType,
                protocol = info.protocol,
                supportsResume = info.resumableV1,
                isManual = false,
                lastSeenMs = System.currentTimeMillis()
            )
        )
    }

    /**
     * Probes an explicit IP:Port over HTTP `/api/localsend/v2/info` and registers it in the peer list.
     * Supports connecting to other devices across subnets or 127.0.0.1 for local loopback verification.
     */
    suspend fun probeManualPeer(ip: String, port: Int): Result<DiscoveredDevice> = withContext(Dispatchers.IO) {
        val cleanIp = ip.trim()
        if (cleanIp.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Enter a valid IP address"))
        }
        val url = "http://$cleanIp:$port/api/localsend/v2/info"
        val req = Request.Builder().url(url).get().build()
        runCatching {
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Peer returned HTTP ${resp.code}")
                }
                val body = resp.body?.string() ?: throw IllegalStateException("Empty peer response")
                val info = dtoAdapter.fromJson(body) ?: throw IllegalStateException("Invalid peer JSON")
                val device = DiscoveredDevice(
                    alias = info.alias,
                    ip = cleanIp,
                    port = info.port.takeIf { it in 1024..65535 } ?: port,
                    fingerprint = info.fingerprint,
                    deviceModel = info.deviceModel,
                    deviceType = info.deviceType,
                    protocol = "http",
                    supportsResume = info.resumableV1,
                    isManual = true,
                    lastSeenMs = System.currentTimeMillis()
                )
                upsertDevice(device)
                device
            }
        }
    }

    private fun sendMulticastAnnouncement(announce: Boolean) {
        runCatching {
            val settings = settingsProvider()
            val payload = DeviceInfoDto(
                alias = settings.alias,
                version = "2.1",
                deviceModel = NetworkUtils.getDeviceModel(),
                deviceType = "mobile",
                fingerprint = settings.fingerprint,
                port = settings.port,
                protocol = "http",
                download = false,
                announce = announce,
                resumableV1 = true
            )
            val bytes = dtoAdapter.toJson(payload).toByteArray(Charsets.UTF_8)
            val group = InetAddress.getByName(MULTICAST_GROUP)
            val packet = DatagramPacket(bytes, bytes.size, group, MULTICAST_PORT)
            val sock = multicastSocket
            if (sock != null && !sock.isClosed) {
                sock.send(packet)
            } else {
                MulticastSocket().use { temp ->
                    temp.timeToLive = 2
                    temp.send(packet)
                }
            }
        }
    }

    private fun replyDirectRegister(peerIp: String, peerPort: Int) {
        runCatching {
            val settings = settingsProvider()
            val payload = DeviceInfoDto(
                alias = settings.alias,
                version = "2.1",
                deviceModel = NetworkUtils.getDeviceModel(),
                deviceType = "mobile",
                fingerprint = settings.fingerprint,
                port = settings.port,
                protocol = "http",
                download = false,
                announce = false,
                resumableV1 = true
            )
            val body = dtoAdapter.toJson(payload)
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("http://$peerIp:$peerPort/api/localsend/v2/register")
                .post(body)
                .build()
            probeClient.newCall(req).execute().close()
        }
    }

    private fun upsertDevice(device: DiscoveredDevice) {
        val current = _devices.value.toMutableList()
        val idx = current.indexOfFirst {
            it.fingerprint == device.fingerprint && it.ip == device.ip
        }
        if (idx >= 0) {
            val existing = current[idx]
            current[idx] = device.copy(isManual = existing.isManual || device.isManual)
        } else {
            current.add(device)
        }
        _devices.value = current.sortedByDescending { it.lastSeenMs }
    }

    private fun pruneStaleDevices() {
        val now = System.currentTimeMillis()
        val filtered = _devices.value.filter { it.isManual || (now - it.lastSeenMs) < 35_000L }
        if (filtered.size != _devices.value.size) {
            _devices.value = filtered
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("LocalPulse::MulticastLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    companion object {
        const val MULTICAST_GROUP = "224.0.0.167"
        const val MULTICAST_PORT = 53317
    }
}

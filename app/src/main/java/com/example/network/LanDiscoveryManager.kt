package com.example.network

import android.content.Context
import android.net.wifi.WifiManager
import com.example.data.DeviceHealthSnapshot
import com.example.model.AppSettings
import com.example.model.DeviceInfoDto
import com.example.model.DiscoveredDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 3-Layer Zero-Config LAN & Mobile Hotspot Discovery Engine (LocalSend v2 compatible):
 * 1. Per-Interface UDP Multicast (`224.0.0.167:53317`): explicitly joins and transmits on EVERY
 *    active Wi-Fi and Android SoftAP/Hotspot interface (`ap0`, `swlan0`, `wlan0`, etc.) so
 *    multicast is never misrouted over mobile data (`rmnet`).
 * 2. Per-Interface Directed Subnet UDP Broadcast (`x.y.z.255:53317`): fallback for OEM hotspots
 *    that filter multicast group forwarding between SoftAP and connected clients.
 * 3. Fast Parallel HTTP Subnet & Gateway Sweep (`POST /api/localsend/v2/register`): immediately
 *    probes hotspot gateway (`.1`) and sweeps the active `/24` LAN/hotspot subnet with bounded
 *    concurrency, discovering & mutually registering peers in ~1.5s even if all UDP is blocked!
 */
class LanDiscoveryManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsProvider: () -> AppSettings,
    private val healthProvider: () -> DeviceHealthSnapshot? = { null }
) {
    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val dtoAdapter = NetworkUtils.moshi.adapter(DeviceInfoDto::class.java)

    private val probeClient = TlsCertManager.configureLanClient(
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
    ).build()

    // Ultra-fast client dedicated to LAN/Hotspot subnet sweeping (local RTT is < 20ms)
    private val fastSweepClient = TlsCertManager.configureLanClient(
        OkHttpClient.Builder()
            .connectTimeout(420, TimeUnit.MILLISECONDS)
            .readTimeout(700, TimeUnit.MILLISECONDS)
            .writeTimeout(500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
    ).build()

    private var listenerJob: Job? = null
    private var announceJob: Job? = null
    private var sweepJob: Job? = null
    private val sweepInProgress = AtomicBoolean(false)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var multicastSocket: MulticastSocket? = null
    private val joinedInterfaceNames = HashSet<String>()

    fun start() {
        if (listenerJob?.isActive == true) return
        _isScanning.value = true

        acquireMulticastLock()

        listenerJob = scope.launch(Dispatchers.IO) {
            var socket: MulticastSocket? = null
            try {
                socket = MulticastSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1500
                    bind(InetSocketAddress(MULTICAST_PORT))
                }
                multicastSocket = socket
                refreshMulticastMemberships(socket)

                val buffer = ByteArray(8192)
                var lastMembershipRefresh = System.currentTimeMillis()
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
                                lastSeenMs = System.currentTimeMillis(),
                                batteryPercent = info.batteryPercent,
                                isCharging = info.isCharging,
                                freeStorageBytes = info.freeStorageBytes,
                                totalStorageBytes = info.totalStorageBytes
                            )
                        )

                        if (info.announce == true) {
                            scope.launch(Dispatchers.IO) {
                                replyDirectRegister(senderIp, info.port, info.protocol)
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        pruneStaleDevices()
                        val now = System.currentTimeMillis()
                        if (now - lastMembershipRefresh >= 6_000L) {
                            // Picks up newly enabled Mobile Hotspot interfaces automatically
                            refreshMulticastMemberships(socket)
                            lastMembershipRefresh = now
                        }
                    } catch (_: Exception) {
                        if (!isActive) break
                        delay(500)
                    }
                }
            } catch (_: Exception) {
                // Socket bind unavailable — HTTP subnet sweep & manual IP connect still work
            } finally {
                joinedInterfaceNames.clear()
                runCatching { socket?.close() }
                multicastSocket = null
            }
        }

        announceJob = scope.launch(Dispatchers.IO) {
            delay(250)
            // Initial fast hotspot/LAN discovery sweep on startup
            triggerSubnetSweep()
            var tick = 0
            while (isActive) {
                sendAllInterfaceAnnouncements(announce = true)
                // Re-probe gateway + subnet periodically (more frequently when no peers found yet)
                if (tick % 3 == 0 && (_devices.value.isEmpty() || tick % 9 == 0)) {
                    triggerSubnetSweep()
                }
                tick++
                delay(5_000)
            }
        }
    }

    fun stop() {
        _isScanning.value = false
        listenerJob?.cancel()
        announceJob?.cancel()
        sweepJob?.cancel()
        listenerJob = null
        announceJob = null
        sweepJob = null
        joinedInterfaceNames.clear()
        runCatching { multicastSocket?.close() }
        multicastSocket = null
        releaseMulticastLock()
    }

    fun triggerImmediateScan() {
        scope.launch(Dispatchers.IO) {
            multicastSocket?.let { refreshMulticastMemberships(it) }
            sendAllInterfaceAnnouncements(announce = true)
            triggerSubnetSweep()
            delay(700)
            sendAllInterfaceAnnouncements(announce = true)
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
                lastSeenMs = System.currentTimeMillis(),
                batteryPercent = info.batteryPercent,
                isCharging = info.isCharging,
                freeStorageBytes = info.freeStorageBytes,
                totalStorageBytes = info.totalStorageBytes
            )
        )
    }

    /**
     * Probes an explicit IP:Port over HTTP or HTTPS `/api/localsend/v2/info` and registers it in the peer list.
     */
    suspend fun probeManualPeer(
        ip: String,
        port: Int,
        preferredProtocol: String? = null
    ): Result<DiscoveredDevice> = withContext(Dispatchers.IO) {
        val cleanIp = ip.trim()
        if (cleanIp.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Enter a valid IP address"))
        }
        val schemes = when (preferredProtocol?.lowercase()) {
            "https" -> listOf("https", "http")
            "http" -> listOf("http", "https")
            else -> if (settingsProvider().httpsEnabled) listOf("https", "http") else listOf("http", "https")
        }

        var lastError: Throwable? = null
        for (scheme in schemes) {
            val url = "$scheme://$cleanIp:$port/api/localsend/v2/info"
            val req = Request.Builder().url(url).get().build()
            val attempt = runCatching {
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
                        protocol = info.protocol.ifBlank { scheme },
                        supportsResume = info.resumableV1,
                        isManual = true,
                        lastSeenMs = System.currentTimeMillis(),
                        batteryPercent = info.batteryPercent,
                        isCharging = info.isCharging,
                        freeStorageBytes = info.freeStorageBytes,
                        totalStorageBytes = info.totalStorageBytes
                    )
                    upsertDevice(device)
                    device
                }
            }
            if (attempt.isSuccess) return@withContext attempt
            lastError = attempt.exceptionOrNull()
        }
        Result.failure(lastError ?: IllegalStateException("Could not reach $cleanIp:$port"))
    }

    /**
     * Joins the LocalSend multicast group on EVERY active Wi-Fi & Hotspot interface.
     */
    private fun refreshMulticastMemberships(socket: MulticastSocket) {
        val groupAddr = runCatching {
            InetSocketAddress(InetAddress.getByName(MULTICAST_GROUP), MULTICAST_PORT)
        }.getOrNull() ?: return

        val interfaces = NetworkUtils.getActiveLanInterfaces()
        if (interfaces.isEmpty()) {
            runCatching { socket.joinGroup(InetAddress.getByName(MULTICAST_GROUP)) }
            return
        }

        val currentNames = interfaces.map { it.name }.toSet()
        joinedInterfaceNames.retainAll(currentNames)

        for (info in interfaces) {
            if (joinedInterfaceNames.contains(info.name)) continue
            runCatching {
                socket.joinGroup(groupAddr, info.networkInterface)
                joinedInterfaceNames.add(info.name)
            }
        }
    }

    /**
     * Broadcasts LocalSend v2 presence via:
     * 1) Explicit per-interface UDP Multicast (fixes Android Hotspot routing over rmnet)
     * 2) Explicit per-interface Directed Subnet Broadcast (x.y.z.255:53317)
     */
    private fun sendAllInterfaceAnnouncements(announce: Boolean) {
        val bytes = buildAnnouncementJson(announce).toByteArray(Charsets.UTF_8)
        val group = runCatching { InetAddress.getByName(MULTICAST_GROUP) }.getOrNull() ?: return
        val interfaces = NetworkUtils.getActiveLanInterfaces()

        if (interfaces.isEmpty()) {
            runCatching {
                MulticastSocket().use { temp ->
                    temp.timeToLive = 2
                    temp.send(DatagramPacket(bytes, bytes.size, group, MULTICAST_PORT))
                }
            }
            return
        }

        for (iface in interfaces) {
            // Layer 1: Multicast explicitly bound to this LAN/Hotspot interface
            runCatching {
                MulticastSocket().use { mSock ->
                    mSock.networkInterface = iface.networkInterface
                    mSock.timeToLive = 2
                    mSock.send(DatagramPacket(bytes, bytes.size, group, MULTICAST_PORT))
                }
            }

            // Layer 2: Directed Subnet Broadcast (e.g., 192.168.43.255:53317)
            val bcast = iface.broadcastAddress
            if (!bcast.isNullOrBlank()) {
                runCatching {
                    val localInet = InetAddress.getByName(iface.ipAddress)
                    val bcastInet = InetAddress.getByName(bcast)
                    DatagramSocket(InetSocketAddress(localInet, 0)).use { dSock ->
                        dSock.broadcast = true
                        dSock.send(DatagramPacket(bytes, bytes.size, bcastInet, MULTICAST_PORT))
                    }
                }
            }
        }
    }

    /**
     * Layer 3: Fast parallel HTTP `/api/localsend/v2/register` sweep across active Wi-Fi & Hotspot
     * `/24` subnets. Immediately probes `.1` (Hotspot host IP!) first for near-instant (<50ms)
     * hotspot discovery, then sweeps remaining `/24` addresses with bounded concurrency.
     */
    private fun triggerSubnetSweep() {
        if (!sweepInProgress.compareAndSet(false, true)) return
        sweepJob = scope.launch(Dispatchers.IO) {
            try {
                val settings = settingsProvider()
                val targetPort = settings.port
                val payloadJson = buildAnnouncementJson(announce = false)
                val interfaces = NetworkUtils.getActiveLanInterfaces()
                if (interfaces.isEmpty()) return@launch

                val selfIps = interfaces.map { it.ipAddress }.toSet()
                val candidateIps = LinkedHashSet<String>()

                // Phase A0: Read kernel ARP neighbor table (/proc/net/arp) for instant USB Tethering / Hotspot peer IP hits
                runCatching {
                    java.io.File("/proc/net/arp").forEachLine { line ->
                        val ip = line.trim().substringBefore(' ').trim()
                        if (ip.count { it == '.' } == 3 && !selfIps.contains(ip) && ip != "0.0.0.0") {
                            candidateIps.add(ip)
                        }
                    }
                }

                // Phase A1: Prioritize Hotspot / Router gateways (.1) and Android USB Tethering DHCP hosts (.129, .2, .10, .100, .42)
                val fastOffsets = intArrayOf(1, 129, 2, 10, 100, 42, 128, 130)
                for (iface in interfaces) {
                    val prefix = ipv4Prefix24(iface.ipAddress) ?: continue
                    for (host in fastOffsets) {
                        val candidate = "$prefix.$host"
                        if (!selfIps.contains(candidate)) candidateIps.add(candidate)
                    }
                }

                // Phase B: Add remaining hosts on up to 3 highest-priority USB/Hotspot/LAN /24 subnets
                for (iface in interfaces.take(3)) {
                    val prefix = ipv4Prefix24(iface.ipAddress) ?: continue
                    for (host in 2..254) {
                        val ip = "$prefix.$host"
                        if (!selfIps.contains(ip)) candidateIps.add(ip)
                    }
                }

                val semaphore = Semaphore(48)
                coroutineScope {
                    for (ip in candidateIps) {
                        if (!isActive) break
                        launch(Dispatchers.IO) {
                            semaphore.withPermit {
                                probeAndRegisterFast(ip, targetPort, payloadJson, settings.fingerprint)
                            }
                        }
                    }
                }
            } finally {
                sweepInProgress.set(false)
            }
        }
    }

    private fun probeAndRegisterFast(
        peerIp: String,
        peerPort: Int,
        selfPayloadJson: String,
        selfFingerprint: String
    ) {
        val schemes = if (settingsProvider().httpsEnabled) listOf("https", "http") else listOf("http", "https")
        for (scheme in schemes) {
            val found = runCatching {
                val body = selfPayloadJson.toRequestBody("application/json; charset=utf-8".toMediaType())
                val req = Request.Builder()
                    .url("$scheme://$peerIp:$peerPort/api/localsend/v2/register")
                    .post(body)
                    .build()
                fastSweepClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val respBody = resp.body?.string() ?: return@use false
                    val info = dtoAdapter.fromJson(respBody) ?: return@use false
                    if (info.fingerprint == selfFingerprint) return@use true
                    upsertDevice(
                        DiscoveredDevice(
                            alias = info.alias,
                            ip = peerIp,
                            port = info.port.takeIf { it in 1024..65535 } ?: peerPort,
                            fingerprint = info.fingerprint,
                            deviceModel = info.deviceModel,
                            deviceType = info.deviceType,
                            protocol = info.protocol.ifBlank { scheme },
                            supportsResume = info.resumableV1,
                            isManual = false,
                            lastSeenMs = System.currentTimeMillis(),
                            batteryPercent = info.batteryPercent,
                            isCharging = info.isCharging,
                            freeStorageBytes = info.freeStorageBytes,
                            totalStorageBytes = info.totalStorageBytes
                        )
                    )
                    true
                }
            }.getOrDefault(false)
            if (found) return
        }
    }

    private fun replyDirectRegister(peerIp: String, peerPort: Int, peerProtocol: String = "http") {
        val scheme = if (peerProtocol.equals("https", ignoreCase = true)) "https" else "http"
        runCatching {
            val body = buildAnnouncementJson(announce = false)
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("$scheme://$peerIp:$peerPort/api/localsend/v2/register")
                .post(body)
                .build()
            probeClient.newCall(req).execute().close()
        }
    }

    private fun buildAnnouncementJson(announce: Boolean): String {
        val settings = settingsProvider()
        val health = healthProvider()
        val payload = DeviceInfoDto(
            alias = settings.alias,
            version = "2.1",
            deviceModel = NetworkUtils.getDeviceModel(),
            deviceType = "mobile",
            fingerprint = settings.fingerprint,
            port = settings.port,
            protocol = if (settings.httpsEnabled) "https" else "http",
            download = false,
            announce = announce,
            resumableV1 = true,
            batteryPercent = health?.batteryPercent?.takeIf { it in 0..100 },
            isCharging = health?.isCharging,
            freeStorageBytes = health?.freeStorageBytes?.takeIf { it > 0L },
            totalStorageBytes = health?.totalStorageBytes?.takeIf { it > 0L }
        )
        return dtoAdapter.toJson(payload)
    }

    private fun ipv4Prefix24(ip: String): String? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}"
    }

    private fun upsertDevice(device: DiscoveredDevice) {
        val current = _devices.value.toMutableList()
        val idx = current.indexOfFirst {
            it.fingerprint == device.fingerprint && it.ip == device.ip
        }
        if (idx >= 0) {
            val existing = current[idx]
            current[idx] = device.copy(
                isManual = existing.isManual || device.isManual,
                batteryPercent = device.batteryPercent ?: existing.batteryPercent,
                isCharging = device.isCharging ?: existing.isCharging,
                freeStorageBytes = device.freeStorageBytes ?: existing.freeStorageBytes,
                totalStorageBytes = device.totalStorageBytes ?: existing.totalStorageBytes
            )
        } else {
            current.add(device)
        }
        _devices.value = current.sortedByDescending { it.lastSeenMs }
    }

    private fun pruneStaleDevices() {
        val now = System.currentTimeMillis()
        val filtered = _devices.value.filter { it.isManual || (now - it.lastSeenMs) < 40_000L }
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

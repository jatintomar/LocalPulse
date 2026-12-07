package com.example.network

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class UsbAoaRole {
    IDLE,
    HOST,
    ACCESSORY
}

data class UsbAoaLinkState(
    val isConnected: Boolean = false,
    val isConnecting: Boolean = false,
    val role: UsbAoaRole = UsbAoaRole.IDLE,
    val peerName: String = "",
    val localBridgePort: Int = UsbAoaBulkTransport.LOCAL_BRIDGE_PORT,
    val statusText: String = "Plug a USB-C cable between two phones for tether-free direct transfer",
    val bytesPerSecond: Long = 0L,
    val totalBytesMoved: Long = 0L,
    val attachedUsbDeviceCount: Int = 0,
    val hasAccessoryAttached: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Non-Root Direct USB-C Raw Bulk Transport (Android Open Accessory 2.0 — ZERO USB Tethering):
 *
 * - Host Phone (`UsbManager` + `UsbDevice`): Performs AOA 2.0 handshake (control requests 51/52/53),
 *   claims Bulk IN/OUT endpoints on the re-enumerated AOA device (VID 0x18D1, PID 0x2D00/0x2D01),
 *   and opens a local loopback TCP bridge on `127.0.0.1:53321`.
 * - Accessory Phone (`UsbAccessory`): Opens the kernel `/dev/usb_accessory` bulk file descriptor
 *   and forwards multiplexed channels straight to the phone's local `LocalSendServer` (`127.0.0.1:port`).
 * - Because it never creates a competing Android network interface or uses USB Tethering, it runs
 *   100% simultaneously alongside Wi-Fi 6 LAN or Wi-Fi Direct 5 GHz for true non-root dual-path speed!
 */
class UsbAoaBulkTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val localServerPortProvider: () -> Int,
    private val onPeerReady: (bridgePort: Int, peerLabel: String) -> Unit = { _, _ -> }
) {
    companion object {
        const val LOCAL_BRIDGE_PORT = 53321
        private const val ACTION_USB_PERMISSION = "com.localpulse.app.USB_AOA_PERMISSION"

        // Google Android Open Accessory 2.0 VID / PIDs
        private const val AOA_VENDOR_ID = 0x18D1
        private const val AOA_PID_ACCESSORY = 0x2D00
        private const val AOA_PID_ACCESSORY_ADB = 0x2D01
        private const val AOA_PID_ACCESSORY_AUDIO = 0x2D04
        private const val AOA_PID_ACCESSORY_AUDIO_ADB = 0x2D05

        private const val AOA_REQ_GET_PROTOCOL = 51
        private const val AOA_REQ_SEND_STRING = 52
        private const val AOA_REQ_START_ACCESSORY = 53

        private const val AOA_MANUFACTURER = "LocalPulse"
        private const val AOA_MODEL = "DirectBulkLink"
        private const val AOA_DESCRIPTION = "LocalPulse High-Speed USB-C Bulk Bridge"
        private const val AOA_VERSION = "2.0"
        private const val AOA_URI = "https://localpulse.app"
        private const val AOA_SERIAL = "LP-AOA-2026"

        // Multiplexed framing protocol over raw USB Bulk
        private const val FRAME_MAGIC = 0x4C504132 // "LPA2"
        private const val FRAME_OPEN: Byte = 1
        private const val FRAME_DATA: Byte = 2
        private const val FRAME_CLOSE: Byte = 3
        private const val FRAME_PING: Byte = 4
        private const val MAX_BULK_PAYLOAD = 256 * 1024 // 256 KB per USB bulk frame
        private const val HEADER_SIZE = 13 // 4 magic + 4 channelId + 1 type + 4 payloadLen
    }

    private val usbManager: UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val _state = MutableStateFlow(UsbAoaLinkState())
    val state: StateFlow<UsbAoaLinkState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    private var transportJob: Job? = null
    private var hostConnection: UsbDeviceConnection? = null
    private var hostInterface: UsbInterface? = null
    private var accessoryPfd: ParcelFileDescriptor? = null
    private var bridgeServer: ServerSocket? = null

    private val nextChannelId = AtomicInteger(1)
    private val channels = ConcurrentHashMap<Int, Socket>()
    private val writeLock = Any()

    private val windowBytes = AtomicLong(0L)
    private val totalBytes = AtomicLong(0L)
    private val windowStartMs = AtomicLong(System.currentTimeMillis())

    private var receiverRegistered = false
    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        val device = getParcelableDevice(intent)
                        val accessory = getParcelableAccessory(intent)
                        if (accessory != null) {
                            startAccessorySession(accessory)
                        } else if (device != null) {
                            handlePermittedHostDevice(device)
                        }
                    } else {
                        _state.value = _state.value.copy(
                            isConnecting = false,
                            errorMessage = "USB permission declined — tap Direct USB-C Bulk again and tap Allow."
                        )
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    refreshHardwareProbe()
                    val device = getParcelableDevice(intent)
                    if (device != null && isAoaDevice(device) && !running.get()) {
                        requestOrStartHostDevice(device)
                    }
                }
                UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                    refreshHardwareProbe()
                    val accessory = getParcelableAccessory(intent)
                    if (accessory != null && !running.get()) {
                        requestOrStartAccessory(accessory)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED,
                UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                    disconnect()
                    refreshHardwareProbe()
                }
            }
        }
    }

    fun register() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(usbReceiver, filter)
            }
            receiverRegistered = true
        }
        refreshHardwareProbe()
    }

    fun unregister() {
        disconnect()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(usbReceiver) }
            receiverRegistered = false
        }
    }

    fun refreshHardwareProbe() {
        val mgr = usbManager ?: return
        val devices = runCatching { mgr.deviceList.values.toList() }.getOrDefault(emptyList())
        val accessories = runCatching { mgr.accessoryList?.toList().orEmpty() }.getOrDefault(emptyList())
        _state.value = _state.value.copy(
            attachedUsbDeviceCount = devices.size,
            hasAccessoryAttached = accessories.isNotEmpty()
        )
    }

    /**
     * One-tap Direct USB-C Bulk auto-connect:
     * - If an AOA Accessory is attached, starts Accessory (Receiver) bulk listener immediately.
     * - If a USB peer device is attached in USB Host mode, initiates AOA 2.0 switch & starts Host bridge.
     */
    fun autoConnectDirectUsb() {
        val mgr = usbManager
        if (mgr == null) {
            _state.value = _state.value.copy(errorMessage = "USB service unavailable on this device")
            return
        }
        refreshHardwareProbe()

        val accessory = runCatching { mgr.accessoryList?.firstOrNull() }.getOrNull()
        if (accessory != null) {
            requestOrStartAccessory(accessory)
            return
        }

        val devices = runCatching { mgr.deviceList.values.toList() }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            _state.value = _state.value.copy(
                isConnecting = false,
                statusText = "Waiting for USB-C peer… Plug both phones together (one phone becomes USB Host).",
                errorMessage = "No USB-C peer detected yet. Ensure OTG/USB Host is active on one phone or try flipping the USB-C cable role."
            )
            return
        }

        // Prefer already-switched AOA device first, otherwise first attached Android USB device
        val targetDevice = devices.firstOrNull { isAoaDevice(it) } ?: devices.first()
        requestOrStartHostDevice(targetDevice)
    }

    fun disconnect() {
        running.set(false)
        transportJob?.cancel()
        transportJob = null
        channels.values.forEach { runCatching { it.close() } }
        channels.clear()
        runCatching { bridgeServer?.close() }
        bridgeServer = null
        runCatching {
            hostInterface?.let { hostConnection?.releaseInterface(it) }
            hostConnection?.close()
        }
        hostInterface = null
        hostConnection = null
        runCatching { accessoryPfd?.close() }
        accessoryPfd = null
        _state.value = _state.value.copy(
            isConnected = false,
            isConnecting = false,
            role = UsbAoaRole.IDLE,
            bytesPerSecond = 0L,
            statusText = "Direct USB-C Bulk link disconnected"
        )
    }

    private fun isAoaDevice(device: UsbDevice): Boolean {
        return device.vendorId == AOA_VENDOR_ID &&
            (device.productId == AOA_PID_ACCESSORY ||
                device.productId == AOA_PID_ACCESSORY_ADB ||
                device.productId == AOA_PID_ACCESSORY_AUDIO ||
                device.productId == AOA_PID_ACCESSORY_AUDIO_ADB)
    }

    private fun requestOrStartHostDevice(device: UsbDevice) {
        val mgr = usbManager ?: return
        _state.value = _state.value.copy(
            isConnecting = true,
            errorMessage = null,
            statusText = "Requesting USB Host permission for ${device.productName ?: "USB Peer"}..."
        )
        if (mgr.hasPermission(device)) {
            handlePermittedHostDevice(device)
        } else {
            val pi = PendingIntent.getBroadcast(
                context,
                1001,
                Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
                PendingIntent.FLAG_MUTABLE
            )
            mgr.requestPermission(device, pi)
        }
    }

    private fun requestOrStartAccessory(accessory: UsbAccessory) {
        val mgr = usbManager ?: return
        _state.value = _state.value.copy(
            isConnecting = true,
            errorMessage = null,
            statusText = "Requesting USB Accessory permission..."
        )
        if (mgr.hasPermission(accessory)) {
            startAccessorySession(accessory)
        } else {
            val pi = PendingIntent.getBroadcast(
                context,
                1002,
                Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
                PendingIntent.FLAG_MUTABLE
            )
            mgr.requestPermission(accessory, pi)
        }
    }

    private fun handlePermittedHostDevice(device: UsbDevice) {
        scope.launch(Dispatchers.IO) {
            val mgr = usbManager ?: return@launch
            if (!isAoaDevice(device)) {
                _state.value = _state.value.copy(
                    isConnecting = true,
                    statusText = "Negotiating AOA 2.0 direct bulk mode (zero tethering)..."
                )
                val switched = negotiateAoaSwitch(mgr, device)
                if (!switched) {
                    _state.value = _state.value.copy(
                        isConnecting = false,
                        errorMessage = "Peer did not accept AOA 2.0 switch. Make sure LocalPulse is open on the other phone."
                    )
                    return@launch
                }
                _state.value = _state.value.copy(
                    statusText = "Peer switching to Direct USB Bulk mode… waiting for re-enumeration..."
                )
                // Wait up to 4 seconds for peer to re-enumerate with VID 0x18D1
                var aoaDev: UsbDevice? = null
                repeat(16) {
                    delay(250)
                    aoaDev = runCatching {
                        mgr.deviceList.values.firstOrNull { isAoaDevice(it) }
                    }.getOrNull()
                    if (aoaDev != null) return@repeat
                }
                val readyDev = aoaDev
                if (readyDev == null) {
                    _state.value = _state.value.copy(
                        isConnecting = false,
                        statusText = "Tap Allow on the other phone, then tap Direct USB-C Bulk once more."
                    )
                    return@launch
                }
                if (mgr.hasPermission(readyDev)) {
                    startHostBulkBridge(mgr, readyDev)
                } else {
                    requestOrStartHostDevice(readyDev)
                }
            } else {
                startHostBulkBridge(mgr, device)
            }
        }
    }

    private fun negotiateAoaSwitch(mgr: UsbManager, device: UsbDevice): Boolean {
        val conn = mgr.openDevice(device) ?: return false
        return try {
            val verBuf = ByteArray(2)
            val protoRes = conn.controlTransfer(
                UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_VENDOR,
                AOA_REQ_GET_PROTOCOL,
                0,
                0,
                verBuf,
                2,
                2000
            )
            if (protoRes < 0) return false
            val aoaVer = (verBuf[0].toInt() and 0xFF) or ((verBuf[1].toInt() and 0xFF) shl 8)
            if (aoaVer < 1) return false

            fun sendAoaString(index: Int, value: String) {
                val bytes = (value + "\u0000").toByteArray(Charsets.UTF_8)
                conn.controlTransfer(
                    UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR,
                    AOA_REQ_SEND_STRING,
                    0,
                    index,
                    bytes,
                    bytes.size,
                    2000
                )
            }
            sendAoaString(0, AOA_MANUFACTURER)
            sendAoaString(1, AOA_MODEL)
            sendAoaString(2, AOA_DESCRIPTION)
            sendAoaString(3, AOA_VERSION)
            sendAoaString(4, AOA_URI)
            sendAoaString(5, AOA_SERIAL)

            val startRes = conn.controlTransfer(
                UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR,
                AOA_REQ_START_ACCESSORY,
                0,
                0,
                null,
                0,
                2000
            )
            startRes >= 0
        } finally {
            runCatching { conn.close() }
        }
    }

    private fun startHostBulkBridge(mgr: UsbManager, device: UsbDevice) {
        disconnect()
        val conn = mgr.openDevice(device)
        if (conn == null) {
            _state.value = _state.value.copy(
                isConnecting = false,
                errorMessage = "Could not open USB Bulk device connection"
            )
            return
        }

        // Locate Bulk IN and Bulk OUT endpoints
        var chosenIface: UsbInterface? = null
        var bulkIn: UsbEndpoint? = null
        var bulkOut: UsbEndpoint? = null
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
                    else if (ep.direction == UsbConstants.USB_DIR_OUT) epOut = ep
                }
            }
            if (epIn != null && epOut != null) {
                chosenIface = iface
                bulkIn = epIn
                bulkOut = epOut
                break
            }
        }

        if (chosenIface == null || bulkIn == null || bulkOut == null || !conn.claimInterface(chosenIface, true)) {
            runCatching { conn.close() }
            _state.value = _state.value.copy(
                isConnecting = false,
                errorMessage = "USB peer does not expose AOA Bulk IN/OUT endpoints"
            )
            return
        }

        hostConnection = conn
        hostInterface = chosenIface
        running.set(true)
        totalBytes.set(0L)
        windowBytes.set(0L)
        windowStartMs.set(System.currentTimeMillis())

        val peerLabel = device.productName?.takeIf { it.isNotBlank() } ?: "USB-C Direct Peer"
        val writeFrame: (Int, Byte, ByteArray, Int) -> Unit = { chId, type, payload, len ->
            writeBulkFrameHost(conn, bulkOut, chId, type, payload, len)
        }

        transportJob = scope.launch(Dispatchers.IO) {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    runCatching { receiveBufferSize = TlsCertManager.TURBO_SOCKET_BUFFER_BYTES }
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), LOCAL_BRIDGE_PORT))
                }
                bridgeServer = server

                _state.value = _state.value.copy(
                    isConnected = true,
                    isConnecting = false,
                    role = UsbAoaRole.HOST,
                    peerName = peerLabel,
                    localBridgePort = LOCAL_BRIDGE_PORT,
                    statusText = "USB-C Direct Bulk Active (Host • No Tethering) ↔ $peerLabel",
                    errorMessage = null
                )
                onPeerReady(LOCAL_BRIDGE_PORT, "$peerLabel (USB-C Direct)")

                // Reader loop: Bulk IN -> local channel sockets
                launch(Dispatchers.IO) {
                    runHostBulkReaderLoop(conn, bulkIn)
                }

                // Accept local TCP connections on 127.0.0.1:53321 and multiplex them across USB Bulk OUT
                while (isActive && running.get() && !server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    val chId = nextChannelId.getAndIncrement()
                    runCatching {
                        client.tcpNoDelay = true
                        client.sendBufferSize = TlsCertManager.TURBO_SOCKET_BUFFER_BYTES
                        client.receiveBufferSize = TlsCertManager.TURBO_SOCKET_BUFFER_BYTES
                    }
                    channels[chId] = client
                    launch(Dispatchers.IO) {
                        pumpSocketToUsb(chId, client, writeFrame)
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    _state.value = _state.value.copy(
                        isConnected = false,
                        isConnecting = false,
                        errorMessage = e.message ?: "USB-C Bulk Host bridge closed"
                    )
                }
            } finally {
                disconnect()
            }
        }
    }

    private fun startAccessorySession(accessory: UsbAccessory) {
        disconnect()
        val mgr = usbManager ?: return
        val pfd = runCatching { mgr.openAccessory(accessory) }.getOrNull()
        if (pfd == null) {
            _state.value = _state.value.copy(
                isConnecting = false,
                errorMessage = "Could not open USB Accessory stream"
            )
            return
        }
        accessoryPfd = pfd
        running.set(true)
        totalBytes.set(0L)
        windowBytes.set(0L)
        windowStartMs.set(System.currentTimeMillis())

        val peerLabel = accessory.manufacturer?.takeIf { it.isNotBlank() } ?: "USB-C Host"
        val usbIn = BufferedInputStream(FileInputStream(pfd.fileDescriptor), MAX_BULK_PAYLOAD)
        val usbOut = BufferedOutputStream(FileOutputStream(pfd.fileDescriptor), MAX_BULK_PAYLOAD)

        val writeFrame: (Int, Byte, ByteArray, Int) -> Unit = { chId, type, payload, len ->
            writeBulkFrameStream(usbOut, chId, type, payload, len)
        }

        _state.value = _state.value.copy(
            isConnected = true,
            isConnecting = false,
            role = UsbAoaRole.ACCESSORY,
            peerName = peerLabel,
            statusText = "USB-C Direct Bulk Active (Receiver • No Tethering) ↔ $peerLabel",
            errorMessage = null
        )

        transportJob = scope.launch(Dispatchers.IO) {
            val dis = DataInputStream(usbIn)
            val payloadBuf = ByteArray(MAX_BULK_PAYLOAD)
            try {
                while (isActive && running.get()) {
                    val magic = dis.readInt()
                    if (magic != FRAME_MAGIC) {
                        throw IOException("Invalid USB AOA frame magic: 0x${Integer.toHexString(magic)}")
                    }
                    val chId = dis.readInt()
                    val type = dis.readByte()
                    val len = dis.readInt()
                    if (len < 0 || len > MAX_BULK_PAYLOAD) {
                        throw IOException("Invalid USB AOA frame payload length: $len")
                    }
                    if (len > 0) {
                        dis.readFully(payloadBuf, 0, len)
                        recordBytes(len.toLong())
                    }
                    when (type) {
                        FRAME_OPEN -> {
                            val targetPort = localServerPortProvider()
                            val localSock = runCatching {
                                Socket().apply {
                                    tcpNoDelay = true
                                    runCatching {
                                        sendBufferSize = TlsCertManager.TURBO_SOCKET_BUFFER_BYTES
                                        receiveBufferSize = TlsCertManager.TURBO_SOCKET_BUFFER_BYTES
                                    }
                                    connect(InetSocketAddress("127.0.0.1", targetPort), 5000)
                                }
                            }.getOrNull()
                            if (localSock != null) {
                                channels[chId] = localSock
                                launch(Dispatchers.IO) {
                                    pumpSocketToUsb(chId, localSock, writeFrame, sendOpenHeader = false)
                                }
                            } else {
                                writeFrame(chId, FRAME_CLOSE, ByteArray(0), 0)
                            }
                        }
                        FRAME_DATA -> {
                            val sock = channels[chId]
                            if (sock != null && len > 0) {
                                runCatching {
                                    sock.getOutputStream().write(payloadBuf, 0, len)
                                }.onFailure {
                                    channels.remove(chId)?.let { runCatching { it.close() } }
                                    writeFrame(chId, FRAME_CLOSE, ByteArray(0), 0)
                                }
                            }
                        }
                        FRAME_CLOSE -> {
                            channels.remove(chId)?.let { runCatching { it.close() } }
                        }
                        FRAME_PING -> Unit
                    }
                }
            } catch (_: Exception) {
                // Accessory disconnected
            } finally {
                disconnect()
            }
        }
    }

    private fun runHostBulkReaderLoop(conn: UsbDeviceConnection, bulkIn: UsbEndpoint) {
        val chunkBuf = ByteArray(MAX_BULK_PAYLOAD + HEADER_SIZE)
        val headerBuf = ByteArray(HEADER_SIZE)
        val payloadBuf = ByteArray(MAX_BULK_PAYLOAD)
        var ringBuf = ByteArray(MAX_BULK_PAYLOAD * 2)
        var ringRead = 0
        var ringWrite = 0

        fun ensureBytes(needed: Int): Boolean {
            while (ringWrite - ringRead < needed) {
                if (!running.get()) return false
                if (ringRead > 0) {
                    val avail = ringWrite - ringRead
                    if (avail > 0) System.arraycopy(ringBuf, ringRead, ringBuf, 0, avail)
                    ringRead = 0
                    ringWrite = avail
                }
                if (ringBuf.size - ringWrite < chunkBuf.size) {
                    val grown = ByteArray(maxOf(ringBuf.size * 2, ringWrite + chunkBuf.size))
                    System.arraycopy(ringBuf, 0, grown, 0, ringWrite)
                    ringBuf = grown
                }
                val n = conn.bulkTransfer(bulkIn, chunkBuf, chunkBuf.size, 2500)
                if (n > 0) {
                    System.arraycopy(chunkBuf, 0, ringBuf, ringWrite, n)
                    ringWrite += n
                    recordBytes(n.toLong())
                } else if (n < 0 && !running.get()) {
                    return false
                }
            }
            return true
        }

        while (running.get()) {
            if (!ensureBytes(HEADER_SIZE)) break
            System.arraycopy(ringBuf, ringRead, headerBuf, 0, HEADER_SIZE)
            ringRead += HEADER_SIZE

            val bb = ByteBuffer.wrap(headerBuf).order(ByteOrder.BIG_ENDIAN)
            val magic = bb.int
            if (magic != FRAME_MAGIC) {
                throw IOException("Invalid USB AOA host frame magic: 0x${Integer.toHexString(magic)}")
            }
            val chId = bb.int
            val type = bb.get()
            val len = bb.int
            if (len < 0 || len > MAX_BULK_PAYLOAD) {
                throw IOException("Invalid USB AOA host frame payload length: $len")
            }
            if (len > 0) {
                if (!ensureBytes(len)) break
                System.arraycopy(ringBuf, ringRead, payloadBuf, 0, len)
                ringRead += len
            }

            when (type) {
                FRAME_DATA -> {
                    val sock = channels[chId]
                    if (sock != null && len > 0) {
                        runCatching {
                            sock.getOutputStream().write(payloadBuf, 0, len)
                        }.onFailure {
                            channels.remove(chId)?.let { runCatching { it.close() } }
                        }
                    }
                }
                FRAME_CLOSE -> {
                    channels.remove(chId)?.let { runCatching { it.close() } }
                }
            }
        }
    }

    private fun pumpSocketToUsb(
        chId: Int,
        socket: Socket,
        writeFrame: (Int, Byte, ByteArray, Int) -> Unit,
        sendOpenHeader: Boolean = true
    ) {
        val buf = ByteArray(MAX_BULK_PAYLOAD)
        var usbWriteFailed = false
        try {
            if (sendOpenHeader) {
                runCatching { writeFrame(chId, FRAME_OPEN, ByteArray(0), 0) }.onFailure {
                    usbWriteFailed = true
                    throw it
                }
            }
            val inp = socket.getInputStream()
            while (running.get() && !socket.isClosed) {
                val n = inp.read(buf)
                if (n <= 0) break
                runCatching { writeFrame(chId, FRAME_DATA, buf, n) }.onFailure {
                    usbWriteFailed = true
                    throw it
                }
                recordBytes(n.toLong())
            }
        } catch (_: Exception) {
            if (usbWriteFailed && running.get()) {
                disconnect()
            }
        } finally {
            channels.remove(chId)
            if (!usbWriteFailed && running.get()) {
                runCatching { writeFrame(chId, FRAME_CLOSE, ByteArray(0), 0) }
            }
            runCatching { socket.close() }
        }
    }

    private fun writeBulkFrameHost(
        conn: UsbDeviceConnection,
        bulkOut: UsbEndpoint,
        chId: Int,
        type: Byte,
        payload: ByteArray,
        len: Int
    ) {
        val frame = ByteArray(HEADER_SIZE + len)
        val bb = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(FRAME_MAGIC)
        bb.putInt(chId)
        bb.put(type)
        bb.putInt(len)
        if (len > 0) System.arraycopy(payload, 0, frame, HEADER_SIZE, len)

        var partialStall = false
        var stalledCode: Int? = null
        synchronized(writeLock) {
            var offset = 0
            while (offset < frame.size && running.get()) {
                val sliceLen = minOf(MAX_BULK_PAYLOAD, frame.size - offset)
                val sent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
                    conn.bulkTransfer(bulkOut, frame, offset, sliceLen, 5000)
                } else {
                    val tmp = frame.copyOfRange(offset, offset + sliceLen)
                    conn.bulkTransfer(bulkOut, tmp, sliceLen, 5000)
                }
                if (sent <= 0) {
                    stalledCode = sent
                    if (offset > 0) {
                        partialStall = true
                        running.set(false)
                    }
                    break
                }
                offset += sent
            }
        }
        if (partialStall) {
            runCatching { disconnect() }
            throw IOException("USB Bulk write stalled mid-frame; reset transport")
        }
        stalledCode?.let { code ->
            throw IOException("USB Bulk write stalled ($code)")
        }
        if (!running.get()) {
            throw IOException("USB Bulk transport closed")
        }
    }

    private fun writeBulkFrameStream(
        out: BufferedOutputStream,
        chId: Int,
        type: Byte,
        payload: ByteArray,
        len: Int
    ) {
        val header = ByteArray(HEADER_SIZE)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(FRAME_MAGIC)
        bb.putInt(chId)
        bb.put(type)
        bb.putInt(len)
        synchronized(writeLock) {
            out.write(header)
            if (len > 0) out.write(payload, 0, len)
            out.flush()
        }
    }

    private fun recordBytes(delta: Long) {
        if (delta <= 0L) return
        val total = totalBytes.addAndGet(delta)
        val win = windowBytes.addAndGet(delta)
        val now = System.currentTimeMillis()
        val start = windowStartMs.get()
        val elapsed = now - start
        if (elapsed >= 500L && windowStartMs.compareAndSet(start, now)) {
            val speed = (win * 1000L) / elapsed.coerceAtLeast(1L)
            windowBytes.set(0L)
            _state.value = _state.value.copy(
                bytesPerSecond = speed,
                totalBytesMoved = total
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun getParcelableDevice(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    @Suppress("DEPRECATION")
    private fun getParcelableAccessory(intent: Intent): UsbAccessory? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }
    }
}

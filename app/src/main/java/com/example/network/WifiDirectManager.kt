package com.example.network

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.NetworkInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class WifiDirectPeer(
    val deviceName: String,
    val deviceAddress: String,
    val status: Int
) {
    val statusLabel: String
        get() = when (status) {
            WifiP2pDevice.CONNECTED -> "Connected"
            WifiP2pDevice.INVITED -> "Invited"
            WifiP2pDevice.FAILED -> "Failed"
            WifiP2pDevice.AVAILABLE -> "Available"
            WifiP2pDevice.UNAVAILABLE -> "Unavailable"
            else -> "Unknown"
        }
}

data class WifiDirectState(
    val isSupported: Boolean = false,
    val isP2pEnabled: Boolean = false,
    val isDiscovering: Boolean = false,
    val isConnected: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerIp: String? = null,
    val networkName: String? = null,
    val passphrase: String? = null,
    val peers: List<WifiDirectPeer> = emptyList(),
    val statusMessage: String? = null
)

/**
 * True Wi-Fi Direct (P2P) Manager using Android's native [WifiP2pManager]:
 * Forms a direct 5 GHz peer-to-peer group (`192.168.49.x`) between two Android phones
 * without needing a Wi-Fi router, Mobile Hotspot toggle, or cellular interruption.
 */
class WifiDirectManager(
    private val context: Context,
    private val onConnectionEstablished: (groupOwnerIp: String?, isGroupOwner: Boolean) -> Unit
) {
    private val manager: WifiP2pManager? =
        context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false

    private val _state = MutableStateFlow(
        WifiDirectState(isSupported = manager != null)
    )
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val enabled = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        WifiP2pManager.WIFI_P2P_STATE_DISABLED
                    ) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    _state.update { it.copy(isP2pEnabled = enabled) }
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    requestPeersInternal()
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val networkInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO, NetworkInfo::class.java)
                    } else {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO)
                    }
                    if (networkInfo?.isConnected == true) {
                        requestConnectionAndGroupInfo()
                    } else {
                        _state.update {
                            it.copy(
                                isConnected = false,
                                isGroupOwner = false,
                                groupOwnerIp = null,
                                networkName = null,
                                passphrase = null
                            )
                        }
                    }
                }
            }
        }
    }

    fun hasRequiredPermission(): Boolean {
        val perm = requiredPermission()
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun ensureInitialized() {
        val mgr = manager ?: return
        if (channel == null) {
            channel = runCatching {
                mgr.initialize(context.applicationContext, Looper.getMainLooper(), null)
            }.getOrNull()
        }
        if (!receiverRegistered && channel != null) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    context.applicationContext,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                receiverRegistered = true
            }
            if (hasRequiredPermission()) {
                requestConnectionAndGroupInfo()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers() {
        ensureInitialized()
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.update { it.copy(statusMessage = "Wi-Fi Direct not supported on this device") }
            return
        }
        if (!hasRequiredPermission()) {
            _state.update { it.copy(statusMessage = "Grant Nearby Wi-Fi permission to scan P2P peers") }
            return
        }
        _state.update { it.copy(isDiscovering = true, statusMessage = "Scanning for Wi-Fi Direct devices...") }
        mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _state.update {
                    it.copy(
                        isDiscovering = true,
                        statusMessage = "Scanning nearby Wi-Fi Direct peers..."
                    )
                }
                requestPeersInternal()
            }

            override fun onFailure(reason: Int) {
                _state.update {
                    it.copy(
                        isDiscovering = false,
                        statusMessage = "P2P scan failed: ${reasonMessage(reason)}"
                    )
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun createDirectGroup() {
        ensureInitialized()
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            _state.update { it.copy(statusMessage = "Wi-Fi Direct not supported on this device") }
            return
        }
        if (!hasRequiredPermission()) {
            _state.update { it.copy(statusMessage = "Grant Nearby Wi-Fi permission first") }
            return
        }
        _state.update { it.copy(statusMessage = "Creating direct 5 GHz P2P group...") }
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _state.update {
                    it.copy(statusMessage = "Direct P2P group started — waiting for peer to connect")
                }
                requestConnectionAndGroupInfo()
            }

            override fun onFailure(reason: Int) {
                if (reason == WifiP2pManager.BUSY) {
                    requestConnectionAndGroupInfo()
                }
                _state.update {
                    it.copy(statusMessage = "Group setup: ${reasonMessage(reason)}")
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun connectToPeer(deviceAddress: String, deviceName: String) {
        ensureInitialized()
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!hasRequiredPermission()) {
            _state.update { it.copy(statusMessage = "Grant Nearby Wi-Fi permission first") }
            return
        }
        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = WpsInfo.PBC
        }
        _state.update { it.copy(statusMessage = "Connecting to $deviceName via Wi-Fi Direct...") }
        mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _state.update {
                    it.copy(statusMessage = "Invitation sent to $deviceName — accept prompt on peer")
                }
            }

            override fun onFailure(reason: Int) {
                _state.update {
                    it.copy(statusMessage = "Connect failed: ${reasonMessage(reason)}")
                }
            }
        })
    }

    fun disconnect() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching { mgr.stopPeerDiscovery(ch, null) }
        runCatching {
            mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.update {
                        it.copy(
                            isDiscovering = false,
                            isConnected = false,
                            isGroupOwner = false,
                            groupOwnerIp = null,
                            networkName = null,
                            passphrase = null,
                            statusMessage = "Wi-Fi Direct disconnected"
                        )
                    }
                }

                override fun onFailure(reason: Int) {
                    _state.update {
                        it.copy(
                            isDiscovering = false,
                            isConnected = false,
                            isGroupOwner = false,
                            groupOwnerIp = null,
                            statusMessage = "Wi-Fi Direct closed"
                        )
                    }
                }
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestPeersInternal() {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!hasRequiredPermission()) return
        runCatching {
            mgr.requestPeers(ch) { peerList ->
                val mapped = peerList.deviceList.map { dev ->
                    WifiDirectPeer(
                        deviceName = dev.deviceName.ifBlank { dev.deviceAddress },
                        deviceAddress = dev.deviceAddress,
                        status = dev.status
                    )
                }.sortedBy { it.status }
                _state.update {
                    it.copy(
                        peers = mapped,
                        statusMessage = if (mapped.isEmpty()) {
                            it.statusMessage ?: "No Wi-Fi Direct devices found yet"
                        } else {
                            "Found ${mapped.size} Wi-Fi Direct device(s)"
                        }
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestConnectionAndGroupInfo() {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!hasRequiredPermission()) return

        runCatching {
            mgr.requestConnectionInfo(ch) { info ->
                if (info != null && info.groupFormed) {
                    val ownerIp = info.groupOwnerAddress?.hostAddress
                    _state.update {
                        it.copy(
                            isConnected = true,
                            isDiscovering = false,
                            isGroupOwner = info.isGroupOwner,
                            groupOwnerIp = ownerIp,
                            statusMessage = if (info.isGroupOwner) {
                                "Direct P2P Host active ($ownerIp)"
                            } else {
                                "Connected directly to $ownerIp"
                            }
                        )
                    }
                    onConnectionEstablished(ownerIp, info.isGroupOwner)
                }
            }
            mgr.requestGroupInfo(ch) { group ->
                if (group != null) {
                    _state.update {
                        it.copy(
                            isConnected = true,
                            isGroupOwner = group.isGroupOwner,
                            networkName = group.networkName,
                            passphrase = group.passphrase
                        )
                    }
                }
            }
        }
    }

    fun release() {
        if (receiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching { channel?.close() }
        }
        channel = null
    }

    private fun reasonMessage(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "Wi-Fi Direct unsupported"
        WifiP2pManager.BUSY -> "Wi-Fi radio busy — retry in 2 seconds"
        WifiP2pManager.ERROR -> "Ensure Wi-Fi is turned ON"
        else -> "Error code $reason"
    }

    companion object {
        fun requiredPermission(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.NEARBY_WIFI_DEVICES
            } else {
                Manifest.permission.ACCESS_FINE_LOCATION
            }
    }
}

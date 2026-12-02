package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Monitors Wi-Fi / LAN / Hotspot network transitions using Android's `ConnectivityManager.NetworkCallback`.
 * Emits an immediate reconnect signal whenever Wi-Fi or local link properties recover so
 * `ResumableUploadClient` breaks out of exponential backoff immediately instead of waiting.
 */
class NetworkReconnectMonitor(context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _reconnectEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val reconnectEvents: SharedFlow<Unit> = _reconnectEvents.asSharedFlow()

    private var registered = false
    private var lastEmitMs = 0L

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            emitDebounced()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (linkProperties.linkAddresses.isNotEmpty()) {
                emitDebounced()
            }
        }
    }

    private fun emitDebounced() {
        val now = System.currentTimeMillis()
        if (now - lastEmitMs >= 800L) {
            lastEmitMs = now
            _reconnectEvents.tryEmit(Unit)
        }
    }

    fun start() {
        if (registered) return
        val cm = connectivityManager ?: return
        runCatching {
            // Listen to all local non-VPN networks (Wi-Fi, USB Tethering NCM/RNDIS, Ethernet, Hotspot)
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(request, callback)
            registered = true
        }.onFailure {
            runCatching {
                val fallback = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build()
                cm.registerNetworkCallback(fallback, callback)
                registered = true
            }
        }
    }

    fun stop() {
        if (!registered) return
        val cm = connectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(callback) }
        registered = false
    }
}

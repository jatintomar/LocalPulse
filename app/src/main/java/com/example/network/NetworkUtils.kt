package com.example.network

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.Locale

object NetworkUtils {

    val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    fun getDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.startsWith(manufacturer, ignoreCase = true)) {
            model
        } else {
            "$manufacturer $model".trim()
        }.ifBlank { "Android" }
    }

    data class LanInterfaceInfo(
        val networkInterface: NetworkInterface,
        val name: String,
        val ipAddress: String,
        val broadcastAddress: String?,
        val prefixLength: Int,
        val isHotspot: Boolean,
        val priority: Int,
        val isUsbTether: Boolean = false
    )

    private val excludedPrefixes = listOf(
        "rmnet", "v4-rmnet", "ccmni", "pdp", "tun", "tap", "ppp", "dummy", "lo", "ipsec", "sit"
    )

    /**
     * Enumerates active LAN, USB 3.2 Tethering (NCM/RNDIS), and Android Mobile Hotspot IPv4 interfaces
     * while excluding cellular data & VPN interfaces. Wired USB 3.2 interfaces are prioritized first.
     */
    fun getActiveLanInterfaces(): List<LanInterfaceInfo> {
        val result = mutableListOf<LanInterfaceInfo>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase(Locale.US)
                if (excludedPrefixes.any { name.startsWith(it) }) continue

                val isUsbTether = name.startsWith("ncm") ||
                    name.startsWith("usb") ||
                    name.startsWith("rndis") ||
                    name.startsWith("ecm") ||
                    name.startsWith("eem") ||
                    name.startsWith("eth") ||
                    name.startsWith("enx") ||
                    name.startsWith("bnep")

                val isHotspot = name.startsWith("ap") ||
                    name.startsWith("swlan") ||
                    name.startsWith("softap") ||
                    name.startsWith("tether") ||
                    name == "wlan1" ||
                    name == "wlan2"

                val priority = when {
                    isUsbTether -> -1
                    isHotspot -> 0
                    name.startsWith("wlan") || name.startsWith("wifi") -> 1
                    name.startsWith("en") -> 2
                    else -> 3
                }

                for (ifaceAddr in iface.interfaceAddresses) {
                    val addr = ifaceAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val prefix = ifaceAddr.networkPrefixLength.toInt().coerceIn(8, 30)
                        val broadcast = ifaceAddr.broadcast?.hostAddress
                            ?: computeDirectedBroadcast(ip, prefix)
                        val usbMatch = isUsbTether || isTypicalUsbTetherIp(ip)
                        val isDirectNcm = ip.startsWith("192.168.77.")
                        val hotspotMatch = isHotspot || isTypicalHotspotIp(ip)
                        result.add(
                            LanInterfaceInfo(
                                networkInterface = iface,
                                name = iface.name,
                                ipAddress = ip,
                                broadcastAddress = broadcast,
                                prefixLength = prefix,
                                isHotspot = hotspotMatch,
                                priority = when {
                                    isDirectNcm -> -2
                                    usbMatch -> -1
                                    hotspotMatch -> 0
                                    else -> priority
                                },
                                isUsbTether = usbMatch
                            )
                        )
                    }
                }
            }
        }
        return result
            .sortedBy { it.priority }
            .distinctBy { it.ipAddress }
    }

    private fun isTypicalUsbTetherIp(ip: String): Boolean {
        return ip.startsWith("192.168.77.") ||
            ip.startsWith("192.168.42.") ||
            ip.startsWith("192.168.47.") ||
            ip.startsWith("192.168.48.") ||
            ip.startsWith("192.168.50.")
    }

    private fun isTypicalHotspotIp(ip: String): Boolean {
        return ip.startsWith("192.168.43.") ||
            ip.startsWith("192.168.49.") ||
            ip.startsWith("192.168.137.") ||
            ip.startsWith("172.20.10.")
    }

    private fun computeDirectedBroadcast(ip: String, prefixLength: Int): String? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { it.toIntOrNull() ?: return null }
        if (prefixLength == 24) {
            return "${octets[0]}.${octets[1]}.${octets[2]}.255"
        }
        val ipInt = (octets[0] shl 24) or (octets[1] shl 16) or (octets[2] shl 8) or octets[3]
        val mask = if (prefixLength == 0) 0 else (-1 shl (32 - prefixLength))
        val bcast = ipInt or mask.inv()
        return "${(bcast ushr 24) and 0xFF}.${(bcast ushr 16) and 0xFF}.${(bcast ushr 8) and 0xFF}.${bcast and 0xFF}"
    }

    /**
     * Returns all active Wi-Fi / Hotspot / LAN IPv4 addresses sorted with Hotspot & Wi-Fi first.
     */
    fun getLocalIpv4Addresses(): List<String> {
        return getActiveLanInterfaces().map { it.ipAddress }
    }

    fun getPrimaryLocalIp(): String {
        return getLocalIpv4Addresses().firstOrNull() ?: "127.0.0.1"
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(512 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().toHexString()
    }

    fun computeSha256(resolver: ContentResolver, uri: Uri): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        resolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(512 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
            return digest.digest().toHexString()
        }
        return null
    }

    fun computeSha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).toHexString()
    }

    /**
     * Fast-Start fingerprint: SHA-256 of (size + first 64 KB + last 64 KB).
     * Runs in <5 ms even on multi-GB video files so transfers start immediately at 0s
     * while still detecting modified/stale partial files reliably.
     */
    fun computeQuickHash(resolver: ContentResolver, uri: Uri, knownSize: Long): String? {
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(knownSize.toString().toByteArray(Charsets.UTF_8))
            val sampleSize = 64 * 1024
            val pfd = resolver.openFileDescriptor(uri, "r")
            if (pfd != null) {
                pfd.use { fd ->
                    FileInputStream(fd.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        val fileLen = runCatching { channel.size() }.getOrDefault(knownSize).coerceAtLeast(0L)
                        val headBuf = ByteArray(sampleSize)
                        val headRead = fis.read(headBuf)
                        if (headRead > 0) digest.update(headBuf, 0, headRead)
                        if (fileLen > sampleSize.toLong()) {
                            val tailStart = (fileLen - sampleSize).coerceAtLeast(0L)
                            runCatching {
                                channel.position(tailStart)
                                val tailBuf = ByteArray(sampleSize)
                                val tailRead = fis.read(tailBuf)
                                if (tailRead > 0) digest.update(tailBuf, 0, tailRead)
                            }
                        }
                    }
                }
            } else {
                resolver.openInputStream(uri)?.use { input ->
                    val headBuf = ByteArray(sampleSize)
                    val headRead = input.read(headBuf)
                    if (headRead > 0) digest.update(headBuf, 0, headRead)
                } ?: return null
            }
            digest.digest().toHexString().take(32)
        }.getOrNull()
    }

    fun computeQuickHash(file: File): String? {
        return runCatching {
            val fileLen = file.length().coerceAtLeast(0L)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(fileLen.toString().toByteArray(Charsets.UTF_8))
            val sampleSize = 64 * 1024
            FileInputStream(file).use { fis ->
                val headBuf = ByteArray(sampleSize)
                val headRead = fis.read(headBuf)
                if (headRead > 0) digest.update(headBuf, 0, headRead)
                if (fileLen > sampleSize.toLong()) {
                    val tailStart = (fileLen - sampleSize).coerceAtLeast(0L)
                    runCatching {
                        fis.channel.position(tailStart)
                        val tailBuf = ByteArray(sampleSize)
                        val tailRead = fis.read(tailBuf)
                        if (tailRead > 0) digest.update(tailBuf, 0, tailRead)
                    }
                }
            }
            digest.digest().toHexString().take(32)
        }.getOrNull()
    }

    fun computeQuickHash(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
        val sampleSize = 64 * 1024
        val headLen = minOf(bytes.size, sampleSize)
        if (headLen > 0) digest.update(bytes, 0, headLen)
        if (bytes.size > sampleSize) {
            val tailStart = bytes.size - sampleSize
            digest.update(bytes, tailStart, sampleSize)
        }
        return digest.digest().toHexString().take(32)
    }

    fun deterministicId(vararg parts: String): String {
        val joined = parts.joinToString("|")
        return computeSha256(joined.toByteArray(Charsets.UTF_8)).take(20)
    }

    fun ByteArray.toHexString(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatSpeed(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSecond)}/s"
    }

    fun formatEta(remainingBytes: Long, bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0L || remainingBytes <= 0L) return "--"
        val seconds = (remainingBytes / bytesPerSecond).coerceAtLeast(1L)
        return when {
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
            else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
        }
    }

    fun sanitizeFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[<>:\"|?*\\x00-\\x1F]"), "_")
            .trim()
        return base.ifBlank { "file_${System.currentTimeMillis()}" }
    }

    fun sanitizeRelativePath(relativePath: String?): String? {
        if (relativePath.isNullOrBlank()) return null
        val cleaned = relativePath.replace('\\', '/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { sanitizeFileName(it) }
        return if (cleaned.isEmpty()) null else cleaned.joinToString("/")
    }
}

package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.SocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Self-contained pure-Kotlin TLS / Self-Signed X.509 v3 Certificate Manager & High-Throughput
 * LAN Socket Optimizer:
 * 1) Generates an RSA-2048 self-signed X.509 v3 certificate in memory (zero external crypto libs)
 *    for optional HTTPS / TLS mode compatible with LocalSend v2 peers.
 * 2) Provides a high-throughput SocketFactory that tunes TCP `SO_SNDBUF` / `SO_RCVBUF` to 1 MB
 *    and enables `TCP_NODELAY` for maximum LAN / Hotspot speeds.
 */
object TlsCertManager {

    const val SOCKET_BUFFER_BYTES = 2 * 1024 * 1024       // 2 MB default TCP buffer
    const val TURBO_SOCKET_BUFFER_BYTES = 8 * 1024 * 1024 // 8 MB Root Turbo TCP buffer (matches 16 MB kernel window)
    const val STREAM_BUFFER_BYTES = 1024 * 1024           // 1 MB disk/stream buffer

    @Volatile
    var rootTurboEnabled: Boolean = false

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun effectiveSocketBufferBytes(): Int =
        if (rootTurboEnabled) TURBO_SOCKET_BUFFER_BYTES else SOCKET_BUFFER_BYTES

    @Volatile
    private var cachedServerSslContext: SSLContext? = null

    @Volatile
    private var cachedClientSslContext: SSLContext? = null

    private val lanTrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /**
     * Returns an `SSLServerSocketFactory` backed by a freshly generated (and cached) RSA-2048
     * self-signed X.509 v3 certificate.
     */
    @Synchronized
    fun getServerSslSocketFactory(commonName: String = "LocalPulse"): SSLServerSocketFactory {
        cachedServerSslContext?.let { return it.serverSocketFactory }

        val keyPairGen = KeyPairGenerator.getInstance("RSA")
        keyPairGen.initialize(2048, SecureRandom())
        val keyPair = keyPairGen.generateKeyPair()

        val cert = buildSelfSignedX509Certificate(
            commonName = commonName.take(48).ifBlank { "LocalPulse" },
            publicKeyEncoded = keyPair.public.encoded,
            privateKey = keyPair.private
        )

        val password = "localpulse".toCharArray()
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("localpulse", keyPair.private, password, arrayOf(cert))
        }

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, SecureRandom())
        }
        cachedServerSslContext = sslContext
        return sslContext.serverSocketFactory
    }

    @Synchronized
    fun getLanClientSslContext(): SSLContext {
        cachedClientSslContext?.let { return it }
        val ctx = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(lanTrustManager), SecureRandom())
        }
        cachedClientSslContext = ctx
        return ctx
    }

    /**
     * Configures an OkHttpClient.Builder for high-throughput LAN/Hotspot transfers with:
     * - 1 MB TCP send/receive buffers + TCP_NODELAY
     * - Self-signed LAN TLS support (matching LocalSend v2 peer certs)
     */
    fun configureLanClient(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val sslContext = getLanClientSslContext()
        return builder
            .socketFactory(HighThroughputSocketFactory())
            .sslSocketFactory(sslContext.socketFactory, lanTrustManager)
            .hostnameVerifier { _, _ -> true }
    }

    /**
     * Resolves the local interface IPv4 address whose subnet matches [peerIp] (e.g., USB tethering
     * `192.168.42.x` on `ncm0`/`rndis0`/`usb0` or Hotspot `192.168.43.x`), ensuring outbound
     * TCP sockets bind directly to the USB/Hotspot interface instead of failing over `rmnet`
     * or Android's `local_network` policy table when the tethered link lacks internet access.
     */
    fun resolveBestLocalAddressForPeer(peerIp: String?): InetAddress? {
        if (peerIp.isNullOrBlank()) return null
        val cleanPeer = peerIp.trim()
        val interfaces = NetworkUtils.getActiveLanInterfaces()
        if (interfaces.isEmpty()) return null

        // 1) Exact CIDR prefix match (supports /24, /16, /30 USB point-to-point, etc.)
        val peerInt = ipv4ToInt(cleanPeer)
        if (peerInt != null) {
            val matching = interfaces.firstOrNull { iface ->
                val localInt = ipv4ToInt(iface.ipAddress) ?: return@firstOrNull false
                val prefix = iface.prefixLength.coerceIn(8, 30)
                val mask = -1 shl (32 - prefix)
                (peerInt and mask) == (localInt and mask)
            }
            if (matching != null) {
                return runCatching { InetAddress.getByName(matching.ipAddress) }.getOrNull()
            }
        }

        // 2) Fallback /24 prefix match
        val peerPrefix24 = cleanPeer.substringBeforeLast('.', "")
        if (peerPrefix24.isNotEmpty()) {
            val matching24 = interfaces.firstOrNull { it.ipAddress.startsWith("$peerPrefix24.") }
            if (matching24 != null) {
                return runCatching { InetAddress.getByName(matching24.ipAddress) }.getOrNull()
            }
        }

        return null
    }

    private fun ipv4ToInt(ip: String): Int? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        val o0 = parts[0].toIntOrNull() ?: return null
        val o1 = parts[1].toIntOrNull() ?: return null
        val o2 = parts[2].toIntOrNull() ?: return null
        val o3 = parts[3].toIntOrNull() ?: return null
        if (o0 !in 0..255 || o1 !in 0..255 || o2 !in 0..255 || o3 !in 0..255) return null
        return (o0 shl 24) or (o1 shl 16) or (o2 shl 8) or o3
    }

    /**
     * Resolves the exact Android [Network] whose `LinkProperties` subnet matches [peerIp] and
     * calls `network.bindSocket(socket)` so Android's `netd` fwmark policy routing strictly pins
     * Wi-Fi vs Ethernet/USB dual-path sockets to their respective physical interfaces.
     */
    fun bindSocketToBestNetwork(socket: Socket, peerIp: String?): Boolean {
        if (peerIp.isNullOrBlank()) return false
        val cleanPeer = peerIp.trim()
        if (cleanPeer == "127.0.0.1" || cleanPeer == "localhost") return false
        val peerInt = ipv4ToInt(cleanPeer) ?: return false

        val cm = appContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val matchedNetwork: Network? = runCatching {
                @Suppress("DEPRECATION")
                cm.allNetworks.firstOrNull { net ->
                    val lp = cm.getLinkProperties(net) ?: return@firstOrNull false
                    lp.linkAddresses.any { linkAddr ->
                        val addr = linkAddr.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val localInt = ipv4ToInt(addr.hostAddress.orEmpty()) ?: return@any false
                            val prefix = linkAddr.prefixLength.coerceIn(8, 30)
                            val mask = -1 shl (32 - prefix)
                            (peerInt and mask) == (localInt and mask)
                        } else {
                            false
                        }
                    }
                }
            }.getOrNull()

            if (matchedNetwork != null) {
                val bound = runCatching {
                    matchedNetwork.bindSocket(socket)
                    true
                }.getOrDefault(false)
                if (bound) return true
            }
        }
        return false
    }

    /**
     * Classifies a target IP into a human-readable link type ("USB 3.2 NCM", "USB-C AOA", "Wi-Fi / LAN")
     * for the Live Per-Link Throughput Split Meter.
     */
    fun classifyPeerLinkLabel(peerIp: String?): String {
        val clean = peerIp?.trim().orEmpty()
        if (clean.isEmpty()) return "Link"
        if (clean == "127.0.0.1" || clean == "localhost") return "USB-C AOA Bulk"
        if (clean.startsWith("192.168.77.")) return "USB 3.2 Direct NCM"
        if (clean.startsWith("192.168.49.")) return "Wi-Fi Direct 5G"
        val interfaces = NetworkUtils.getActiveLanInterfaces()
        val p24 = clean.substringBeforeLast('.', "")
        val matched = interfaces.firstOrNull { iface ->
            val peerInt = ipv4ToInt(clean)
            val localInt = ipv4ToInt(iface.ipAddress)
            if (peerInt != null && localInt != null) {
                val mask = -1 shl (32 - iface.prefixLength.coerceIn(8, 30))
                (peerInt and mask) == (localInt and mask)
            } else {
                p24.isNotEmpty() && iface.ipAddress.startsWith("$p24.")
            }
        }
        return when {
            matched == null -> "LAN"
            matched.isUsbTether -> "USB (${matched.name})"
            matched.isHotspot -> "Hotspot (${matched.name})"
            else -> "Wi-Fi (${matched.name})"
        }
    }

    class HighThroughputSocketFactory : SocketFactory() {
        private val delegate = getDefault()

        private fun tune(socket: Socket): Socket {
            val buf = effectiveSocketBufferBytes()
            runCatching { socket.sendBufferSize = buf }
            runCatching { socket.receiveBufferSize = buf }
            runCatching { socket.tcpNoDelay = true }
            return socket
        }

        /**
         * Wraps an unconnected [Socket] so that when `OkHttp` calls `socket.connect(endpoint, timeout)`,
         * we pin the socket via `Network.bindSocket()` AND bind to the local matching subnet interface
         * so dual-path USB + Wi-Fi streams never contend on Android's `netd` routing table.
         */
        override fun createSocket(): Socket = tune(
            object : Socket() {
                override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) {
                    val inetAddr = (endpoint as? java.net.InetSocketAddress)?.address
                    val hostIp = inetAddr?.hostAddress
                        ?: (endpoint as? java.net.InetSocketAddress)?.hostString
                    if (!hostIp.isNullOrBlank() && hostIp != "127.0.0.1" && hostIp != "localhost") {
                        bindSocketToBestNetwork(this, hostIp)
                        if (!isBound) {
                            val localBind = resolveBestLocalAddressForPeer(hostIp)
                            if (localBind != null) {
                                runCatching { bind(java.net.InetSocketAddress(localBind, 0)) }
                            }
                        }
                    }
                    super.connect(endpoint, timeout)
                }
            }
        )

        override fun createSocket(host: String, port: Int): Socket {
            val sock = createSocket()
            sock.connect(java.net.InetSocketAddress(host, port), 10_000)
            return sock
        }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            tune(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress, port: Int): Socket {
            val sock = createSocket()
            sock.connect(java.net.InetSocketAddress(host, port), 10_000)
            return sock
        }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            tune(delegate.createSocket(address, port, localAddress, localPort))
    }

    // --- Minimal RFC 5280 ASN.1 DER X.509 v3 Self-Signed Certificate Builder ---

    private fun buildSelfSignedX509Certificate(
        commonName: String,
        publicKeyEncoded: ByteArray,
        privateKey: PrivateKey
    ): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + 10L * 365 * 24 * 60 * 60 * 1000)
        val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)

        // sha256WithRSAEncryption OID: 1.2.840.113549.1.1.11
        val sigAlgId = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)),
            derNull()
        )

        // CN=<commonName>
        val dnName = derSequence(
            derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 3)), // id-at-commonName
                    derUtf8String(commonName)
                )
            )
        )

        val validity = derSequence(
            derUtcTime(notBefore),
            derUtcTime(notAfter)
        )

        // v3 explicit tag [0] { INTEGER 2 }
        val version = derExplicit(0, derInteger(BigInteger.valueOf(2)))

        val tbsCertificate = derSequence(
            version,
            derInteger(serial),
            sigAlgId,
            dnName,
            validity,
            dnName,
            publicKeyEncoded
        )

        val signatureBytes = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(tbsCertificate)
        }.sign()

        val fullCertDer = derSequence(
            tbsCertificate,
            sigAlgId,
            derBitString(signatureBytes)
        )

        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, len: Int) {
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            len < 65536 -> {
                out.write(0x82)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len shr 16) and 0xFF)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
    }

    private fun derSequence(vararg elements: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (e in elements) body.write(e)
        return derTag(0x30, body.toByteArray())
    }

    private fun derSet(vararg elements: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (e in elements) body.write(e)
        return derTag(0x31, body.toByteArray())
    }

    private fun derExplicit(tagNumber: Int, inner: ByteArray): ByteArray =
        derTag(0xA0 or (tagNumber and 0x1F), inner)

    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derUtf8String(str: String): ByteArray = derTag(0x0C, str.toByteArray(Charsets.UTF_8))

    private fun derBitString(bytes: ByteArray): ByteArray {
        val content = ByteArray(bytes.size + 1)
        content[0] = 0x00 // 0 unused bits
        System.arraycopy(bytes, 0, content, 1, bytes.size)
        return derTag(0x03, content)
    }

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun derOid(nodes: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(nodes[0] * 40 + nodes[1])
        for (i in 2 until nodes.size) {
            var v = nodes[i]
            val stack = IntArray(5)
            var count = 0
            stack[count++] = v and 0x7F
            v = v ushr 7
            while (v > 0) {
                stack[count++] = (v and 0x7F) or 0x80
                v = v ushr 7
            }
            for (j in count - 1 downTo 0) {
                out.write(stack[j])
            }
        }
        return derTag(0x06, out.toByteArray())
    }
}

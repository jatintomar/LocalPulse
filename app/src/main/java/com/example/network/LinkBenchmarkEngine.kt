package com.example.network

import android.content.Context
import android.net.wifi.WifiManager
import com.example.model.DiscoveredDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class LinkBenchmarkProgress(
    val isRunning: Boolean = false,
    val stageTitle: String = "",
    val fraction: Float = 0f,
    val liveBytesPerSecond: Long = 0L,
    val error: String? = null
)

data class LinkBenchmarkResult(
    val peerAlias: String,
    val peerIp: String,
    val uploadBytesPerSec: Long,
    val downloadBytesPerSec: Long,
    val diskWriteBytesPerSec: Long,
    val linkTypeLabel: String,
    val wifiBandLabel: String?,
    val tlsActive: Boolean,
    val bottleneckTitle: String,
    val bottleneckDetail: String,
    val recommendedStreams: Int,
    val recommendedHttps: Boolean,
    val recommendedChunking: Boolean
)

/**
 * 5-Second Zero-Disk LAN/USB Link Benchmark & Bottleneck Detector:
 * 1) Memory-to-memory upload stream test (~2s, 3 parallel TCP streams)
 * 2) Memory-to-memory download stream test (~2s, 2 parallel TCP streams)
 * 3) Sequential local storage write + fsync test (~1s, 48 MB in cacheDir, auto-cleaned)
 * Compares network speed vs. local disk speed & Wi-Fi/USB link metrics to diagnose bottlenecks
 * and generate one-tap auto-tune recommendations.
 */
class LinkBenchmarkEngine(private val context: Context) {

    private val client: OkHttpClient = TlsCertManager.configureLanClient(
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(6, 30, TimeUnit.SECONDS))
            .retryOnConnectionFailure(false)
    ).build()

    private val patternChunk: ByteArray by lazy {
        ByteArray(TlsCertManager.STREAM_BUFFER_BYTES) { idx -> ((idx * 19 + 7) and 0xFF).toByte() }
    }

    suspend fun runBenchmark(
        target: DiscoveredDevice,
        onProgress: (LinkBenchmarkProgress) -> Unit
    ): Result<LinkBenchmarkResult> = withContext(Dispatchers.IO) {
        runCatching {
            val scheme = if (target.protocol.equals("https", ignoreCase = true)) "https" else "http"
            val baseUrl = "$scheme://${target.ip}:${target.port}"

            // Stage 1: Memory-to-memory Upload Test (~2 seconds across 3 parallel streams)
            onProgress(LinkBenchmarkProgress(isRunning = true, stageTitle = "Testing upload link (memory-to-memory)...", fraction = 0.08f))
            val uploadBps = runUploadNetworkTest(baseUrl) { frac, liveBps ->
                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = "Testing upload link (memory-to-memory)...",
                        fraction = 0.08f + frac * 0.36f,
                        liveBytesPerSecond = liveBps
                    )
                )
            }

            // Stage 2: Memory-to-memory Download Test (~2 seconds across 2 parallel streams)
            onProgress(LinkBenchmarkProgress(isRunning = true, stageTitle = "Testing download link (memory-to-memory)...", fraction = 0.46f))
            val downloadBps = runDownloadNetworkTest(baseUrl) { frac, liveBps ->
                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = "Testing download link (memory-to-memory)...",
                        fraction = 0.46f + frac * 0.34f,
                        liveBytesPerSecond = liveBps
                    )
                )
            }

            // Stage 3: Local Storage Sequential Write Ceiling (~1 second, 48 MB + fsync)
            onProgress(LinkBenchmarkProgress(isRunning = true, stageTitle = "Measuring local storage write speed...", fraction = 0.82f))
            val diskWriteBps = runLocalStorageWriteTest { frac, liveBps ->
                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = "Measuring local storage write speed...",
                        fraction = 0.82f + frac * 0.16f,
                        liveBytesPerSecond = liveBps
                    )
                )
            }

            val linkInfo = inspectLinkInfo(target.ip)
            val tlsActive = scheme == "https"
            val diagnosis = diagnoseBottleneck(
                uploadBps = uploadBps,
                downloadBps = downloadBps,
                diskWriteBps = diskWriteBps,
                isUsbLink = linkInfo.isUsb,
                isWifiDirect = linkInfo.isWifiDirect,
                wifiFreqMhz = linkInfo.wifiFreqMhz,
                wifiLinkMbps = linkInfo.wifiLinkMbps,
                tlsActive = tlsActive
            )

            onProgress(LinkBenchmarkProgress(isRunning = false, stageTitle = "Complete", fraction = 1f))
            LinkBenchmarkResult(
                peerAlias = target.alias,
                peerIp = target.ip,
                uploadBytesPerSec = uploadBps,
                downloadBytesPerSec = downloadBps,
                diskWriteBytesPerSec = diskWriteBps,
                linkTypeLabel = linkInfo.linkLabel,
                wifiBandLabel = linkInfo.bandLabel,
                tlsActive = tlsActive,
                bottleneckTitle = diagnosis.title,
                bottleneckDetail = diagnosis.detail,
                recommendedStreams = diagnosis.recommendedStreams,
                recommendedHttps = diagnosis.recommendedHttps,
                recommendedChunking = true
            )
        }
    }

    private suspend fun runUploadNetworkTest(
        baseUrl: String,
        onUpdate: (Float, Long) -> Unit
    ): Long = coroutineScope {
        val totalSent = AtomicLong(0L)
        val durationMs = 2_000L
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + durationMs

        val workers = (0 until 3).map {
            async(Dispatchers.IO) {
                val body = object : RequestBody() {
                    override fun contentType(): MediaType = "application/octet-stream".toMediaType()
                    override fun writeTo(sink: BufferedSink) {
                        var lastEmit = System.currentTimeMillis()
                        while (isActive && System.currentTimeMillis() < deadlineMs) {
                            sink.write(patternChunk)
                            val sentNow = totalSent.addAndGet(patternChunk.size.toLong())
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 160L) {
                                val elapsed = (now - startMs).coerceAtLeast(1L)
                                val frac = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                                onUpdate(frac, (sentNow * 1000L) / elapsed)
                                lastEmit = now
                            }
                        }
                        sink.flush()
                    }
                }
                val req = Request.Builder()
                    .url("$baseUrl/api/localsend/v2/benchmark/sink")
                    .post(body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Peer does not support benchmark yet (HTTP ${resp.code})")
                    }
                }
            }
        }
        workers.awaitAll()
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        (totalSent.get() * 1000L) / elapsed
    }

    private suspend fun runDownloadNetworkTest(
        baseUrl: String,
        onUpdate: (Float, Long) -> Unit
    ): Long = coroutineScope {
        val totalRead = AtomicLong(0L)
        val durationMs = 2_000L
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + durationMs

        val workers = (0 until 2).map {
            async(Dispatchers.IO) {
                val req = Request.Builder()
                    .url("$baseUrl/api/localsend/v2/benchmark/source?bytes=${96L * 1024L * 1024L}")
                    .get()
                    .build()
                val call = client.newCall(req)
                runCatching {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("Download benchmark failed (HTTP ${resp.code})")
                        }
                        val stream = resp.body?.byteStream() ?: return@use
                        val buf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
                        var lastEmit = System.currentTimeMillis()
                        while (isActive && System.currentTimeMillis() < deadlineMs) {
                            val n = stream.read(buf)
                            if (n <= 0) break
                            val readNow = totalRead.addAndGet(n.toLong())
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 160L) {
                                val elapsed = (now - startMs).coerceAtLeast(1L)
                                val frac = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                                onUpdate(frac, (readNow * 1000L) / elapsed)
                                lastEmit = now
                            }
                        }
                        call.cancel()
                    }
                }
            }
        }
        workers.awaitAll()
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        (totalRead.get() * 1000L) / elapsed
    }

    private fun runLocalStorageWriteTest(onUpdate: (Float, Long) -> Unit): Long {
        val tempFile = File(context.cacheDir, "localpulse_bench_${System.currentTimeMillis()}.tmp")
        val targetBytes = 48L * 1024L * 1024L // 48 MB sequential write
        val startMs = System.currentTimeMillis()
        var written = 0L
        try {
            FileOutputStream(tempFile).use { fos ->
                while (written < targetBytes) {
                    val toWrite = minOf(patternChunk.size.toLong(), targetBytes - written).toInt()
                    fos.write(patternChunk, 0, toWrite)
                    written += toWrite
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    onUpdate((written.toFloat() / targetBytes.toFloat()).coerceIn(0f, 1f), (written * 1000L) / elapsed)
                }
                fos.flush()
                runCatching { fos.fd.sync() }
            }
        } finally {
            runCatching { tempFile.delete() }
        }
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        return (written * 1000L) / elapsed
    }

    private data class LinkInspection(
        val isUsb: Boolean,
        val isWifiDirect: Boolean,
        val wifiFreqMhz: Int,
        val wifiLinkMbps: Int,
        val linkLabel: String,
        val bandLabel: String?
    )

    @Suppress("DEPRECATION")
    private fun inspectLinkInfo(peerIp: String): LinkInspection {
        val isUsb = peerIp.startsWith("192.168.42.") || peerIp.startsWith("192.168.47.") ||
            peerIp.startsWith("192.168.48.") || peerIp.startsWith("192.168.50.")
        val isWifiDirect = peerIp.startsWith("192.168.49.")
        val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val info = runCatching { wifiMgr?.connectionInfo }.getOrNull()
        val freq = info?.frequency ?: 0
        val linkMbps = info?.linkSpeed ?: 0
        val band = when {
            freq >= 5925 -> "6 GHz Wi-Fi"
            freq >= 4900 -> "5 GHz Wi-Fi"
            freq in 2400..2500 -> "2.4 GHz Wi-Fi"
            else -> null
        }
        val bandLabel = if (band != null && linkMbps > 0) "$band • $linkMbps Mbps" else band
        val linkLabel = when {
            isUsb -> "USB Cable Tethering"
            isWifiDirect -> "Wi-Fi Direct P2P"
            band != null -> band
            else -> "Local Network"
        }
        return LinkInspection(
            isUsb = isUsb,
            isWifiDirect = isWifiDirect,
            wifiFreqMhz = freq,
            wifiLinkMbps = linkMbps,
            linkLabel = linkLabel,
            bandLabel = bandLabel
        )
    }

    private data class BottleneckDiagnosis(
        val title: String,
        val detail: String,
        val recommendedStreams: Int,
        val recommendedHttps: Boolean
    )

    private fun diagnoseBottleneck(
        uploadBps: Long,
        downloadBps: Long,
        diskWriteBps: Long,
        isUsbLink: Boolean,
        isWifiDirect: Boolean,
        wifiFreqMhz: Int,
        wifiLinkMbps: Int,
        tlsActive: Boolean
    ): BottleneckDiagnosis {
        val netPeakMBs = maxOf(uploadBps, downloadBps) / (1024.0 * 1024.0)
        val diskMBs = diskWriteBps / (1024.0 * 1024.0)

        return when {
            isUsbLink && netPeakMBs < 45.0 -> BottleneckDiagnosis(
                title = "USB 2.0 Cable or Port Cap (~${netPeakMBs.toInt()} MB/s)",
                detail = "Your USB link topped out under 45 MB/s (typical USB 2.0 480 Mbps ceiling). Swap to a USB 3.2 Gen 1/2 cable or enable Dual-Path (USB + 5 GHz Wi-Fi) for higher speed.",
                recommendedStreams = 4,
                recommendedHttps = false
            )
            !isUsbLink && !isWifiDirect && wifiFreqMhz in 2400..2500 -> BottleneckDiagnosis(
                title = "2.4 GHz Wi-Fi Bottleneck",
                detail = "Connected on 2.4 GHz (${wifiLinkMbps} Mbps link). Switching both devices to 5 GHz / 6 GHz Wi-Fi or Wi-Fi Direct will typically boost speeds 3×–5×.",
                recommendedStreams = 3,
                recommendedHttps = false
            )
            tlsActive && netPeakMBs < 55.0 && diskMBs > 90.0 -> BottleneckDiagnosis(
                title = "HTTPS/TLS CPU Overhead Detected",
                detail = "Encryption is limiting throughput on a trusted home/cable link while storage can write at ${diskMBs.toInt()} MB/s. Disabling HTTPS for trusted offline transfers can unlock extra speed.",
                recommendedStreams = 5,
                recommendedHttps = false
            )
            diskMBs < netPeakMBs * 0.85 -> BottleneckDiagnosis(
                title = "Phone Storage Write Limit (${diskMBs.toInt()} MB/s)",
                detail = "Your network link (${netPeakMBs.toInt()} MB/s) is already faster than local storage write speed. Keeping 3–4 parallel streams with chunked transfers avoids flash contention.",
                recommendedStreams = 3,
                recommendedHttps = tlsActive
            )
            netPeakMBs >= 90.0 -> BottleneckDiagnosis(
                title = "High-Speed Link Healthy (${netPeakMBs.toInt()} MB/s)",
                detail = "Excellent ${if (isUsbLink) "USB 3.x" else "Wi-Fi 5/6"} link! Use 5–6 parallel streams with Multi-Stream Chunking to saturate the full pipe on large videos and folders.",
                recommendedStreams = 6,
                recommendedHttps = tlsActive
            )
            else -> BottleneckDiagnosis(
                title = "Balanced Local Link (${netPeakMBs.toInt()} MB/s)",
                detail = "Network and storage are balanced. Enabling 4 parallel streams + Multi-Stream Chunking + Small-File Batching will maximize real-world folder speed.",
                recommendedStreams = 4,
                recommendedHttps = tlsActive
            )
        }
    }
}

package com.example.network

import android.content.Context
import android.net.wifi.WifiManager
import com.example.data.TransferDiagnosticLog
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
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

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
    val recommendedChunking: Boolean,
    val minRttMs: Double = 0.0,
    val avgRttMs: Double = 0.0,
    val maxRttMs: Double = 0.0,
    val jitterMs: Double = 0.0,
    val secondaryIp: String? = null,
    val secondaryLinkLabel: String? = null,
    val secondaryUploadBytesPerSec: Long = 0L,
    val dualPathUploadBytesPerSec: Long = 0L,
    val dualPathGainPercent: Int = 0
)

/**
 * Zero-Disk LAN/USB Link Benchmark, Peer Latency & Multipath Bottleneck Detector:
 * 0) Peer Ping / RTT Latency & Jitter probes (6 probes to /api/localsend/v2/info)
 * 1) Memory-to-memory upload stream test (~2s, 3 parallel TCP streams)
 * 2) Memory-to-memory download stream test (~2s, 2 parallel TCP streams)
 * 3) Sequential local storage write + fsync test (~1s, 48 MB in cacheDir, auto-cleaned)
 * 4) Optional Dual-Path (USB + Wi-Fi) concurrent upload benchmark when a secondary IP exists
 */
class LinkBenchmarkEngine(private val context: Context) {

    private val client: OkHttpClient = TlsCertManager.configureLanClient(
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(8, 30, TimeUnit.SECONDS))
            .retryOnConnectionFailure(false)
    ).build()

    private val patternChunk: ByteArray by lazy {
        ByteArray(TlsCertManager.STREAM_BUFFER_BYTES) { idx -> ((idx * 19 + 7) and 0xFF).toByte() }
    }

    private data class LatencyMetrics(
        val minMs: Double,
        val avgMs: Double,
        val maxMs: Double,
        val jitterMs: Double
    )

    suspend fun runBenchmark(
        target: DiscoveredDevice,
        secondaryIp: String? = null,
        onProgress: (LinkBenchmarkProgress) -> Unit
    ): Result<LinkBenchmarkResult> = withContext(Dispatchers.IO) {
        runCatching {
            val scheme = if (target.protocol.equals("https", ignoreCase = true)) "https" else "http"
            val baseUrl = "$scheme://${target.ip}:${target.port}"
            val cleanSecondaryIp = secondaryIp?.trim()?.takeIf { it.isNotBlank() && it != target.ip }
            val hasDualPath = cleanSecondaryIp != null

            // Stage 0: Peer Ping / RTT Latency & Jitter
            onProgress(
                LinkBenchmarkProgress(
                    isRunning = true,
                    stageTitle = "Measuring peer RTT latency & jitter...",
                    fraction = 0.04f
                )
            )
            val latency = runPingLatencyTest(baseUrl)

            // Stage 1: Memory-to-memory Upload Test (~2 seconds across 3 parallel streams)
            val uploadStartFrac = 0.12f
            val uploadSpan = if (hasDualPath) 0.28f else 0.34f
            onProgress(
                LinkBenchmarkProgress(
                    isRunning = true,
                    stageTitle = "Testing upload link (memory-to-memory)...",
                    fraction = uploadStartFrac
                )
            )
            val uploadBps = runUploadNetworkTest(baseUrl, durationMs = 2_000L, streamCount = 3) { frac, liveBps ->
                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = "Testing upload link (memory-to-memory)...",
                        fraction = uploadStartFrac + frac * uploadSpan,
                        liveBytesPerSecond = liveBps
                    )
                )
            }

            // Stage 2: Memory-to-memory Download Test (~2 seconds across 2 parallel streams)
            val downStartFrac = uploadStartFrac + uploadSpan
            val downSpan = if (hasDualPath) 0.24f else 0.32f
            onProgress(
                LinkBenchmarkProgress(
                    isRunning = true,
                    stageTitle = "Testing download link (memory-to-memory)...",
                    fraction = downStartFrac
                )
            )
            val downloadBps = runDownloadNetworkTest(baseUrl) { frac, liveBps ->
                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = "Testing download link (memory-to-memory)...",
                        fraction = downStartFrac + frac * downSpan,
                        liveBytesPerSecond = liveBps
                    )
                )
            }

            // Stage 3: Local Storage Sequential Write Ceiling (~1 second, 48 MB + fsync)
            val diskStartFrac = downStartFrac + downSpan
            val diskSpan = if (hasDualPath) 0.14f else 0.18f
            onProgress(
                LinkBenchmarkProgress(
                    isRunning = true,
                    stageTitle = "Measuring local storage write speed...",
                    fraction = diskStartFrac
                )
            )
            val diskWriteBps = runLocalStorageWriteTest { frac, liveBps ->
                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = "Measuring local storage write speed...",
                        fraction = diskStartFrac + frac * diskSpan,
                        liveBytesPerSecond = liveBps
                    )
                )
            }

            // Stage 4: Optional Dual-Path Multipath Benchmark (Primary + Secondary concurrent)
            var secondaryLinkLabel: String? = null
            var secondaryUploadBps = 0L
            var dualPathUploadBps = 0L
            var dualPathGainPercent = 0
            if (cleanSecondaryIp != null) {
                val secBaseUrl = "$scheme://$cleanSecondaryIp:${target.port}"
                val secInfo = inspectLinkInfo(cleanSecondaryIp)
                secondaryLinkLabel = secInfo.linkLabel

                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = "Testing secondary path (${secInfo.linkLabel})...",
                        fraction = 0.80f
                    )
                )
                secondaryUploadBps = runCatching {
                    runUploadNetworkTest(secBaseUrl, durationMs = 1_200L, streamCount = 2) { frac, liveBps ->
                        onProgress(
                            LinkBenchmarkProgress(
                                isRunning = true,
                                stageTitle = "Testing secondary path (${secInfo.linkLabel})...",
                                fraction = 0.80f + frac * 0.08f,
                                liveBytesPerSecond = liveBps
                            )
                        )
                    }
                }.getOrDefault(0L)

                if (secondaryUploadBps > 0L) {
                    onProgress(
                        LinkBenchmarkProgress(
                            isRunning = true,
                            stageTitle = "Testing combined Dual-Path (USB + Wi-Fi)...",
                            fraction = 0.89f
                        )
                    )
                    dualPathUploadBps = runCatching {
                        runDualPathUploadTest(baseUrl, secBaseUrl) { frac, liveBps ->
                            onProgress(
                                LinkBenchmarkProgress(
                                    isRunning = true,
                                    stageTitle = "Testing combined Dual-Path (USB + Wi-Fi)...",
                                    fraction = 0.89f + frac * 0.09f,
                                    liveBytesPerSecond = liveBps
                                )
                            )
                        }
                    }.getOrDefault(0L)

                    val singleBest = maxOf(uploadBps, secondaryUploadBps).coerceAtLeast(1L)
                    if (dualPathUploadBps > 0L) {
                        dualPathGainPercent = (((dualPathUploadBps - singleBest).toDouble() / singleBest.toDouble()) * 100.0).roundToInt()
                    }
                }
            }

            val linkInfo = inspectLinkInfo(target.ip)
            val tlsActive = scheme == "https"
            val diagnosis = diagnoseBottleneck(
                uploadBps = uploadBps,
                downloadBps = downloadBps,
                diskWriteBps = diskWriteBps,
                avgRttMs = latency.avgMs,
                jitterMs = latency.jitterMs,
                dualPathUploadBps = dualPathUploadBps,
                dualPathGainPercent = dualPathGainPercent,
                isUsbLink = linkInfo.isUsb,
                isWifiDirect = linkInfo.isWifiDirect,
                wifiFreqMhz = linkInfo.wifiFreqMhz,
                wifiLinkMbps = linkInfo.wifiLinkMbps,
                tlsActive = tlsActive
            )

            TransferDiagnosticLog.log(
                "BENCHMARK",
                String.format(
                    Locale.US,
                    "Peer %s (%s): RTT avg %.1f ms (jitter %.1f ms), UL %s, DL %s, Disk %s%s",
                    target.alias,
                    target.ip,
                    latency.avgMs,
                    latency.jitterMs,
                    NetworkUtils.formatSpeed(uploadBps),
                    NetworkUtils.formatSpeed(downloadBps),
                    NetworkUtils.formatSpeed(diskWriteBps),
                    if (dualPathUploadBps > 0L) ", Dual-Path ${NetworkUtils.formatSpeed(dualPathUploadBps)} (${if (dualPathGainPercent >= 0) "+" else ""}$dualPathGainPercent%)" else ""
                )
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
                recommendedChunking = true,
                minRttMs = latency.minMs,
                avgRttMs = latency.avgMs,
                maxRttMs = latency.maxMs,
                jitterMs = latency.jitterMs,
                secondaryIp = if (secondaryUploadBps > 0L) cleanSecondaryIp else null,
                secondaryLinkLabel = secondaryLinkLabel,
                secondaryUploadBytesPerSec = secondaryUploadBps,
                dualPathUploadBytesPerSec = dualPathUploadBps,
                dualPathGainPercent = dualPathGainPercent
            )
        }
    }

    private fun runPingLatencyTest(baseUrl: String): LatencyMetrics {
        val samplesMs = mutableListOf<Double>()
        val req = Request.Builder()
            .url("$baseUrl/api/localsend/v2/info")
            .get()
            .build()

        repeat(6) {
            val startNs = System.nanoTime()
            runCatching {
                client.newCall(req).execute().use { resp ->
                    resp.body?.bytes()
                    if (resp.isSuccessful) {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                        samplesMs.add(elapsedMs)
                    }
                }
            }
        }

        if (samplesMs.isEmpty()) {
            return LatencyMetrics(minMs = 0.0, avgMs = 0.0, maxMs = 0.0, jitterMs = 0.0)
        }

        // Drop initial TCP handshake warmup sample when we have multiple readings
        val steady = if (samplesMs.size >= 3) samplesMs.drop(1) else samplesMs
        val minMs = steady.minOrNull() ?: 0.0
        val maxMs = steady.maxOrNull() ?: 0.0
        val avgMs = steady.average()
        val jitterMs = if (steady.size >= 2) {
            var diffSum = 0.0
            for (i in 1 until steady.size) {
                diffSum += abs(steady[i] - steady[i - 1])
            }
            diffSum / (steady.size - 1)
        } else {
            0.0
        }
        return LatencyMetrics(minMs = minMs, avgMs = avgMs, maxMs = maxMs, jitterMs = jitterMs)
    }

    private suspend fun runUploadNetworkTest(
        baseUrl: String,
        durationMs: Long = 2_000L,
        streamCount: Int = 3,
        onUpdate: (Float, Long) -> Unit
    ): Long = coroutineScope {
        val totalSent = AtomicLong(0L)
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + durationMs

        val workers = (0 until streamCount).map {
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

    private suspend fun runDualPathUploadTest(
        primaryBaseUrl: String,
        secondaryBaseUrl: String,
        onUpdate: (Float, Long) -> Unit
    ): Long = coroutineScope {
        val totalSent = AtomicLong(0L)
        val durationMs = 1_500L
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + durationMs
        val urls = listOf(primaryBaseUrl, primaryBaseUrl, secondaryBaseUrl, secondaryBaseUrl)

        val workers = urls.map { url ->
            async(Dispatchers.IO) {
                runCatching {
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
                        .url("$url/api/localsend/v2/benchmark/sink")
                        .post(body)
                        .build()
                    client.newCall(req).execute().use { /* consumed */ }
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
        avgRttMs: Double,
        jitterMs: Double,
        dualPathUploadBps: Long,
        dualPathGainPercent: Int,
        isUsbLink: Boolean,
        isWifiDirect: Boolean,
        wifiFreqMhz: Int,
        wifiLinkMbps: Int,
        tlsActive: Boolean
    ): BottleneckDiagnosis {
        val netPeakMBs = maxOf(uploadBps, downloadBps, dualPathUploadBps) / (1024.0 * 1024.0)
        val diskMBs = diskWriteBps / (1024.0 * 1024.0)

        return when {
            dualPathUploadBps > 0L && dualPathGainPercent >= 18 -> BottleneckDiagnosis(
                title = "Dual-Path Multipath Boost (+$dualPathGainPercent% · ${netPeakMBs.toInt()} MB/s)",
                detail = "Combining both paths delivered ${NetworkUtils.formatSpeed(dualPathUploadBps)} with ${String.format(Locale.US, "%.1f", avgRttMs)} ms RTT. Keep Dual-Path Multipath ON with 6 streams to saturate both radios.",
                recommendedStreams = 6,
                recommendedHttps = false
            )
            avgRttMs >= 30.0 || jitterMs >= 15.0 -> BottleneckDiagnosis(
                title = "High LAN Latency / Jitter (${String.format(Locale.US, "%.1f", avgRttMs)} ms RTT)",
                detail = "Peer ping jitter reached ${String.format(Locale.US, "%.1f", jitterMs)} ms, indicating router congestion or weak Wi-Fi signal. Moving closer, using Wi-Fi Direct, or connecting via USB-C will stabilize speeds.",
                recommendedStreams = 3,
                recommendedHttps = tlsActive
            )
            isUsbLink && netPeakMBs < 45.0 -> BottleneckDiagnosis(
                title = "USB 2.0 Cable or Port Cap (~${netPeakMBs.toInt()} MB/s)",
                detail = "Your USB link topped out under 45 MB/s (typical USB 2.0 480 Mbps ceiling). Swap to a USB 3.2 Gen 1/2 cable or enable Dual-Path (USB + 5 GHz Wi-Fi) for higher speed.",
                recommendedStreams = 4,
                recommendedHttps = false
            )
            !isUsbLink && !isWifiDirect && wifiFreqMhz in 2400..2500 -> BottleneckDiagnosis(
                title = "2.4 GHz Wi-Fi Bottleneck",
                detail = "Connected on 2.4 GHz (${wifiLinkMbps} Mbps link, ${String.format(Locale.US, "%.1f", avgRttMs)} ms RTT). Switching both devices to 5 GHz / 6 GHz Wi-Fi or Wi-Fi Direct will typically boost speeds 3×–5×.",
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
                detail = "Excellent ${if (isUsbLink) "USB 3.x" else "Wi-Fi 5/6"} link with ${String.format(Locale.US, "%.1f", avgRttMs)} ms ping! Use 6 parallel streams with Multi-Stream Chunking to saturate the full pipe.",
                recommendedStreams = 6,
                recommendedHttps = tlsActive
            )
            else -> BottleneckDiagnosis(
                title = "Balanced Local Link (${netPeakMBs.toInt()} MB/s)",
                detail = "Network (${String.format(Locale.US, "%.1f", avgRttMs)} ms RTT) and storage are balanced. Enabling 4 parallel streams + Multi-Stream Chunking + Small-File Batching will maximize folder speed.",
                recommendedStreams = 4,
                recommendedHttps = tlsActive
            )
        }
    }
}

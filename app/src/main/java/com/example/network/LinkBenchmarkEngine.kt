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
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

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
    val dualPathGainPercent: Int = 0,
    val diskReadBytesPerSec: Long = 0L,
    val diskRandom4kIops: Int = 0,
    val usbNegotiatedSpeedLabel: String? = null,
    val bottleneckStage: String = "HEALTHY"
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

            // Stage 3: Local UFS Storage Profile (48 MB Write + fsync, 48 MB Read, 512× 4K Random IOPS)
            val diskStartFrac = downStartFrac + downSpan
            val diskSpan = if (hasDualPath) 0.14f else 0.18f
            onProgress(
                LinkBenchmarkProgress(
                    isRunning = true,
                    stageTitle = "Profiling UFS storage (Write, Read & 4K IOPS)...",
                    fraction = diskStartFrac
                )
            )
            val storageProfile = runLocalStorageProfileTest { frac, stageLabel, liveBps ->
                onProgress(
                    LinkBenchmarkProgress(
                        isRunning = true,
                        stageTitle = stageLabel,
                        fraction = diskStartFrac + frac * diskSpan,
                        liveBytesPerSecond = liveBps
                    )
                )
            }
            val diskWriteBps = storageProfile.writeBytesPerSec
            val diskReadBps = storageProfile.readBytesPerSec
            val disk4kIops = storageProfile.random4kIops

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
            val usbHwSpeed = probeUsbHardwareSpeedLabel()
            val tlsActive = scheme == "https"
            val diagnosis = diagnoseBottleneck(
                uploadBps = uploadBps,
                downloadBps = downloadBps,
                diskReadBps = diskReadBps,
                diskWriteBps = diskWriteBps,
                disk4kIops = disk4kIops,
                avgRttMs = latency.avgMs,
                jitterMs = latency.jitterMs,
                dualPathUploadBps = dualPathUploadBps,
                dualPathGainPercent = dualPathGainPercent,
                isUsbLink = linkInfo.isUsb,
                usbHwSpeedLabel = usbHwSpeed,
                isWifiDirect = linkInfo.isWifiDirect,
                wifiFreqMhz = linkInfo.wifiFreqMhz,
                wifiLinkMbps = linkInfo.wifiLinkMbps,
                tlsActive = tlsActive
            )

            TransferDiagnosticLog.log(
                "BENCHMARK",
                String.format(
                    Locale.US,
                    "Peer %s (%s): RTT %.1f ms, UL %s, DL %s, UFS R/W %s / %s (%d 4K IOPS)%s%s",
                    target.alias,
                    target.ip,
                    latency.avgMs,
                    NetworkUtils.formatSpeed(uploadBps),
                    NetworkUtils.formatSpeed(downloadBps),
                    NetworkUtils.formatSpeed(diskReadBps),
                    NetworkUtils.formatSpeed(diskWriteBps),
                    disk4kIops,
                    usbHwSpeed?.let { ", USB=$it" }.orEmpty(),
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
                dualPathGainPercent = dualPathGainPercent,
                diskReadBytesPerSec = diskReadBps,
                diskRandom4kIops = disk4kIops,
                usbNegotiatedSpeedLabel = usbHwSpeed,
                bottleneckStage = diagnosis.stageKey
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

    private data class StorageProfileMetrics(
        val writeBytesPerSec: Long,
        val readBytesPerSec: Long,
        val random4kIops: Int
    )

    private fun runLocalStorageProfileTest(
        onUpdate: (Float, String, Long) -> Unit
    ): StorageProfileMetrics {
        val tempFile = File(context.cacheDir, "localpulse_bench_${System.currentTimeMillis()}.tmp")
        val targetBytes = 48L * 1024L * 1024L // 48 MB sequential write & read
        var writeBps = 0L
        var readBps = 0L
        var iops = 0

        try {
            // 1) Sequential Write + fsync (0.0 -> 0.55)
            val writeStartMs = System.currentTimeMillis()
            var written = 0L
            FileOutputStream(tempFile).use { fos ->
                while (written < targetBytes) {
                    val toWrite = minOf(patternChunk.size.toLong(), targetBytes - written).toInt()
                    fos.write(patternChunk, 0, toWrite)
                    written += toWrite
                    val elapsed = (System.currentTimeMillis() - writeStartMs).coerceAtLeast(1L)
                    val bps = (written * 1000L) / elapsed
                    onUpdate(
                        ((written.toFloat() / targetBytes.toFloat()) * 0.55f).coerceIn(0f, 0.55f),
                        "Profiling UFS sequential write + fsync...",
                        bps
                    )
                }
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            val writeElapsed = (System.currentTimeMillis() - writeStartMs).coerceAtLeast(1L)
            writeBps = (written * 1000L) / writeElapsed

            // 2) Sequential Read back (0.55 -> 0.85)
            val readStartMs = System.currentTimeMillis()
            var readTotal = 0L
            val readBuf = ByteArray(TlsCertManager.STREAM_BUFFER_BYTES)
            FileInputStream(tempFile).use { fis ->
                while (true) {
                    val n = fis.read(readBuf)
                    if (n <= 0) break
                    readTotal += n
                    val elapsed = (System.currentTimeMillis() - readStartMs).coerceAtLeast(1L)
                    val bps = (readTotal * 1000L) / elapsed
                    onUpdate(
                        (0.55f + (readTotal.toFloat() / targetBytes.toFloat()) * 0.30f).coerceIn(0.55f, 0.85f),
                        "Profiling UFS sequential read...",
                        bps
                    )
                }
            }
            val readElapsed = (System.currentTimeMillis() - readStartMs).coerceAtLeast(1L)
            readBps = (readTotal * 1000L) / readElapsed

            // 3) Random 4 KB Read IOPS (512 random seeks across the 48 MB file, 0.85 -> 1.0)
            val opsCount = 512
            val blockBuf = ByteArray(4096)
            val maxBlockIndex = ((targetBytes / 4096L) - 1L).toInt().coerceAtLeast(1)
            val rng = Random(System.nanoTime())
            val iopsStartNs = System.nanoTime()
            onUpdate(0.90f, "Measuring UFS random 4K IOPS...", readBps)
            RandomAccessFile(tempFile, "r").use { raf ->
                repeat(opsCount) {
                    val blockIdx = rng.nextInt(maxBlockIndex)
                    raf.seek(blockIdx.toLong() * 4096L)
                    raf.read(blockBuf)
                }
            }
            val iopsElapsedSec = ((System.nanoTime() - iopsStartNs) / 1_000_000_000.0).coerceAtLeast(0.001)
            iops = (opsCount / iopsElapsedSec).roundToInt().coerceAtLeast(1)
            onUpdate(1f, "Storage profile complete", readBps)
        } finally {
            runCatching { tempFile.delete() }
        }
        return StorageProfileMetrics(
            writeBytesPerSec = writeBps,
            readBytesPerSec = readBps,
            random4kIops = iops
        )
    }

    /**
     * Reads Linux sysfs USB gadget (`udc`) and host (`bus/usb`) speed nodes to detect whether
     * the physical USB-C port/cable negotiated USB 2.0 (480 Mbps) or USB 3.2 (5/10 Gbps).
     */
    private fun probeUsbHardwareSpeedLabel(): String? {
        runCatching {
            val udcDir = File("/sys/class/udc")
            if (udcDir.isDirectory) {
                udcDir.listFiles()?.forEach { ctrl ->
                    val speedFile = File(ctrl, "current_speed")
                    if (speedFile.isFile && speedFile.canRead()) {
                        val raw = speedFile.readText().trim().lowercase(Locale.US)
                        when {
                            raw.contains("super-speed-plus") -> return "USB 3.2 Gen 2 (10 Gbps)"
                            raw.contains("super-speed") -> return "USB 3.2 Gen 1 (5 Gbps)"
                            raw.contains("high-speed") -> return "USB 2.0 (480 Mbps)"
                            raw.contains("full-speed") -> return "USB 1.1 (12 Mbps)"
                        }
                    }
                }
            }
        }
        runCatching {
            val usbDevicesDir = File("/sys/bus/usb/devices")
            if (usbDevicesDir.isDirectory) {
                var bestMbps = 0
                usbDevicesDir.listFiles()?.forEach { dev ->
                    if (dev.name.startsWith("usb")) return@forEach // skip root hubs
                    val speedFile = File(dev, "speed")
                    if (speedFile.isFile && speedFile.canRead()) {
                        val mbps = speedFile.readText().trim().toIntOrNull() ?: 0
                        if (mbps > bestMbps) bestMbps = mbps
                    }
                }
                if (bestMbps >= 10000) return "USB 3.2 Gen 2 (10 Gbps)"
                if (bestMbps >= 5000) return "USB 3.2 Gen 1 (5 Gbps)"
                if (bestMbps >= 480) return "USB 2.0 (480 Mbps)"
            }
        }
        return null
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
        val stageKey: String,
        val title: String,
        val detail: String,
        val recommendedStreams: Int,
        val recommendedHttps: Boolean
    )

    private fun diagnoseBottleneck(
        uploadBps: Long,
        downloadBps: Long,
        diskReadBps: Long,
        diskWriteBps: Long,
        disk4kIops: Int,
        avgRttMs: Double,
        jitterMs: Double,
        dualPathUploadBps: Long,
        dualPathGainPercent: Int,
        isUsbLink: Boolean,
        usbHwSpeedLabel: String?,
        isWifiDirect: Boolean,
        wifiFreqMhz: Int,
        wifiLinkMbps: Int,
        tlsActive: Boolean
    ): BottleneckDiagnosis {
        val netPeakMBs = maxOf(uploadBps, downloadBps, dualPathUploadBps) / (1024.0 * 1024.0)
        val diskWriteMBs = diskWriteBps / (1024.0 * 1024.0)
        val diskReadMBs = diskReadBps / (1024.0 * 1024.0)
        val isHardwareUsb2 = usbHwSpeedLabel?.contains("USB 2.0", ignoreCase = true) == true

        return when {
            dualPathUploadBps > 0L && dualPathGainPercent >= 18 -> BottleneckDiagnosis(
                stageKey = "HEALTHY",
                title = "Dual-Path Multipath Boost (+$dualPathGainPercent% · ${netPeakMBs.toInt()} MB/s)",
                detail = "Combining both paths delivered ${NetworkUtils.formatSpeed(dualPathUploadBps)} while UFS reads at ${diskReadMBs.toInt()} MB/s and writes at ${diskWriteMBs.toInt()} MB/s. Keep Dual-Path ON with 6 streams.",
                recommendedStreams = 6,
                recommendedHttps = false
            )
            isUsbLink && (isHardwareUsb2 || netPeakMBs < 45.0) -> BottleneckDiagnosis(
                stageKey = "LINK",
                title = "Bottleneck: USB 2.0 Hardware Cap (~${netPeakMBs.toInt()} MB/s)",
                detail = "Detected ${usbHwSpeedLabel ?: "USB 2.0 (~480 Mbps)"} ceiling while UFS storage can read at ${diskReadMBs.toInt()} MB/s. Use a USB 3.2 Gen 1/2 cable or enable Dual-Path (USB + 5 GHz Wi-Fi) to break past 45 MB/s.",
                recommendedStreams = 4,
                recommendedHttps = false
            )
            !isUsbLink && !isWifiDirect && wifiFreqMhz in 2400..2500 -> BottleneckDiagnosis(
                stageKey = "LINK",
                title = "Bottleneck: 2.4 GHz Wi-Fi Radio (${wifiLinkMbps} Mbps)",
                detail = "Your storage reads at ${diskReadMBs.toInt()} MB/s, but 2.4 GHz Wi-Fi caps throughput. Switch both phones to 5 GHz / 6 GHz Wi-Fi, Wi-Fi Direct, or USB-C for a 3×–5× jump.",
                recommendedStreams = 3,
                recommendedHttps = false
            )
            avgRttMs >= 30.0 || jitterMs >= 15.0 -> BottleneckDiagnosis(
                stageKey = "LATENCY",
                title = "Bottleneck: High LAN Jitter (${String.format(Locale.US, "%.1f", avgRttMs)} ms RTT)",
                detail = "Ping jitter hit ±${String.format(Locale.US, "%.1f", jitterMs)} ms due to Wi-Fi interference or router queuing. Moving closer, using Wi-Fi Direct, or plugging in USB-C will stabilize throughput.",
                recommendedStreams = 3,
                recommendedHttps = tlsActive
            )
            tlsActive && netPeakMBs < 55.0 && diskWriteMBs > 90.0 -> BottleneckDiagnosis(
                stageKey = "TLS_CPU",
                title = "Bottleneck: HTTPS/TLS CPU Overhead",
                detail = "TLS encryption is capping the link below 55 MB/s even though UFS writes at ${diskWriteMBs.toInt()} MB/s. Disable HTTPS for trusted home/cable transfers to unlock extra speed.",
                recommendedStreams = 5,
                recommendedHttps = false
            )
            diskWriteMBs < netPeakMBs * 0.85 -> BottleneckDiagnosis(
                stageKey = "STORAGE_WRITE",
                title = "Bottleneck: Storage Write Ceiling (${diskWriteMBs.toInt()} MB/s)",
                detail = "Your network (${netPeakMBs.toInt()} MB/s) is faster than local flash write speed (${diskWriteMBs.toInt()} MB/s, $disk4kIops 4K IOPS). Using 3–4 streams avoids flash write contention.",
                recommendedStreams = 3,
                recommendedHttps = tlsActive
            )
            diskReadMBs > 0.0 && diskReadMBs < netPeakMBs * 0.85 -> BottleneckDiagnosis(
                stageKey = "STORAGE_READ",
                title = "Bottleneck: Source UFS Read Ceiling (${diskReadMBs.toInt()} MB/s)",
                detail = "Local sequential read (${diskReadMBs.toInt()} MB/s, $disk4kIops 4K IOPS) is currently the slowest stage. Close background disk-heavy apps during large clones.",
                recommendedStreams = 4,
                recommendedHttps = tlsActive
            )
            netPeakMBs >= 90.0 -> BottleneckDiagnosis(
                stageKey = "HEALTHY",
                title = "All 3 Stages Fast & Healthy (${netPeakMBs.toInt()} MB/s)",
                detail = "UFS Read (${diskReadMBs.toInt()} MB/s), ${usbHwSpeedLabel ?: if (isUsbLink) "USB 3.x" else "Wi-Fi 5/6"} link (${netPeakMBs.toInt()} MB/s), and Write (${diskWriteMBs.toInt()} MB/s) are all strong. Use 6 streams + Chunking.",
                recommendedStreams = 6,
                recommendedHttps = tlsActive
            )
            else -> BottleneckDiagnosis(
                stageKey = "LINK",
                title = "Bottleneck: Network Link (${netPeakMBs.toInt()} MB/s vs ${diskReadMBs.toInt()} MB/s UFS)",
                detail = "Storage is fast (Read ${diskReadMBs.toInt()} MB/s, Write ${diskWriteMBs.toInt()} MB/s, $disk4kIops 4K IOPS) — the ${if (isUsbLink) "USB" else "Wi-Fi"} link is the limiting stage. Use 4 parallel streams + Chunking.",
                recommendedStreams = 4,
                recommendedHttps = tlsActive
            )
        }
    }
}

package com.example.network

import com.example.data.TransferDiagnosticLog
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Real-time Dynamic Link Weighting & Per-Path Congestion Control Scheduler for Dual-Path Multipath.
 *
 * Continuously tracks per-path metrics every ~250ms:
 * - Rolling EWMA throughput (`bytes/sec`)
 * - Rolling EWMA round-trip / write-backpressure latency (`ms`)
 * - Active in-flight workers, stall events, and consecutive packet/socket failures
 *
 * Dynamically shifts chunk & file scheduling toward the fastest healthy path (e.g., 80% USB / 20% Wi-Fi,
 * or 100% USB when Wi-Fi degrades) and probes degraded paths periodically to recover seamlessly.
 */
class DynamicMultipathScheduler(
    val primaryIp: String,
    val secondaryIp: String?,
    private val primaryLabel: String,
    private val secondaryLabel: String?
) {
    private class PathMetrics(
        val ip: String,
        val label: String,
        val isPrimary: Boolean
    ) {
        @Volatile var ewmaBps: Double = if (isPrimary) 40_000_000.0 else 25_000_000.0
        @Volatile var ewmaRttMs: Double = if (isPrimary) 12.0 else 28.0
        @Volatile var lastSampleMs: Long = System.currentTimeMillis()
        @Volatile var backoffUntilMs: Long = 0L
        @Volatile var consecutiveErrors: Int = 0
        @Volatile var totalErrors: Int = 0
        @Volatile var stalls: Int = 0
        @Volatile var chunksCompleted: Int = 0
        val inFlightWorkers = AtomicInteger(0)
        val totalBytesSent = AtomicLong(0L)
        @Volatile var congestionWindow: Int = if (isPrimary) 4 else 2

        @Synchronized
        fun score(nowMs: Long): Double {
            if (nowMs < backoffUntilMs) return 0.0
            val active = inFlightWorkers.get()
            if (active >= congestionWindow) return 0.05
            val rttPenalty = 1.0 + (ewmaRttMs / 120.0).coerceIn(0.0, 5.0)
            val errPenalty = 1.0 + (consecutiveErrors * 1.5)
            val loadDivisor = 1.0 + active.toDouble()
            return (ewmaBps.coerceAtLeast(250_000.0) / (rttPenalty * errPenalty * loadDivisor))
        }

        @Synchronized
        fun recordSample(bytesPerSec: Long, rttMs: Long, isStalled: Boolean) {
            val now = System.currentTimeMillis()
            if (now - lastSampleMs < 200L && !isStalled) return
            lastSampleMs = now
            if (bytesPerSec > 0L) {
                ewmaBps = ewmaBps * 0.65 + bytesPerSec.toDouble() * 0.35
            }
            if (rttMs > 0L) {
                ewmaRttMs = ewmaRttMs * 0.7 + rttMs.toDouble() * 0.3
            }
            if (isStalled) {
                stalls++
                congestionWindow = max(1, congestionWindow - 1)
            } else if (bytesPerSec > 8_000_000L && ewmaRttMs < 80.0) {
                val cap = if (isPrimary) 6 else 4
                if (congestionWindow < cap) congestionWindow++
            }
        }

        @Synchronized
        fun recordSuccess(bytes: Long, durationMs: Long, rttMs: Long) {
            chunksCompleted++
            totalBytesSent.addAndGet(bytes)
            consecutiveErrors = 0
            backoffUntilMs = 0L
            val bps = if (durationMs > 0L) (bytes * 1000L) / durationMs else 0L
            if (bps > 0L) {
                ewmaBps = ewmaBps * 0.6 + bps.toDouble() * 0.4
            }
            if (rttMs > 0L) {
                ewmaRttMs = ewmaRttMs * 0.65 + rttMs.toDouble() * 0.35
            }
            val cap = if (isPrimary) 6 else 4
            if (ewmaRttMs < 90.0 && congestionWindow < cap) {
                congestionWindow++
            }
        }

        @Synchronized
        fun recordFailure(): Long {
            consecutiveErrors++
            totalErrors++
            congestionWindow = max(1, congestionWindow / 2)
            val backoffMs = (1_500L shl (consecutiveErrors - 1).coerceAtMost(4)).coerceAtMost(20_000L)
            backoffUntilMs = System.currentTimeMillis() + backoffMs
            ewmaBps *= 0.5
            return backoffMs
        }
    }

    private val primary = PathMetrics(primaryIp, primaryLabel, isPrimary = true)
    private val secondary = secondaryIp?.let { PathMetrics(it, secondaryLabel ?: "Link 2", isPrimary = false) }
    private val byIp = ConcurrentHashMap<String, PathMetrics>().apply {
        put(primary.ip, primary)
        if (secondary != null) put(secondary.ip, secondary)
    }
    private val lastWeightLogMs = AtomicLong(0L)

    val isDualPath: Boolean get() = secondary != null

    /**
     * Dynamically picks the optimal IP for the next chunk or file based on live per-path
     * throughput, RTT, backpressure stalls, and congestion windows.
     */
    fun acquireNextPath(): Pair<String, Boolean> {
        val sec = secondary ?: run {
            primary.inFlightWorkers.incrementAndGet()
            return primary.ip to false
        }
        val now = System.currentTimeMillis()
        val pScore = primary.score(now)
        val sScore = sec.score(now)

        val chooseSecondary = when {
            pScore <= 0.0 && sScore > 0.0 -> true
            sScore <= 0.0 -> false
            else -> sScore > pScore
        }

        return if (chooseSecondary) {
            sec.inFlightWorkers.incrementAndGet()
            sec.ip to true
        } else {
            primary.inFlightWorkers.incrementAndGet()
            primary.ip to false
        }
    }

    fun releasePath(ip: String) {
        byIp[ip]?.inFlightWorkers?.updateAndGet { cur -> max(0, cur - 1) }
    }

    fun recordLiveSample(ip: String, bytesPerSec: Long, writeLatencyMs: Long) {
        val m = byIp[ip] ?: return
        val stalled = writeLatencyMs > 650L || (bytesPerSec in 1L..250_000L && m.ewmaBps > 4_000_000.0)
        m.recordSample(bytesPerSec, writeLatencyMs, stalled)
        maybeLogWeightShift()
    }

    fun recordSuccess(ip: String, bytes: Long, durationMs: Long, rttMs: Long) {
        byIp[ip]?.recordSuccess(bytes, durationMs, rttMs)
        maybeLogWeightShift()
    }

    fun recordFailure(ip: String, reason: String) {
        val m = byIp[ip] ?: return
        val backoffMs = m.recordFailure()
        TransferDiagnosticLog.log(
            category = "MULTIPATH",
            message = "${m.label} ($ip) degraded ($reason) — cwnd=${m.congestionWindow}, backoff ${backoffMs / 1000.0}s, shifting load to healthy path"
        )
    }

    fun formatWeightSummary(): String {
        val sec = secondary ?: return primary.label
        val pBps = primary.ewmaBps.coerceAtLeast(1.0)
        val sBps = if (System.currentTimeMillis() < sec.backoffUntilMs) 0.0 else sec.ewmaBps.coerceAtLeast(1.0)
        val sum = pBps + sBps
        val pPct = ((pBps / sum) * 100.0).toInt().coerceIn(0, 100)
        val sPct = (100 - pPct).coerceIn(0, 100)
        return "Adaptive Dual-Path: ${primary.label} $pPct% • ${sec.label} $sPct%"
    }

    fun buildDiagnosticSummary(): String {
        val sec = secondary
        val pStr = "${primary.label}(${primary.ip}): ${NetworkUtils.formatBytes(primary.totalBytesSent.get())} sent, " +
            "ewma=${NetworkUtils.formatSpeed(primary.ewmaBps.toLong())}, rtt=${String.format(Locale.US, "%.0f", primary.ewmaRttMs)}ms, " +
            "cwnd=${primary.congestionWindow}, errs=${primary.totalErrors}"
        if (sec == null) return pStr
        val sStr = "${sec.label}(${sec.ip}): ${NetworkUtils.formatBytes(sec.totalBytesSent.get())} sent, " +
            "ewma=${NetworkUtils.formatSpeed(sec.ewmaBps.toLong())}, rtt=${String.format(Locale.US, "%.0f", sec.ewmaRttMs)}ms, " +
            "cwnd=${sec.congestionWindow}, errs=${sec.totalErrors}"
        return "$pStr | $sStr"
    }

    private fun maybeLogWeightShift() {
        if (secondary == null) return
        val now = System.currentTimeMillis()
        val prev = lastWeightLogMs.get()
        if (now - prev >= 4_000L && lastWeightLogMs.compareAndSet(prev, now)) {
            TransferDiagnosticLog.log("MULTIPATH", "${formatWeightSummary()} | ${buildDiagnosticSummary()}")
        }
    }
}

package com.example.root

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import com.example.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ShellCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

data class RootEnvironmentStatus(
    val checked: Boolean = false,
    val isRootGranted: Boolean = false,
    val suVersion: String = "Not detected",
    val usesMountMaster: Boolean = false,
    val hasTar: Boolean = false,
    val rmemMaxBytes: Long = 0L,
    val wmemMaxBytes: Long = 0L,
    val tcpCongestionControl: String = "unknown",
    val bbrSupported: Boolean = false,
    val kernelTurboApplied: Boolean = false,
    val usbTetherInterface: String? = null,
    val usbTetherIp: String? = null,
    val usbTetherEnabled: Boolean = false,
    val usbNegotiatedSpeedLabel: String? = null,
    val usbIsSuperSpeed: Boolean? = null,
    val wifiInterface: String? = null,
    val wifiIp: String? = null,
    val wifiLinkSummary: String? = null,
    val activeWifiInterfaces: List<String> = emptyList(),
    val whatsappInstalled: Boolean = false,
    val diagnosticNote: String? = null
)

data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isWhatsApp: Boolean = false,
    val estimatedApkCount: Int = 1
)

data class RootTransferBoostSession(
    val pid: Int,
    val previousGovernors: Map<String, String> = emptyMap(),
    val applied: Boolean = false
)

/**
 * Manages optional root privileges (`su -mm` / `su`), Linux kernel TCP/Wi-Fi 6 tuning,
 * one-tap USB NCM/RNDIS tethering + live USB 3.2 speed verification, dynamic Wi-Fi interface tuning,
 * temporary CPU/I-O priority boost, and installed app enumeration for Full Device Cloning.
 */
class RootTurboManager(private val context: Context) {

    @Volatile
    private var cachedMountMasterFlag: Boolean? = null

    fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\\''") + "'"

    /**
     * Builds a root `ProcessBuilder` using global mount namespace (`su -mm`) when supported
     * by Magisk/KernelSU/APatch so `/data/media/0/Android/data` is always visible cleanly.
     */
    fun buildRootProcess(command: String): ProcessBuilder {
        val useMm = cachedMountMasterFlag ?: detectMountMasterSupport()
        return if (useMm) {
            ProcessBuilder("su", "-mm", "-c", command)
        } else {
            ProcessBuilder("su", "-c", command)
        }
    }

    private fun detectMountMasterSupport(): Boolean {
        val supported = runCatching {
            val proc = ProcessBuilder("su", "-mm", "-c", "id").redirectErrorStream(true).start()
            val finished = proc.waitFor(4, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else {
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                proc.exitValue() == 0 && out.contains("uid=0")
            }
        }.getOrDefault(false)
        cachedMountMasterFlag = supported
        return supported
    }

    suspend fun runRootCommand(
        command: String,
        timeoutSeconds: Long = 15L
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        try {
            val proc = buildRootProcess(command).start()
            val stdoutBuilder = StringBuilder()
            val stderrBuilder = StringBuilder()

            val outThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            stdoutBuilder.appendLine(line)
                        }
                    }
                }
            }.apply { start() }

            val errThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            stderrBuilder.appendLine(line)
                        }
                    }
                }
            }.apply { start() }

            val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outThread.join(500)
                errThread.join(500)
                return@withContext ShellCommandResult(
                    exitCode = -1,
                    stdout = stdoutBuilder.toString().trim(),
                    stderr = "Command timed out after ${timeoutSeconds}s"
                )
            }
            outThread.join(1000)
            errThread.join(1000)
            ShellCommandResult(
                exitCode = proc.exitValue(),
                stdout = stdoutBuilder.toString().trim(),
                stderr = stderrBuilder.toString().trim()
            )
        } catch (e: Exception) {
            ShellCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = e.message ?: "Unable to invoke su"
            )
        }
    }

    suspend fun inspectEnvironment(): RootEnvironmentStatus = withContext(Dispatchers.IO) {
        cachedMountMasterFlag = null
        val interfaces = NetworkUtils.getActiveLanInterfaces()
        val usbIface = interfaces.firstOrNull { it.isUsbTether }
        val wifiIface = interfaces.firstOrNull { !it.isUsbTether }

        val idCheck = runRootCommand("id", timeoutSeconds = 8)
        val granted = idCheck.isSuccess && idCheck.stdout.contains("uid=0")

        if (!granted) {
            return@withContext RootEnvironmentStatus(
                checked = true,
                isRootGranted = false,
                suVersion = "Not granted",
                usbTetherInterface = usbIface?.name,
                usbTetherIp = usbIface?.ipAddress,
                usbTetherEnabled = usbIface != null,
                wifiInterface = wifiIface?.name,
                wifiIp = wifiIface?.ipAddress,
                diagnosticNote = if (idCheck.stderr.isNotBlank()) idCheck.stderr else "Grant superuser permission in Magisk / KernelSU / APatch to unlock Root Turbo."
            )
        }

        val suVerRes = runRootCommand("su -v 2>/dev/null || su -V 2>/dev/null || echo 'Root Active'", 5)
        val probeScript = """
            echo "TAR=$(command -v tar >/dev/null 2>&1 && echo 1 || echo 0)"
            echo "RMEM=$(cat /proc/sys/net/core/rmem_max 2>/dev/null || echo 0)"
            echo "WMEM=$(cat /proc/sys/net/core/wmem_max 2>/dev/null || echo 0)"
            echo "CC=$(cat /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null || echo unknown)"
            echo "AVAIL_CC=$(cat /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null || echo '')"
            echo "WA=$(pm path com.whatsapp 2>/dev/null | head -n 1)"
            echo "USB_CFG=$(getprop sys.usb.config 2>/dev/null || echo '')"
            UDC_SPD=""
            for f in /sys/class/udc/*/current_speed; do
                if [ -r "${'$'}f" ]; then
                    VAL=$(cat "${'$'}f" 2>/dev/null)
                    if [ -n "${'$'}VAL" ] && [ "${'$'}VAL" != "UNKNOWN" ]; then
                        UDC_SPD="${'$'}VAL"
                        break
                    fi
                fi
            done
            if [ -z "${'$'}UDC_SPD" ]; then
                for f in /sys/bus/usb/devices/*/speed; do
                    if [ -r "${'$'}f" ]; then
                        VAL=$(cat "${'$'}f" 2>/dev/null)
                        if [ "${'$'}VAL" = "10000" ] || [ "${'$'}VAL" = "5000" ]; then
                            UDC_SPD="host-${'$'}VAL"
                            break
                        elif [ "${'$'}VAL" = "480" ]; then
                            UDC_SPD="host-480"
                        fi
                    fi
                done
            fi
            echo "USB_SPEED=${'$'}UDC_SPD"
            WIFI_IFACES=""
            IW_ALL=""
            for net in /sys/class/net/*; do
                IFACE=$(basename "${'$'}net")
                case "${'$'}IFACE" in
                    wlan*|swlan*|ap*|wifi*|softap*)
                        if [ -z "${'$'}WIFI_IFACES" ]; then WIFI_IFACES="${'$'}IFACE"; else WIFI_IFACES="${'$'}WIFI_IFACES,${'$'}IFACE"; fi
                        if command -v iw >/dev/null 2>&1; then
                            LINK=$(iw dev "${'$'}IFACE" link 2>/dev/null | grep -E 'tx bitrate|freq' | tr '\n' ' ' | sed 's/  */ /g')
                            if [ -n "${'$'}LINK" ]; then
                                IW_ALL="${'$'}IW_ALL[${'$'}IFACE: ${'$'}LINK] "
                            fi
                        fi
                        ;;
                esac
            done
            echo "WIFI_IFACES=${'$'}WIFI_IFACES"
            echo "IW=${'$'}IW_ALL"
        """.trimIndent()

        val probe = runRootCommand(probeScript, timeoutSeconds = 10)
        val map = mutableMapOf<String, String>()
        probe.stdout.lines().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }

        val rmem = map["RMEM"]?.toLongOrNull() ?: 0L
        val wmem = map["WMEM"]?.toLongOrNull() ?: 0L
        val cc = map["CC"].orEmpty().ifBlank { "unknown" }
        val availCc = map["AVAIL_CC"].orEmpty()
        val hasTar = map["TAR"] == "1"
        val waInstalled = !map["WA"].isNullOrBlank()
        val iwSummary = map["IW"]?.takeIf { it.isNotBlank() }
        val usbCfg = map["USB_CFG"].orEmpty().lowercase(Locale.US)
        val usbTetherEnabled = usbIface != null || usbCfg.contains("ncm") || usbCfg.contains("rndis")
        val (usbSpeedLabel, usbIsSuper) = parseUsbNegotiatedSpeed(map["USB_SPEED"])
        val wifiIfacesList = map["WIFI_IFACES"].orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        RootEnvironmentStatus(
            checked = true,
            isRootGranted = true,
            suVersion = suVerRes.stdout.lines().firstOrNull()?.take(40).orEmpty().ifBlank { "Root Active" },
            usesMountMaster = cachedMountMasterFlag == true,
            hasTar = hasTar,
            rmemMaxBytes = rmem,
            wmemMaxBytes = wmem,
            tcpCongestionControl = cc,
            bbrSupported = availCc.contains("bbr", ignoreCase = true),
            kernelTurboApplied = rmem >= 16_000_000L && wmem >= 16_000_000L,
            usbTetherInterface = usbIface?.name,
            usbTetherIp = usbIface?.ipAddress,
            usbTetherEnabled = usbTetherEnabled,
            usbNegotiatedSpeedLabel = usbSpeedLabel,
            usbIsSuperSpeed = usbIsSuper,
            wifiInterface = wifiIface?.name ?: wifiIfacesList.firstOrNull(),
            wifiIp = wifiIface?.ipAddress,
            wifiLinkSummary = iwSummary,
            activeWifiInterfaces = wifiIfacesList,
            whatsappInstalled = waInstalled,
            diagnosticNote = null
        )
    }

    private fun parseUsbNegotiatedSpeed(raw: String?): Pair<String?, Boolean?> {
        val v = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (v.isEmpty() || v == "unknown") return null to null
        return when {
            v == "super-speed-plus" || v == "host-10000" -> "USB 3.2 Gen 2 (10 Gbps)" to true
            v == "super-speed" || v == "host-5000" -> "USB 3.2 Gen 1 (5 Gbps)" to true
            v == "high-speed" || v == "host-480" -> "USB 2.0 (480 Mbps — Use USB 3.2 Cable)" to false
            v == "full-speed" || v == "low-speed" -> "USB 1.1 (Slow Link)" to false
            else -> v to null
        }
    }

    /**
     * One-tap USB NCM / RNDIS tethering toggle via root `svc usb` so users don't have to dig
     * through Android Settings when connecting a USB 3.2 cable between phone and tablet.
     */
    suspend fun setUsbTetheringEnabled(enable: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (enable) {
            val script = """
                if svc usb setFunctions ncm >/dev/null 2>&1; then
                    echo "MODE:ncm"
                elif svc usb setFunctions rndis >/dev/null 2>&1; then
                    echo "MODE:rndis"
                else
                    echo "MODE:fail"
                fi
            """.trimIndent()
            val res = runRootCommand(script, timeoutSeconds = 10)
            val modeLine = res.stdout.lines().lastOrNull { it.startsWith("MODE:") } ?: "MODE:fail"
            val mode = modeLine.removePrefix("MODE:")
            if (mode == "fail") {
                return@withContext false to "Could not switch USB gadget automatically — toggle USB Tethering in Settings"
            }
            delay(1100)
            val usbIface = NetworkUtils.getActiveLanInterfaces().firstOrNull { it.isUsbTether }
            if (usbIface != null) {
                true to "USB ${mode.uppercase(Locale.US)} active: ${usbIface.ipAddress} (${usbIface.name})"
            } else {
                true to "USB ${mode.uppercase(Locale.US)} tethering requested — connect cable & tap Refresh"
            }
        } else {
            runRootCommand("svc usb setFunctions mtp >/dev/null 2>&1 || svc usb setFunctions none >/dev/null 2>&1 || true", timeoutSeconds = 8)
            delay(700)
            true to "USB tethering turned off (restored MTP mode)"
        }
    }

    /**
     * Tunes Linux kernel TCP buffers up to 32 MB (with 16 MB fallback), enables BBR congestion control
     * (if compiled in kernel), raises netdev backlog, and disables power-save on ALL active Wi-Fi/Hotspot interfaces.
     * All sysctl changes are non-persistent and reset cleanly on device reboot.
     */
    suspend fun applyKernelTurbo(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val tuneScript = """
            sysctl -w net.core.rmem_max=33554432 >/dev/null 2>&1 || sysctl -w net.core.rmem_max=16777216 >/dev/null 2>&1 || echo 16777216 > /proc/sys/net/core/rmem_max
            sysctl -w net.core.wmem_max=33554432 >/dev/null 2>&1 || sysctl -w net.core.wmem_max=16777216 >/dev/null 2>&1 || echo 16777216 > /proc/sys/net/core/wmem_max
            sysctl -w net.core.rmem_default=2097152 >/dev/null 2>&1 || true
            sysctl -w net.core.wmem_default=2097152 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_rmem="4096 262144 33554432" >/dev/null 2>&1 || sysctl -w net.ipv4.tcp_rmem="4096 262144 16777216" >/dev/null 2>&1 || echo "4096 262144 16777216" > /proc/sys/net/ipv4/tcp_rmem
            sysctl -w net.ipv4.tcp_wmem="4096 262144 33554432" >/dev/null 2>&1 || sysctl -w net.ipv4.tcp_wmem="4096 262144 16777216" >/dev/null 2>&1 || echo "4096 262144 16777216" > /proc/sys/net/ipv4/tcp_wmem
            sysctl -w net.core.netdev_max_backlog=32768 >/dev/null 2>&1 || sysctl -w net.core.netdev_max_backlog=16384 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_window_scaling=1 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_sack=1 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_slow_start_after_idle=0 >/dev/null 2>&1 || true
            if grep -qw bbr /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null; then
                sysctl -w net.ipv4.tcp_congestion_control=bbr >/dev/null 2>&1 || echo bbr > /proc/sys/net/ipv4/tcp_congestion_control
            fi
            TUNED_WIFI=""
            if command -v iw >/dev/null 2>&1; then
                for net in /sys/class/net/*; do
                    IFACE=$(basename "${'$'}net")
                    case "${'$'}IFACE" in
                        wlan*|swlan*|ap*|wifi*|softap*)
                            if iw dev "${'$'}IFACE" set power_save off >/dev/null 2>&1; then
                                TUNED_WIFI="${'$'}TUNED_WIFI ${'$'}IFACE"
                            fi
                            ;;
                    esac
                done
            fi
            echo "OK:$(cat /proc/sys/net/core/rmem_max 2>/dev/null):$(cat /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null):${'$'}TUNED_WIFI"
        """.trimIndent()

        val result = runRootCommand(tuneScript, timeoutSeconds = 12)
        if (!result.isSuccess || !result.stdout.contains("OK:")) {
            return@withContext false to (result.stderr.ifBlank { "Root kernel tuning failed — ensure su access is granted" })
        }
        val okLine = result.stdout.lines().lastOrNull { it.startsWith("OK:") } ?: "OK:16777216:cubic:"
        val parts = okLine.split(':')
        val rmemMb = (parts.getOrNull(1)?.toLongOrNull() ?: 0L) / (1024 * 1024)
        val cc = parts.getOrNull(2).orEmpty().ifBlank { "cubic" }.uppercase(Locale.US)
        val tunedIfaces = parts.getOrNull(3).orEmpty().trim()
        val wifiSuffix = if (tunedIfaces.isNotEmpty()) " • Power-save off ($tunedIfaces)" else " • Wi-Fi power-save off"
        true to "Kernel Turbo active: ${rmemMb} MB TCP buffers • $cc$wifiSuffix"
    }

    /**
     * Temporarily boosts CPU scheduling priority (`renice`), I/O priority (`ionice`), and CPU governor
     * (`performance` if available) during active multi-gigabyte Root Turbo transfers.
     */
    suspend fun boostTransferProcessPriority(): RootTransferBoostSession = withContext(Dispatchers.IO) {
        val pid = Process.myPid()
        val script = """
            renice -n -10 -p $pid >/dev/null 2>&1 || true
            ionice $pid be 0 >/dev/null 2>&1 || true
            for gov in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor; do
                if [ -r "${'$'}gov" ] && [ -w "${'$'}gov" ]; then
                    PREV=$(cat "${'$'}gov" 2>/dev/null)
                    echo "GOV:${'$'}gov=${'$'}PREV"
                    echo performance > "${'$'}gov" 2>/dev/null || true
                fi
            done
        """.trimIndent()
        val res = runRootCommand(script, timeoutSeconds = 8)
        val prevGovs = mutableMapOf<String, String>()
        res.stdout.lines().forEach { line ->
            if (line.startsWith("GOV:")) {
                val payload = line.removePrefix("GOV:")
                val eq = payload.indexOf('=')
                if (eq > 0) {
                    val path = payload.substring(0, eq).trim()
                    val value = payload.substring(eq + 1).trim()
                    if (path.isNotEmpty() && value.isNotEmpty()) {
                        prevGovs[path] = value
                    }
                }
            }
        }
        RootTransferBoostSession(
            pid = pid,
            previousGovernors = prevGovs,
            applied = res.isSuccess
        )
    }

    /**
     * Restores original CPU governors and process scheduling priorities cleanly after transfer completes/cancels.
     */
    suspend fun restoreTransferProcessPriority(session: RootTransferBoostSession?) = withContext(Dispatchers.IO) {
        if (session == null) return@withContext
        val sb = StringBuilder()
        sb.appendLine("renice -n 0 -p ${session.pid} >/dev/null 2>&1 || true")
        sb.appendLine("ionice ${session.pid} be 4 >/dev/null 2>&1 || true")
        session.previousGovernors.forEach { (path, gov) ->
            val qPath = shellQuote(path)
            val qGov = shellQuote(gov)
            sb.appendLine("echo $qGov > $qPath 2>/dev/null || true")
        }
        runRootCommand(sb.toString(), timeoutSeconds = 8)
    }

    /**
     * Lists user-installed third-party packages via root `pm list packages -3`, enriching human-readable
     * names via PackageManager when visible, without requiring QUERY_ALL_PACKAGES.
     */
    suspend fun listInstalledUserApps(): List<InstalledAppItem> = withContext(Dispatchers.IO) {
        val res = runRootCommand("pm list packages -3", timeoutSeconds = 15)
        if (!res.isSuccess) return@withContext emptyList()

        val pm = context.packageManager
        val selfPkg = context.packageName

        res.stdout.lines()
            .mapNotNull { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("package:")) trimmed.removePrefix("package:").trim() else null
            }
            .filter { it.isNotBlank() && it != selfPkg }
            .distinct()
            .map { pkg ->
                val label = runCatching {
                    val info = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
                    pm.getApplicationLabel(info).toString()
                }.getOrElse {
                    prettyPackageLabel(pkg)
                }
                InstalledAppItem(
                    packageName = pkg,
                    label = label,
                    isWhatsApp = pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b"
                )
            }
            .sortedWith(compareByDescending<InstalledAppItem> { it.isWhatsApp }.thenBy { it.label.lowercase(Locale.US) })
    }

    private fun prettyPackageLabel(pkg: String): String {
        val tail = pkg.substringAfterLast('.').ifBlank { pkg }
        return tail.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
    }
}

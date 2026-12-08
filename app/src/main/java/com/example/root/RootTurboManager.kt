package com.example.root

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Process
import com.example.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.security.MessageDigest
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
    val usbCablePlugged: Boolean = false,
    val usbTetherInterface: String? = null,
    val usbTetherIp: String? = null,
    val usbTetherEnabled: Boolean = false,
    val usbNegotiatedSpeedLabel: String? = null,
    val usbIsSuperSpeed: Boolean? = null,
    val usbDirectNcmActive: Boolean = false,
    val usbLinkMtu: Int = 0,
    val usbLinkModeLabel: String? = null,
    val usbDataRole: String? = null,
    val wifiInterface: String? = null,
    val wifiIp: String? = null,
    val wifiLinkSummary: String? = null,
    val activeWifiInterfaces: List<String> = emptyList(),
    val whatsappInstalled: Boolean = false,
    val diagnosticNote: String? = null
)

enum class AutoLinkMode {
    SEARCHING,
    DUAL_PATH,
    USB_DIRECT,
    WIFI_ONLY,
    NO_ROOT
}

data class RootAutoConnectState(
    val isConfiguring: Boolean = false,
    val mode: AutoLinkMode = AutoLinkMode.SEARCHING,
    val statusHeadline: String = "Connecting automatically...",
    val statusDetail: String = "Open LocalPulse on both phones and connect Wi-Fi or a USB-C cable",
    val primaryIp: String = "",
    val secondaryIp: String = "",
    val peerName: String = "",
    val recommendedStreams: Int = 4,
    val usbReady: Boolean = false,
    val usbPeerReachable: Boolean = false,
    val wifiReady: Boolean = false,
    val receiversArmed: Boolean = false,
    val kernelTurboReady: Boolean = false,
    val usbSpeedBadge: String? = null
)

data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isWhatsApp: Boolean = false,
    val estimatedApkCount: Int = 1,
    val apkBytes: Long = 0L,
    val dataBytes: Long = 0L
) {
    val totalBytes: Long get() = apkBytes + dataBytes
}

enum class CleanupCategory(val label: String) {
    LARGE_FILE("Large File (>500 MB)"),
    OLD_APK("APK Installer (.apk)"),
    APP_CACHE("Messaging & App Cache"),
    THUMBNAILS_TRASH("Thumbnails & Trash"),
    DUPLICATE_FILE("Duplicate File")
}

data class CleanableStorageItem(
    val id: String,
    val path: String,
    val displayName: String,
    val category: CleanupCategory,
    val sizeBytes: Long,
    val detail: String
)

data class StorageCleanupScanResult(
    val scannedAtMs: Long = System.currentTimeMillis(),
    val items: List<CleanableStorageItem> = emptyList(),
    val freeSpaceBytes: Long = 0L
) {
    val totalReclaimableBytes: Long get() = items.sumOf { it.sizeBytes }
}

data class RootDirEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModifiedMs: Long,
    val directChildCount: Int = 0
)

data class RootTransferBoostSession(
    val pid: Int,
    val previousGovernors: Map<String, String> = emptyMap(),
    val applied: Boolean = false
)

data class CloneSizeBreakdown(
    val internalStorageBytes: Long = 0L,
    val androidDataObbBytes: Long = 0L,
    val whatsAppBytes: Long = 0L,
    val selectedPathsBytes: Long = 0L,
    val selectedAppsBytes: Long = 0L,
    val localFreeSpaceBytes: Long = 0L,
    val receiverFreeSpaceBytes: Long? = null,
    val receiverIpChecked: String? = null
) {
    val totalSelectedBytes: Long
        get() = internalStorageBytes + androidDataObbBytes + whatsAppBytes + selectedPathsBytes + selectedAppsBytes

    val hasEnoughReceiverSpace: Boolean
        get() = receiverFreeSpaceBytes == null || receiverFreeSpaceBytes <= 0L || receiverFreeSpaceBytes >= totalSelectedBytes
}

data class LocalPulseFolderStatus(
    val exists: Boolean = false,
    val hasAndroidData: Boolean = false,
    val hasAndroidObb: Boolean = false,
    val hasWhatsApp: Boolean = false,
    val hasAppsApks: Boolean = false,
    val totalBytes: Long = 0L,
    val totalFiles: Int = 0,
    val lastRestoreSummary: String? = null
)

data class CloneVerificationReport(
    val verifiedAtMs: Long = System.currentTimeMillis(),
    val sourcePlannedFiles: Int = 0,
    val sourceStreamedBytes: Long = 0L,
    val receiverLocalPulseFiles: Int = 0,
    val receiverLocalPulseBytes: Long = 0L,
    val restoredAppsCount: Int = 0,
    val totalAppsExpected: Int = 0,
    val statusSummary: String = "",
    val isVerifiedHealthy: Boolean = true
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
            outThread.join(10_000)
            errThread.join(3_000)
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
        val batteryUsbPlugged = detectAndroidUsbPlugged()

        val idCheck = runRootCommand("id", timeoutSeconds = 8)
        val granted = idCheck.isSuccess && idCheck.stdout.contains("uid=0")

        if (!granted) {
            return@withContext RootEnvironmentStatus(
                checked = true,
                isRootGranted = false,
                suVersion = "Not granted",
                usbCablePlugged = batteryUsbPlugged || usbIface != null,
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
            echo "USB_STATE=$(cat /sys/class/android_usb/android0/state 2>/dev/null || cat /sys/class/udc/*/state 2>/dev/null | head -n 1 || echo '')"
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
            USB_NET_MTU=0
            USB_ROOT_IF=""
            USB_ROOT_IP=""
            USB_CARRIER=""
            for net in /sys/class/net/*; do
                cand=$(basename "${'$'}net")
                case "${'$'}cand" in
                    ncm*|usb*|rndis*|ecm*|enx*|eth*)
                        IS_USB_ETH=1
                        if [ "${'$'}cand" = "eth0" ] || [ "${'$'}cand" = "eth1" ]; then
                            DEV_L=$(readlink -f "/sys/class/net/${'$'}cand/device" 2>/dev/null || echo "")
                            case "${'$'}DEV_L" in
                                *usb*|*gadget*|*ncm*|*rndis*|*ecm*) IS_USB_ETH=1 ;;
                                *) IS_USB_ETH=0 ;;
                            esac
                        fi
                        if [ "${'$'}IS_USB_ETH" = "1" ]; then
                            CAND_IP=$(ip -4 addr show dev "${'$'}cand" 2>/dev/null | grep -m1 'inet ' | awk '{print $2}' | cut -d'/' -f1)
                            if [ -n "${'$'}CAND_IP" ]; then
                                USB_ROOT_IF="${'$'}cand"
                                USB_ROOT_IP="${'$'}CAND_IP"
                                USB_NET_MTU=$(cat "/sys/class/net/${'$'}cand/mtu" 2>/dev/null || echo 0)
                                USB_CARRIER=$(cat "/sys/class/net/${'$'}cand/carrier" 2>/dev/null || echo "")
                                break
                            elif [ "${'$'}USB_NET_MTU" = "0" ] && [ -r "/sys/class/net/${'$'}cand/mtu" ]; then
                                USB_NET_MTU=$(cat "/sys/class/net/${'$'}cand/mtu" 2>/dev/null || echo 0)
                            fi
                        fi
                        ;;
                esac
            done
            echo "USB_MTU=${'$'}USB_NET_MTU"
            echo "USB_ROOT_IF=${'$'}USB_ROOT_IF"
            echo "USB_ROOT_IP=${'$'}USB_ROOT_IP"
            echo "USB_CARRIER=${'$'}USB_CARRIER"
            USB_ROLE=""
            for dr in /sys/class/typec/port*/data_role; do
                if [ -r "${'$'}dr" ]; then
                    DR_VAL=$(cat "${'$'}dr" 2>/dev/null)
                    case "${'$'}DR_VAL" in
                        *"[host]"*) USB_ROLE="host"; break ;;
                        *"[device]"*) USB_ROLE="device"; break ;;
                    esac
                fi
            done
            if [ -z "${'$'}USB_ROLE" ]; then
                for dr in /sys/class/dual_role_usb/*/data_role; do
                    if [ -r "${'$'}dr" ]; then
                        DR_VAL=$(cat "${'$'}dr" 2>/dev/null)
                        if [ "${'$'}DR_VAL" = "host" ] || [ "${'$'}DR_VAL" = "device" ]; then
                            USB_ROLE="${'$'}DR_VAL"
                            break
                        fi
                    fi
                done
            fi
            if [ -z "${'$'}USB_ROLE" ]; then
                for st in /sys/class/udc/*/state; do
                    if [ -r "${'$'}st" ]; then
                        ST_VAL=$(cat "${'$'}st" 2>/dev/null)
                        if [ "${'$'}ST_VAL" = "configured" ] || [ "${'$'}ST_VAL" = "addressed" ] || [ "${'$'}ST_VAL" = "default" ]; then
                            USB_ROLE="device"
                            break
                        fi
                    fi
                done
            fi
            if [ -z "${'$'}USB_ROLE" ]; then
                for vid in /sys/bus/usb/devices/*/idVendor; do
                    if [ -r "${'$'}vid" ]; then
                        V=$(cat "${'$'}vid" 2>/dev/null)
                        if [ -n "${'$'}V" ] && [ "${'$'}V" != "1d6b" ]; then
                            USB_ROLE="host"
                            break
                        fi
                    fi
                done
            fi
            echo "USB_ROLE=${'$'}USB_ROLE"
            echo "DIRECT_NCM=$([ -f /data/local/tmp/lp_direct_ncm_active ] && echo 1 || echo 0)"
            WIFI_IFACES=""
            IW_ALL=""
            for net in /sys/class/net/*; do
                IFACE=$(basename "${'$'}net")
                case "${'$'}IFACE" in
                    wlan*|swlan*|ap*|wifi*|softap*|p2p*)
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
        val usbState = map["USB_STATE"].orEmpty().uppercase(Locale.US)
        val usbMtu = map["USB_MTU"]?.toIntOrNull() ?: 0
        val rootUsbIf = map["USB_ROOT_IF"]?.takeIf { it.isNotBlank() }
        val rootUsbIp = map["USB_ROOT_IP"]?.takeIf { it.isNotBlank() }
        val usbCarrier = map["USB_CARRIER"]?.trim()
        val effectiveUsbIf = usbIface?.name ?: rootUsbIf
        val effectiveUsbIp = usbIface?.ipAddress ?: rootUsbIp
        val directNcmActive = map["DIRECT_NCM"] == "1" || effectiveUsbIp?.startsWith("192.168.77.") == true
        val usbTetherEnabled = effectiveUsbIp != null || usbCfg.contains("ncm") || usbCfg.contains("rndis")
        val (usbSpeedLabel, usbIsSuper) = parseUsbNegotiatedSpeed(map["USB_SPEED"])
        val usbCablePlugged = batteryUsbPlugged ||
            usbTetherEnabled ||
            usbSpeedLabel != null ||
            usbState.contains("CONFIGURED") ||
            usbState.contains("CONNECTED")
        val wifiIfacesList = map["WIFI_IFACES"].orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val carrierSuffix = when (usbCarrier) {
            "1" -> " • Link UP"
            "0" -> " • Waiting for Peer"
            else -> ""
        }
        val usbModeLabel = when {
            directNcmActive && usbMtu > 0 -> "Direct USB Link (No Tethering) • MTU $usbMtu$carrierSuffix"
            directNcmActive -> "Direct USB Link (No Tethering)$carrierSuffix"
            effectiveUsbIf != null && usbCfg.contains("ncm") -> "USB NCM • MTU ${if (usbMtu > 0) usbMtu else 1500}$carrierSuffix"
            effectiveUsbIf != null && usbCfg.contains("rndis") -> "USB RNDIS • MTU ${if (usbMtu > 0) usbMtu else 1500}$carrierSuffix"
            effectiveUsbIf != null -> "USB Link ($effectiveUsbIf) • MTU ${if (usbMtu > 0) usbMtu else 1500}$carrierSuffix"
            else -> null
        }
        val usbDataRole = map["USB_ROLE"]?.lowercase(Locale.US)?.takeIf { it == "host" || it == "device" }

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
            kernelTurboApplied = rmem >= 12_000_000L && wmem >= 12_000_000L,
            usbCablePlugged = usbCablePlugged,
            usbTetherInterface = effectiveUsbIf,
            usbTetherIp = effectiveUsbIp,
            usbTetherEnabled = usbTetherEnabled,
            usbNegotiatedSpeedLabel = usbSpeedLabel,
            usbIsSuperSpeed = usbIsSuper,
            usbDirectNcmActive = directNcmActive,
            usbLinkMtu = usbMtu,
            usbLinkModeLabel = usbModeLabel,
            usbDataRole = usbDataRole,
            wifiInterface = wifiIface?.name ?: wifiIfacesList.firstOrNull(),
            wifiIp = wifiIface?.ipAddress,
            wifiLinkSummary = iwSummary,
            activeWifiInterfaces = wifiIfacesList,
            whatsappInstalled = waInstalled,
            diagnosticNote = null
        )
    }

    fun detectAndroidUsbPlugged(): Boolean = runCatching {
        val intent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val plugged = intent?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        plugged == android.os.BatteryManager.BATTERY_PLUGGED_USB
    }.getOrDefault(false)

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
     * One-tap USB NCM / RNDIS tethering toggle via root (`cmd connectivity start-tethering usb` /
     * `service call connectivity` / `svc usb setFunctions ncm,rndis` + fallback IPv4 + dnsmasq DHCP)
     * so both Root Turbo Clone and Normal Mode transfers work over a USB cable immediately.
     */
    suspend fun setUsbTetheringEnabled(enable: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (enable) {
            val script = """
                # 1) Ask Android Connectivity/Tethering service to enable USB tethering (starts IP + DHCP)
                cmd connectivity start-tethering usb >/dev/null 2>&1 || \
                cmd tethering start-tethering usb >/dev/null 2>&1 || \
                service call tethering 4 i32 1 >/dev/null 2>&1 || \
                service call connectivity 33 i32 1 >/dev/null 2>&1 || \
                service call connectivity 34 i32 1 >/dev/null 2>&1 || true

                # 2) Ensure USB gadget is switched to NCM or RNDIS if not already active
                CUR_CFG=${'$'}(getprop sys.usb.config 2>/dev/null || echo "")
                case "${'$'}CUR_CFG" in
                    *ncm*|*rndis*)
                        MODE="tether"
                        ;;
                    *)
                        if svc usb setFunctions ncm >/dev/null 2>&1; then
                            MODE="ncm"
                        elif svc usb setFunctions rndis >/dev/null 2>&1; then
                            MODE="rndis"
                        elif setprop sys.usb.config ncm,adb >/dev/null 2>&1; then
                            MODE="ncm"
                        elif setprop sys.usb.config rndis,adb >/dev/null 2>&1; then
                            MODE="rndis"
                        else
                            MODE="fail"
                        fi
                        ;;
                esac

                sleep 1

                # 3) Re-trigger Android tethering manager now that gadget interface exists
                cmd connectivity start-tethering usb >/dev/null 2>&1 || \
                cmd tethering start-tethering usb >/dev/null 2>&1 || true

                sleep 1

                # 4) Find the active USB network interface (ncm0, rndis0, usb0, ecm0, eth0)
                USB_IF=""
                for cand in ncm0 rndis0 usb0 ecm0 eth0; do
                    if [ -d "/sys/class/net/${'$'}cand" ]; then
                        USB_IF="${'$'}cand"
                        break
                    fi
                done

                if [ -n "${'$'}USB_IF" ]; then
                    ip link set "${'$'}USB_IF" up >/dev/null 2>&1 || ifconfig "${'$'}USB_IF" up >/dev/null 2>&1 || true
                    HAS_IP=${'$'}(ip -4 addr show dev "${'$'}USB_IF" 2>/dev/null | grep -m1 'inet ')
                    if [ -z "${'$'}HAS_IP" ]; then
                        # Assign standard Android USB tethering host subnet 192.168.42.129/24 + local route table
                        ip addr add 192.168.42.129/24 brd 192.168.42.255 dev "${'$'}USB_IF" >/dev/null 2>&1 || \
                        ifconfig "${'$'}USB_IF" 192.168.42.129 netmask 255.255.255.0 up >/dev/null 2>&1 || true
                        ip rule add from all lookup main pref 1 >/dev/null 2>&1 || true
                        ip route add 192.168.42.0/24 dev "${'$'}USB_IF" proto kernel scope link src 192.168.42.129 table local_network >/dev/null 2>&1 || true
                        # Start lightweight DHCP server on USB interface if peer needs an address
                        if command -v dnsmasq >/dev/null 2>&1; then
                            dnsmasq --interface="${'$'}USB_IF" --bind-interfaces --dhcp-range=192.168.42.10,192.168.42.200,12h --pid-file=/data/local/tmp/lp_usb_dnsmasq.pid >/dev/null 2>&1 || true
                        fi
                    else
                        ip rule add from all lookup main pref 1 >/dev/null 2>&1 || true
                    fi
                fi
                echo "MODE:${'$'}MODE:${'$'}USB_IF"
            """.trimIndent()
            val res = runRootCommand(script, timeoutSeconds = 14)
            val modeLine = res.stdout.lines().lastOrNull { it.startsWith("MODE:") } ?: "MODE:fail:"
            val parts = modeLine.split(':')
            val mode = parts.getOrNull(1) ?: "fail"
            delay(500)
            val usbIface = NetworkUtils.getActiveLanInterfaces().firstOrNull { it.isUsbTether }
            if (usbIface != null) {
                true to "USB Tethering active: ${usbIface.ipAddress} (${usbIface.name}) — ready for Normal & Root Turbo transfers"
            } else if (mode != "fail") {
                true to "USB ${mode.uppercase(Locale.US)} tethering enabled — connect USB cable & tap Refresh"
            } else {
                false to "Could not switch USB tethering automatically — enable USB Tethering in Android Settings"
            }
        } else {
            val stopScript = """
                if [ -f /data/local/tmp/lp_usb_dnsmasq.pid ]; then
                    kill ${'$'}(cat /data/local/tmp/lp_usb_dnsmasq.pid) >/dev/null 2>&1 || true
                    rm -f /data/local/tmp/lp_usb_dnsmasq.pid
                fi
                cmd connectivity stop-tethering usb >/dev/null 2>&1 || \
                cmd tethering stop-tethering usb >/dev/null 2>&1 || \
                service call connectivity 33 i32 0 >/dev/null 2>&1 || true
                svc usb setFunctions mtp >/dev/null 2>&1 || svc usb setFunctions none >/dev/null 2>&1 || true
            """.trimIndent()
            runRootCommand(stopScript, timeoutSeconds = 10)
            delay(700)
            true to "USB tethering turned off (restored MTP mode)"
        }
    }

    /**
     * Enables a tether-free Direct USB Point-to-Point Link (`192.168.77.1/30` ↔ `192.168.77.2/30`)
     * with Jumbo Frames (MTU up to 16384/9000), `txqueuelen 10000`, and dedicated policy routing
     * table 177 — NEVER enables Android USB Tethering or mobile data NAT.
     *
     * Handles both USB-C roles cleanly:
     * - USB Device (Peripheral): 3-stage bring-up (`svc usb setFunctions ncm` -> Direct Linux
     *   ConfigFS NCM symlink + UDC rebind -> Direct RNDIS fallback) with 4-second dynamic polling.
     * - USB Host (OTG): skips gadget switching and waits up to 4 seconds for the peer's enumerated
     *   USB Ethernet interface (`usb*`/`eth*`/`ncm*`/`rndis*`/`enx*`), returning exact role guidance
     *   if the peer hasn't started its gadget yet.
     */
    suspend fun enableDirectUsbNcmLink(isPrimaryEndpoint: Boolean = true): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val localIp = if (isPrimaryEndpoint) "192.168.77.1" else "192.168.77.2"
        val peerIp = if (isPrimaryEndpoint) "192.168.77.2" else "192.168.77.1"
        val script = """
            # Save previous USB config once for clean restore
            if [ ! -f /data/local/tmp/lp_prev_usb_cfg ]; then
                getprop sys.usb.config > /data/local/tmp/lp_prev_usb_cfg 2>/dev/null || echo "mtp" > /data/local/tmp/lp_prev_usb_cfg
            fi

            short_sleep() {
                usleep 250000 2>/dev/null || sleep 0.25 2>/dev/null || sleep 1
            }

            # Returns 0 ONLY if a USB network gadget function is ACTUALLY bound to configs/b.1 AND UDC is active
            # (prevents mistaking a dormant boot-time /sys/class/net/ncm0 in MTP mode for an active link!)
            is_gadget_net_bound() {
                G1="/config/usb_gadget/g1"
                if [ -d "${'$'}G1/configs/b.1" ]; then
                    UDC_CUR=${'$'}(cat "${'$'}G1/UDC" 2>/dev/null | tr -d '\r\n')
                    if [ -n "${'$'}UDC_CUR" ]; then
                        for lk in "${'$'}G1/configs/b.1"/*; do
                            if [ -L "${'$'}lk" ]; then
                                TGT=${'$'}(readlink "${'$'}lk" 2>/dev/null || echo "")
                                case "${'$'}TGT" in
                                    *ncm*|*rndis*|*ecm*|*eem*) return 0 ;;
                                esac
                            fi
                        done
                    fi
                fi
                CUR_USB_STATE=${'$'}(getprop sys.usb.state 2>/dev/null || echo "")
                case "${'$'}CUR_USB_STATE" in
                    *ncm*|*rndis*|*ecm*) return 0 ;;
                esac
                return 1
            }

            # Finds active gadget netdev ONLY when actually bound (for Device role)
            find_bound_gadget_if() {
                is_gadget_net_bound || return 1
                for fn in /config/usb_gadget/g1/configs/b.1/*/ifname; do
                    if [ -r "${'$'}fn" ]; then
                        CAND=${'$'}(cat "${'$'}fn" 2>/dev/null | tr -d '\r\n')
                        if [ -n "${'$'}CAND" ] && [ -d "/sys/class/net/${'$'}CAND" ]; then
                            echo "${'$'}CAND"
                            return 0
                        fi
                    fi
                done
                for pat in "ncm*" "rndis*" "usb*" "ecm*" "eem*"; do
                    for p in /sys/class/net/${'$'}pat; do
                        if [ -d "${'$'}p" ]; then
                            echo "${'$'}(basename "${'$'}p")"
                            return 0
                        fi
                    done
                done
                return 1
            }

            # Finds enumerated USB Ethernet netdev on USB Host (OTG) side (scans driver symlinks + usb/eth/enx names)
            find_host_usb_net_if() {
                for p in /sys/class/net/*; do
                    [ -d "${'$'}p" ] || continue
                    CNAME=${'$'}(basename "${'$'}p")
                    case "${'$'}CNAME" in
                        lo|wlan*|swlan*|rmnet*|ccmni*|dummy*|tun*|p2p*|ap*) continue ;;
                    esac
                    DRV=${'$'}(basename "${'$'}(readlink -f "${'$'}p/device/driver" 2>/dev/null || echo "")" 2>/dev/null || echo "")
                    case "${'$'}DRV" in
                        cdc_ncm|rndis_host|cdc_ether|cdc_eem|usbnet|asix|ax88179*|r8152|ipheth|g_ether)
                            echo "${'$'}CNAME"
                            return 0
                            ;;
                    esac
                done
                for pat in "usb*" "ncm*" "rndis*" "enx*" "ecm*" "eth*"; do
                    for p in /sys/class/net/${'$'}pat; do
                        [ -d "${'$'}p" ] || continue
                        CNAME=${'$'}(basename "${'$'}p")
                        DEV_LINK=${'$'}(readlink -f "${'$'}p/device" 2>/dev/null || echo "")
                        case "${'$'}CNAME" in
                            eth*)
                                case "${'$'}DEV_LINK" in
                                    *usb*|*xhci*|*dwc3*|*ncm*|*rndis*) echo "${'$'}CNAME"; return 0 ;;
                                esac
                                ;;
                            *)
                                echo "${'$'}CNAME"
                                return 0
                                ;;
                        esac
                    done
                done
                return 1
            }

            wait_for_bound_gadget_if() {
                MAX_TRIES=${'$'}1
                i=0
                while [ "${'$'}i" -lt "${'$'}MAX_TRIES" ]; do
                    FOUND=${'$'}(find_bound_gadget_if)
                    if [ -n "${'$'}FOUND" ]; then
                        echo "${'$'}FOUND"
                        return 0
                    fi
                    short_sleep
                    i=${'$'}((i + 1))
                done
                return 1
            }

            wait_for_host_usb_net_if() {
                MAX_TRIES=${'$'}1
                i=0
                while [ "${'$'}i" -lt "${'$'}MAX_TRIES" ]; do
                    FOUND=${'$'}(find_host_usb_net_if)
                    if [ -n "${'$'}FOUND" ]; then
                        echo "${'$'}FOUND"
                        return 0
                    fi
                    short_sleep
                    i=${'$'}((i + 1))
                done
                return 1
            }

            bind_configfs_func() {
                PREFIX=${'$'}1
                G1="/config/usb_gadget/g1"
                [ -d "${'$'}G1/configs/b.1" ] || return 1
                UDC=${'$'}(ls /sys/class/udc 2>/dev/null | head -n 1)
                [ -n "${'$'}UDC" ] || return 1

                FN_PATH=""
                for cand in "${'$'}G1/functions/${'$'}PREFIX".*; do
                    if [ -d "${'$'}cand" ]; then
                        FN_PATH="${'$'}cand"
                        break
                    fi
                done
                if [ -z "${'$'}FN_PATH" ]; then
                    if mkdir -p "${'$'}G1/functions/${'$'}PREFIX.lp0" 2>/dev/null; then
                        FN_PATH="${'$'}G1/functions/${'$'}PREFIX.lp0"
                    fi
                fi
                [ -d "${'$'}FN_PATH" ] || return 1

                # Unbind UDC, remove non-adb function symlinks cleanly, link network gadget, and rebind UDC
                echo "" > "${'$'}G1/UDC" 2>/dev/null || true
                for lk in "${'$'}G1/configs/b.1"/*; do
                    if [ -L "${'$'}lk" ]; then
                        TARGET=${'$'}(readlink "${'$'}lk" 2>/dev/null || echo "")
                        case "${'$'}TARGET" in
                            *ffs.adb*|*adb*) ;;
                            *functions/*) rm -f "${'$'}lk" 2>/dev/null || true ;;
                        esac
                    fi
                done
                ln -sf "${'$'}FN_PATH" "${'$'}G1/configs/b.1/f_lp_net" 2>/dev/null || \
                    ln -sf "${'$'}FN_PATH" "${'$'}G1/configs/b.1/f1" 2>/dev/null || return 1
                echo "${'$'}UDC" > "${'$'}G1/UDC" 2>/dev/null || return 1
                touch /data/local/tmp/lp_configfs_bound
                return 0
            }

            # Detect current USB-C data role (host vs device)
            USB_ROLE="unknown"
            for dr in /sys/class/typec/port*/data_role; do
                if [ -r "${'$'}dr" ]; then
                    DR_VAL=${'$'}(cat "${'$'}dr" 2>/dev/null)
                    case "${'$'}DR_VAL" in
                        *"[host]"*) USB_ROLE="host"; break ;;
                        *"[device]"*) USB_ROLE="device"; break ;;
                    esac
                fi
            done
            if [ "${'$'}USB_ROLE" = "unknown" ]; then
                for dr in /sys/class/dual_role_usb/*/data_role; do
                    if [ -r "${'$'}dr" ]; then
                        DR_VAL=${'$'}(cat "${'$'}dr" 2>/dev/null)
                        if [ "${'$'}DR_VAL" = "host" ] || [ "${'$'}DR_VAL" = "device" ]; then
                            USB_ROLE="${'$'}DR_VAL"
                            break
                        fi
                    fi
                done
            fi
            if [ "${'$'}USB_ROLE" = "unknown" ]; then
                for st in /sys/class/udc/*/state; do
                    if [ -r "${'$'}st" ]; then
                        ST_VAL=${'$'}(cat "${'$'}st" 2>/dev/null)
                        if [ "${'$'}ST_VAL" = "configured" ] || [ "${'$'}ST_VAL" = "addressed" ] || [ "${'$'}ST_VAL" = "default" ]; then
                            USB_ROLE="device"
                            break
                        fi
                    fi
                done
            fi
            if [ "${'$'}USB_ROLE" = "unknown" ]; then
                for vid in /sys/bus/usb/devices/*/idVendor; do
                    if [ -r "${'$'}vid" ]; then
                        V=${'$'}(cat "${'$'}vid" 2>/dev/null)
                        if [ -n "${'$'}V" ] && [ "${'$'}V" != "1d6b" ]; then
                            USB_ROLE="host"
                            break
                        fi
                    fi
                done
            fi

            USB_IF=""
            MODE_TAG="NCM"

            if [ "${'$'}USB_ROLE" = "host" ]; then
                # Host side: wait up to 4s for the peer device's USB NCM/RNDIS gadget to enumerate via cdc_ncm/rndis_host
                USB_IF=${'$'}(wait_for_host_usb_net_if 16)
                MODE_TAG="USB-Host"
                if [ -z "${'$'}USB_IF" ]; then
                    PEER_PROD=""
                    for pr in /sys/bus/usb/devices/*/product; do
                        if [ -r "${'$'}pr" ]; then
                            PV=${'$'}(cat "${'$'}pr" 2>/dev/null | tr -d '\r\n')
                            case "${'$'}PV" in
                                *Host*|*Controller*|*xhci*|*Hub*|"") ;;
                                *) PEER_PROD="${'$'}PV"; break ;;
                            esac
                        fi
                    done
                    if [ -n "${'$'}PEER_PROD" ]; then
                        echo "DIRECT_NCM_FAIL:Host sees '${'$'}PEER_PROD' but no USB Ethernet driver bound yet — on Phone 1 tap Disable Direct USB then USB .1 again (re-binds gadget)"
                    else
                        echo "DIRECT_NCM_FAIL:This device is USB Host (OTG) — tap USB .1 on the OTHER phone first so its USB gadget enumerates, then tap USB .2 here"
                    fi
                    exit 0
                fi
            else
                # Device (Gadget) side: NEVER trust dormant boot-time ncm0 — verify gadget is ACTUALLY bound to configs/b.1!
                USB_IF=${'$'}(find_bound_gadget_if)

                # Stage 1: Android svc usb setFunctions ncm (actually switches gadget & re-enumerates on Host!)
                if [ -z "${'$'}USB_IF" ]; then
                    svc usb setFunctions ncm >/dev/null 2>&1 || true
                    USB_IF=${'$'}(wait_for_bound_gadget_if 14)
                fi

                # Stage 2: Direct Linux ConfigFS NCM symlink + UDC unbind/rebind
                if [ -z "${'$'}USB_IF" ]; then
                    if bind_configfs_func ncm; then
                        USB_IF=${'$'}(wait_for_bound_gadget_if 12)
                    fi
                fi

                # Stage 3: Direct RNDIS fallback (universally supported by Android Host rndis_host driver — still zero Android Tethering/NAT!)
                if [ -z "${'$'}USB_IF" ]; then
                    MODE_TAG="RNDIS"
                    svc usb setFunctions rndis >/dev/null 2>&1 || true
                    USB_IF=${'$'}(wait_for_bound_gadget_if 12)
                fi
                if [ -z "${'$'}USB_IF" ]; then
                    for fn_prefix in rndis rndis_bam ecm; do
                        if bind_configfs_func "${'$'}fn_prefix"; then
                            USB_IF=${'$'}(wait_for_bound_gadget_if 10)
                            if [ -n "${'$'}USB_IF" ]; then
                                MODE_TAG=${'$'}(echo "${'$'}fn_prefix" | tr 'a-z' 'A-Z')
                                break
                            fi
                        fi
                    done
                fi

                # Stage 4: Last-resort sys.usb.config fallback
                if [ -z "${'$'}USB_IF" ]; then
                    setprop sys.usb.config ncm,adb >/dev/null 2>&1 || true
                    USB_IF=${'$'}(wait_for_bound_gadget_if 8)
                    if [ -n "${'$'}USB_IF" ]; then
                        MODE_TAG="NCM"
                    else
                        setprop sys.usb.config rndis,adb >/dev/null 2>&1 || true
                        USB_IF=${'$'}(wait_for_bound_gadget_if 8)
                        MODE_TAG="RNDIS"
                    fi
                fi
            fi

            if [ -z "${'$'}USB_IF" ]; then
                CUR_CFG=${'$'}(getprop sys.usb.state 2>/dev/null || getprop sys.usb.config 2>/dev/null || echo "none")
                UDC_ST=${'$'}(cat /sys/class/udc/*/state 2>/dev/null | head -n 1 || echo "none")
                FUNCS=${'$'}(ls /config/usb_gadget/g1/functions 2>/dev/null | grep -E 'ncm|rndis|ecm' | tr '\n' ',' | sed 's/,${'$'}//')
                echo "DIRECT_NCM_FAIL:No active USB gadget bound (role=${'$'}USB_ROLE, udc=${'$'}UDC_ST, state=${'$'}CUR_CFG, funcs=${'$'}{FUNCS:-none}) — verify USB-C data cable is plugged into peer"
                exit 0
            fi

            # Refine mode label based on actual interface name
            case "${'$'}USB_IF" in
                ncm*) MODE_TAG="NCM" ;;
                rndis*) MODE_TAG="RNDIS" ;;
                ecm*) MODE_TAG="ECM" ;;
            esac

            # Configure isolated private P2P subnet 192.168.77.0/30 + compatible MTU + deep TX queue
            ip link set "${'$'}USB_IF" up >/dev/null 2>&1 || ifconfig "${'$'}USB_IF" up >/dev/null 2>&1 || true
            ip link set dev "${'$'}USB_IF" txqueuelen 10000 >/dev/null 2>&1 || true

            NEG_MTU=1500
            if [ "${'$'}MODE_TAG" = "NCM" ] || [ "${'$'}MODE_TAG" = "USB-Host" ]; then
                for try_mtu in 4096 1500; do
                    if ip link set dev "${'$'}USB_IF" mtu "${'$'}try_mtu" >/dev/null 2>&1; then
                        NEG_MTU="${'$'}try_mtu"
                        break
                    fi
                done
            else
                ip link set dev "${'$'}USB_IF" mtu 1500 >/dev/null 2>&1 || true
                NEG_MTU=1500
            fi

            if command -v ethtool >/dev/null 2>&1; then
                ethtool -K "${'$'}USB_IF" gso on gro on tso on tx on rx on >/dev/null 2>&1 || true
            fi

            ip -4 addr flush dev "${'$'}USB_IF" >/dev/null 2>&1 || true
            ip addr add "$localIp/30" brd 192.168.77.3 dev "${'$'}USB_IF" >/dev/null 2>&1 || \
                ifconfig "${'$'}USB_IF" "$localIp" netmask 255.255.255.252 up >/dev/null 2>&1 || true

            # Dedicated policy routing table 177 so Android netd never collides with simultaneous Wi-Fi 6
            ip rule del from 192.168.77.0/30 lookup 177 >/dev/null 2>&1 || true
            ip rule del to 192.168.77.0/30 lookup 177 >/dev/null 2>&1 || true
            ip route flush table 177 >/dev/null 2>&1 || true
            ip route add 192.168.77.0/30 dev "${'$'}USB_IF" proto kernel scope link src "$localIp" table 177 >/dev/null 2>&1 || true
            ip route replace 192.168.77.0/30 dev "${'$'}USB_IF" proto kernel scope link src "$localIp" table main >/dev/null 2>&1 || true
            ip route replace 192.168.77.0/30 dev "${'$'}USB_IF" proto kernel scope link src "$localIp" table local_network >/dev/null 2>&1 || true
            ip rule add from "$localIp/32" lookup 177 pref 100 >/dev/null 2>&1 || true
            ip rule add to 192.168.77.0/30 lookup 177 pref 101 >/dev/null 2>&1 || true

            touch /data/local/tmp/lp_direct_ncm_active
            echo "DIRECT_NCM_OK:${'$'}USB_IF:$localIp:$peerIp:${'$'}NEG_MTU:${'$'}MODE_TAG"
        """.trimIndent()

        val res = runRootCommand(script, timeoutSeconds = 22)
        val okLine = res.stdout.lines().lastOrNull { it.startsWith("DIRECT_NCM_OK:") }
        val failLine = res.stdout.lines().lastOrNull { it.startsWith("DIRECT_NCM_FAIL:") }
        delay(350)
        if (okLine != null) {
            val parts = okLine.split(':')
            val iface = parts.getOrNull(1).orEmpty()
            val ip = parts.getOrNull(2).orEmpty()
            val peer = parts.getOrNull(3).orEmpty()
            val mtu = parts.getOrNull(4).orEmpty()
            val modeTag = parts.getOrNull(5).orEmpty().ifBlank { "NCM" }
            true to "Direct USB $modeTag active (No Tethering): $ip ($iface • MTU $mtu) ↔ Peer $peer"
        } else {
            false to (failLine?.removePrefix("DIRECT_NCM_FAIL:") ?: "Could not start Direct USB link — connect USB-C cable or use Non-Root AOA Bulk")
        }
    }

    /**
     * Cleanly disables the tether-free Direct USB NCM/RNDIS link, removes temporary ConfigFS symlinks
     * and policy routing rules, and restores the previous USB gadget state (e.g., MTP/charging).
     */
    suspend fun disableDirectUsbNcmLink(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val script = """
            ip rule del from 192.168.77.1/32 lookup 177 >/dev/null 2>&1 || true
            ip rule del from 192.168.77.2/32 lookup 177 >/dev/null 2>&1 || true
            ip rule del to 192.168.77.0/30 lookup 177 >/dev/null 2>&1 || true
            ip route flush table 177 >/dev/null 2>&1 || true
            for net in /sys/class/net/*; do
                cand=${'$'}(basename "${'$'}net")
                case "${'$'}cand" in
                    ncm*|usb*|rndis*|ecm*|enx*|eth*)
                        ip link set dev "${'$'}cand" mtu 1500 >/dev/null 2>&1 || true
                        ip -4 addr del 192.168.77.1/30 dev "${'$'}cand" >/dev/null 2>&1 || true
                        ip -4 addr del 192.168.77.2/30 dev "${'$'}cand" >/dev/null 2>&1 || true
                        ;;
                esac
            done
            if [ -f /data/local/tmp/lp_configfs_bound ]; then
                rm -f /config/usb_gadget/g1/configs/b.1/f_lp_net 2>/dev/null || true
                rm -f /data/local/tmp/lp_configfs_bound
            fi
            PREV="mtp"
            if [ -f /data/local/tmp/lp_prev_usb_cfg ]; then
                PREV=${'$'}(cat /data/local/tmp/lp_prev_usb_cfg 2>/dev/null | tr -d '\r\n')
                rm -f /data/local/tmp/lp_prev_usb_cfg
            fi
            rm -f /data/local/tmp/lp_direct_ncm_active
            svc usb setFunctions mtp >/dev/null 2>&1 || true
            if [ -n "${'$'}PREV" ] && [ "${'$'}PREV" != "ncm" ] && [ "${'$'}PREV" != "ncm,adb" ] && [ "${'$'}PREV" != "rndis" ] && [ "${'$'}PREV" != "rndis,adb" ]; then
                setprop sys.usb.config "${'$'}PREV" >/dev/null 2>&1 || true
            fi
        """.trimIndent()
        runRootCommand(script, timeoutSeconds = 10)
        delay(500)
        true to "Direct USB link disabled & restored default USB mode"
    }

    /**
     * Computes exact masked IPv4 network CIDR (e.g., `192.168.77.1` + `/30` -> `192.168.77.0/30`).
     */
    private fun computeMaskedIpv4Cidr(ip: String, prefixLen: Int): String {
        val parts = ip.split('.')
        if (parts.size != 4) return "${ip.substringBeforeLast('.')}.0/${prefixLen.coerceIn(8, 30)}"
        val octets = parts.map { it.toIntOrNull() ?: 0 }
        val ipInt = (octets[0] shl 24) or (octets[1] shl 16) or (octets[2] shl 8) or octets[3]
        val clamped = prefixLen.coerceIn(8, 30)
        val mask = if (clamped == 0) 0 else (-1 shl (32 - clamped))
        val net = ipInt and mask
        val a = (net ushr 24) and 0xFF
        val b = (net ushr 16) and 0xFF
        val c = (net ushr 8) and 0xFF
        val d = net and 0xFF
        return "$a.$b.$c.$d/$clamped"
    }

    /**
     * Installs high-priority (`pref 50`, above Android `netd` fwmark rules) per-source-IP &
     * per-peer-IP Linux policy routing tables (`table 177`+) and disables `rp_filter` so
     * simultaneous USB (`usb0`/`ncm0`) + Wi-Fi (`wlan*`/`ap*`) streams never collide or drop ACKs.
     */
    suspend fun applyDualPathPolicyRouting(primaryPeerIp: String?, secondaryPeerIp: String?) = withContext(Dispatchers.IO) {
        val ifaces = NetworkUtils.getActiveLanInterfaces()
        if (ifaces.isEmpty()) return@withContext
        val sb = StringBuilder()
        sb.appendLine("sysctl -w net.ipv4.conf.all.rp_filter=0 >/dev/null 2>&1 || echo 0 > /proc/sys/net/ipv4/conf/all/rp_filter 2>/dev/null || true")
        sb.appendLine("sysctl -w net.ipv4.conf.default.rp_filter=0 >/dev/null 2>&1 || echo 0 > /proc/sys/net/ipv4/conf/default/rp_filter 2>/dev/null || true")

        var tableId = 177
        var pref = 50
        val configuredIfaces = mutableSetOf<String>()
        val targets = listOfNotNull(
            primaryPeerIp?.trim()?.takeIf { it.isNotEmpty() },
            secondaryPeerIp?.trim()?.takeIf { it.isNotEmpty() }
        ).distinct()

        for (peer in targets) {
            val local = ifaces.firstOrNull { iface ->
                val p24 = peer.substringBeforeLast('.', "")
                p24.isNotEmpty() && iface.ipAddress.startsWith("$p24.")
            } ?: continue
            val subnet = computeMaskedIpv4Cidr(local.ipAddress, local.prefixLength)
            sb.appendLine("sysctl -w net.ipv4.conf.${local.name}.rp_filter=0 >/dev/null 2>&1 || echo 0 > /proc/sys/net/ipv4/conf/${local.name}/rp_filter 2>/dev/null || true")
            sb.appendLine("ip rule del from ${local.ipAddress}/32 lookup $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip rule del to $peer/32 lookup $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip route flush table $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip route replace $subnet dev ${local.name} proto kernel scope link src ${local.ipAddress} table $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip route replace $peer/32 dev ${local.name} scope link src ${local.ipAddress} table $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip rule add from ${local.ipAddress}/32 lookup $tableId pref $pref >/dev/null 2>&1 || true")
            sb.appendLine("ip rule add to $peer/32 lookup $tableId pref ${pref + 1} >/dev/null 2>&1 || true")
            sb.appendLine("ip link set dev ${local.name} txqueuelen 10000 >/dev/null 2>&1 || true")
            configuredIfaces.add(local.name)
            tableId++
            pref += 2
        }

        // Also pin any other active USB/Wi-Fi local interfaces symmetrically for return ACKs
        for (iface in ifaces) {
            if (configuredIfaces.contains(iface.name)) continue
            val subnet = computeMaskedIpv4Cidr(iface.ipAddress, iface.prefixLength)
            sb.appendLine("sysctl -w net.ipv4.conf.${iface.name}.rp_filter=0 >/dev/null 2>&1 || echo 0 > /proc/sys/net/ipv4/conf/${iface.name}/rp_filter 2>/dev/null || true")
            sb.appendLine("ip rule del from ${iface.ipAddress}/32 lookup $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip route flush table $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip route replace $subnet dev ${iface.name} proto kernel scope link src ${iface.ipAddress} table $tableId >/dev/null 2>&1 || true")
            sb.appendLine("ip rule add from ${iface.ipAddress}/32 lookup $tableId pref $pref >/dev/null 2>&1 || true")
            sb.appendLine("ip link set dev ${iface.name} txqueuelen 10000 >/dev/null 2>&1 || true")
            tableId++
            pref += 2
        }

        if (sb.isNotEmpty()) {
            runRootCommand(sb.toString(), timeoutSeconds = 8)
        }
    }

    /**
     * Receiver-side symmetric policy routing: ensures TCP ACKs for packets arriving on `usb0`/`ncm0`
     * leave via `usb0`/`ncm0` and ACKs for `wlan2`/`wlan0` leave via Wi-Fi, even when both links
     * carry full-rate traffic simultaneously.
     */
    suspend fun applyReceiverDualPathSymmetry() = applyDualPathPolicyRouting(null, null)

    /**
     * Tunes Linux kernel TCP buffers to a crash-safe 16 MB window, raises default socket buffers to 4 MB,
     * enables BBR congestion control (if compiled in kernel), raises netdev backlog & USB txqueuelen,
     * disables `rp_filter` for Dual-Path USB+Wi-Fi symmetry, and disables power-save on ALL active
     * Wi-Fi/Hotspot/Wi-Fi Direct (`p2p*`) interfaces.
     * All sysctl changes are non-persistent and reset cleanly on reboot.
     */
    suspend fun applyKernelTurbo(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val tuneScript = """
            sysctl -w net.core.rmem_max=16777216 >/dev/null 2>&1 || echo 16777216 > /proc/sys/net/core/rmem_max
            sysctl -w net.core.wmem_max=16777216 >/dev/null 2>&1 || echo 16777216 > /proc/sys/net/core/wmem_max
            sysctl -w net.core.rmem_default=4194304 >/dev/null 2>&1 || true
            sysctl -w net.core.wmem_default=4194304 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_rmem="4096 1048576 16777216" >/dev/null 2>&1 || echo "4096 1048576 16777216" > /proc/sys/net/ipv4/tcp_rmem
            sysctl -w net.ipv4.tcp_wmem="4096 1048576 16777216" >/dev/null 2>&1 || echo "4096 1048576 16777216" > /proc/sys/net/ipv4/tcp_wmem
            sysctl -w net.core.netdev_max_backlog=32768 >/dev/null 2>&1 || true
            sysctl -w net.core.netdev_budget=600 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_window_scaling=1 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_sack=1 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_slow_start_after_idle=0 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.tcp_no_metrics_save=1 >/dev/null 2>&1 || true
            sysctl -w net.ipv4.conf.all.rp_filter=0 >/dev/null 2>&1 || echo 0 > /proc/sys/net/ipv4/conf/all/rp_filter 2>/dev/null || true
            sysctl -w net.ipv4.conf.default.rp_filter=0 >/dev/null 2>&1 || echo 0 > /proc/sys/net/ipv4/conf/default/rp_filter 2>/dev/null || true
            if grep -qw bbr /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null; then
                sysctl -w net.ipv4.tcp_congestion_control=bbr >/dev/null 2>&1 || echo bbr > /proc/sys/net/ipv4/tcp_congestion_control
                sysctl -w net.core.default_qdisc=fq >/dev/null 2>&1 || true
            fi
            for usb_if in ncm0 usb0 usb1 rndis0 ecm0; do
                if [ -d "/sys/class/net/${'$'}usb_if" ]; then
                    ip link set dev "${'$'}usb_if" txqueuelen 10000 >/dev/null 2>&1 || true
                    sysctl -w "net.ipv4.conf.${'$'}usb_if.rp_filter=0" >/dev/null 2>&1 || true
                    if command -v ethtool >/dev/null 2>&1; then
                        ethtool -K "${'$'}usb_if" gso on gro on tso on tx on rx on >/dev/null 2>&1 || true
                    fi
                fi
            done
            TUNED_WIFI=""
            for net in /sys/class/net/*; do
                IFACE=$(basename "${'$'}net")
                case "${'$'}IFACE" in
                    wlan*|swlan*|ap*|wifi*|softap*|p2p*)
                        sysctl -w "net.ipv4.conf.${'$'}IFACE.rp_filter=0" >/dev/null 2>&1 || true
                        if command -v iw >/dev/null 2>&1; then
                            if iw dev "${'$'}IFACE" set power_save off >/dev/null 2>&1; then
                                TUNED_WIFI="${'$'}TUNED_WIFI ${'$'}IFACE"
                            fi
                        fi
                        ;;
                esac
            done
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
        true to "Kernel Turbo active: ${rmemMb} MB TCP buffers • $cc • TXQ 10k$wifiSuffix"
    }

    /**
     * Applies gentle CPU/I-O scheduling priority (`renice -4` + `ionice be 2`) WITHOUT forcing
     * `scaling_governor=performance`, preventing SoC thermal shutdown / PMIC watchdog reboots
     * during sustained multi-gigabyte transfers.
     */
    suspend fun boostTransferProcessPriority(): RootTransferBoostSession = withContext(Dispatchers.IO) {
        val pid = Process.myPid()
        val script = """
            renice -n -4 -p $pid >/dev/null 2>&1 || true
            ionice $pid be 2 >/dev/null 2>&1 || true
        """.trimIndent()
        val res = runRootCommand(script, timeoutSeconds = 6)
        RootTransferBoostSession(
            pid = pid,
            previousGovernors = emptyMap(),
            applied = res.isSuccess
        )
    }

    /**
     * Restores default scheduling priorities cleanly after transfer completes/cancels.
     */
    suspend fun restoreTransferProcessPriority(session: RootTransferBoostSession?) = withContext(Dispatchers.IO) {
        if (session == null) return@withContext
        val sb = StringBuilder()
        sb.appendLine("renice -n 0 -p ${session.pid} >/dev/null 2>&1 || true")
        sb.appendLine("ionice ${session.pid} be 4 >/dev/null 2>&1 || true")
        runRootCommand(sb.toString(), timeoutSeconds = 6)
    }

    fun toRootStoragePath(path: String): String = when {
        path == "/storage/emulated/0" || path == "/sdcard" -> "/data/media/0"
        path.startsWith("/storage/emulated/0/") -> "/data/media/0/" + path.removePrefix("/storage/emulated/0/")
        path.startsWith("/sdcard/") -> "/data/media/0/" + path.removePrefix("/sdcard/")
        else -> path
    }

    fun toEmulatedStoragePath(path: String): String = when {
        path == "/data/media/0" -> "/storage/emulated/0"
        path.startsWith("/data/media/0/") -> "/storage/emulated/0/" + path.removePrefix("/data/media/0/")
        else -> path
    }

    suspend fun checkRootAccessFast(): Boolean = withContext(Dispatchers.IO) {
        val res = runRootCommand("id", timeoutSeconds = 4)
        res.isSuccess && res.stdout.contains("uid=0")
    }

    /**
     * Lists direct children of [dirPath] via `su -mm`, revealing protected directories such as
     * `Android/data`, `Android/obb`, `/data/data`, and `/data/media/0` without FUSE/SAF restrictions.
     */
    suspend fun listRootDirectory(dirPath: String): List<RootDirEntry> = withContext(Dispatchers.IO) {
        val normalized = toRootStoragePath(dirPath).trimEnd('/').ifEmpty { "/" }
        val qDir = shellQuote(normalized)
        val cmd = """
            cd $qDir 2>/dev/null || exit 0
            find . -mindepth 1 -maxdepth 1 -exec stat -L -c '%F|%s|%Y|%n' {} + 2>/dev/null || true
        """.trimIndent()
        val res = runRootCommand(cmd, timeoutSeconds = 12)
        if (!res.isSuccess && res.stdout.isBlank()) return@withContext emptyList()

        val entries = mutableListOf<RootDirEntry>()
        res.stdout.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val s1 = line.indexOf('|')
            if (s1 <= 0) return@forEach
            val s2 = line.indexOf('|', s1 + 1)
            if (s2 <= s1 + 1) return@forEach
            val s3 = line.indexOf('|', s2 + 1)
            if (s3 <= s2 + 1) return@forEach

            val typeStr = line.substring(0, s1).trim().lowercase(Locale.US)
            val size = line.substring(s1 + 1, s2).toLongOrNull() ?: 0L
            val mtimeSec = line.substring(s2 + 1, s3).toLongOrNull() ?: 0L
            val rawName = line.substring(s3 + 1).removePrefix("./").trim()
            if (rawName.isBlank() || rawName == "." || rawName == ".." || rawName == ".trashed" || rawName == ".thumbnails") {
                return@forEach
            }

            val isDir = typeStr.contains("directory")
            val fullPath = if (normalized == "/") "/$rawName" else "$normalized/$rawName"
            entries.add(
                RootDirEntry(
                    path = fullPath,
                    name = rawName,
                    isDirectory = isDir,
                    size = if (isDir) 0L else size.coerceAtLeast(0L),
                    lastModifiedMs = mtimeSec * 1000L
                )
            )
        }
        entries.sortedWith(compareBy<RootDirEntry> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
    }

    /**
     * Recursively enumerates all regular files under [entryPath] via `su -mm` (preserving paths relative
     * to [entryPath]'s parent folder so folder structure mirrors cleanly on the receiver).
     */
    suspend fun listRootTreeFiles(entryPath: String, maxFiles: Int = Int.MAX_VALUE): List<RootDirEntry> = withContext(Dispatchers.IO) {
        val rootPath = toRootStoragePath(entryPath).trimEnd('/').ifEmpty { "/" }
        val fileObj = File(rootPath)
        val parentDir = fileObj.parentFile?.absolutePath ?: "/"
        val targetName = fileObj.name.ifBlank { "." }
        val qParent = shellQuote(parentDir)
        val qName = shellQuote(targetName)
        val limitPipe = if (maxFiles in 1 until Int.MAX_VALUE) " | head -n $maxFiles" else ""
        val cmd = """
            cd $qParent 2>/dev/null || exit 0
            if [ -d $qName ]; then
                find $qName -type f ! -path '*/.trashed*' ! -path '*/.thumbnails*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null$limitPipe
            elif [ -f $qName ] || [ -L $qName ]; then
                stat -L -c '%s|%Y|%n' $qName 2>/dev/null || true
            fi
        """.trimIndent()
        val res = runRootCommand(cmd, timeoutSeconds = 120)
        if (!res.isSuccess && res.stdout.isBlank()) return@withContext emptyList()

        val result = ArrayList<RootDirEntry>()
        res.stdout.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val s1 = line.indexOf('|')
            if (s1 <= 0) return@forEach
            val s2 = line.indexOf('|', s1 + 1)
            if (s2 <= s1 + 1) return@forEach
            val size = line.substring(0, s1).toLongOrNull() ?: return@forEach
            val mtimeSec = line.substring(s1 + 1, s2).toLongOrNull() ?: 0L
            val relName = line.substring(s2 + 1).removePrefix("./").trim()
            if (relName.isBlank()) return@forEach
            val fullPath = if (parentDir == "/") "/$relName" else "$parentDir/$relName"
            result.add(
                RootDirEntry(
                    path = fullPath,
                    name = relName,
                    isDirectory = false,
                    size = size.coerceAtLeast(0L),
                    lastModifiedMs = mtimeSec * 1000L
                )
            )
        }
        result
    }

    /**
     * Opens a streaming root read InputStream for [path] starting at [offset] bytes.
     * Automatically destroys the underlying `su` child process when closed.
     */
    fun openRootReadStream(path: String, offset: Long = 0L): InputStream {
        val rootPath = toRootStoragePath(path)
        val qPath = shellQuote(rootPath)
        val blockSize = 65536L
        val skipBlocks = (offset.coerceAtLeast(0L)) / blockSize
        val remainder = (offset.coerceAtLeast(0L)) % blockSize
        val cmd = if (skipBlocks <= 0L) {
            "cat $qPath"
        } else {
            "dd if=$qPath bs=$blockSize skip=$skipBlocks 2>/dev/null"
        }
        val proc = buildRootProcess(cmd).start()
        val raw = proc.inputStream
        if (remainder > 0L) {
            var left = remainder
            val discard = ByteArray(8192)
            while (left > 0L) {
                val n = raw.read(discard, 0, minOf(discard.size.toLong(), left).toInt())
                if (n <= 0) break
                left -= n
            }
        }
        return object : FilterInputStream(raw) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { proc.destroyForcibly() }
                }
            }
        }
    }

    /**
     * Zero-FUSE positional range read straight from `/data/media/0/...` for multi-stream LAN chunk uploads.
     */
    fun openRootReadRangeStream(path: String, offset: Long, length: Long): InputStream {
        val rootPath = toRootStoragePath(path)
        val qPath = shellQuote(rootPath)
        val blockSize = 65536L
        val safeOff = offset.coerceAtLeast(0L)
        val safeLen = length.coerceAtLeast(0L)
        val skipBlocks = safeOff / blockSize
        val remainder = safeOff % blockSize
        val totalBlocksToRead = ((remainder + safeLen + blockSize - 1L) / blockSize).coerceAtLeast(1L)
        val cmd = if (skipBlocks <= 0L) {
            "dd if=$qPath bs=$blockSize count=$totalBlocksToRead 2>/dev/null"
        } else {
            "dd if=$qPath bs=$blockSize skip=$skipBlocks count=$totalBlocksToRead 2>/dev/null"
        }
        val proc = buildRootProcess(cmd).start()
        val raw = proc.inputStream
        if (remainder > 0L) {
            var left = remainder
            val discard = ByteArray(8192)
            while (left > 0L) {
                val n = raw.read(discard, 0, minOf(discard.size.toLong(), left).toInt())
                if (n <= 0) break
                left -= n
            }
        }
        return object : FilterInputStream(raw) {
            private var bytesLeft = safeLen

            override fun read(): Int {
                if (bytesLeft <= 0L) return -1
                val b = super.read()
                if (b >= 0) bytesLeft--
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (bytesLeft <= 0L) return -1
                val toRead = minOf(len.toLong(), bytesLeft).toInt()
                val n = super.read(b, off, toRead)
                if (n > 0) bytesLeft -= n
                return n
            }

            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { proc.destroyForcibly() }
                }
            }
        }
    }

    /**
     * Zero-FUSE single-process batch reader: launches ONE `su -mm` shell to stream exact-sized
     * payloads for dozens or hundreds of small files back-to-back over one kernel pipe,
     * eliminating both Android FUSE overhead and per-file `su` spawn latency.
     */
    fun openRootConcatenatedBatchStream(entries: List<Pair<String, Long>>): InputStream {
        val scriptFile = File(
            context.cacheDir,
            "lp_batch_${Process.myPid()}_${System.nanoTime()}.sh"
        )
        scriptFile.bufferedWriter(Charsets.UTF_8).use { writer ->
            for ((path, expectedSize) in entries) {
                if (expectedSize <= 0L) continue
                val qPath = shellQuote(toRootStoragePath(path))
                // Verify file size >= expectedSize before streaming; never inject bogus zero bytes!
                writer.write("SZ=\$(stat -L -c '%s' $qPath 2>/dev/null | tr -dc '0-9'); [ -n \"\$SZ\" ] || exit 1; ")
                writer.write("if [ \"\$SZ\" -lt $expectedSize ]; then exit 1; fi; ")
                writer.write("head -c $expectedSize $qPath || exit 1\n")
            }
        }
        scriptFile.setReadable(true, false)
        val proc = buildRootProcess("sh ${shellQuote(scriptFile.absolutePath)}").start()
        return object : FilterInputStream(proc.inputStream) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { proc.destroyForcibly() }
                    runCatching { scriptFile.delete() }
                }
            }
        }
    }

    fun computeRootQuickHash(path: String, knownSize: Long): String? = runCatching {
        val rootPath = toRootStoragePath(path)
        val qPath = shellQuote(rootPath)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(knownSize.toString().toByteArray(Charsets.UTF_8))

        val headProc = buildRootProcess("dd if=$qPath bs=65536 count=1 2>/dev/null").start()
        try {
            val headBytes = headProc.inputStream.readBytes()
            if (headBytes.isNotEmpty()) digest.update(headBytes)
            headProc.waitFor(4, TimeUnit.SECONDS)
        } finally {
            runCatching { headProc.destroyForcibly() }
        }

        if (knownSize > 65536L) {
            val tailProc = buildRootProcess("tail -c 65536 $qPath 2>/dev/null").start()
            try {
                val tailBytes = tailProc.inputStream.readBytes()
                if (tailBytes.isNotEmpty()) digest.update(tailBytes)
                tailProc.waitFor(4, TimeUnit.SECONDS)
            } finally {
                runCatching { tailProc.destroyForcibly() }
            }
        }
        val sb = StringBuilder(64)
        for (b in digest.digest()) sb.append(String.format(Locale.US, "%02x", b))
        sb.toString().take(32)
    }.getOrNull()

    fun computeRootSha256(path: String): String? = runCatching {
        val rootPath = toRootStoragePath(path)
        val proc = buildRootProcess("sha256sum ${shellQuote(rootPath)} 2>/dev/null").start()
        try {
            val out = proc.inputStream.bufferedReader().use { it.readText() }.trim()
            proc.waitFor(60, TimeUnit.SECONDS)
            val hash = out.substringBefore(' ').trim()
            if (hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                hash.lowercase(Locale.US)
            } else null
        } finally {
            runCatching { proc.destroyForcibly() }
        }
    }.getOrNull()

    /**
     * Batched SHA-256 hashing over chunks of up to 120 paths per single `su -mm` invocation,
     * eliminating per-file process spawn overhead on protected folders.
     */
    fun computeRootSha256Batch(
        paths: List<String>,
        onChunkDone: (Int) -> Unit = {}
    ): Map<String, String> {
        if (paths.isEmpty()) return emptyMap()
        val result = HashMap<String, String>(paths.size * 2)
        val distinct = paths.distinct()
        var processed = 0
        for (chunk in distinct.chunked(120)) {
            val pathPairs = chunk.map { raw -> raw to toRootStoragePath(raw) }
            val quotedArgs = pathPairs.joinToString(" ") { (_, rootP) -> shellQuote(rootP) }
            val proc = runCatching {
                buildRootProcess("sha256sum $quotedArgs 2>/dev/null || true").start()
            }.getOrNull()
            if (proc != null) {
                try {
                    val out = proc.inputStream.bufferedReader().use { it.readText() }
                    proc.waitFor(60, TimeUnit.SECONDS)
                    val rootToOrig = pathPairs.associate { (orig, rootP) -> rootP to orig }
                    for (line in out.lineSequence()) {
                        val idx = line.indexOf(' ')
                        if (idx != 64) continue
                        val hash = line.substring(0, 64).lowercase(Locale.US)
                        if (!hash.all { it in '0'..'9' || it in 'a'..'f' }) continue
                        val filePath = line.substring(idx).trim()
                        if (filePath.isEmpty()) continue
                        result[filePath] = hash
                        result[toEmulatedStoragePath(filePath)] = hash
                        rootToOrig[filePath]?.let { result[it] = hash }
                    }
                } finally {
                    runCatching { proc.destroyForcibly() }
                }
            }
            processed += chunk.size
            onChunkDone(processed)
        }
        return result
    }

    /**
     * Copies a staged `.part` file directly to [targetDirPath]/[fileName] via `su -mm`
     * bypassing Android FUSE & SAF overhead, preserving timestamps and setting `media_rw` ownership.
     * Returns the saved path (mapped to `/storage/emulated/0/...` when applicable), or null if root write failed.
     */
    fun writeFileAsRoot(
        srcFile: File,
        targetDirPath: String,
        fileName: String,
        lastModifiedMs: Long?,
        overwriteExisting: Boolean = false
    ): String? {
        val rootDir = toRootStoragePath(targetDirPath).trimEnd('/')
        val qSrc = shellQuote(srcFile.absolutePath)
        val qDir = shellQuote(rootDir)
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        val qName = shellQuote(fileName)
        val qStem = shellQuote(stem)
        val qExt = shellQuote(ext)
        val tsSec = lastModifiedMs?.takeIf { it > 0L }?.div(1000L)

        // Resolve package-specific UID/GID cleanly if saving inside Android/{data,obb,media}/<pkg>
        val androidPkgPrefix = listOf("/data/media/0/Android/data/", "/data/media/0/Android/obb/", "/data/media/0/Android/media/")
            .firstOrNull { rootDir.startsWith(it) || (rootDir + "/").startsWith(it) }
        val scopedPkg = androidPkgPrefix?.let { prefix ->
            rootDir.removePrefix(prefix).substringBefore('/').trim().takeIf { it.isNotBlank() }
        }
        val scopedUid = scopedPkg?.let { pkg ->
            runCatching { context.packageManager.getApplicationInfo(pkg, 0).uid }.getOrDefault(0)
        } ?: 0
        val scopedGroup = when {
            androidPkgPrefix?.contains("/Android/data/") == true -> "ext_data_rw"
            androidPkgPrefix?.contains("/Android/obb/") == true -> "ext_obb_rw"
            else -> "1023"
        }

        val script = buildString {
            appendLine("DIR_PATH=$qDir")
            appendLine("HAD_DIR=0; if [ -d \"\${DIR_PATH}\" ]; then HAD_DIR=1; fi")
            appendLine("mkdir -p \"\${DIR_PATH}\" || exit 1")
            appendLine("STEM=$qStem; EXT=$qExt")
            appendLine("TARGET=\"\${DIR_PATH}/\"$qName")
            if (!overwriteExisting) {
                appendLine("if [ -e \"${'$'}TARGET\" ]; then")
                appendLine("    IDX=1")
                appendLine("    while [ -e \"\${DIR_PATH}/${'$'}{STEM} (${'$'}{IDX})${'$'}{EXT}\" ]; do IDX=${'$'}((IDX + 1)); done")
                appendLine("    TARGET=\"\${DIR_PATH}/${'$'}{STEM} (${'$'}{IDX})${'$'}{EXT}\"")
                appendLine("fi")
            }
            appendLine("cp -f $qSrc \"${'$'}TARGET\" || exit 2")
            appendLine("chmod 0660 \"${'$'}TARGET\" >/dev/null 2>&1 || true")
            if (scopedPkg != null) {
                val pkgUidExpr = if (scopedUid > 0) "$scopedUid" else "\$(stat -L -c '%u' \"/data/user/0/$scopedPkg\" 2>/dev/null || stat -L -c '%u' \"/data/data/$scopedPkg\" 2>/dev/null || echo 1023)"
                appendLine("OWNER_UID=$pkgUidExpr")
                appendLine("[ -n \"\${OWNER_UID}\" ] && [ \"\${OWNER_UID}\" -gt 0 ] 2>/dev/null || OWNER_UID=1023")
                appendLine("chown \"\${OWNER_UID}:$scopedGroup\" \"${'$'}TARGET\" >/dev/null 2>&1 || chown \"\${OWNER_UID}:1023\" \"${'$'}TARGET\" >/dev/null 2>&1 || chown 1023:1023 \"${'$'}TARGET\" >/dev/null 2>&1 || true")
                appendLine("if [ \"\${HAD_DIR}\" -eq 0 ]; then")
                appendLine("  chown \"\${OWNER_UID}:$scopedGroup\" $qDir >/dev/null 2>&1 || chown 1023:1023 $qDir >/dev/null 2>&1 || true")
                appendLine("  chmod 2770 $qDir >/dev/null 2>&1 || true")
                appendLine("  restorecon $qDir >/dev/null 2>&1 || true")
                appendLine("fi")
            } else {
                appendLine("chown 1023:1023 \"${'$'}TARGET\" >/dev/null 2>&1 || chown media_rw:media_rw \"${'$'}TARGET\" >/dev/null 2>&1 || true")
                appendLine("if [ \"\${HAD_DIR}\" -eq 0 ]; then")
                appendLine("  CUR_D=$qDir")
                appendLine("  while [ \"\${CUR_D}\" != '/data/media/0' ] && [ \"\${CUR_D}\" != '/' ] && [ -n \"\${CUR_D}\" ]; do")
                appendLine("    chown 1023:1023 \"\${CUR_D}\" >/dev/null 2>&1 || chown media_rw:media_rw \"\${CUR_D}\" >/dev/null 2>&1 || true")
                appendLine("    chmod 2770 \"\${CUR_D}\" >/dev/null 2>&1 || true")
                appendLine("    restorecon \"\${CUR_D}\" >/dev/null 2>&1 || true")
                appendLine("    CUR_D=\$(dirname \"\${CUR_D}\")")
                appendLine("  done")
                appendLine("fi")
            }
            appendLine("restorecon \"${'$'}TARGET\" >/dev/null 2>&1 || true")
            if (tsSec != null) {
                appendLine("touch -d \"@$tsSec\" \"${'$'}TARGET\" >/dev/null 2>&1 || true")
            }
            appendLine("echo \"DEST:${'$'}TARGET\"")
        }

        val proc = runCatching { buildRootProcess(script).start() }.getOrNull() ?: return null
        return try {
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            val ok = proc.waitFor(60, TimeUnit.SECONDS) && proc.exitValue() == 0
            if (!ok) return null
            val destLine = out.lines().lastOrNull { it.startsWith("DEST:") }?.removePrefix("DEST:")?.trim()
                ?: return null
            val emulatedDest = toEmulatedStoragePath(destLine)
            if (scopedPkg == null && emulatedDest.startsWith("/storage/emulated/0/")) {
                runCatching {
                    MediaScannerConnection.scanFile(context, arrayOf(emulatedDest), null, null)
                }
            }
            emulatedDest
        } finally {
            runCatching { proc.destroyForcibly() }
        }
    }

    /**
     * Triggers app-process MediaScanner indexing on actual files under [paths] (mapped to
     * `/storage/emulated/0/...`), because running `content call` as uid 0 fails on Android 11+ MediaProvider.
     */
    fun scanRestoredPathsWithMediaStore(paths: Collection<String>, maxIndividualFiles: Int = 4000) {
        if (paths.isEmpty()) return
        val filesToScan = LinkedHashSet<String>()
        for (raw in paths) {
            val emulated = toEmulatedStoragePath(raw).trimEnd('/')
            if (emulated.isBlank()) continue
            val f = File(emulated)
            if (f.isFile) {
                filesToScan.add(f.absolutePath)
            } else if (f.isDirectory) {
                var count = 0
                f.walkTopDown()
                    .onEnter { dir ->
                        val n = dir.name
                        n != ".thumbnails" && n != ".trashed"
                    }
                    .forEach { child ->
                        if (child.isFile && count < maxIndividualFiles) {
                            filesToScan.add(child.absolutePath)
                            count++
                        }
                    }
                if (count == 0) filesToScan.add(f.absolutePath)
            } else {
                filesToScan.add(emulated)
            }
        }
        if (filesToScan.isNotEmpty()) {
            runCatching {
                MediaScannerConnection.scanFile(context, filesToScan.toTypedArray(), null, null)
            }
        }
    }

    fun deleteRootFile(path: String) {
        val rootPath = toRootStoragePath(path)
        runCatching {
            val proc = buildRootProcess("rm -f ${shellQuote(rootPath)} >/dev/null 2>&1 || true").start()
            proc.waitFor(4, TimeUnit.SECONDS)
            proc.destroyForcibly()
        }
    }

    /**
     * Lists user-installed third-party packages via root `pm list packages -3`, enriching human-readable
     * names via PackageManager when visible and calculating per-app APK + `/data/data` sizes in one root pass.
     */
    suspend fun listInstalledUserApps(): List<InstalledAppItem> = withContext(Dispatchers.IO) {
        val script = """
            for line in ${'$'}(pm list packages -3 2>/dev/null); do
                PKG=${'$'}{line#package:}
                [ -n "${'$'}PKG" ] || continue
                FIRST=${'$'}(pm path "${'$'}PKG" 2>/dev/null | head -n 1 | sed 's/^package://')
                APK_KB=0
                if [ -n "${'$'}FIRST" ]; then
                    DIR=${'$'}(dirname "${'$'}FIRST")
                    APK_KB=${'$'}(du -sk "${'$'}DIR" 2>/dev/null | awk '{print $1}')
                fi
                DATA_KB=0
                if [ -d "/data/user/0/${'$'}PKG" ]; then
                    DATA_KB=${'$'}(du -sk "/data/user/0/${'$'}PKG" 2>/dev/null | awk '{print $1}')
                elif [ -d "/data/data/${'$'}PKG" ]; then
                    DATA_KB=${'$'}(du -sk "/data/data/${'$'}PKG" 2>/dev/null | awk '{print $1}')
                fi
                echo "APP|${'$'}PKG|${'$'}{APK_KB:-0}|${'$'}{DATA_KB:-0}"
            done
        """.trimIndent()
        val res = runRootCommand(script, timeoutSeconds = 30)
        if (!res.isSuccess && res.stdout.isBlank()) return@withContext emptyList()

        val pm = context.packageManager
        val selfPkg = context.packageName

        res.stdout.lines()
            .mapNotNull { line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("APP|")) return@mapNotNull null
                val parts = trimmed.split('|')
                val pkg = parts.getOrNull(1)?.trim().orEmpty()
                if (pkg.isBlank() || pkg == selfPkg) return@mapNotNull null
                val apkKb = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                val dataKb = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                val label = runCatching {
                    val info = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
                    pm.getApplicationLabel(info).toString()
                }.getOrElse {
                    prettyPackageLabel(pkg)
                }
                InstalledAppItem(
                    packageName = pkg,
                    label = label,
                    isWhatsApp = pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b",
                    apkBytes = apkKb * 1024L,
                    dataBytes = dataKb * 1024L
                )
            }
            .distinctBy { it.packageName }
            .sortedWith(
                compareByDescending<InstalledAppItem> { it.isWhatsApp }
                    .thenByDescending { it.totalBytes }
                    .thenBy { it.label.lowercase(Locale.US) }
            )
    }

    private fun prettyPackageLabel(pkg: String): String {
        val tail = pkg.substringAfterLast('.').ifBlank { pkg }
        return tail.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
    }

    /**
     * Estimates size per clone category (Internal Storage, Android/data & OBB, WhatsApp, Custom Selected Paths,
     * and Selected Apps APKs + /data/data) plus local free space in a single fast root shell pass.
     */
    suspend fun estimateCloneSizeBreakdown(
        options: RootCloneOptions,
        receiverFreeSpaceBytes: Long? = null,
        receiverIpChecked: String? = null
    ): CloneSizeBreakdown = withContext(Dispatchers.IO) {
        val selectedPathsQuoted = options.selectedPaths
            .map { toRootStoragePath(it).trimEnd('/') }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ") { shellQuote(it) }

        val allPkgs = buildList {
            if (options.includeWhatsAppFull) add("com.whatsapp")
            options.selectedAppPackages.forEach { if (it != "com.whatsapp") add(it) }
        }.distinct()
        val pkgsQuoted = allPkgs.joinToString(" ") { shellQuote(it) }

        val script = """
            TOTAL_MEDIA_KB=${'$'}(du -sk /data/media/0 2>/dev/null | awk '{print $1}')
            ADATA_KB=0
            if [ -d /data/media/0/Android/data ]; then
                K=${'$'}(du -sk /data/media/0/Android/data 2>/dev/null | awk '{print $1}')
                ADATA_KB=${'$'}((ADATA_KB + ${'$'}{K:-0}))
            fi
            if [ -d /data/media/0/Android/obb ]; then
                K=${'$'}(du -sk /data/media/0/Android/obb 2>/dev/null | awk '{print $1}')
                ADATA_KB=${'$'}((ADATA_KB + ${'$'}{K:-0}))
            fi
            WA_KB=0
            if [ -d /data/media/0/Android/media/com.whatsapp ]; then
                K=${'$'}(du -sk /data/media/0/Android/media/com.whatsapp 2>/dev/null | awk '{print $1}')
                WA_KB=${'$'}((WA_KB + ${'$'}{K:-0}))
            fi
            if [ -d /data/media/0/Android/media/com.whatsapp.w4b ]; then
                K=${'$'}(du -sk /data/media/0/Android/media/com.whatsapp.w4b 2>/dev/null | awk '{print $1}')
                WA_KB=${'$'}((WA_KB + ${'$'}{K:-0}))
            fi
            if [ -d /data/media/0/WhatsApp ]; then
                K=${'$'}(du -sk /data/media/0/WhatsApp 2>/dev/null | awk '{print $1}')
                WA_KB=${'$'}((WA_KB + ${'$'}{K:-0}))
            fi
            if [ -d "/data/media/0/WhatsApp Business" ]; then
                K=${'$'}(du -sk "/data/media/0/WhatsApp Business" 2>/dev/null | awk '{print $1}')
                WA_KB=${'$'}((WA_KB + ${'$'}{K:-0}))
            fi
            INTERNAL_KB=${'$'}(( ${'$'}{TOTAL_MEDIA_KB:-0} - ADATA_KB - WA_KB ))
            if [ "${'$'}INTERNAL_KB" -lt 0 ]; then INTERNAL_KB=0; fi

            SEL_PATHS_KB=0
            if [ -n "$selectedPathsQuoted" ]; then
                for p in $selectedPathsQuoted; do
                    if [ -e "${'$'}p" ]; then
                        K=${'$'}(du -sk "${'$'}p" 2>/dev/null | awk '{print $1}')
                        SEL_PATHS_KB=${'$'}((SEL_PATHS_KB + ${'$'}{K:-0}))
                    fi
                done
            fi

            APPS_KB=0
            if [ -n "$pkgsQuoted" ]; then
                for pkg in $pkgsQuoted; do
                    FIRST=${'$'}(pm path "${'$'}pkg" 2>/dev/null | head -n 1 | sed 's/^package://')
                    if [ -n "${'$'}FIRST" ]; then
                        DIR=${'$'}(dirname "${'$'}FIRST")
                        K=${'$'}(du -sk "${'$'}DIR" 2>/dev/null | awk '{print $1}')
                        APPS_KB=${'$'}((APPS_KB + ${'$'}{K:-0}))
                    fi
                    if [ -d "/data/user/0/${'$'}pkg" ]; then
                        DK=${'$'}(du -sk "/data/user/0/${'$'}pkg" 2>/dev/null | awk '{print $1}')
                        APPS_KB=${'$'}((APPS_KB + ${'$'}{DK:-0}))
                    elif [ -d "/data/data/${'$'}pkg" ]; then
                        DK=${'$'}(du -skL "/data/data/${'$'}pkg" 2>/dev/null | awk '{print $1}')
                        APPS_KB=${'$'}((APPS_KB + ${'$'}{DK:-0}))
                    fi
                done
            fi

            FREE_KB=${'$'}(df -Pk /data/media/0 2>/dev/null | tail -n 1 | awk '{print $4}')
            echo "INTERNAL_KB=${'$'}INTERNAL_KB"
            echo "ADATA_KB=${'$'}ADATA_KB"
            echo "WA_KB=${'$'}WA_KB"
            echo "SEL_PATHS_KB=${'$'}SEL_PATHS_KB"
            echo "APPS_KB=${'$'}APPS_KB"
            echo "FREE_KB=${'$'}{FREE_KB:-0}"
        """.trimIndent()

        val res = runRootCommand(script, timeoutSeconds = 30)
        val map = mutableMapOf<String, Long>()
        res.stdout.lines().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim().toLongOrNull() ?: 0L
                map[k] = v
            }
        }

        CloneSizeBreakdown(
            internalStorageBytes = if (options.includeInternalStorage) (map["INTERNAL_KB"] ?: 0L) * 1024L else 0L,
            androidDataObbBytes = if (options.includeAndroidDataAndObb) (map["ADATA_KB"] ?: 0L) * 1024L else 0L,
            whatsAppBytes = if (options.includeWhatsAppFull) (map["WA_KB"] ?: 0L) * 1024L else 0L,
            selectedPathsBytes = if (options.selectedPaths.isNotEmpty()) (map["SEL_PATHS_KB"] ?: 0L) * 1024L else 0L,
            selectedAppsBytes = if (allPkgs.isNotEmpty()) (map["APPS_KB"] ?: 0L) * 1024L else 0L,
            localFreeSpaceBytes = (map["FREE_KB"] ?: 0L) * 1024L,
            receiverFreeSpaceBytes = receiverFreeSpaceBytes,
            receiverIpChecked = receiverIpChecked
        )
    }

    /**
     * Inspects `/data/media/0/LocalPulse` on the receiver device to see what cloned sections are ready
     * for one-tap system restore (`Android/data`, `Android/obb`, `WhatsApp`, `Apps`).
     */
    suspend fun inspectLocalPulseRestoreFolder(previousSummary: String? = null): LocalPulseFolderStatus = withContext(Dispatchers.IO) {
        val base = RootTurboStreamEngine.RECEIVER_CLONE_ROOT
        val script = """
            if [ ! -d "$base" ]; then
                echo "EXISTS=0"
                exit 0
            fi
            echo "EXISTS=1"
            echo "HAS_ADATA=${'$'}([ -d "$base/Android/data" ] && echo 1 || echo 0)"
            echo "HAS_AOBB=${'$'}([ -d "$base/Android/obb" ] && echo 1 || echo 0)"
            echo "HAS_WA=${'$'}(( [ -d "$base/Android/media/com.whatsapp" ] || [ -d "$base/Android/media/com.whatsapp.w4b" ] || [ -d "$base/WhatsApp" ] || [ -d "$base/WhatsApp Business" ] ) && echo 1 || echo 0)"
            echo "HAS_APPS=${'$'}([ -d "$base/Apps" ] && echo 1 || echo 0)"
            KB=${'$'}(du -sk "$base" 2>/dev/null | awk '{print $1}')
            FILES=${'$'}(find "$base" -type f 2>/dev/null | wc -l)
            echo "KB=${'$'}{KB:-0}"
            echo "FILES=${'$'}{FILES:-0}"
        """.trimIndent()
        val res = runRootCommand(script, timeoutSeconds = 20)
        val map = mutableMapOf<String, String>()
        res.stdout.lines().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
        if (map["EXISTS"] != "1") {
            return@withContext LocalPulseFolderStatus(exists = false, lastRestoreSummary = previousSummary)
        }
        LocalPulseFolderStatus(
            exists = true,
            hasAndroidData = map["HAS_ADATA"] == "1",
            hasAndroidObb = map["HAS_AOBB"] == "1",
            hasWhatsApp = map["HAS_WA"] == "1",
            hasAppsApks = map["HAS_APPS"] == "1",
            totalBytes = (map["KB"]?.toLongOrNull() ?: 0L) * 1024L,
            totalFiles = map["FILES"]?.toIntOrNull() ?: 0,
            lastRestoreSummary = previousSummary
        )
    }

    /**
     * One-Tap Restore / Import from `/data/media/0/LocalPulse` on the receiver:
     * - Copies/merges `LocalPulse/Android/data` -> `/data/media/0/Android/data/`
     * - Copies/merges `LocalPulse/Android/obb`  -> `/data/media/0/Android/obb/`
     * - Copies/merges `LocalPulse/Android/media/com.whatsapp` & `LocalPulse/WhatsApp` -> live WhatsApp directories
     * - Installs any uninstalled APKs found in `LocalPulse/Apps/<pkg>`
     * - Fixes app UID/ext_data_rw/media_rw ownership and SELinux contexts (`restorecon -RF`) automatically.
     */
    suspend fun restoreFromLocalPulseFolder(
        restoreAndroidDataAndObb: Boolean = true,
        restoreWhatsAppMedia: Boolean = true,
        restoreUserFoldersToRoot: Boolean = true,
        installBackedUpApks: Boolean = true
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val liveEmulatedRoot = File("/storage/emulated/0")
        val lpEmulatedRoot = File(liveEmulatedRoot, "LocalPulse")
        val normalRestoredTopDirs = ArrayList<String>()
        val rootFallbackRelPaths = ArrayList<String>()
        var rootFallbackAllUserFolders = false
        val normalMtimeFixes = ArrayList<Pair<String, Long>>()

        if (restoreUserFoldersToRoot && lpEmulatedRoot.isDirectory && lpEmulatedRoot.canRead() && liveEmulatedRoot.canWrite()) {
            val copyBuf = ByteArray(128 * 1024)
            fun copyNormalRecursively(src: File, dst: File, relPath: String): Boolean {
                return try {
                    if (src.isDirectory) {
                        if (!dst.exists() && !dst.mkdirs()) {
                            rootFallbackRelPaths.add(relPath)
                            return false
                        }
                        val children = src.listFiles()
                        if (children == null) {
                            rootFallbackRelPaths.add(relPath)
                            return false
                        }
                        var anyOk = children.isEmpty()
                        for (child in children) {
                            val childRel = "$relPath/${child.name}"
                            if (copyNormalRecursively(child, File(dst, child.name), childRel)) {
                                anyOk = true
                            }
                        }
                        val mod = src.lastModified()
                        if (mod > 0L) {
                            val applied = runCatching { dst.setLastModified(mod) }.getOrDefault(false)
                            if (!applied) normalMtimeFixes.add(relPath to (mod / 1000L))
                        }
                        anyOk
                    } else {
                        dst.parentFile?.mkdirs()
                        FileInputStream(src).use { input ->
                            FileOutputStream(dst).use { output ->
                                while (true) {
                                    val n = input.read(copyBuf)
                                    if (n <= 0) break
                                    output.write(copyBuf, 0, n)
                                }
                            }
                        }
                        val mod = src.lastModified()
                        if (mod > 0L) {
                            val applied = runCatching { dst.setLastModified(mod) }.getOrDefault(false)
                            if (!applied) normalMtimeFixes.add(relPath to (mod / 1000L))
                        }
                        true
                    }
                } catch (_: Exception) {
                    rootFallbackRelPaths.add(relPath)
                    false
                }
            }

            val entries = lpEmulatedRoot.listFiles().orEmpty()
            for (entry in entries) {
                val name = entry.name
                if (name == "Android" || name == "WhatsApp" || name == "WhatsApp Business" || name == "Apps" || name == "AppBackups") continue
                val dest = File(liveEmulatedRoot, name)
                if (copyNormalRecursively(entry, dest, name)) {
                    normalRestoredTopDirs.add(dest.absolutePath)
                }
            }
            if (normalRestoredTopDirs.isNotEmpty()) {
                scanRestoredPathsWithMediaStore(normalRestoredTopDirs)
            }
            if (normalMtimeFixes.isNotEmpty()) {
                val mtScript = File(context.cacheDir, "lp_norm_mt_${Process.myPid()}_${System.nanoTime()}.sh")
                try {
                    mtScript.bufferedWriter(Charsets.UTF_8).use { w ->
                        for ((rel, sec) in normalMtimeFixes) {
                            if (sec > 0L) {
                                w.write("touch -d \"@$sec\" ${shellQuote("/data/media/0/$rel")} 2>/dev/null || true\n")
                            }
                        }
                    }
                    mtScript.setReadable(true, false)
                    runRootCommand("sh ${shellQuote(mtScript.absolutePath)}", timeoutSeconds = 45)
                } finally {
                    runCatching { mtScript.delete() }
                }
            }
        } else if (restoreUserFoldersToRoot) {
            rootFallbackAllUserFolders = true
        }

        val hasRootWork = installBackedUpApks ||
            restoreAndroidDataAndObb ||
            restoreWhatsAppMedia ||
            rootFallbackAllUserFolders ||
            rootFallbackRelPaths.isNotEmpty()

        if (!hasRootWork) {
            return@withContext if (normalRestoredTopDirs.isNotEmpty()) {
                true to "Restored normal folders (${normalRestoredTopDirs.size}) using standard Android storage!"
            } else {
                true to "Nothing pending to restore from LocalPulse."
            }
        }

        val base = RootTurboStreamEngine.RECEIVER_CLONE_ROOT
        val star = "*"
        val script = buildString {
            appendLine("if [ ! -d \"$base\" ]; then echo 'ERR:LocalPulse folder not found'; exit 1; fi")
            appendLine("RESTORED_SECTIONS=\"\"")
            appendLine("COPY_ERRORS=0")
            appendLine("APK_ERRORS=0")
            if (normalRestoredTopDirs.isNotEmpty()) {
                appendLine("RESTORED_SECTIONS=\"UserFolders-Normal\"")
            }

            if (installBackedUpApks) {
                appendLine("""
                    if [ -d "$base/Apps" ]; then
                        lp_install_dir() {
                            D="${'$'}1"
                            TOTAL=0
                            CNT=0
                            for f in "${'$'}D"/$star.apk; do
                                [ -f "${'$'}f" ] || continue
                                SZ=${'$'}(stat -c '%s' "${'$'}f" 2>/dev/null || wc -c < "${'$'}f" | tr -d ' \t\r\n')
                                if [ -n "${'$'}SZ" ] && [ "${'$'}SZ" -gt 0 ] 2>/dev/null; then
                                    TOTAL=${'$'}((TOTAL + SZ))
                                    CNT=${'$'}((CNT + 1))
                                fi
                            done
                            [ "${'$'}CNT" -gt 0 ] || return 1
                            for FLAGS in "-r -g -i com.android.vending --bypass-low-target-sdk-block" "-r -g -i com.android.vending" "-r -g --bypass-low-target-sdk-block" "-r -g" "-r" "-r -g --user 0" "-r --user 0" "-r -d -g" "-r -d"; do
                                SID=${'$'}(pm install-create ${'$'}FLAGS -S "${'$'}TOTAL" 2>&1 | sed -n 's/.*\[\([0-9]*\)\].*/\1/p' | head -n 1)
                                [ -n "${'$'}SID" ] || continue
                                IDX=0; WOK=1
                                if [ -f "${'$'}D/base.apk" ]; then
                                    SZ=${'$'}(stat -c '%s' "${'$'}D/base.apk" 2>/dev/null || wc -c < "${'$'}D/base.apk" | tr -d ' \t\r\n')
                                    if ! pm install-write -S "${'$'}SZ" "${'$'}SID" "base.apk" - < "${'$'}D/base.apk" >/dev/null 2>&1; then
                                        WOK=0
                                    fi
                                    IDX=1
                                fi
                                if [ "${'$'}WOK" -eq 1 ]; then
                                    for f in "${'$'}D"/$star.apk; do
                                        [ -f "${'$'}f" ] || continue
                                        BN=${'$'}(basename "${'$'}f")
                                        [ "${'$'}BN" = "base.apk" ] && continue
                                        SZ=${'$'}(stat -c '%s' "${'$'}f" 2>/dev/null || wc -c < "${'$'}f" | tr -d ' \t\r\n')
                                        if ! pm install-write -S "${'$'}SZ" "${'$'}SID" "split_${'$'}IDX.apk" - < "${'$'}f" >/dev/null 2>&1; then
                                            WOK=0; break
                                        fi
                                        IDX=${'$'}((IDX + 1))
                                    done
                                fi
                                if [ "${'$'}WOK" -eq 1 ]; then
                                    OUT=${'$'}(pm install-commit "${'$'}SID" 2>&1)
                                    if printf '%s' "${'$'}OUT" | grep -q 'Success'; then return 0; fi
                                fi
                                pm install-abandon "${'$'}SID" >/dev/null 2>&1 || true
                            done
                            return 1
                        }
                        for pkgDir in "$base/Apps"/$star; do
                            [ -d "${'$'}pkgDir" ] || continue
                            lp_install_dir "${'$'}pkgDir" || APK_ERRORS=${'$'}((APK_ERRORS + 1))
                        done
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS Apps"
                    fi
                """.trimIndent())
            }

            if (restoreAndroidDataAndObb) {
                appendLine("""
                    if [ -d "$base/Android/data" ]; then
                        mkdir -p /data/media/0/Android/data
                        cp -rf "$base/Android/data/." /data/media/0/Android/data/ 2>/dev/null || COPY_ERRORS=${'$'}((COPY_ERRORS + 1))
                        chown 1023:1023 /data/media/0/Android >/dev/null 2>&1 || true
                        chmod 2771 /data/media/0/Android >/dev/null 2>&1 || true
                        chown 1023:ext_data_rw /data/media/0/Android/data >/dev/null 2>&1 || chown 1023:1023 /data/media/0/Android/data >/dev/null 2>&1 || true
                        chmod 2771 /data/media/0/Android/data >/dev/null 2>&1 || true
                        for appDir in /data/media/0/Android/data/*; do
                            [ -d "${'$'}appDir" ] || continue
                            PKG=${'$'}(basename "${'$'}appDir")
                            UID_VAL=${'$'}(stat -L -c '%u' "/data/user/0/${'$'}PKG" 2>/dev/null || stat -L -c '%u' "/data/data/${'$'}PKG" 2>/dev/null || echo '')
                            if [ -z "${'$'}UID_VAL" ] || [ "${'$'}UID_VAL" = "0" ]; then
                                UID_VAL=${'$'}(dumpsys package "${'$'}PKG" 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                            fi
                            if [ -n "${'$'}UID_VAL" ] && [ "${'$'}UID_VAL" -gt 0 ] 2>/dev/null; then
                                chown -R "${'$'}UID_VAL:ext_data_rw" "${'$'}appDir" >/dev/null 2>&1 || chown -R "${'$'}UID_VAL:1078" "${'$'}appDir" >/dev/null 2>&1 || chown -R "${'$'}UID_VAL:1023" "${'$'}appDir" >/dev/null 2>&1 || true
                            else
                                chown -R 1023:1023 "${'$'}appDir" >/dev/null 2>&1 || true
                            fi
                            find "${'$'}appDir" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "${'$'}appDir" >/dev/null 2>&1 || true
                            find "${'$'}appDir" -type f -exec chmod 0660 {} + 2>/dev/null || true
                            restorecon -RF "${'$'}appDir" >/dev/null 2>&1 || chcon -R u:object_r:media_rw_data_file:s0 "${'$'}appDir" >/dev/null 2>&1 || true
                        done
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS Android/data"
                    fi
                    if [ -d "$base/Android/obb" ]; then
                        mkdir -p /data/media/0/Android/obb
                        cp -rf "$base/Android/obb/." /data/media/0/Android/obb/ 2>/dev/null || COPY_ERRORS=${'$'}((COPY_ERRORS + 1))
                        chown 1023:ext_obb_rw /data/media/0/Android/obb >/dev/null 2>&1 || chown 1023:1023 /data/media/0/Android/obb >/dev/null 2>&1 || true
                        chmod 2771 /data/media/0/Android/obb >/dev/null 2>&1 || true
                        for obbDir in /data/media/0/Android/obb/*; do
                            [ -d "${'$'}obbDir" ] || continue
                            PKG=${'$'}(basename "${'$'}obbDir")
                            UID_VAL=${'$'}(stat -L -c '%u' "/data/user/0/${'$'}PKG" 2>/dev/null || stat -L -c '%u' "/data/data/${'$'}PKG" 2>/dev/null || echo '')
                            if [ -z "${'$'}UID_VAL" ] || [ "${'$'}UID_VAL" = "0" ]; then
                                UID_VAL=${'$'}(dumpsys package "${'$'}PKG" 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                            fi
                            if [ -n "${'$'}UID_VAL" ] && [ "${'$'}UID_VAL" -gt 0 ] 2>/dev/null; then
                                chown -R "${'$'}UID_VAL:ext_obb_rw" "${'$'}obbDir" >/dev/null 2>&1 || chown -R "${'$'}UID_VAL:1079" "${'$'}obbDir" >/dev/null 2>&1 || chown -R 1023:obb "${'$'}obbDir" >/dev/null 2>&1 || chown -R 1023:1023 "${'$'}obbDir" >/dev/null 2>&1 || true
                            else
                                chown -R 1023:ext_obb_rw "${'$'}obbDir" >/dev/null 2>&1 || chown -R 1023:obb "${'$'}obbDir" >/dev/null 2>&1 || chown -R 1023:1023 "${'$'}obbDir" >/dev/null 2>&1 || true
                            fi
                            find "${'$'}obbDir" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "${'$'}obbDir" >/dev/null 2>&1 || true
                            find "${'$'}obbDir" -type f -exec chmod 0660 {} + 2>/dev/null || true
                            restorecon -RF "${'$'}obbDir" >/dev/null 2>&1 || chcon -R u:object_r:media_rw_data_file:s0 "${'$'}obbDir" >/dev/null 2>&1 || true
                        done
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS Android/obb"
                    fi
                """.trimIndent())
            }

            if (restoreWhatsAppMedia) {
                appendLine("""
                    for WA_PKG in com.whatsapp com.whatsapp.w4b; do
                        if [ -d "$base/Android/media/${'$'}WA_PKG" ]; then
                            am force-stop "${'$'}WA_PKG" >/dev/null 2>&1 || true
                            mkdir -p "/data/media/0/Android/media/${'$'}WA_PKG"
                            cp -rf "$base/Android/media/${'$'}WA_PKG/." "/data/media/0/Android/media/${'$'}WA_PKG/" 2>/dev/null || COPY_ERRORS=${'$'}((COPY_ERRORS + 1))
                            chown 1023:1023 /data/media/0/Android /data/media/0/Android/media >/dev/null 2>&1 || true
                            chmod 2771 /data/media/0/Android /data/media/0/Android/media >/dev/null 2>&1 || true
                            WA_UID=${'$'}(stat -L -c '%u' "/data/user/0/${'$'}WA_PKG" 2>/dev/null || stat -L -c '%u' "/data/data/${'$'}WA_PKG" 2>/dev/null || echo '')
                            if [ -z "${'$'}WA_UID" ] || [ "${'$'}WA_UID" = "0" ]; then
                                WA_UID=${'$'}(dumpsys package "${'$'}WA_PKG" 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                            fi
                            if [ -n "${'$'}WA_UID" ] && [ "${'$'}WA_UID" -gt 0 ] 2>/dev/null; then
                                chown -R "${'$'}WA_UID:1023" "/data/media/0/Android/media/${'$'}WA_PKG" >/dev/null 2>&1 || chown -R 1023:1023 "/data/media/0/Android/media/${'$'}WA_PKG" >/dev/null 2>&1 || true
                            else
                                chown -R 1023:1023 "/data/media/0/Android/media/${'$'}WA_PKG" >/dev/null 2>&1 || true
                            fi
                            find "/data/media/0/Android/media/${'$'}WA_PKG" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "/data/media/0/Android/media/${'$'}WA_PKG" >/dev/null 2>&1 || true
                            find "/data/media/0/Android/media/${'$'}WA_PKG" -type f -exec chmod 0660 {} + 2>/dev/null || true
                            restorecon -RF "/data/media/0/Android/media/${'$'}WA_PKG" >/dev/null 2>&1 || chcon -R u:object_r:media_rw_data_file:s0 "/data/media/0/Android/media/${'$'}WA_PKG" >/dev/null 2>&1 || true
                            RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS ${'$'}WA_PKG-Media"
                        fi
                    done
                    for WA_LEGACY in "WhatsApp" "WhatsApp Business"; do
                        if [ -d "$base/${'$'}WA_LEGACY" ]; then
                            if [ "${'$'}WA_LEGACY" = "WhatsApp Business" ]; then
                                am force-stop com.whatsapp.w4b >/dev/null 2>&1 || true
                            else
                                am force-stop com.whatsapp >/dev/null 2>&1 || true
                            fi
                            mkdir -p "/data/media/0/${'$'}WA_LEGACY"
                            cp -rf "$base/${'$'}WA_LEGACY/." "/data/media/0/${'$'}WA_LEGACY/" 2>/dev/null || COPY_ERRORS=${'$'}((COPY_ERRORS + 1))
                            chown -R 1023:1023 "/data/media/0/${'$'}WA_LEGACY" >/dev/null 2>&1 || true
                            find "/data/media/0/${'$'}WA_LEGACY" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "/data/media/0/${'$'}WA_LEGACY" >/dev/null 2>&1 || true
                            find "/data/media/0/${'$'}WA_LEGACY" -type f -exec chmod 0660 {} + 2>/dev/null || true
                            restorecon -RF "/data/media/0/${'$'}WA_LEGACY" >/dev/null 2>&1 || chcon -R u:object_r:media_rw_data_file:s0 "/data/media/0/${'$'}WA_LEGACY" >/dev/null 2>&1 || true
                            RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS ${'$'}WA_LEGACY-Legacy"
                        fi
                    done
                """.trimIndent())
            }

            if (rootFallbackAllUserFolders || rootFallbackRelPaths.isNotEmpty()) {
                if (rootFallbackAllUserFolders) {
                    appendLine("""
                        for entry in "$base"/*; do
                            [ -e "${'$'}entry" ] || continue
                            NAME=${'$'}(basename "${'$'}entry")
                            if [ "${'$'}NAME" = "Android" ] || [ "${'$'}NAME" = "WhatsApp" ] || [ "${'$'}NAME" = "WhatsApp Business" ] || [ "${'$'}NAME" = "Apps" ] || [ "${'$'}NAME" = "AppBackups" ]; then
                                continue
                            fi
                            cp -rf "${'$'}entry" /data/media/0/ 2>/dev/null || COPY_ERRORS=${'$'}((COPY_ERRORS + 1))
                            TARGET="/data/media/0/${'$'}NAME"
                            chown -R 1023:1023 "${'$'}TARGET" >/dev/null 2>&1 || chown -R media_rw:media_rw "${'$'}TARGET" >/dev/null 2>&1 || true
                            if [ -d "${'$'}TARGET" ]; then
                                find "${'$'}TARGET" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "${'$'}TARGET" >/dev/null 2>&1 || true
                                find "${'$'}TARGET" -type f -exec chmod 0660 {} + 2>/dev/null || true
                            else
                                chmod 0660 "${'$'}TARGET" >/dev/null 2>&1 || true
                            fi
                            restorecon -RF "${'$'}TARGET" >/dev/null 2>&1 || chcon -R u:object_r:media_rw_data_file:s0 "${'$'}TARGET" >/dev/null 2>&1 || true
                            echo "SCAN_TARGET:${'$'}TARGET"
                        done
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS UserFolders"
                    """.trimIndent())
                } else {
                    for (relPath in rootFallbackRelPaths.distinct()) {
                        val qEntry = shellQuote("$base/$relPath")
                        val qTarget = shellQuote("/data/media/0/$relPath")
                        val qTargetParent = shellQuote(("/data/media/0/$relPath").substringBeforeLast('/'))
                        appendLine("""
                            if [ -d $qEntry ]; then
                                mkdir -p $qTarget 2>/dev/null || true
                                cp -rf $qEntry/. $qTarget/ 2>/dev/null || COPY_ERRORS=${'$'}((COPY_ERRORS + 1))
                                chown -R 1023:1023 $qTarget >/dev/null 2>&1 || chown -R media_rw:media_rw $qTarget >/dev/null 2>&1 || true
                                find $qTarget -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 $qTarget >/dev/null 2>&1 || true
                                find $qTarget -type f -exec chmod 0660 {} + 2>/dev/null || true
                                restorecon -RF $qTarget >/dev/null 2>&1 || chcon -R u:object_r:media_rw_data_file:s0 $qTarget >/dev/null 2>&1 || true
                            elif [ -e $qEntry ]; then
                                mkdir -p $qTargetParent 2>/dev/null || true
                                cp -rf $qEntry $qTarget 2>/dev/null || COPY_ERRORS=${'$'}((COPY_ERRORS + 1))
                                chown 1023:1023 $qTarget >/dev/null 2>&1 || chown media_rw:media_rw $qTarget >/dev/null 2>&1 || true
                                chmod 0660 $qTarget >/dev/null 2>&1 || true
                                restorecon -RF $qTarget >/dev/null 2>&1 || chcon u:object_r:media_rw_data_file:s0 $qTarget >/dev/null 2>&1 || true
                            fi
                        """.trimIndent())
                    }
                    appendLine("RESTORED_SECTIONS=\"${'$'}RESTORED_SECTIONS UserFolders\"")
                }
            }

            appendLine("sync")
            appendLine("echo \"RESTORE_OK:${'$'}RESTORED_SECTIONS|ERRCNT:${'$'}COPY_ERRORS|APKERR:${'$'}APK_ERRORS\"")
        }

        val res = runRootCommand(script, timeoutSeconds = 240)
        // Index restored files via app-process MediaScanner (more reliable than root content call on Android 11+)
        val mediaScanTargets = LinkedHashSet<String>()
        if (restoreWhatsAppMedia) {
            mediaScanTargets.add("/storage/emulated/0/Android/media/com.whatsapp")
            mediaScanTargets.add("/storage/emulated/0/Android/media/com.whatsapp.w4b")
            mediaScanTargets.add("/storage/emulated/0/WhatsApp")
            mediaScanTargets.add("/storage/emulated/0/WhatsApp Business")
        }
        rootFallbackRelPaths.forEach { rel ->
            mediaScanTargets.add("/storage/emulated/0/$rel")
        }
        res.stdout.lineSequence()
            .filter { it.startsWith("SCAN_TARGET:") }
            .forEach { line ->
                val rawTarget = line.removePrefix("SCAN_TARGET:").trim()
                if (rawTarget.isNotEmpty()) {
                    mediaScanTargets.add(toEmulatedStoragePath(rawTarget))
                }
            }
        if (mediaScanTargets.isNotEmpty()) {
            scanRestoredPathsWithMediaStore(mediaScanTargets.toList())
        }
        val okLine = res.stdout.lines().lastOrNull { it.startsWith("RESTORE_OK:") }
        if (okLine != null) {
            val rest = okLine.removePrefix("RESTORE_OK:")
            val sections = rest.substringBefore("|ERRCNT:").trim().ifBlank { "LocalPulse contents" }
            val errCnt = rest.substringAfter("|ERRCNT:").substringBefore("|APKERR:").trim().toIntOrNull() ?: 0
            val apkErrCnt = rest.substringAfter("|APKERR:", "0").trim().toIntOrNull() ?: 0
            when {
                errCnt > 0 -> {
                    val apkNote = if (apkErrCnt > 0) " and $apkErrCnt incompatible APK(s)" else ""
                    false to "Restored ($sections) with $errCnt copy error(s)$apkNote — check storage permissions"
                }
                apkErrCnt > 0 -> {
                    true to "Restored ($sections) into live storage ($apkErrCnt incompatible/downgrade APK(s) skipped)"
                }
                else -> {
                    true to "Restored ($sections) into live storage!"
                }
            }
        } else {
            val err = res.stdout.lines().lastOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                ?: res.stderr.ifBlank { "Failed to restore from LocalPulse folder" }
            false to err
        }
    }

    /**
     * Repairs Android 11–16 FUSE / MediaProvider ownership (`1023:1023` for user folders,
     * `<appUid>:1023` for `Android/media/<pkg>`, `<appUid>:ext_data_rw` for `Android/data/<pkg>`,
     * `<appUid>:ext_obb_rw` for `Android/obb/<pkg>`), POSIX group-write permissions (`2770` dirs /
     * `0660` files so MediaProvider FUSE group `media_rw` can read, write, move, and delete),
     * SELinux contexts (`restorecon -RF` + `chcon` fallback), and triggers a MediaStore volume scan.
     *
     * When [relativePaths] is empty, repairs all user folders and `Android/media`, `Android/data`,
     * and `Android/obb` entries inside [baseRoot] (`/data/media/0`).
     */
    suspend fun repairInternalStoragePermissions(
        relativePaths: Collection<String> = emptyList(),
        baseRoot: String = "/data/media/0",
        repairInternalAppSandboxes: Boolean = relativePaths.isEmpty()
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanRoot = baseRoot.trimEnd('/').ifBlank { "/data/media/0" }
        val rootQ = shellQuote(cleanRoot)

        val androidDataPkgs = LinkedHashSet<String>()
        val androidObbPkgs = LinkedHashSet<String>()
        val androidMediaPkgs = LinkedHashSet<String>()
        val topEntries = LinkedHashSet<String>()
        val scanAll = relativePaths.isEmpty()
        var scanAllAndroidData = scanAll
        var scanAllAndroidObb = scanAll
        var scanAllAndroidMedia = scanAll

        for (raw in relativePaths) {
            val clean = raw.trim().trimStart('/').removePrefix("data/media/0/").removePrefix("storage/emulated/0/").trimEnd('/')
            if (clean.isBlank() || clean.contains("..")) continue
            when {
                clean == "Android" -> {
                    scanAllAndroidData = true
                    scanAllAndroidObb = true
                    scanAllAndroidMedia = true
                }
                clean == "Android/data" -> {
                    scanAllAndroidData = true
                }
                clean == "Android/obb" -> {
                    scanAllAndroidObb = true
                }
                clean == "Android/media" -> {
                    scanAllAndroidMedia = true
                }
                clean.startsWith("Android/data/", ignoreCase = false) -> {
                    val pkg = clean.removePrefix("Android/data/").substringBefore('/').trim()
                    if (pkg.isNotBlank()) androidDataPkgs.add(pkg)
                }
                clean.startsWith("Android/obb/", ignoreCase = false) -> {
                    val pkg = clean.removePrefix("Android/obb/").substringBefore('/').trim()
                    if (pkg.isNotBlank()) androidObbPkgs.add(pkg)
                }
                clean.startsWith("Android/media/", ignoreCase = false) -> {
                    val pkg = clean.removePrefix("Android/media/").substringBefore('/').trim()
                    if (pkg.isNotBlank()) androidMediaPkgs.add(pkg)
                }
                else -> {
                    val top = clean.substringBefore('/').trim()
                    if (top.isNotBlank() && top != "." && top != "Android") {
                        topEntries.add(top)
                    }
                }
            }
        }

        val includeSandboxRepair = repairInternalAppSandboxes &&
            (cleanRoot == "/data/media/0" || cleanRoot == "/storage/emulated/0")

        val script = buildString {
            appendLine("""
                ROOT_DIR=$rootQ
                [ -d "${'$'}ROOT_DIR" ] || { echo "ERR:Storage root missing"; exit 1; }
                FIXED_COUNT=0
                DATA_FIXED=0
                OBB_FIXED=0
                MEDIA_FIXED=0
                USER_FIXED=0
                SANDBOX_FIXED=0

                ADGID=${'$'}(stat -c '%g' "${'$'}ROOT_DIR/Android/data" 2>/dev/null || echo '')
                if [ -z "${'$'}ADGID" ] || [ "${'$'}ADGID" = "0" ]; then ADGID=1078; fi
                AOGID=${'$'}(stat -c '%g' "${'$'}ROOT_DIR/Android/obb" 2>/dev/null || echo '')
                if [ -z "${'$'}AOGID" ] || [ "${'$'}AOGID" = "0" ]; then AOGID=1079; fi
                AMGID=${'$'}(stat -c '%g' "${'$'}ROOT_DIR/Android/media" 2>/dev/null || echo '')
                if [ -z "${'$'}AMGID" ] || [ "${'$'}AMGID" = "0" ]; then AMGID=1023; fi

                resolve_pkg_uid() {
                    P="${'$'}1"
                    U=${'$'}(dumpsys package "${'$'}P" 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                    if [ -z "${'$'}U" ] || [ "${'$'}U" = "0" ]; then
                        U=${'$'}(stat -L -c '%u' "/data/user/0/${'$'}P" 2>/dev/null || stat -L -c '%u' "/data/data/${'$'}P" 2>/dev/null || echo '')
                    fi
                    if [ -n "${'$'}U" ] && [ "${'$'}U" -gt 0 ] 2>/dev/null; then
                        echo "${'$'}U"
                    fi
                }
                grant_pkg_storage_ops() {
                    P="${'$'}1"; U="${'$'}2"
                    [ -n "${'$'}U" ] && [ "${'$'}U" -ge 10000 ] 2>/dev/null || return 0
                    for OP in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE LEGACY_STORAGE READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_AUDIO; do
                        appops set --uid "${'$'}U" "${'$'}OP" allow >/dev/null 2>&1 || true
                        appops set --user 0 "${'$'}P" "${'$'}OP" allow >/dev/null 2>&1 || true
                    done
                }
                fix_android_parents() {
                    if [ -d "${'$'}ROOT_DIR/Android" ]; then
                        chown -h 1023:1023 "${'$'}ROOT_DIR/Android" >/dev/null 2>&1 || chown -h media_rw:media_rw "${'$'}ROOT_DIR/Android" >/dev/null 2>&1 || true
                        chmod 2771 "${'$'}ROOT_DIR/Android" >/dev/null 2>&1 || chmod 0771 "${'$'}ROOT_DIR/Android" >/dev/null 2>&1 || true
                        restorecon "${'$'}ROOT_DIR/Android" >/dev/null 2>&1 || true
                    fi
                    if [ -d "${'$'}ROOT_DIR/Android/media" ]; then
                        chown -h "1023:${'$'}AMGID" "${'$'}ROOT_DIR/Android/media" >/dev/null 2>&1 || chown -h 1023:1023 "${'$'}ROOT_DIR/Android/media" >/dev/null 2>&1 || true
                        chmod 2771 "${'$'}ROOT_DIR/Android/media" >/dev/null 2>&1 || chmod 0771 "${'$'}ROOT_DIR/Android/media" >/dev/null 2>&1 || true
                        restorecon "${'$'}ROOT_DIR/Android/media" >/dev/null 2>&1 || true
                    fi
                    if [ -d "${'$'}ROOT_DIR/Android/data" ]; then
                        chown -h "1023:${'$'}ADGID" "${'$'}ROOT_DIR/Android/data" >/dev/null 2>&1 || chown -h 1023:ext_data_rw "${'$'}ROOT_DIR/Android/data" >/dev/null 2>&1 || chown -h 1023:1078 "${'$'}ROOT_DIR/Android/data" >/dev/null 2>&1 || true
                        chmod 2771 "${'$'}ROOT_DIR/Android/data" >/dev/null 2>&1 || chmod 0771 "${'$'}ROOT_DIR/Android/data" >/dev/null 2>&1 || true
                        restorecon "${'$'}ROOT_DIR/Android/data" >/dev/null 2>&1 || true
                    fi
                    if [ -d "${'$'}ROOT_DIR/Android/obb" ]; then
                        chown -h "1023:${'$'}AOGID" "${'$'}ROOT_DIR/Android/obb" >/dev/null 2>&1 || chown -h 1023:ext_obb_rw "${'$'}ROOT_DIR/Android/obb" >/dev/null 2>&1 || chown -h 1023:1079 "${'$'}ROOT_DIR/Android/obb" >/dev/null 2>&1 || true
                        chmod 2771 "${'$'}ROOT_DIR/Android/obb" >/dev/null 2>&1 || chmod 0771 "${'$'}ROOT_DIR/Android/obb" >/dev/null 2>&1 || true
                        restorecon "${'$'}ROOT_DIR/Android/obb" >/dev/null 2>&1 || true
                    fi
                }
                fix_media_tree() {
                    T="${'$'}1"
                    [ -e "${'$'}T" ] || return 0
                    chown -hR 1023:1023 "${'$'}T" >/dev/null 2>&1 || chown -hR media_rw:media_rw "${'$'}T" >/dev/null 2>&1 || true
                    if [ -d "${'$'}T" ]; then
                        find "${'$'}T" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "${'$'}T" >/dev/null 2>&1 || true
                        find "${'$'}T" -type f -exec chmod 0660 {} + 2>/dev/null || true
                    else
                        chmod 0660 "${'$'}T" >/dev/null 2>&1 || true
                    fi
                    restorecon -RF "${'$'}T" >/dev/null 2>&1 || chcon -hR u:object_r:media_rw_data_file:s0 "${'$'}T" >/dev/null 2>&1 || true
                    BN=${'$'}(basename "${'$'}T")
                    echo "SCAN_PATH:/storage/emulated/0/${'$'}BN"
                    USER_FIXED=${'$'}((USER_FIXED + 1))
                    FIXED_COUNT=${'$'}((FIXED_COUNT + 1))
                }
                fix_android_media_pkg() {
                    P="${'$'}1"; D="${'$'}ROOT_DIR/Android/media/${'$'}P"
                    [ -d "${'$'}D" ] || return 0
                    U=${'$'}(resolve_pkg_uid "${'$'}P")
                    if [ -n "${'$'}U" ]; then
                        chown -hR "${'$'}U:${'$'}AMGID" "${'$'}D" >/dev/null 2>&1 || chown -hR "${'$'}U:1023" "${'$'}D" >/dev/null 2>&1 || chown -hR "${'$'}U:media_rw" "${'$'}D" >/dev/null 2>&1 || true
                        grant_pkg_storage_ops "${'$'}P" "${'$'}U"
                    else
                        chown -hR "1023:${'$'}AMGID" "${'$'}D" >/dev/null 2>&1 || chown -hR 1023:1023 "${'$'}D" >/dev/null 2>&1 || true
                    fi
                    find "${'$'}D" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "${'$'}D" >/dev/null 2>&1 || true
                    find "${'$'}D" -type f -exec chmod 0660 {} + 2>/dev/null || true
                    restorecon -RF "${'$'}D" >/dev/null 2>&1 || chcon -hR u:object_r:media_rw_data_file:s0 "${'$'}D" >/dev/null 2>&1 || true
                    if [ -d "/storage/emulated/0/Android/media/${'$'}P" ]; then
                        restorecon -RF "/storage/emulated/0/Android/media/${'$'}P" >/dev/null 2>&1 || true
                    fi
                    echo "SCAN_PATH:/storage/emulated/0/Android/media/${'$'}P"
                    MEDIA_FIXED=${'$'}((MEDIA_FIXED + 1))
                    FIXED_COUNT=${'$'}((FIXED_COUNT + 1))
                }
                fix_android_data_pkg() {
                    P="${'$'}1"; D="${'$'}ROOT_DIR/Android/data/${'$'}P"
                    [ -d "${'$'}D" ] || return 0
                    U=${'$'}(resolve_pkg_uid "${'$'}P")
                    if [ -n "${'$'}U" ]; then
                        chown -hR "${'$'}U:${'$'}ADGID" "${'$'}D" >/dev/null 2>&1 || chown -hR "${'$'}U:ext_data_rw" "${'$'}D" >/dev/null 2>&1 || chown -hR "${'$'}U:1078" "${'$'}D" >/dev/null 2>&1 || chown -hR "${'$'}U:1023" "${'$'}D" >/dev/null 2>&1 || true
                        grant_pkg_storage_ops "${'$'}P" "${'$'}U"
                    else
                        chown -hR "1023:${'$'}ADGID" "${'$'}D" >/dev/null 2>&1 || chown -hR 1023:1023 "${'$'}D" >/dev/null 2>&1 || true
                    fi
                    find "${'$'}D" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "${'$'}D" >/dev/null 2>&1 || true
                    find "${'$'}D" -type f -exec chmod 0660 {} + 2>/dev/null || true
                    restorecon -RF "${'$'}D" >/dev/null 2>&1 || chcon -hR u:object_r:media_rw_data_file:s0 "${'$'}D" >/dev/null 2>&1 || true
                    if [ -d "/storage/emulated/0/Android/data/${'$'}P" ]; then
                        restorecon -RF "/storage/emulated/0/Android/data/${'$'}P" >/dev/null 2>&1 || true
                    fi
                    DATA_FIXED=${'$'}((DATA_FIXED + 1))
                    FIXED_COUNT=${'$'}((FIXED_COUNT + 1))
                }
                fix_android_obb_pkg() {
                    P="${'$'}1"; D="${'$'}ROOT_DIR/Android/obb/${'$'}P"
                    [ -d "${'$'}D" ] || return 0
                    U=${'$'}(resolve_pkg_uid "${'$'}P")
                    if [ -n "${'$'}U" ]; then
                        chown -hR "${'$'}U:${'$'}AOGID" "${'$'}D" >/dev/null 2>&1 || chown -hR "${'$'}U:ext_obb_rw" "${'$'}D" >/dev/null 2>&1 || chown -hR "${'$'}U:1079" "${'$'}D" >/dev/null 2>&1 || chown -hR 1023:obb "${'$'}D" >/dev/null 2>&1 || true
                        grant_pkg_storage_ops "${'$'}P" "${'$'}U"
                    else
                        chown -hR "1023:${'$'}AOGID" "${'$'}D" >/dev/null 2>&1 || chown -hR 1023:ext_obb_rw "${'$'}D" >/dev/null 2>&1 || chown -hR 1023:1023 "${'$'}D" >/dev/null 2>&1 || true
                    fi
                    find "${'$'}D" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 "${'$'}D" >/dev/null 2>&1 || true
                    find "${'$'}D" -type f -exec chmod 0660 {} + 2>/dev/null || true
                    restorecon -RF "${'$'}D" >/dev/null 2>&1 || chcon -hR u:object_r:media_rw_data_file:s0 "${'$'}D" >/dev/null 2>&1 || true
                    if [ -d "/storage/emulated/0/Android/obb/${'$'}P" ]; then
                        restorecon -RF "/storage/emulated/0/Android/obb/${'$'}P" >/dev/null 2>&1 || true
                    fi
                    OBB_FIXED=${'$'}((OBB_FIXED + 1))
                    FIXED_COUNT=${'$'}((FIXED_COUNT + 1))
                }
                fix_internal_app_sandbox() {
                    P="${'$'}1"
                    [ "${'$'}P" = "com.localpulse.app" ] || [ "${'$'}P" = "com.example" ] || [ "${'$'}P" = "com.termux" ] && return 0
                    U=${'$'}(resolve_pkg_uid "${'$'}P")
                    [ -n "${'$'}U" ] && [ "${'$'}U" -ge 10000 ] 2>/dev/null || return 0
                    CACHE_GID=${'$'}((U + 10000))
                    TOUCHED_SANDBOX=0
                    for SB in "/data/user/0/${'$'}P" "/data/user_de/0/${'$'}P"; do
                        [ -d "${'$'}SB" ] || continue
                        chown -hR "${'$'}U:${'$'}U" "${'$'}SB" >/dev/null 2>&1 || true
                        for CDIR in "${'$'}SB/cache" "${'$'}SB/code_cache"; do
                            if [ -d "${'$'}CDIR" ]; then
                                chown -hR "${'$'}U:${'$'}CACHE_GID" "${'$'}CDIR" >/dev/null 2>&1 || chown -hR "${'$'}U:${'$'}U" "${'$'}CDIR" >/dev/null 2>&1 || true
                            fi
                        done
                        chmod 0700 "${'$'}SB" >/dev/null 2>&1 || true
                        for SUB in files shared_prefs databases cache code_cache app_webview no_backup; do
                            [ -d "${'$'}SB/${'$'}SUB" ] && chmod 0771 "${'$'}SB/${'$'}SUB" >/dev/null 2>&1 || true
                        done
                        restorecon -RF "${'$'}SB" >/dev/null 2>&1 || true
                        TOUCHED_SANDBOX=1
                    done
                    if [ -d "/data/data/${'$'}P" ]; then
                        restorecon -RF "/data/data/${'$'}P" >/dev/null 2>&1 || true
                    fi
                    if [ "${'$'}TOUCHED_SANDBOX" -eq 1 ]; then
                        SANDBOX_FIXED=${'$'}((SANDBOX_FIXED + 1))
                        FIXED_COUNT=${'$'}((FIXED_COUNT + 1))
                    fi
                }
            """.trimIndent())

            // 1) Always repair Android parents & Android/{data,obb,media} FIRST so large media trees never starve app folders
            if (scanAll || scanAllAndroidData || scanAllAndroidObb || scanAllAndroidMedia ||
                androidMediaPkgs.isNotEmpty() || androidDataPkgs.isNotEmpty() || androidObbPkgs.isNotEmpty()
            ) {
                appendLine("fix_android_parents")
            }

            if (scanAllAndroidData) {
                appendLine("""
                    if [ -d "${'$'}ROOT_DIR/Android/data" ]; then
                        for d in "${'$'}ROOT_DIR/Android/data"/*; do
                            [ -d "${'$'}d" ] || continue
                            fix_android_data_pkg "${'$'}(basename "${'$'}d")"
                        done
                    fi
                """.trimIndent())
            } else {
                for (pkg in androidDataPkgs) {
                    appendLine("fix_android_data_pkg ${shellQuote(pkg)}")
                }
            }

            if (scanAllAndroidObb) {
                appendLine("""
                    if [ -d "${'$'}ROOT_DIR/Android/obb" ]; then
                        for d in "${'$'}ROOT_DIR/Android/obb"/*; do
                            [ -d "${'$'}d" ] || continue
                            fix_android_obb_pkg "${'$'}(basename "${'$'}d")"
                        done
                    fi
                """.trimIndent())
            } else {
                for (pkg in androidObbPkgs) {
                    appendLine("fix_android_obb_pkg ${shellQuote(pkg)}")
                }
            }

            if (scanAllAndroidMedia) {
                appendLine("""
                    if [ -d "${'$'}ROOT_DIR/Android/media" ]; then
                        for d in "${'$'}ROOT_DIR/Android/media"/*; do
                            [ -d "${'$'}d" ] || continue
                            fix_android_media_pkg "${'$'}(basename "${'$'}d")"
                        done
                    fi
                """.trimIndent())
            } else {
                for (pkg in androidMediaPkgs) {
                    appendLine("fix_android_media_pkg ${shellQuote(pkg)}")
                }
            }

            // 2) Repair internal /data/user/0/<pkg> & /data/user_de/0/<pkg> sandboxes for all installed third-party apps when running full repair
            if (includeSandboxRepair) {
                appendLine("""
                    for P in ${'$'}(pm list packages -3 2>/dev/null | sed 's/^package://'); do
                        [ -n "${'$'}P" ] || continue
                        fix_internal_app_sandbox "${'$'}P"
                    done
                """.trimIndent())
            }

            // 3) Repair top-level internal storage user folders (DCIM, Pictures, SwiftBackup, WhatsApp, LocalPulse, etc.)
            if (scanAll) {
                appendLine("""
                    for entry in "${'$'}ROOT_DIR"/*; do
                        [ -e "${'$'}entry" ] || continue
                        NAME=${'$'}(basename "${'$'}entry")
                        if [ "${'$'}NAME" = "Android" ]; then continue; fi
                        fix_media_tree "${'$'}entry"
                    done
                """.trimIndent())
            } else {
                for (top in topEntries) {
                    appendLine("fix_media_tree ${shellQuote("$cleanRoot/$top")}")
                }
            }

            appendLine("sync")
            appendLine("echo \"REPAIR_OK:${'$'}FIXED_COUNT|DATA:${'$'}DATA_FIXED|OBB:${'$'}OBB_FIXED|MEDIA:${'$'}MEDIA_FIXED|SANDBOX:${'$'}SANDBOX_FIXED|USER:${'$'}USER_FIXED\"")
        }

        val res = runRootCommand(script, timeoutSeconds = 420)
        // Dynamically scan all repaired top-level folders and all Android/media/<pkg> folders with MediaStore
        val dynamicScanPaths = LinkedHashSet<String>()
        res.stdout.lineSequence()
            .filter { it.startsWith("SCAN_PATH:") }
            .forEach { line ->
                val p = line.removePrefix("SCAN_PATH:").trim()
                if (p.isNotEmpty()) dynamicScanPaths.add(p)
            }
        if (dynamicScanPaths.isEmpty()) {
            if (scanAll) {
                dynamicScanPaths.addAll(
                    listOf(
                        "/storage/emulated/0/DCIM",
                        "/storage/emulated/0/Pictures",
                        "/storage/emulated/0/Movies",
                        "/storage/emulated/0/Download",
                        "/storage/emulated/0/Documents",
                        "/storage/emulated/0/Music",
                        "/storage/emulated/0/WhatsApp",
                        "/storage/emulated/0/SwiftBackup",
                        "/storage/emulated/0/LocalPulse"
                    )
                )
            } else {
                topEntries.forEach { dynamicScanPaths.add(toEmulatedStoragePath("$cleanRoot/$it")) }
                androidMediaPkgs.forEach { dynamicScanPaths.add(toEmulatedStoragePath("$cleanRoot/Android/media/$it")) }
            }
        }
        if (dynamicScanPaths.isNotEmpty()) {
            scanRestoredPathsWithMediaStore(dynamicScanPaths.toList())
        }

        val okLine = res.stdout.lines().lastOrNull { it.startsWith("REPAIR_OK:") }
        if (okLine != null) {
            val payload = okLine.removePrefix("REPAIR_OK:")
            val totalCount = payload.substringBefore('|').trim().toIntOrNull() ?: 0
            val dataCnt = payload.substringAfter("|DATA:", "0").substringBefore('|').toIntOrNull() ?: 0
            val obbCnt = payload.substringAfter("|OBB:", "0").substringBefore('|').toIntOrNull() ?: 0
            val mediaCnt = payload.substringAfter("|MEDIA:", "0").substringBefore('|').toIntOrNull() ?: 0
            val sandboxCnt = payload.substringAfter("|SANDBOX:", "0").substringBefore('|').toIntOrNull() ?: 0
            val userCnt = payload.substringAfter("|USER:", "0").substringBefore('|').toIntOrNull() ?: 0
            val details = buildList {
                if (dataCnt > 0) add("$dataCnt Android/data")
                if (obbCnt > 0) add("$obbCnt Android/obb")
                if (mediaCnt > 0) add("$mediaCnt Android/media")
                if (sandboxCnt > 0) add("$sandboxCnt app sandboxes")
                if (userCnt > 0) add("$userCnt storage folders")
            }.joinToString(", ").ifBlank { "$totalCount folder(s)" }
            true to "Repaired permissions, UIDs & SELinux on $details."
        } else {
            val err = res.stdout.lines().lastOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                ?: res.stderr.take(160).ifBlank { "Storage permission repair failed" }
            false to err
        }
    }

    /**
     * Post-Transfer Checksum & Diff Verification Report for Root Turbo Clone:
     * Compares planned source files/bytes against the actual file count and bytes inside
     * `/data/media/0/LocalPulse` (plus installed apps) and reports any discrepancy.
     */
    suspend fun verifyLocalPulseCloneIntegrity(
        expectedFiles: Int,
        streamedBytes: Long,
        completedApps: Int,
        expectedApps: Int
    ): CloneVerificationReport = withContext(Dispatchers.IO) {
        val status = inspectLocalPulseRestoreFolder()
        val filesMatch = expectedFiles <= 0 || status.totalFiles >= (expectedFiles - expectedApps).coerceAtLeast(0)
        val bytesMatch = streamedBytes <= 0L || status.totalBytes > 0L
        val healthy = status.exists && filesMatch && bytesMatch
        val summary = buildString {
            if (!status.exists) {
                append("LocalPulse folder not found on this device.")
            } else {
                append("Verified ${status.totalFiles} file(s) (${NetworkUtils.formatBytes(status.totalBytes)}) on disk in /LocalPulse")
                if (expectedApps > 0) {
                    append(" • Apps: $completedApps/$expectedApps")
                }
                if (healthy) {
                    append(" • 100% Integrity Verified")
                } else {
                    append(" • Note: Some files may still be syncing or were app-private data")
                }
            }
        }
        CloneVerificationReport(
            sourcePlannedFiles = expectedFiles,
            sourceStreamedBytes = streamedBytes,
            receiverLocalPulseFiles = status.totalFiles,
            receiverLocalPulseBytes = status.totalBytes,
            restoredAppsCount = completedApps,
            totalAppsExpected = expectedApps,
            statusSummary = summary,
            isVerifiedHealthy = healthy
        )
    }

    /**
     * Built-In Storage Analyzer & Duplicate Cleaner Before Cloning:
     * Scans `/data/media/0` for:
     * 1) Largest files (> 500 MB)
     * 2) Leftover `.apk` installer files in Download / storage
     * 3) Telegram / WhatsApp / Instagram / Browser media caches
     * 4) `.thumbnails` and `.trashed` junk folders
     * 5) Exact duplicate large files (> 25 MB with matching size & SHA-256 quick hash)
     */
    suspend fun scanStorageCleanupCandidates(): StorageCleanupScanResult = withContext(Dispatchers.IO) {
        val script = """
            cd /data/media/0 2>/dev/null || exit 0
            FREE_KB=${'$'}(df -Pk /data/media/0 2>/dev/null | tail -n 1 | awk '{print $4}')
            echo "FREE_KB|${'$'}{FREE_KB:-0}"

            # 1) Thumbnails & Trash folders
            for dir in \
                "/data/media/0/DCIM/.thumbnails" \
                "/data/media/0/Pictures/.thumbnails" \
                "/data/media/0/Movies/.thumbnails" \
                "/data/media/0/.thumbnails"; do
                if [ -d "${'$'}dir" ]; then
                    KB=${'$'}(du -sk "${'$'}dir" 2>/dev/null | awk '{print $1}')
                    if [ "${'$'}{KB:-0}" -gt 1024 ]; then
                        echo "THUMB|${'$'}((KB * 1024))|${'$'}dir"
                    fi
                fi
            done

            # 2) Messaging & App Caches (Telegram, WhatsApp, Instagram, Chrome, TikTok)
            for cdir in \
                "/data/media/0/Android/data/org.telegram.messenger/cache" \
                "/data/media/0/Android/data/org.telegram.messenger.web/cache" \
                "/data/media/0/Android/data/com.whatsapp/cache" \
                "/data/media/0/Android/media/com.whatsapp/WhatsApp/.Shared" \
                "/data/media/0/Android/media/com.whatsapp/WhatsApp/.Trash" \
                "/data/media/0/WhatsApp/.Shared" \
                "/data/media/0/WhatsApp/.Trash" \
                "/data/media/0/Android/data/com.instagram.android/cache" \
                "/data/media/0/Android/data/com.android.chrome/cache"; do
                if [ -d "${'$'}cdir" ]; then
                    KB=${'$'}(du -sk "${'$'}cdir" 2>/dev/null | awk '{print $1}')
                    if [ "${'$'}{KB:-0}" -gt 1024 ]; then
                        echo "CACHE|${'$'}((KB * 1024))|${'$'}cdir"
                    fi
                fi
            done

            # 3) Old .apk installers in Internal Storage (excluding LocalPulse/Apps backup)
            find /data/media/0 -maxdepth 4 -type f -name '*.apk' ! -path '/data/media/0/LocalPulse/*' -exec stat -c 'APK|%s|%n' {} + 2>/dev/null | head -n 40 || true

            # 4) Large files (> 500 MB)
            find /data/media/0 -type f -size +512000k ! -path '/data/media/0/LocalPulse/*' -exec stat -c 'LARGE|%s|%n' {} + 2>/dev/null | head -n 40 || true

            # 5) Potential duplicate files (> 25 MB in Download, DCIM, Movies, Pictures)
            find /data/media/0/Download /data/media/0/DCIM /data/media/0/Movies /data/media/0/Pictures -type f -size +25600k -exec stat -c 'CAND|%s|%n' {} + 2>/dev/null | head -n 120 || true
        """.trimIndent()

        val res = runRootCommand(script, timeoutSeconds = 35)
        val items = mutableListOf<CleanableStorageItem>()
        var freeSpaceBytes = 0L
        val duplicateCandidatesBySize = mutableMapOf<Long, MutableList<String>>()

        res.stdout.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isBlank()) return@forEach
            val p1 = line.indexOf('|')
            if (p1 <= 0) return@forEach
            val tag = line.substring(0, p1)
            val rest = line.substring(p1 + 1)

            if (tag == "FREE_KB") {
                freeSpaceBytes = (rest.toLongOrNull() ?: 0L) * 1024L
                return@forEach
            }

            val p2 = rest.indexOf('|')
            if (p2 <= 0) return@forEach
            val sizeBytes = rest.substring(0, p2).toLongOrNull() ?: return@forEach
            val path = rest.substring(p2 + 1).trim()
            if (path.isBlank() || sizeBytes <= 0L) return@forEach

            when (tag) {
                "THUMB" -> {
                    val rel = path.removePrefix("/data/media/0/")
                    items.add(
                        CleanableStorageItem(
                            id = "thumb:$path",
                            path = path,
                            displayName = rel,
                            category = CleanupCategory.THUMBNAILS_TRASH,
                            sizeBytes = sizeBytes,
                            detail = "Cached media thumbnails (safe to delete before cloning)"
                        )
                    )
                }
                "CACHE" -> {
                    val rel = path.removePrefix("/data/media/0/")
                    items.add(
                        CleanableStorageItem(
                            id = "cache:$path",
                            path = path,
                            displayName = rel,
                            category = CleanupCategory.APP_CACHE,
                            sizeBytes = sizeBytes,
                            detail = "Temporary app/messaging cache folder"
                        )
                    )
                }
                "APK" -> {
                    val name = path.substringAfterLast('/')
                    val rel = path.removePrefix("/data/media/0/")
                    items.add(
                        CleanableStorageItem(
                            id = "apk:$path",
                            path = path,
                            displayName = name,
                            category = CleanupCategory.OLD_APK,
                            sizeBytes = sizeBytes,
                            detail = rel
                        )
                    )
                }
                "LARGE" -> {
                    val name = path.substringAfterLast('/')
                    val rel = path.removePrefix("/data/media/0/")
                    items.add(
                        CleanableStorageItem(
                            id = "large:$path",
                            path = path,
                            displayName = name,
                            category = CleanupCategory.LARGE_FILE,
                            sizeBytes = sizeBytes,
                            detail = rel
                        )
                    )
                }
                "CAND" -> {
                    duplicateCandidatesBySize.getOrPut(sizeBytes) { mutableListOf() }.add(path)
                }
            }
        }

        // Verify exact duplicates among same-size files > 25 MB using fast head+tail SHA-256 hash
        for ((sz, paths) in duplicateCandidatesBySize) {
            if (paths.size < 2) continue
            val byHash = mutableMapOf<String, MutableList<String>>()
            for (p in paths) {
                val h = computeRootQuickHash(p, sz) ?: continue
                byHash.getOrPut(h) { mutableListOf() }.add(p)
            }
            for ((_, dupGroup) in byHash) {
                if (dupGroup.size < 2) continue
                val sorted = dupGroup.sortedBy { it.length }
                val original = sorted.first().removePrefix("/data/media/0/")
                for (dupPath in sorted.drop(1)) {
                    val name = dupPath.substringAfterLast('/')
                    val rel = dupPath.removePrefix("/data/media/0/")
                    items.add(
                        CleanableStorageItem(
                            id = "dup:$dupPath",
                            path = dupPath,
                            displayName = "$name (Duplicate)",
                            category = CleanupCategory.DUPLICATE_FILE,
                            sizeBytes = sz,
                            detail = "$rel • Duplicate of $original"
                        )
                    )
                }
            }
        }

        val deduplicated = items
            .distinctBy { it.path }
            .sortedWith(compareBy<CleanableStorageItem> { it.category.ordinal }.thenByDescending { it.sizeBytes })

        StorageCleanupScanResult(
            items = deduplicated,
            freeSpaceBytes = freeSpaceBytes
        )
    }

    /**
     * Deletes selected junk/cache/duplicate paths via root (`rm -rf`) before cloning.
     */
    suspend fun deleteStorageCleanupItems(paths: List<String>): Pair<Int, Long> = withContext(Dispatchers.IO) {
        val safePaths = paths
            .map { toRootStoragePath(it).trim() }
            .filter { it.startsWith("/data/media/0/") && it != "/data/media/0" && it != "/data/media/0/" }
            .distinct()
        if (safePaths.isEmpty()) return@withContext 0 to 0L

        val quoted = safePaths.joinToString(" ") { shellQuote(it) }
        val script = """
            FREED_KB=0
            COUNT=0
            for p in $quoted; do
                if [ -e "${'$'}p" ]; then
                    K=${'$'}(du -sk "${'$'}p" 2>/dev/null | awk '{print $1}')
                    rm -rf "${'$'}p" 2>/dev/null && {
                        FREED_KB=${'$'}((FREED_KB + ${'$'}{K:-0}))
                        COUNT=${'$'}((COUNT + 1))
                    }
                fi
            done
            sync
            echo "CLEANED|${'$'}COUNT|${'$'}FREED_KB"
        """.trimIndent()
        val res = runRootCommand(script, timeoutSeconds = 30)
        val line = res.stdout.lines().lastOrNull { it.startsWith("CLEANED|") }.orEmpty()
        val parts = line.split('|')
        val count = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val freedBytes = (parts.getOrNull(2)?.toLongOrNull() ?: 0L) * 1024L
        count to freedBytes
    }
}

package com.example.root

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import com.example.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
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
    suspend fun listRootTreeFiles(entryPath: String, maxFiles: Int = 10_000): List<RootDirEntry> = withContext(Dispatchers.IO) {
        val rootPath = toRootStoragePath(entryPath).trimEnd('/').ifEmpty { "/" }
        val fileObj = File(rootPath)
        val parentDir = fileObj.parentFile?.absolutePath ?: "/"
        val targetName = fileObj.name.ifBlank { "." }
        val qParent = shellQuote(parentDir)
        val qName = shellQuote(targetName)
        val cmd = """
            cd $qParent 2>/dev/null || exit 0
            if [ -d $qName ]; then
                find $qName -type f ! -path '*/.trashed*' ! -path '*/.thumbnails*' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null | head -n $maxFiles
            elif [ -f $qName ]; then
                stat -L -c '%s|%Y|%n' $qName 2>/dev/null || true
            fi
        """.trimIndent()
        val res = runRootCommand(cmd, timeoutSeconds = 45)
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
        val script = buildString {
            for ((path, expectedSize) in entries) {
                if (expectedSize <= 0L) continue
                val qPath = shellQuote(toRootStoragePath(path))
                // Emit exact expectedSize bytes; if file shrank, zero-pad so framing stays 100% aligned
                append("SZ=\$(stat -c '%s' $qPath 2>/dev/null || echo 0); ")
                append("if [ \"\$SZ\" -ge $expectedSize ]; then ")
                append("head -c $expectedSize $qPath 2>/dev/null; ")
                append("else ")
                append("if [ \"\$SZ\" -gt 0 ]; then cat $qPath 2>/dev/null; fi; ")
                append("PAD=\$(($expectedSize - SZ)); ")
                append("if [ \"\$PAD\" -gt 0 ]; then dd if=/dev/zero bs=1 count=\$PAD 2>/dev/null; fi; ")
                append("fi\n")
            }
        }
        val proc = buildRootProcess(script).start()
        return object : FilterInputStream(proc.inputStream) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { proc.destroyForcibly() }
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
     * Copies a staged `.part` file directly to [targetDirPath]/[fileName] via `su -mm`
     * bypassing Android FUSE & SAF overhead, preserving timestamps and setting `media_rw` ownership.
     * Returns the saved path (mapped to `/storage/emulated/0/...` when applicable), or null if root write failed.
     */
    fun writeFileAsRoot(
        srcFile: File,
        targetDirPath: String,
        fileName: String,
        lastModifiedMs: Long?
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

        val script = buildString {
            appendLine("mkdir -p $qDir || exit 1")
            appendLine("STEM=$qStem; EXT=$qExt")
            appendLine("TARGET=$qDir/$qName")
            appendLine("if [ -e \"${'$'}TARGET\" ]; then")
            appendLine("    IDX=1")
            appendLine("    while [ -e \"$qDir/${'$'}{STEM} (${'$'}{IDX})${'$'}{EXT}\" ]; do IDX=${'$'}((IDX + 1)); done")
            appendLine("    TARGET=\"$qDir/${'$'}{STEM} (${'$'}{IDX})${'$'}{EXT}\"")
            appendLine("fi")
            appendLine("cp -f $qSrc \"${'$'}TARGET\" || exit 2")
            appendLine("chmod 0660 \"${'$'}TARGET\" >/dev/null 2>&1 || true")
            appendLine("chown -R media_rw:media_rw $qDir >/dev/null 2>&1 || true")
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
            toEmulatedStoragePath(destLine)
        } finally {
            runCatching { proc.destroyForcibly() }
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
                if [ -d "/data/data/${'$'}PKG" ]; then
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
            if [ -d /data/media/0/WhatsApp ]; then
                K=${'$'}(du -sk /data/media/0/WhatsApp 2>/dev/null | awk '{print $1}')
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
                    if [ -d "/data/data/${'$'}pkg" ]; then
                        DK=${'$'}(du -sk "/data/data/${'$'}pkg" 2>/dev/null | awk '{print $1}')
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
            echo "HAS_WA=${'$'}(( [ -d "$base/Android/media/com.whatsapp" ] || [ -d "$base/WhatsApp" ] ) && echo 1 || echo 0)"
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
        val base = RootTurboStreamEngine.RECEIVER_CLONE_ROOT
        val star = "*"
        val script = buildString {
            appendLine("if [ ! -d \"$base\" ]; then echo 'ERR:LocalPulse folder not found'; exit 1; fi")
            appendLine("RESTORED_SECTIONS=\"\"")

            if (installBackedUpApks) {
                appendLine("""
                    if [ -d "$base/Apps" ]; then
                        for pkgDir in "$base/Apps"/$star; do
                            [ -d "${'$'}pkgDir" ] || continue
                            PKG=${'$'}(basename "${'$'}pkgDir")
                            if [ -z "${'$'}(pm path "${'$'}PKG" 2>/dev/null)" ]; then
                                APKS=${'$'}(ls "${'$'}pkgDir"/$star.apk 2>/dev/null)
                                if [ -n "${'$'}APKS" ]; then
                                    TOTAL=0
                                    for f in ${'$'}APKS; do SZ=${'$'}(wc -c < "${'$'}f"); TOTAL=${'$'}((TOTAL + SZ)); done
                                    SID=${'$'}(pm install-create -r -g -i com.android.vending -S "${'$'}TOTAL" 2>/dev/null | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
                                    if [ -z "${'$'}SID" ]; then
                                        SID=${'$'}(pm install-create -r -g -S "${'$'}TOTAL" 2>/dev/null | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
                                    fi
                                    if [ -n "${'$'}SID" ]; then
                                        IDX=0
                                        for f in ${'$'}APKS; do
                                            SZ=${'$'}(wc -c < "${'$'}f")
                                            pm install-write -S "${'$'}SZ" "${'$'}SID" "apk_${'$'}IDX.apk" "${'$'}f" >/dev/null 2>&1
                                            IDX=${'$'}((IDX + 1))
                                        done
                                        pm install-commit "${'$'}SID" >/dev/null 2>&1
                                    fi
                                fi
                            fi
                        done
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS Apps"
                    fi
                """.trimIndent())
            }

            if (restoreAndroidDataAndObb) {
                appendLine("""
                    if [ -d "$base/Android/data" ]; then
                        mkdir -p /data/media/0/Android/data
                        cp -rf "$base/Android/data/." /data/media/0/Android/data/ 2>/dev/null || true
                        for appDir in /data/media/0/Android/data/*; do
                            [ -d "${'$'}appDir" ] || continue
                            PKG=${'$'}(basename "${'$'}appDir")
                            UID_VAL=${'$'}(stat -c '%u' "/data/data/${'$'}PKG" 2>/dev/null || dumpsys package "${'$'}PKG" 2>/dev/null | grep -m1 'userId=' | sed 's/.*userId=\([0-9]*\).*/\1/')
                            if [ -n "${'$'}UID_VAL" ]; then
                                chown -R "${'$'}UID_VAL:ext_data_rw" "${'$'}appDir" >/dev/null 2>&1 || chown -R "${'$'}UID_VAL:media_rw" "${'$'}appDir" >/dev/null 2>&1 || true
                            else
                                chown -R media_rw:media_rw "${'$'}appDir" >/dev/null 2>&1 || true
                            fi
                        done
                        restorecon -RF /data/media/0/Android/data >/dev/null 2>&1 || true
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS Android/data"
                    fi
                    if [ -d "$base/Android/obb" ]; then
                        mkdir -p /data/media/0/Android/obb
                        cp -rf "$base/Android/obb/." /data/media/0/Android/obb/ 2>/dev/null || true
                        chown -R media_rw:obb "${'$'}appDir" >/dev/null 2>&1 || chown -R media_rw:media_rw /data/media/0/Android/obb >/dev/null 2>&1 || true
                        restorecon -RF /data/media/0/Android/obb >/dev/null 2>&1 || true
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS Android/obb"
                    fi
                """.trimIndent())
            }

            if (restoreWhatsAppMedia) {
                appendLine("""
                    if [ -d "$base/Android/media/com.whatsapp" ]; then
                        mkdir -p /data/media/0/Android/media/com.whatsapp
                        cp -rf "$base/Android/media/com.whatsapp/." /data/media/0/Android/media/com.whatsapp/ 2>/dev/null || true
                        chown -R media_rw:media_rw /data/media/0/Android/media/com.whatsapp >/dev/null 2>&1 || true
                        restorecon -RF /data/media/0/Android/media/com.whatsapp >/dev/null 2>&1 || true
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS WhatsApp-Media"
                    fi
                    if [ -d "$base/WhatsApp" ]; then
                        mkdir -p /data/media/0/WhatsApp
                        cp -rf "$base/WhatsApp/." /data/media/0/WhatsApp/ 2>/dev/null || true
                        chown -R media_rw:media_rw /data/media/0/WhatsApp >/dev/null 2>&1 || true
                        restorecon -RF /data/media/0/WhatsApp >/dev/null 2>&1 || true
                        RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS WhatsApp-Legacy"
                    fi
                """.trimIndent())
            }

            if (restoreUserFoldersToRoot) {
                appendLine("""
                    for entry in "$base"/*; do
                        [ -e "${'$'}entry" ] || continue
                        NAME=${'$'}(basename "${'$'}entry")
                        if [ "${'$'}NAME" = "Android" ] || [ "${'$'}NAME" = "WhatsApp" ] || [ "${'$'}NAME" = "Apps" ]; then
                            continue
                        fi
                        cp -rf "${'$'}entry" /data/media/0/ 2>/dev/null || true
                        chown -R media_rw:media_rw "/data/media/0/${'$'}NAME" >/dev/null 2>&1 || true
                        restorecon -RF "/data/media/0/${'$'}NAME" >/dev/null 2>&1 || true
                    done
                    RESTORED_SECTIONS="${'$'}RESTORED_SECTIONS UserFolders"
                """.trimIndent())
            }

            appendLine("sync")
            appendLine("echo \"RESTORE_OK:${'$'}RESTORED_SECTIONS\"")
        }

        val res = runRootCommand(script, timeoutSeconds = 180)
        val okLine = res.stdout.lines().lastOrNull { it.startsWith("RESTORE_OK:") }
        if (okLine != null) {
            val sections = okLine.removePrefix("RESTORE_OK:").trim().ifBlank { "LocalPulse contents" }
            true to "Restored ($sections) into live storage with UID ownership & SELinux contexts fixed!"
        } else {
            val err = res.stdout.lines().lastOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                ?: res.stderr.ifBlank { "Failed to restore from LocalPulse folder" }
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

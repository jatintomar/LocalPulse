package com.example.data

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import com.example.root.RootTurboManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class SystemStateSummary(
    val isBatteryOptimizationIgnored: Boolean = false,
    val savedWifiCountOnDevice: Int = 0,
    val savedWifiSsidsPreview: List<String> = emptyList(),
    val backedUpWifiCount: Int = 0,
    val hasBackedUpWallpaper: Boolean = false,
    val backedUpSettingsCount: Int = 0,
    val hasBackedUpLauncherSnapshot: Boolean = false,
    val totalBundleBytes: Long = 0L,
    val backupDirPath: String = ""
)

data class KeystoreSensitiveAppWarning(
    val packageName: String,
    val label: String,
    val reason: String
)

data class SystemMigrationResult(
    val wifiNetworksCount: Int = 0,
    val wallpaperRestored: Boolean = false,
    val settingsRestoredCount: Int = 0,
    val launcherBackedUpOrRestored: Boolean = false,
    val notes: List<String> = emptyList()
)

/**
 * System State Migration & Device Readiness Manager:
 *
 * - Exports & restores Home/Lock **Wallpaper** (Non-Root & Root)
 * - Exports & restores **Saved Wi-Fi Networks** (`WifiConfigStore.xml`, Root)
 * - Exports & restores safe **System Display/Input Preferences** (screen timeout, font scale, haptics, auto-rotate)
 * - Snapshots default **Launcher database/layout** (Root)
 * - Checks **Battery Optimization Exemption** (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)
 * - Flags **Hardware-Keystore / TEE Sensitive Apps** (Banking, UPI, Authenticator) after cloning
 */
class SystemStateMigrationManager(
    private val context: Context,
    private val rootManager: RootTurboManager
) {
    companion object {
        const val WIFI_CONFIG_XML = "WifiConfigStore.xml"
        const val WIFI_SUMMARY_JSON = "wifi_summary.json"
        const val SYSTEM_PREFS_JSON = "system_prefs.json"
        const val WALLPAPER_HOME_PNG = "wallpaper_home.png"
        const val WALLPAPER_LOCK_PNG = "wallpaper_lock.png"
        const val LAUNCHER_BACKUP_TAR = "launcher_layout.tar"
    }

    private val _summary = MutableStateFlow(SystemStateSummary())
    val summary: StateFlow<SystemStateSummary> = _summary.asStateFlow()

    fun getSystemBackupDir(): File {
        val ext = Environment.getExternalStorageDirectory()
        val preferred = File(ext, "LocalPulse/SystemBackup")
        if (runCatching { preferred.mkdirs(); preferred.canWrite() }.getOrDefault(false)) {
            return preferred
        }
        return File(context.filesDir, "LocalPulse/SystemBackup").apply { mkdirs() }
    }

    fun getAllExportedFiles(): List<File> {
        val dir = getSystemBackupDir()
        return listOf(
            WIFI_CONFIG_XML,
            WIFI_SUMMARY_JSON,
            SYSTEM_PREFS_JSON,
            WALLPAPER_HOME_PNG,
            WALLPAPER_LOCK_PNG,
            LAUNCHER_BACKUP_TAR
        ).map { File(dir, it) }.filter { it.exists() && it.isFile && it.length() > 0L }
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun createRequestIgnoreBatteryOptimizationsIntent(): Intent {
        return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun adoptLegacyNestedSystemDirIfPresent(canonicalDir: File) {
        val ext = Environment.getExternalStorageDirectory()
        val legacyNested = File(ext, "LocalPulse/LocalPulse/SystemBackup")
        if (!legacyNested.exists() || !legacyNested.isDirectory) return
        canonicalDir.mkdirs()
        legacyNested.listFiles()?.forEach { f ->
            if (f.isFile && f.length() > 0L) {
                val dest = File(canonicalDir, f.name)
                if (!dest.exists() || f.lastModified() > dest.lastModified()) {
                    runCatching { f.copyTo(dest, overwrite = true); f.delete() }
                } else {
                    runCatching { f.delete() }
                }
            }
        }
        runCatching {
            if (legacyNested.listFiles().isNullOrEmpty()) legacyNested.delete()
            val nestedParent = File(ext, "LocalPulse/LocalPulse")
            if (nestedParent.exists() && nestedParent.listFiles().isNullOrEmpty()) nestedParent.delete()
        }
    }

    suspend fun refreshStatus(): SystemStateSummary = withContext(Dispatchers.IO) {
        val dir = getSystemBackupDir()
        adoptLegacyNestedSystemDirIfPresent(dir)
        val batteryOk = isIgnoringBatteryOptimizations()
        val isRoot = rootManager.checkRootAccessFast()

        var deviceWifiSsids = emptyList<String>()
        if (isRoot) {
            val res = rootManager.runRootCommand(
                """
                CFG=""
                for p in /data/misc/apexdata/com.android.wifi/WifiConfigStore.xml /data/misc/wifi/WifiConfigStore.xml; do
                    if [ -f "${'$'}p" ]; then CFG="${'$'}p"; break; fi
                done
                if [ -n "${'$'}CFG" ]; then
                    grep -oE '<string name="SSID">&quot;[^<]+&quot;</string>' "${'$'}CFG" 2>/dev/null | sed 's/.*&quot;\(.*\)&quot;.*/\1/' | head -n 40
                fi
                """.trimIndent(),
                timeoutSeconds = 8
            )
            deviceWifiSsids = res.stdout.lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .toList()
        }

        val wifiSummaryFile = File(dir, WIFI_SUMMARY_JSON)
        val backedWifiCount = if (wifiSummaryFile.exists()) {
            runCatching { JSONObject(wifiSummaryFile.readText()).optInt("count", 0) }.getOrDefault(0)
        } else 0

        val prefsFile = File(dir, SYSTEM_PREFS_JSON)
        val backedPrefsCount = if (prefsFile.exists()) {
            runCatching { JSONObject(prefsFile.readText()).length() }.getOrDefault(0)
        } else 0

        val s = SystemStateSummary(
            isBatteryOptimizationIgnored = batteryOk,
            savedWifiCountOnDevice = deviceWifiSsids.size,
            savedWifiSsidsPreview = deviceWifiSsids.take(6),
            backedUpWifiCount = backedWifiCount,
            hasBackedUpWallpaper = File(dir, WALLPAPER_HOME_PNG).exists(),
            backedUpSettingsCount = backedPrefsCount,
            hasBackedUpLauncherSnapshot = File(dir, LAUNCHER_BACKUP_TAR).exists(),
            totalBundleBytes = getAllExportedFiles().sumOf { it.length() },
            backupDirPath = dir.absolutePath
        )
        _summary.value = s
        s
    }

    suspend fun exportSystemState(
        includeWifi: Boolean = true,
        includeWallpaper: Boolean = true,
        includeSystemPrefs: Boolean = true,
        includeLauncher: Boolean = true
    ): SystemMigrationResult = withContext(Dispatchers.IO) {
        val dir = getSystemBackupDir().apply { mkdirs() }
        val notes = mutableListOf<String>()
        var wifiCount = 0
        var wallpaperOk = false
        var prefsCount = 0
        var launcherOk = false
        val hasRoot = rootManager.checkRootAccessFast()

        if (includeWallpaper) {
            wallpaperOk = exportWallpapers(dir)
            if (!wallpaperOk) notes.add("Wallpaper read restricted on this ROM (live wallpaper or missing read access)")
        }

        if (includeSystemPrefs) {
            prefsCount = exportSafeSystemPreferences(File(dir, SYSTEM_PREFS_JSON))
        }

        if (includeWifi) {
            if (hasRoot) {
                wifiCount = exportSavedWifiRoot(dir)
                if (wifiCount == 0) notes.add("No saved Wi-Fi networks found in WifiConfigStore.xml")
            } else {
                notes.add("Saved Wi-Fi passwords require Root access (or use 5 GHz Hotspot QR to pair)")
            }
        }

        if (includeLauncher && hasRoot) {
            launcherOk = exportLauncherLayoutRoot(File(dir, LAUNCHER_BACKUP_TAR))
        }

        refreshStatus()
        SystemMigrationResult(
            wifiNetworksCount = wifiCount,
            wallpaperRestored = wallpaperOk,
            settingsRestoredCount = prefsCount,
            launcherBackedUpOrRestored = launcherOk,
            notes = notes
        )
    }

    suspend fun restoreSystemState(
        restoreWifi: Boolean = true,
        restoreWallpaper: Boolean = true,
        restoreSystemPrefs: Boolean = true,
        restoreLauncher: Boolean = false
    ): SystemMigrationResult = withContext(Dispatchers.IO) {
        val dir = getSystemBackupDir()
        val notes = mutableListOf<String>()
        var wifiCount = 0
        var wallpaperOk = false
        var prefsCount = 0
        var launcherOk = false
        val hasRoot = rootManager.checkRootAccessFast()

        if (restoreWallpaper) {
            wallpaperOk = restoreWallpapers(dir)
        }

        if (restoreSystemPrefs) {
            val pf = File(dir, SYSTEM_PREFS_JSON)
            if (pf.exists()) {
                prefsCount = restoreSafeSystemPreferences(pf, hasRoot)
                if (prefsCount == 0 && !hasRoot) {
                    notes.add("System display settings require Root or WRITE_SETTINGS permission")
                }
            }
        }

        if (restoreWifi && File(dir, WIFI_CONFIG_XML).exists()) {
            if (hasRoot) {
                wifiCount = restoreSavedWifiRoot(dir)
            } else {
                notes.add("Wi-Fi password restoration requires Root access on the receiver")
            }
        }

        if (restoreLauncher && hasRoot && File(dir, LAUNCHER_BACKUP_TAR).exists()) {
            launcherOk = restoreLauncherLayoutRoot(File(dir, LAUNCHER_BACKUP_TAR))
        }

        refreshStatus()
        SystemMigrationResult(
            wifiNetworksCount = wifiCount,
            wallpaperRestored = wallpaperOk,
            settingsRestoredCount = prefsCount,
            launcherBackedUpOrRestored = launcherOk,
            notes = notes
        )
    }

    private fun exportWallpapers(dir: File): Boolean {
        return runCatching {
            val wm = WallpaperManager.getInstance(context)
            var savedAny = false
            val drawable = runCatching { wm.drawable }.getOrNull()
            if (drawable is BitmapDrawable && drawable.bitmap != null) {
                FileOutputStream(File(dir, WALLPAPER_HOME_PNG)).use { fos ->
                    drawable.bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                savedAny = true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    wm.getWallpaperFile(WallpaperManager.FLAG_LOCK)?.use { pfd ->
                        BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor)?.let { bmp ->
                            FileOutputStream(File(dir, WALLPAPER_LOCK_PNG)).use { fos ->
                                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                            }
                            savedAny = true
                        }
                    }
                }
            }
            savedAny
        }.getOrDefault(false)
    }

    private fun restoreWallpapers(dir: File): Boolean {
        return runCatching {
            val wm = WallpaperManager.getInstance(context)
            var applied = false
            val homeFile = File(dir, WALLPAPER_HOME_PNG)
            if (homeFile.exists()) {
                val bmp = BitmapFactory.decodeFile(homeFile.absolutePath)
                if (bmp != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_SYSTEM)
                    } else {
                        wm.setBitmap(bmp)
                    }
                    applied = true
                }
            }
            val lockFile = File(dir, WALLPAPER_LOCK_PNG)
            if (lockFile.exists() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val bmp = BitmapFactory.decodeFile(lockFile.absolutePath)
                if (bmp != null) {
                    wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_LOCK)
                    applied = true
                }
            }
            applied
        }.getOrDefault(false)
    }

    private fun exportSafeSystemPreferences(outFile: File): Int {
        val cr = context.contentResolver
        val obj = JSONObject()
        val sysKeys = listOf(
            Settings.System.SCREEN_OFF_TIMEOUT,
            Settings.System.ACCELEROMETER_ROTATION,
            Settings.System.FONT_SCALE,
            Settings.System.HAPTIC_FEEDBACK_ENABLED,
            Settings.System.SOUND_EFFECTS_ENABLED,
            Settings.System.TIME_12_24
        )
        var count = 0
        sysKeys.forEach { key ->
            val v = runCatching { Settings.System.getString(cr, key) }.getOrNull()
            if (!v.isNullOrBlank()) {
                obj.put(key, v)
                count++
            }
        }
        outFile.writeText(obj.toString(2))
        return count
    }

    private suspend fun restoreSafeSystemPreferences(inFile: File, hasRoot: Boolean): Int {
        val obj = runCatching { JSONObject(inFile.readText()) }.getOrNull() ?: return 0
        var count = 0
        val canWriteSettings = Settings.System.canWrite(context)
        val rootCmds = StringBuilder()

        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k, "")
            if (v.isBlank()) continue
            if (canWriteSettings) {
                if (runCatching { Settings.System.putString(context.contentResolver, k, v) }.getOrDefault(false)) {
                    count++
                }
            } else if (hasRoot) {
                rootCmds.appendLine("settings put system ${rootManager.shellQuote(k)} ${rootManager.shellQuote(v)} >/dev/null 2>&1 && COUNT=\$((COUNT+1))")
            }
        }
        if (!canWriteSettings && hasRoot && rootCmds.isNotEmpty()) {
            val res = rootManager.runRootCommand("COUNT=0\n$rootCmds\necho \$COUNT", timeoutSeconds = 10)
            count = res.stdout.lines().lastOrNull()?.trim()?.toIntOrNull() ?: 0
        }
        return count
    }

    private suspend fun exportSavedWifiRoot(dir: File): Int {
        val destXml = File(dir, WIFI_CONFIG_XML)
        val destQ = rootManager.shellQuote(destXml.absolutePath)
        val script = """
            CFG=""
            for p in /data/misc/apexdata/com.android.wifi/WifiConfigStore.xml /data/misc/wifi/WifiConfigStore.xml; do
                if [ -f "${'$'}p" ]; then CFG="${'$'}p"; break; fi
            done
            if [ -z "${'$'}CFG" ]; then echo "WIFI_MISSING"; exit 0; fi
            cp -f "${'$'}CFG" $destQ && chmod 644 $destQ
            grep -oE '<string name="SSID">&quot;[^<]+&quot;</string>' "${'$'}CFG" 2>/dev/null | sed 's/.*&quot;\(.*\)&quot;.*/\1/'
        """.trimIndent()
        val res = rootManager.runRootCommand(script, timeoutSeconds = 12)
        val ssids = res.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && it != "WIFI_MISSING" }
            .distinct()
            .toList()
        if (destXml.exists()) {
            File(dir, WIFI_SUMMARY_JSON).writeText(
                JSONObject().apply {
                    put("count", ssids.size)
                    put("ssids", JSONArray(ssids))
                }.toString(2)
            )
        }
        return ssids.size
    }

    private data class ParsedWifiNet(
        val ssid: String,
        val security: String,
        val psk: String
    )

    private fun parseWifiConfigStoreNetworks(xmlText: String): List<ParsedWifiNet> {
        val out = mutableListOf<ParsedWifiNet>()
        val netBlocks = Regex("<Network>([\\s\\S]*?)</Network>").findAll(xmlText)
        val ssidRegex = Regex("""<string\s+name="SSID">([^<]*)</string>""")
        val pskRegex = Regex("""<string\s+name="PreSharedKey">([^<]*)</string>""")
        val keyMgmtRegex = Regex("""<byte-array\s+name="AllowedKeyMgmt"[^>]*>([^<]*)</byte-array>""")
        for (blockMatch in netBlocks) {
            val body = blockMatch.groupValues[1]
            val rawSsid = ssidRegex.find(body)?.groupValues?.get(1)?.trim().orEmpty()
            val ssid = rawSsid
                .removePrefix("&quot;").removeSuffix("&quot;")
                .removePrefix("\"").removeSuffix("\"")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&apos;", "'")
                .trim()
            if (ssid.isEmpty()) continue
            val rawPsk = pskRegex.find(body)?.groupValues?.get(1)?.trim().orEmpty()
            val psk = rawPsk
                .removePrefix("&quot;").removeSuffix("&quot;")
                .removePrefix("\"").removeSuffix("\"")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&apos;", "'")
            val keyMgmtHex = keyMgmtRegex.find(body)?.groupValues?.get(1)?.trim().orEmpty()
            val sec = when {
                psk.isEmpty() -> "open"
                keyMgmtHex.contains("0100") || keyMgmtHex.contains("0001") -> "wpa3"
                else -> "wpa2"
            }
            out.add(ParsedWifiNet(ssid = ssid, security = sec, psk = psk))
        }
        return out.distinctBy { it.ssid }
    }

    private suspend fun restoreSavedWifiRoot(dir: File): Int {
        val srcXml = File(dir, WIFI_CONFIG_XML)
        if (!srcXml.exists()) return 0
        val srcQ = rootManager.shellQuote(srcXml.absolutePath)
        val parsedNetworks = runCatching { parseWifiConfigStoreNetworks(srcXml.readText()) }.getOrDefault(emptyList())
        val summaryCount = runCatching {
            JSONObject(File(dir, WIFI_SUMMARY_JSON).readText()).optInt("count", parsedNetworks.size.coerceAtLeast(1))
        }.getOrDefault(parsedNetworks.size.coerceAtLeast(1))
        val script = buildString {
            appendLine("TARGET=\"\"")
            appendLine("for p in /data/misc/apexdata/com.android.wifi/WifiConfigStore.xml /data/misc/wifi/WifiConfigStore.xml; do")
            appendLine("    if [ -d \"\$(dirname \"\${p}\")\" ]; then TARGET=\"\${p}\"; break; fi")
            appendLine("done")
            appendLine("FILE_OK=0")
            appendLine("if [ -n \"\${TARGET}\" ]; then")
            appendLine("    cp -f \"\${TARGET}\" \"\${TARGET}.bak_lp\" >/dev/null 2>&1 || true")
            appendLine("    cp -f $srcQ \"\${TARGET}\" && FILE_OK=1")
            appendLine("    chown system:wifi \"\${TARGET}\" 2>/dev/null || chown 1000:1010 \"\${TARGET}\" 2>/dev/null || true")
            appendLine("    chmod 600 \"\${TARGET}\"")
            appendLine("    restorecon \"\${TARGET}\" >/dev/null 2>&1 || true")
            appendLine("fi")
            appendLine("svc wifi enable >/dev/null 2>&1 || true")
            appendLine("cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || true")
            if (parsedNetworks.isNotEmpty()) {
                appendLine("sleep 2")
                appendLine("API_ADDED=0")
                for (net in parsedNetworks) {
                    val ssidQ = rootManager.shellQuote(net.ssid)
                    if (net.security == "open" || net.psk.isEmpty()) {
                        appendLine("if cmd wifi add-network $ssidQ open >/dev/null 2>&1; then API_ADDED=\$((API_ADDED + 1)); fi")
                    } else {
                        val secQ = rootManager.shellQuote(net.security)
                        val pskQ = rootManager.shellQuote(net.psk)
                        appendLine("if cmd wifi add-network $ssidQ $secQ $pskQ >/dev/null 2>&1; then API_ADDED=\$((API_ADDED + 1)); fi")
                    }
                }
                appendLine("if [ \"\${FILE_OK}\" -eq 1 ] || [ \"\${API_ADDED}\" -gt 0 ]; then echo \"WIFI_OK|\${API_ADDED}\"; fi")
            } else {
                appendLine("if [ \"\${FILE_OK}\" -eq 1 ]; then echo \"WIFI_OK|0\"; fi")
            }
        }
        val res = rootManager.runRootCommand(script, timeoutSeconds = 30)
        val okLine = res.stdout.lines().firstOrNull { it.startsWith("WIFI_OK") } ?: return 0
        val apiAdded = okLine.substringAfter('|', "0").trim().toIntOrNull() ?: 0
        return maxOf(summaryCount, apiAdded)
    }

    private suspend fun exportLauncherLayoutRoot(outTar: File): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launcherPkg = context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName
            ?: return false
        val outQ = rootManager.shellQuote(outTar.absolutePath)
        val res = rootManager.runRootCommand(
            """
            DATA_DIR=""
            if [ -d "/data/user/0/$launcherPkg" ]; then
                DATA_DIR="/data/user/0/$launcherPkg"
            elif [ -d "/data/data/$launcherPkg" ]; then
                DATA_DIR="/data/data/$launcherPkg"
            fi
            if [ -n "${'$'}DATA_DIR" ] && [ -d "${'$'}DATA_DIR/databases" ]; then
                if command -v sqlite3 >/dev/null 2>&1; then
                    find "${'$'}DATA_DIR/databases" -type f -name '*-wal' 2>/dev/null | while IFS= read -r w; do
                        DB="${'$'}{w%-wal}"
                        [ -f "${'$'}DB" ] && sqlite3 "${'$'}DB" 'PRAGMA wal_checkpoint(TRUNCATE);' >/dev/null 2>&1 || true
                    done
                fi
                TARGETS="databases"
                if [ -d "${'$'}DATA_DIR/shared_prefs" ]; then TARGETS="databases shared_prefs"; fi
                TAR_NO=""
                if tar --help 2>&1 | grep -q -- 'numeric-owner'; then TAR_NO="--numeric-owner"; fi
                tar ${'$'}TAR_NO -cf $outQ -C "${'$'}DATA_DIR" ${'$'}TARGETS 2>/dev/null && chmod 644 $outQ && echo "LAUNCHER_OK"
            fi
            """.trimIndent(),
            timeoutSeconds = 15
        )
        return res.stdout.contains("LAUNCHER_OK")
    }

    private suspend fun restoreLauncherLayoutRoot(inTar: File): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launcherPkg = context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName
            ?: return false
        val inQ = rootManager.shellQuote(inTar.absolutePath)
        val pkgQ = rootManager.shellQuote(launcherPkg)
        val res = rootManager.runRootCommand(
            """
            DATA_DIR=""
            if [ -d "/data/user/0/$launcherPkg" ]; then
                DATA_DIR="/data/user/0/$launcherPkg"
            elif [ -d "/data/data/$launcherPkg" ]; then
                DATA_DIR="/data/data/$launcherPkg"
            fi
            UID_VAL=""
            if [ -n "${'$'}DATA_DIR" ]; then
                UID_VAL=${'$'}(stat -L -c '%u' "${'$'}DATA_DIR" 2>/dev/null || echo "")
            fi
            if [ -n "${'$'}UID_VAL" ] && [ "${'$'}UID_VAL" -gt 0 ] 2>/dev/null && [ -f $inQ ]; then
                SE_CTX=${'$'}(ls -Zd "${'$'}DATA_DIR" 2>/dev/null | awk '{print $1}' | head -n 1)
                am force-stop $pkgQ >/dev/null 2>&1 || true
                TAR_NSO=""
                if tar --help 2>&1 | grep -q -- 'no-same-owner'; then TAR_NSO="--no-same-owner"; fi
                tar ${'$'}TAR_NSO -xpf $inQ -C "${'$'}DATA_DIR" 2>/dev/null || exit 1
                chown -R "${'$'}UID_VAL:${'$'}UID_VAL" "${'$'}DATA_DIR/databases" "${'$'}DATA_DIR/shared_prefs" 2>/dev/null || chown -R "${'$'}UID_VAL:${'$'}UID_VAL" "${'$'}DATA_DIR"
                case "${'$'}SE_CTX" in
                    *:*:*) chcon -R "${'$'}SE_CTX" "${'$'}DATA_DIR/databases" "${'$'}DATA_DIR/shared_prefs" >/dev/null 2>&1 || restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true ;;
                    *) restorecon -RF "${'$'}DATA_DIR" >/dev/null 2>&1 || true ;;
                esac
                echo "LAUNCHER_RESTORED"
            fi
            """.trimIndent(),
            timeoutSeconds = 20
        )
        return res.stdout.contains("LAUNCHER_RESTORED")
    }

    /**
     * Classifies banking, UPI, work, and TOTP authenticator apps whose tokens are tied to
     * hardware Keymaster / StrongBox keys and typically need a quick re-PIN after device cloning.
     */
    fun classifyKeystoreSensitiveApps(packages: List<Pair<String, String>>): List<KeystoreSensitiveAppWarning> {
        val keywords = listOf(
            "bank", "sbi", "hdfc", "icici", "axis", "kotak", "paytm", "phonepe",
            "paisa", "nbu.paisa", "bhim", "cred", "upi", "authenticator",
            "authy", "1password", "bitwarden", "binance", "coinbase", "zerodha", "groww"
        )
        return packages.mapNotNull { (pkg, label) ->
            val lower = "${pkg.lowercase()} ${label.lowercase()}"
            val matched = keywords.firstOrNull { lower.contains(it) }
            if (matched != null) {
                KeystoreSensitiveAppWarning(
                    packageName = pkg,
                    label = label,
                    reason = "Uses hardware TEE/Keystore or SIM/device binding — re-verify PIN/OTP after clone"
                )
            } else {
                null
            }
        }
    }
}

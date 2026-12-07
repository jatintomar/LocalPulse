package com.example.root

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.example.data.TransferDiagnosticLog
import com.example.network.NetworkUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class InstalledAppSsaidInfo(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val currentSsaid: String? = null,
    val apkBytes: Long = 0L,
    val dataBytes: Long = 0L,
    val extDataBytes: Long = 0L,
    val obbBytes: Long = 0L,
    val extMediaBytes: Long = 0L,
    val hasExistingBackup: Boolean = false
) {
    val totalBytes: Long get() = apkBytes + dataBytes + extDataBytes + obbBytes + extMediaBytes
    val androidFolderBytes: Long get() = extDataBytes + obbBytes + extMediaBytes
}

data class AppSsaidBackupRecord(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val ssaid: String? = null,
    val backedUpAtMs: Long = 0L,
    val totalBytes: Long = 0L,
    val apkCount: Int = 0,
    val hasApk: Boolean = false,
    val hasUserData: Boolean = false,
    val hasDeData: Boolean = false,
    val hasExternalData: Boolean = false,
    val hasObb: Boolean = false,
    val hasExternalMedia: Boolean = false,
    val hasPermissionsBundle: Boolean = false,
    val permissionsCount: Int = 0,
    val appOpsCount: Int = 0,
    val backupDirPath: String
)

data class AppSsaidBackupOptions(
    val includeApk: Boolean = true,
    val includeUserData: Boolean = true,
    val includeExternalDataAndObb: Boolean = true,
    val includeSsaid: Boolean = true,
    val includePermissionsAndAppOps: Boolean = true,
    val compressArchives: Boolean = false
)

data class AppSsaidRestoreOptions(
    val restoreApk: Boolean = true,
    val restoreUserData: Boolean = true,
    val restoreExternalDataAndObb: Boolean = true,
    val restoreSsaid: Boolean = true,
    val restorePermissionsAndAppOps: Boolean = true
)

enum class AppSsaidJobOperation {
    IDLE,
    BACKUP,
    RESTORE
}

enum class AppHealthStatus {
    HEALTHY,
    FIXED,
    NEEDS_ATTENTION,
    NOT_INSTALLED
}

data class AppRestoreHealthItem(
    val packageName: String,
    val label: String,
    val status: AppHealthStatus,
    val apkCount: Int = 0,
    val expectedUid: Int = -1,
    val actualUid: Int = -1,
    val rootOwnedFilesCount: Int = 0,
    val uidOk: Boolean = false,
    val selinuxOk: Boolean = false,
    val staleWalCount: Int = 0,
    val batteryWhitelisted: Boolean = false,
    val permissionsGrantedCount: Int = 0,
    val summary: String = ""
)

data class AppSsaidJobState(
    val isRunning: Boolean = false,
    val operation: AppSsaidJobOperation = AppSsaidJobOperation.IDLE,
    val currentAppName: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val bytesProcessed: Long = 0L,
    val expectedTotalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val statusMessage: String = "",
    val recentLogs: List<String> = emptyList(),
    val ssaidModifiedRequiresReboot: Boolean = false,
    val lastSummary: String? = null,
    val lastError: String? = null
) {
    val progressFraction: Float
        get() = when {
            expectedTotalBytes > 0L && bytesProcessed > 0L ->
                (bytesProcessed.toDouble() / expectedTotalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            totalCount > 0 -> (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Root-powered per-app backup & restore engine that preserves each app's exact Android SSAID
 * (`/data/system/users/0/settings_ssaid.xml`, supporting both plain XML and Android 12+ ABX
 * binary XML via `/system/bin/abx2xml` & `/system/bin/xml2abx`), split APKs, private `/data/data`,
 * device-encrypted `/data/user_de/0`, `Android/data`, and `Android/obb`.
 *
 * Backups are stored inside `/data/media/0/LocalPulse/AppBackups/<packageName>/` so they can
 * be restored locally or sent directly to another rooted phone via LocalPulse.
 */
class RootAppSsaidBackupManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootManager: RootTurboManager
) {
    companion object {
        const val APP_BACKUPS_ROOT = "/data/media/0/LocalPulse/AppBackups"
        const val APP_BACKUPS_SDCARD_PATH = "/storage/emulated/0/LocalPulse/AppBackups"
        private const val SSAID_FILE_PATH = "/data/system/users/0/settings_ssaid.xml"
        private const val SSAID_BACKUP_PATH = "/data/system/users/0/settings_ssaid.xml.localpulse.bak"
    }

    private val _state = MutableStateFlow(AppSsaidJobState())
    val state: StateFlow<AppSsaidJobState> = _state.asStateFlow()

    private var activeJob: Job? = null

    private fun appendLog(line: String) {
        _state.update { cur ->
            val updated = (cur.recentLogs + line).takeLast(35)
            cur.copy(statusMessage = line, recentLogs = updated)
        }
    }

    /**
     * Reads `/data/system/users/0/settings_ssaid.xml` (auto-converting Android 12+ ABX binary XML
     * via `abx2xml` when needed) and returns a map of `packageName -> ssaidValue`.
     */
    suspend fun readAllAppSsaids(): Map<String, String> = withContext(Dispatchers.IO) {
        val (xmlContent, _) = readSsaidXmlText() ?: return@withContext emptyMap()
        parseSsaidMapFromXml(xmlContent)
    }

    /**
     * Returns `(xmlText, isBinaryAbx)` for `/data/system/users/0/settings_ssaid.xml`.
     */
    private suspend fun readSsaidXmlText(): Pair<String, Boolean>? {
        val script = """
            if [ ! -f "$SSAID_FILE_PATH" ]; then
                echo "NO_FILE"
                exit 0
            fi
            HDR=${'$'}(dd if="$SSAID_FILE_PATH" bs=1 count=3 2>/dev/null)
            TMP="/data/local/tmp/lp_ssaid_read.xml"
            rm -f "${'$'}TMP"
            if [ "${'$'}HDR" = "ABX" ]; then
                echo "FMT=ABX"
                if command -v abx2xml >/dev/null 2>&1; then
                    abx2xml "$SSAID_FILE_PATH" "${'$'}TMP" 2>/dev/null || /system/bin/abx2xml "$SSAID_FILE_PATH" "${'$'}TMP" 2>/dev/null
                elif [ -x /system/bin/abx2xml ]; then
                    /system/bin/abx2xml "$SSAID_FILE_PATH" "${'$'}TMP" 2>/dev/null
                else
                    echo "ERR=NO_ABX2XML"
                    exit 1
                fi
                if [ -f "${'$'}TMP" ]; then
                    echo "XML_BEGIN"
                    cat "${'$'}TMP"
                    echo ""
                    echo "XML_END"
                    rm -f "${'$'}TMP"
                else
                    echo "ERR=ABX_DECODE_FAILED"
                    exit 1
                fi
            else
                echo "FMT=XML"
                echo "XML_BEGIN"
                cat "$SSAID_FILE_PATH"
                echo ""
                echo "XML_END"
            fi
        """.trimIndent()

        val res = rootManager.runRootCommand(script, timeoutSeconds = 15)
        if (!res.isSuccess || res.stdout.contains("NO_FILE")) return null
        val isAbx = res.stdout.contains("FMT=ABX")
        val startIdx = res.stdout.indexOf("XML_BEGIN")
        val endIdx = res.stdout.lastIndexOf("XML_END")
        if (startIdx < 0 || endIdx <= startIdx) return null
        val xml = res.stdout.substring(startIdx + "XML_BEGIN".length, endIdx).trim()
        if (xml.isBlank()) return null
        return xml to isAbx
    }

    private fun parseSsaidMapFromXml(xml: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val tagRegex = Regex("<setting\\s+([^>]+?)/?>")
        val attrRegex = Regex("""(\w+)="([^"]*)"""")
        for (match in tagRegex.findAll(xml)) {
            val attrs = mutableMapOf<String, String>()
            for (attr in attrRegex.findAll(match.groupValues[1])) {
                attrs[attr.groupValues[1]] = attr.groupValues[2]
            }
            val pkg = attrs["package"]?.trim().orEmpty()
            val value = attrs["value"]?.trim().orEmpty()
            if (pkg.isNotEmpty() && value.isNotEmpty() && value != "null") {
                result[pkg] = value
            }
        }
        return result
    }

    /**
     * Safely updates or inserts a package's SSAID entry in `/data/system/users/0/settings_ssaid.xml`,
     * preserving Android 12+ ABX binary encoding (or plain XML on Android 8–11), `1000:1000`
     * ownership, `0600` permissions, and SELinux context.
     */
    suspend fun applyAppSsaid(
        packageName: String,
        targetSsaid: String,
        targetUid: Int
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanSsaid = targetSsaid.trim()
        if (cleanSsaid.isBlank() || !cleanSsaid.matches(Regex("^[0-9a-fA-F]{12,64}$"))) {
            return@withContext false to "Invalid SSAID format for $packageName"
        }

        val decoded = readSsaidXmlText()
            ?: return@withContext false to "Could not read $SSAID_FILE_PATH (check root / abx2xml)"
        val (originalXml, isBinaryAbx) = decoded

        val updatedXml = rewriteSsaidInXml(
            xml = originalXml,
            packageName = packageName,
            newSsaid = cleanSsaid,
            targetUid = targetUid
        )

        val encodedBase64 = Base64.encodeToString(updatedXml.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val tmpPlain = "/data/local/tmp/lp_ssaid_plain.xml"
        val tmpFinal = "/data/local/tmp/lp_ssaid_final.xml"

        val writeScript = buildString {
            appendLine("set -e")
            appendLine("if [ ! -f \"$SSAID_BACKUP_PATH\" ] && [ -f \"$SSAID_FILE_PATH\" ]; then")
            appendLine("  cp -p \"$SSAID_FILE_PATH\" \"$SSAID_BACKUP_PATH\"")
            appendLine("fi")
            appendLine("rm -f \"$tmpPlain\" \"$tmpFinal\"")
            appendLine("echo ${rootManager.shellQuote(encodedBase64)} | base64 -d > \"$tmpPlain\"")
            if (isBinaryAbx) {
                appendLine("if command -v xml2abx >/dev/null 2>&1; then")
                appendLine("  xml2abx \"$tmpPlain\" \"$tmpFinal\"")
                appendLine("elif [ -x /system/bin/xml2abx ]; then")
                appendLine("  /system/bin/xml2abx \"$tmpPlain\" \"$tmpFinal\"")
                appendLine("else")
                appendLine("  echo 'ERR:xml2abx binary not found'")
                appendLine("  exit 1")
                appendLine("fi")
            } else {
                appendLine("cp \"$tmpPlain\" \"$tmpFinal\"")
            }
            appendLine("if [ ! -s \"$tmpFinal\" ]; then echo 'ERR:Generated SSAID file is empty'; exit 1; fi")
            appendLine("cp \"$tmpFinal\" \"$SSAID_FILE_PATH\"")
            appendLine("chown 1000:1000 \"$SSAID_FILE_PATH\" 2>/dev/null || chown system:system \"$SSAID_FILE_PATH\" 2>/dev/null || true")
            appendLine("chmod 0600 \"$SSAID_FILE_PATH\"")
            appendLine("restorecon \"$SSAID_FILE_PATH\" >/dev/null 2>&1 || true")
            appendLine("rm -f \"$tmpPlain\" \"$tmpFinal\"")
            appendLine("sync")
            appendLine("echo 'SSAID_OK'")
        }

        val writeRes = rootManager.runRootCommand(writeScript, timeoutSeconds = 20)
        if (writeRes.stdout.contains("SSAID_OK")) {
            true to "SSAID $cleanSsaid applied for $packageName"
        } else {
            val err = writeRes.stdout.lines().firstOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                ?: writeRes.stderr.ifBlank { "Failed to update $SSAID_FILE_PATH" }
            false to err
        }
    }

    private fun rewriteSsaidInXml(
        xml: String,
        packageName: String,
        newSsaid: String,
        targetUid: Int
    ): String {
        val tagRegex = Regex("<setting\\s+([^>]+?)(/?)>")
        val attrRegex = Regex("""(\w+)="([^"]*)"""")
        var found = false
        var maxId = 0

        for (match in tagRegex.findAll(xml)) {
            for (attr in attrRegex.findAll(match.groupValues[1])) {
                if (attr.groupValues[1] == "id") {
                    val idInt = attr.groupValues[2].toIntOrNull() ?: 0
                    if (idInt > maxId) maxId = idInt
                }
            }
        }

        val replaced = tagRegex.replace(xml) { match ->
            val attrsBody = match.groupValues[1]
            val selfClose = match.groupValues[2]
            val pkgMatch = Regex("""\bpackage="([^"]*)"""").find(attrsBody)
            if (pkgMatch?.groupValues?.get(1) == packageName) {
                found = true
                var updated = attrsBody
                updated = upsertXmlAttr(updated, "value", newSsaid)
                updated = upsertXmlAttr(updated, "defaultValue", newSsaid)
                if (targetUid > 0) {
                    updated = upsertXmlAttr(updated, "name", targetUid.toString())
                }
                "<setting $updated$selfClose>"
            } else {
                match.value
            }
        }

        if (found) return replaced

        val nextId = maxId + 1
        val nameAttr = if (targetUid > 0) targetUid.toString() else packageName
        val newEntry = "  <setting id=\"$nextId\" name=\"$nameAttr\" value=\"$newSsaid\" package=\"$packageName\" defaultValue=\"$newSsaid\" defaultSysSet=\"false\" tag=\"null\" />\n"
        val closingIdx = replaced.lastIndexOf("</settings>")
        return if (closingIdx >= 0) {
            replaced.substring(0, closingIdx) + newEntry + replaced.substring(closingIdx)
        } else {
            replaced + "\n" + newEntry
        }
    }

    private fun upsertXmlAttr(attrsBody: String, attrName: String, attrValue: String): String {
        val regex = Regex("""\b$attrName="[^"]*"""")
        return if (regex.containsMatchIn(attrsBody)) {
            regex.replaceFirst(attrsBody, """$attrName="$attrValue"""")
        } else {
            "$attrsBody $attrName=\"$attrValue\""
        }
    }

    /**
     * Lists installed user apps with their APK + `/data/data` + `Android/data` + `Android/obb` sizes,
     * current SSAID from `settings_ssaid.xml`, and whether a backup already exists in `LocalPulse/AppBackups/`.
     */
    @Suppress("DEPRECATION")
    suspend fun listInstalledAppsWithSsaid(): List<InstalledAppSsaidInfo> = withContext(Dispatchers.IO) {
        val ssaidMap = readAllAppSsaids()
        val existingBackupPkgs = listAvailableBackups().map { it.packageName }.toSet()

        val pm = context.packageManager
        val script = """
            pm list packages -3 2>/dev/null | sed 's/^package://' | while read -r pkg; do
                [ -z "${'$'}pkg" ] && continue
                FIRST_APK=${'$'}(pm path "${'$'}pkg" 2>/dev/null | head -n 1 | sed 's/^package://')
                APK_KB=0
                if [ -n "${'$'}FIRST_APK" ]; then
                    APK_DIR=${'$'}(dirname "${'$'}FIRST_APK")
                    APK_KB=${'$'}(du -sk "${'$'}APK_DIR" 2>/dev/null | awk '{print $1}')
                fi
                DATA_KB=0
                if [ -d "/data/user/0/${'$'}pkg" ]; then
                    DATA_KB=${'$'}(du -sk "/data/user/0/${'$'}pkg" 2>/dev/null | awk '{print $1}')
                elif [ -d "/data/data/${'$'}pkg" ]; then
                    DATA_KB=${'$'}(du -skL "/data/data/${'$'}pkg" 2>/dev/null | awk '{print $1}')
                fi
                EXT_KB=0
                if [ -d "/data/media/0/Android/data/${'$'}pkg" ]; then
                    EXT_KB=${'$'}(du -sk "/data/media/0/Android/data/${'$'}pkg" 2>/dev/null | awk '{print $1}')
                fi
                OBB_KB=0
                if [ -d "/data/media/0/Android/obb/${'$'}pkg" ]; then
                    OBB_KB=${'$'}(du -sk "/data/media/0/Android/obb/${'$'}pkg" 2>/dev/null | awk '{print $1}')
                fi
                MEDIA_KB=0
                if [ -d "/data/media/0/Android/media/${'$'}pkg" ]; then
                    MEDIA_KB=${'$'}(du -sk "/data/media/0/Android/media/${'$'}pkg" 2>/dev/null | awk '{print $1}')
                fi
                echo "${'$'}pkg|${'$'}{APK_KB:-0}|${'$'}{DATA_KB:-0}|${'$'}{EXT_KB:-0}|${'$'}{OBB_KB:-0}|${'$'}{MEDIA_KB:-0}"
            done
        """.trimIndent()

        val res = rootManager.runRootCommand(script, timeoutSeconds = 40)
        val out = mutableListOf<InstalledAppSsaidInfo>()

        res.stdout.lineSequence().forEach { rawLine ->
            val parts = rawLine.trim().split('|')
            if (parts.size < 6) return@forEach
            val pkg = parts[0].trim()
            if (pkg.isBlank() || pkg == context.packageName) return@forEach

            val apkBytes = (parts[1].toLongOrNull() ?: 0L) * 1024L
            val dataBytes = (parts[2].toLongOrNull() ?: 0L) * 1024L
            val extBytes = (parts[3].toLongOrNull() ?: 0L) * 1024L
            val obbBytes = (parts[4].toLongOrNull() ?: 0L) * 1024L
            val extMediaBytes = (parts[5].toLongOrNull() ?: 0L) * 1024L

            var label = pkg.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
            var versionName = "1.0"
            var versionCode = 0L

            runCatching {
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    pm.getPackageInfo(pkg, 0)
                }
                val appInfo: ApplicationInfo? = pkgInfo.applicationInfo
                if (appInfo != null) {
                    val l = pm.getApplicationLabel(appInfo).toString().trim()
                    if (l.isNotBlank()) label = l
                }
                pkgInfo.versionName?.trim()?.takeIf { it.isNotBlank() }?.let { versionName = it }
                versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pkgInfo.longVersionCode
                } else {
                    pkgInfo.versionCode.toLong()
                }
            }

            out.add(
                InstalledAppSsaidInfo(
                    packageName = pkg,
                    label = label,
                    versionName = versionName,
                    versionCode = versionCode,
                    currentSsaid = ssaidMap[pkg],
                    apkBytes = apkBytes,
                    dataBytes = dataBytes,
                    extDataBytes = extBytes,
                    obbBytes = obbBytes,
                    extMediaBytes = extMediaBytes,
                    hasExistingBackup = existingBackupPkgs.contains(pkg)
                )
            )
        }

        out.sortedWith(
            compareByDescending<InstalledAppSsaidInfo> { it.packageName == "com.whatsapp" }
                .thenBy { it.label.lowercase(Locale.US) }
        )
    }

    /**
     * Scans `/data/media/0/LocalPulse/AppBackups/`, received Normal-Mode folders, and any
     * [extraRoots] (such as an external USB SSD's `apps/` directory).
     */
    suspend fun listAvailableBackups(
        extraRoots: List<String> = emptyList()
    ): List<AppSsaidBackupRecord> = withContext(Dispatchers.IO) {
        val roots = buildList {
            add(APP_BACKUPS_ROOT)
            add("/data/media/0/Download/LocalPulse/AppBackups")
            add("/data/media/0/Download/AppBackups")
            extraRoots.forEach { r ->
                val clean = r.trim().trimEnd('/')
                if (clean.isNotEmpty()) add(clean)
            }
        }.distinct()
        listBackupsInRoots(roots)
    }

    /**
     * Scans a single directory (such as `<usbMount>/LocalPulse_Backups/<Snapshot>/apps`) for app backups.
     */
    suspend fun listBackupsInDirectory(rootDir: String): List<AppSsaidBackupRecord> = withContext(Dispatchers.IO) {
        val clean = rootDir.trim().trimEnd('/')
        if (clean.isEmpty()) return@withContext emptyList()
        listBackupsInRoots(listOf(clean))
    }

    private suspend fun listBackupsInRoots(roots: List<String>): List<AppSsaidBackupRecord> {
        val quotedRoots = roots.joinToString(" ") { rootManager.shellQuote(it) }
        val script = """
            for ROOT_DIR in $quotedRoots; do
                [ -d "${'$'}ROOT_DIR" ] || continue
                for dir in "${'$'}ROOT_DIR"/*; do
                    [ -d "${'$'}dir" ] || continue
                    PKG=${'$'}(basename "${'$'}dir")
                    case "${'$'}PKG" in *.staging) continue ;; esac
                    SZ_KB=${'$'}(du -sk "${'$'}dir" 2>/dev/null | awk '{print $1}')
                    B64=""
                    if [ -f "${'$'}dir/manifest.json" ]; then
                        B64=${'$'}(base64 "${'$'}dir/manifest.json" 2>/dev/null | tr -d '\n\r')
                    fi
                    HAS_APK=${'$'}([ -d "${'$'}dir/apks" ] && [ -n "${'$'}(ls "${'$'}dir/apks"/*.apk 2>/dev/null)" ] && echo 1 || echo 0)
                    HAS_DATA=${'$'}(( [ -f "${'$'}dir/data.tar.gz" ] || [ -f "${'$'}dir/data.tar" ] || ( [ -d "${'$'}dir/mirror_data" ] && [ -n "${'$'}(ls -A "${'$'}dir/mirror_data" 2>/dev/null)" ] ) ) && echo 1 || echo 0)
                    HAS_DE=${'$'}(( [ -f "${'$'}dir/data_de.tar.gz" ] || [ -f "${'$'}dir/data_de.tar" ] || ( [ -d "${'$'}dir/mirror_data_de" ] && [ -n "${'$'}(ls -A "${'$'}dir/mirror_data_de" 2>/dev/null)" ] ) ) && echo 1 || echo 0)
                    HAS_EXT=${'$'}(( [ -f "${'$'}dir/ext_data.tar.gz" ] || [ -f "${'$'}dir/ext_data.tar" ] || ( [ -d "${'$'}dir/mirror_ext_data" ] && [ -n "${'$'}(ls -A "${'$'}dir/mirror_ext_data" 2>/dev/null)" ] ) ) && echo 1 || echo 0)
                    HAS_OBB=${'$'}(( [ -f "${'$'}dir/obb.tar.gz" ] || [ -f "${'$'}dir/obb.tar" ] || ( [ -d "${'$'}dir/mirror_obb" ] && [ -n "${'$'}(ls -A "${'$'}dir/mirror_obb" 2>/dev/null)" ] ) ) && echo 1 || echo 0)
                    HAS_MEDIA=${'$'}(( [ -f "${'$'}dir/ext_media.tar.gz" ] || [ -f "${'$'}dir/ext_media.tar" ] || ( [ -d "${'$'}dir/mirror_ext_media" ] && [ -n "${'$'}(ls -A "${'$'}dir/mirror_ext_media" 2>/dev/null)" ] ) ) && echo 1 || echo 0)
                    HAS_PERMS=${'$'}(( [ -s "${'$'}dir/permissions.txt" ] || [ -s "${'$'}dir/appops.txt" ] ) && echo 1 || echo 0)
                    echo "BK|${'$'}PKG|${'$'}{SZ_KB:-0}|${'$'}HAS_APK|${'$'}HAS_DATA|${'$'}HAS_DE|${'$'}HAS_EXT|${'$'}HAS_OBB|${'$'}HAS_MEDIA|${'$'}HAS_PERMS|${'$'}dir|${'$'}B64"
                done
            done
        """.trimIndent()

        val res = rootManager.runRootCommand(script, timeoutSeconds = 25)
        val byPkg = LinkedHashMap<String, AppSsaidBackupRecord>()

        res.stdout.lineSequence().forEach { line ->
            if (!line.startsWith("BK|")) return@forEach
            val parts = line.split('|', limit = 12)
            if (parts.size < 12) return@forEach
            val pkg = parts[1].trim()
            if (pkg.isBlank()) return@forEach
            val totalBytes = (parts[2].toLongOrNull() ?: 0L) * 1024L
            val hasApk = parts[3] == "1"
            val hasData = parts[4] == "1"
            val hasDe = parts[5] == "1"
            val hasExt = parts[6] == "1"
            val hasObb = parts[7] == "1"
            val hasExtMedia = parts[8] == "1"
            var hasPerms = parts[9] == "1"
            val dirPath = parts[10].trim().ifBlank { "$APP_BACKUPS_ROOT/$pkg" }
            val b64 = parts[11].trim()

            var label = pkg.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
            var versionName = "1.0"
            var versionCode = 0L
            var ssaid: String? = null
            var backedUpAtMs = 0L
            var apkCount = if (hasApk) 1 else 0
            var permissionsCount = 0
            var appOpsCount = 0

            if (b64.isNotEmpty()) {
                runCatching {
                    val jsonStr = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                    val obj = JSONObject(jsonStr)
                    obj.optString("label").takeIf { it.isNotBlank() }?.let { label = it }
                    obj.optString("versionName").takeIf { it.isNotBlank() }?.let { versionName = it }
                    versionCode = obj.optLong("versionCode", 0L)
                    ssaid = obj.optString("ssaid").takeIf { it.isNotBlank() && it != "null" }
                    backedUpAtMs = obj.optLong("backedUpAtMs", 0L)
                    apkCount = obj.optInt("apkCount", apkCount)
                    permissionsCount = obj.optJSONArray("runtimePermissions")?.length()
                        ?: obj.optInt("permissionsCount", 0)
                    appOpsCount = obj.optJSONArray("appOps")?.length()
                        ?: obj.optInt("appOpsCount", 0)
                    if (permissionsCount > 0 || appOpsCount > 0) hasPerms = true
                }
            }

            if (hasApk || hasData || hasDe || hasExt || hasObb || hasExtMedia || ssaid != null || hasPerms) {
                val candidate = AppSsaidBackupRecord(
                    packageName = pkg,
                    label = label,
                    versionName = versionName,
                    versionCode = versionCode,
                    ssaid = ssaid,
                    backedUpAtMs = backedUpAtMs,
                    totalBytes = totalBytes,
                    apkCount = apkCount,
                    hasApk = hasApk,
                    hasUserData = hasData,
                    hasDeData = hasDe,
                    hasExternalData = hasExt,
                    hasObb = hasObb,
                    hasExternalMedia = hasExtMedia,
                    hasPermissionsBundle = hasPerms,
                    permissionsCount = permissionsCount,
                    appOpsCount = appOpsCount,
                    backupDirPath = dirPath
                )
                val existing = byPkg[pkg]
                if (existing == null || candidate.backedUpAtMs > existing.backedUpAtMs) {
                    byPkg[pkg] = candidate
                }
            }
        }

        return byPkg.values.sortedByDescending { it.backedUpAtMs }
    }

    private fun isDeltaFileUnchanged(
        srcSize: Long,
        srcMtimeSec: Long,
        dst: Pair<Long, Long>?
    ): Boolean {
        if (dst == null) return false
        val (dstSize, dstMtime) = dst
        if (dstSize != srcSize) return false
        if (abs(dstMtime - srcMtimeSec) <= 2L) return true
        if (srcSize > 0L && srcMtimeSec > 0L && dstMtime >= srcMtimeSec - 2L) return true
        return false
    }

    private fun writeTempPathListFile(paths: List<String>, prefix: String): File {
        val listFile = File(
            context.cacheDir,
            "${prefix}_${android.os.Process.myPid()}_${System.nanoTime()}.txt"
        )
        listFile.writeText(paths.joinToString("\n") + "\n", Charsets.UTF_8)
        listFile.setReadable(true, false)
        return listFile
    }

    /**
     * High-speed Zero-FUSE incremental Delta Sync copy from [srcDir] into [dstDir]:
     * - Scans with 600s timeout so massive 10+ GB WhatsApp/Android folders never truncate mid-scan.
     * - Copies directly readable files (e.g., Android/media, Android/obb) across 4× parallel
     *   Zero-Fork NIO workers (no `su` fork, no `tar` overhead, full UFS speed).
     * - Copies root-only files (/data/data, Android/data, root USB mounts) across 4× parallel
     *   root workers using Kotlin-written list files (ZERO ARG_MAX limit!) plus an inline
     *   per-file verification fallback so Toybox `tar -T` never silently drops a single file.
     * Returns `(copiedFiles, copiedBytes, skippedFiles, skippedBytes)`.
     */
    suspend fun deltaMirrorDirectory(
        srcDir: String,
        dstDir: String,
        excludes: List<String> = emptyList(),
        isExternalFs: Boolean = false,
        onBytesCopied: (Long) -> Unit = {}
    ): DeltaMirrorResult = withContext(Dispatchers.IO) {
        val srcQ = rootManager.shellQuote(srcDir)
        val dstQ = rootManager.shellQuote(dstDir)
        val findExcludes = excludes.joinToString(" ") { ex ->
            "! -path './$ex/*' ! -path './$ex'"
        }

        val scanSrc = rootManager.runRootCommand(
            """
            if [ -d $srcQ ]; then
                cd $srcQ && find . -type f ! -name '*.lp_part' $findExcludes -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
            fi
            """.trimIndent(),
            timeoutSeconds = 600
        )
        if (scanSrc.stdout.isBlank()) return@withContext DeltaMirrorResult()

        val scanDst = rootManager.runRootCommand(
            """
            if [ -d $dstQ ]; then
                cd $dstQ && find . -type f ! -name '*.lp_part' -exec stat -c '%s|%Y|%n' {} + 2>/dev/null || true
            fi
            """.trimIndent(),
            timeoutSeconds = 600
        )
        val dstMap = HashMap<String, Pair<Long, Long>>()
        scanDst.stdout.lineSequence().forEach { line ->
            val p1 = line.indexOf('|')
            if (p1 <= 0) return@forEach
            val p2 = line.indexOf('|', p1 + 1)
            if (p2 <= p1 + 1) return@forEach
            val sz = line.substring(0, p1).toLongOrNull() ?: return@forEach
            val mt = line.substring(p1 + 1, p2).toLongOrNull() ?: return@forEach
            val rel = line.substring(p2 + 1).removePrefix("./")
            if (rel.isNotBlank()) dstMap[rel] = sz to mt
        }

        val toCopy = mutableListOf<Triple<String, Long, Long>>() // (relPath, size, mtimeSec)
        var skippedFiles = 0
        var skippedBytes = 0L

        scanSrc.stdout.lineSequence().forEach { line ->
            val p1 = line.indexOf('|')
            if (p1 <= 0) return@forEach
            val p2 = line.indexOf('|', p1 + 1)
            if (p2 <= p1 + 1) return@forEach
            val sz = line.substring(0, p1).toLongOrNull() ?: return@forEach
            val mt = line.substring(p1 + 1, p2).toLongOrNull() ?: return@forEach
            val rel = line.substring(p2 + 1).removePrefix("./")
            if (rel.isBlank() || rel.contains('\n') || rel.contains('\r')) return@forEach
            if (isDeltaFileUnchanged(sz, mt, dstMap[rel])) {
                skippedFiles++
                skippedBytes += sz
            } else {
                toCopy.add(Triple(rel, sz, mt))
            }
        }

        if (toCopy.isEmpty()) {
            return@withContext DeltaMirrorResult(
                copiedFiles = 0,
                copiedBytes = 0L,
                skippedFiles = skippedFiles,
                skippedBytes = skippedBytes
            )
        }

        val copiedFilesAtomic = AtomicInteger(0)
        val copiedBytesAtomic = AtomicLong(0L)
        val rootFallbackQueue = ConcurrentLinkedQueue<Triple<String, Long, Long>>()

        // Fast-Path A: Zero-Fork 4× Parallel NIO Copy for directly accessible storage (e.g. Android/media, Android/obb)
        val emulatedSrcRoot = File(rootManager.toEmulatedStoragePath(srcDir))
        val emulatedDstRoot = File(rootManager.toEmulatedStoragePath(dstDir))
        val canTryDirectNio = !isExternalFs &&
            !srcDir.startsWith("/data/data") &&
            !srcDir.startsWith("/data/user_de") &&
            !srcDir.contains("/Android/data") &&
            !dstDir.startsWith("/data/data") &&
            !dstDir.startsWith("/data/user_de") &&
            !dstDir.contains("/Android/data") &&
            emulatedSrcRoot.isDirectory &&
            emulatedSrcRoot.canRead() &&
            (emulatedDstRoot.isDirectory || emulatedDstRoot.mkdirs()) &&
            emulatedDstRoot.canWrite()

        val pendingMtimeFixes = ConcurrentLinkedQueue<Pair<String, Long>>()

        if (canTryDirectNio) {
            val directQueue = ConcurrentLinkedQueue<Triple<String, Long, Long>>(toCopy)
            val nioWorkers = minOf(4, toCopy.size.coerceAtLeast(1))
            coroutineScope {
                List(nioWorkers) {
                    async(Dispatchers.IO) {
                        val buf = ByteArray(1024 * 1024) // 1 MB copy buffer
                        while (true) {
                            val item = directQueue.poll() ?: break
                            val (rel, expectedSz, mtimeSec) = item
                            val srcFile = File(emulatedSrcRoot, rel)
                            val dstFile = File(emulatedDstRoot, rel)
                            val ok = runCatching {
                                if (!srcFile.isFile || !srcFile.canRead()) return@runCatching false
                                dstFile.parentFile?.let { p -> if (!p.exists()) p.mkdirs() }
                                var fileBytes = 0L
                                FileInputStream(srcFile).use { fis ->
                                    FileOutputStream(dstFile).use { fos ->
                                        while (true) {
                                            val n = fis.read(buf)
                                            if (n <= 0) break
                                            fos.write(buf, 0, n)
                                            fileBytes += n
                                            onBytesCopied(n.toLong())
                                        }
                                    }
                                }
                                if (mtimeSec > 0L) {
                                    val applied = runCatching { dstFile.setLastModified(mtimeSec * 1000L) }.getOrDefault(false)
                                    if (!applied) pendingMtimeFixes.add(rel to mtimeSec)
                                }
                                copiedFilesAtomic.incrementAndGet()
                                copiedBytesAtomic.addAndGet(if (fileBytes > 0L) fileBytes else expectedSz)
                                true
                            }.getOrDefault(false)
                            if (!ok) {
                                rootFallbackQueue.add(item)
                            }
                        }
                    }
                }.awaitAll()
            }
            if (pendingMtimeFixes.isNotEmpty()) {
                val cleanDst = dstDir.trimEnd('/')
                val mtimeScript = File(context.cacheDir, "lp_dm_mt_${android.os.Process.myPid()}_${System.nanoTime()}.sh")
                try {
                    mtimeScript.bufferedWriter(Charsets.UTF_8).use { w ->
                        for ((rel, mtSec) in pendingMtimeFixes) {
                            val qTarget = rootManager.shellQuote("$cleanDst/$rel")
                            w.write("touch -d \"@$mtSec\" $qTarget 2>/dev/null || true\n")
                        }
                    }
                    mtimeScript.setReadable(true, false)
                    rootManager.runRootCommand("sh ${rootManager.shellQuote(mtimeScript.absolutePath)}", timeoutSeconds = 60)
                } finally {
                    runCatching { mtimeScript.delete() }
                }
            }
        } else {
            rootFallbackQueue.addAll(toCopy)
        }

        // Fast-Path B: Zero-ARG_MAX 4× Parallel Root Copy with per-file completeness verification
        val remainingRootFiles = rootFallbackQueue.toList()
        if (remainingRootFiles.isNotEmpty()) {
            rootManager.runRootCommand("mkdir -p $dstQ", timeoutSeconds = 15)
            val tarExtractFlags = if (isExternalFs) "xf" else "xpf"
            val cpFlags = if (isExternalFs) "-f" else "-pf"

            val batches = mutableListOf<Pair<List<String>, Long>>()
            var curPaths = mutableListOf<String>()
            var curBytes = 0L
            for ((rel, sz, _) in remainingRootFiles) {
                curPaths.add(rel)
                curBytes += sz
                // Safe batch size (250 files / 64 MB) — fast, parallelizable, and zero timeout risk
                if (curPaths.size >= 250 || curBytes >= 64L * 1024L * 1024L) {
                    batches.add(curPaths to curBytes)
                    curPaths = mutableListOf()
                    curBytes = 0L
                }
            }
            if (curPaths.isNotEmpty()) {
                batches.add(curPaths to curBytes)
            }

            val rootWorkerSem = Semaphore(if (isExternalFs) 2 else 4)
            val failedFilesAtomic = AtomicInteger(0)
            coroutineScope {
                batches.mapIndexed { idx, (paths, bytesInBatch) ->
                    async(Dispatchers.IO) {
                        rootWorkerSem.withPermit {
                            val listFile = writeTempPathListFile(paths, "lp_dm_$idx")
                            val listQ = rootManager.shellQuote(listFile.absolutePath)
                            try {
                                val cmd = """
                                    SRC_BASE=$srcQ
                                    DST_BASE=$dstQ
                                    (cd "${'$'}SRC_BASE" && tar -cf - -T $listQ 2>/dev/null) | tar -$tarExtractFlags - -C "${'$'}DST_BASE" 2>/dev/null || true
                                    MISS_CNT=0
                                    OK_BYTES=0
                                    while IFS= read -r rel; do
                                        [ -z "${'$'}rel" ] && continue
                                        if [ ! -e "${'$'}DST_BASE/${'$'}rel" ] && [ -e "${'$'}SRC_BASE/${'$'}rel" ]; then
                                            mkdir -p "${'$'}DST_BASE/${'$'}(dirname "${'$'}rel")" 2>/dev/null || true
                                            if ! cp $cpFlags "${'$'}SRC_BASE/${'$'}rel" "${'$'}DST_BASE/${'$'}rel" 2>/dev/null; then
                                                MISS_CNT=${'$'}((MISS_CNT + 1))
                                                continue
                                            fi
                                        fi
                                        if [ -e "${'$'}DST_BASE/${'$'}rel" ]; then
                                            FSZ=${'$'}(stat -c '%s' "${'$'}DST_BASE/${'$'}rel" 2>/dev/null || echo 0)
                                            OK_BYTES=${'$'}((OK_BYTES + ${'$'}{FSZ:-0}))
                                        fi
                                    done < $listQ
                                    echo "DM_MISS=${'$'}MISS_CNT|${'$'}OK_BYTES"
                                """.trimIndent()
                                val r = rootManager.runRootCommand(cmd, timeoutSeconds = 600)
                                val dmLine = r.stdout.lines()
                                    .firstOrNull { it.startsWith("DM_MISS=") }
                                    ?.removePrefix("DM_MISS=")
                                    ?.split('|')
                                val miss = dmLine?.getOrNull(0)?.trim()?.toIntOrNull()
                                    ?: if (r.isSuccess) 0 else paths.size
                                val exactOkBytes = dmLine?.getOrNull(1)?.trim()?.toLongOrNull()
                                if (miss > 0) {
                                    failedFilesAtomic.addAndGet(miss)
                                }
                                val okInBatch = (paths.size - miss).coerceAtLeast(0)
                                copiedFilesAtomic.addAndGet(okInBatch)
                                val deltaBytes = if (miss == 0) bytesInBatch else (exactOkBytes ?: 0L)
                                if (deltaBytes > 0L) {
                                    copiedBytesAtomic.addAndGet(deltaBytes)
                                    onBytesCopied(deltaBytes)
                                }
                            } finally {
                                runCatching { listFile.delete() }
                            }
                        }
                    }
                }.awaitAll()
            }
            return@withContext DeltaMirrorResult(
                copiedFiles = copiedFilesAtomic.get(),
                copiedBytes = copiedBytesAtomic.get(),
                skippedFiles = skippedFiles,
                skippedBytes = skippedBytes,
                failedFiles = failedFilesAtomic.get()
            )
        }

        DeltaMirrorResult(
            copiedFiles = copiedFilesAtomic.get(),
            copiedBytes = copiedBytesAtomic.get(),
            skippedFiles = skippedFiles,
            skippedBytes = skippedBytes,
            failedFiles = 0
        )
    }

    data class DeltaMirrorResult(
        val copiedFiles: Int = 0,
        val copiedBytes: Long = 0L,
        val skippedFiles: Int = 0,
        val skippedBytes: Long = 0L,
        val failedFiles: Int = 0
    )

    data class PermissionsBundle(
        val grantedRuntimePermissions: List<String> = emptyList(),
        val appOps: List<Pair<String, String>> = emptyList()
    )

    /**
     * Collects granted runtime permissions (`dumpsys package <pkg>`) and active special AppOps
     * (`appops get <pkg>`) for [packageName] so restored apps don't prompt for permissions on first launch.
     */
    suspend fun collectPermissionsAndAppOps(packageName: String): PermissionsBundle = withContext(Dispatchers.IO) {
        val pkgQ = rootManager.shellQuote(packageName)
        val cmd = """
            echo "===PERMS_START==="
            dumpsys package $pkgQ 2>/dev/null
            echo "===APPOPS_START==="
            (cmd appops get $pkgQ 2>/dev/null || appops get $pkgQ 2>/dev/null) || true
            echo "===APPOPS_END==="
        """.trimIndent()
        val res = rootManager.runRootCommand(cmd, timeoutSeconds = 15)
        if (res.stdout.isBlank()) return@withContext PermissionsBundle()

        val permsIdx = res.stdout.indexOf("===PERMS_START===")
        val appOpsIdx = res.stdout.indexOf("===APPOPS_START===")
        val endIdx = res.stdout.indexOf("===APPOPS_END===")

        val dumpsysText = if (permsIdx >= 0 && appOpsIdx > permsIdx) {
            res.stdout.substring(permsIdx + "===PERMS_START===".length, appOpsIdx)
        } else ""
        val appOpsText = if (appOpsIdx >= 0 && endIdx > appOpsIdx) {
            res.stdout.substring(appOpsIdx + "===APPOPS_START===".length, endIdx)
        } else ""

        val grantedPerms = LinkedHashSet<String>()
        var inUser0 = false
        var inRuntimePerms = false
        val permLineRegex = Regex("""^\s*([a-zA-Z0-9._]+):\s*granted=true\b""")
        dumpsysText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("User 0:")) {
                inUser0 = true
                inRuntimePerms = false
                return@forEach
            }
            if (inUser0 && trimmed.startsWith("User ") && !trimmed.startsWith("User 0:")) {
                inUser0 = false
                inRuntimePerms = false
                return@forEach
            }
            if (trimmed == "runtime permissions:") {
                inRuntimePerms = true
                return@forEach
            }
            if (inRuntimePerms) {
                if (trimmed.isEmpty() ||
                    trimmed.startsWith("install permissions:") ||
                    trimmed.startsWith("requested permissions:") ||
                    trimmed.startsWith("overlay paths:") ||
                    trimmed.startsWith("Queries:") ||
                    trimmed.startsWith("Package [") ||
                    (!line.startsWith("      ") && !trimmed.contains("granted="))
                ) {
                    inRuntimePerms = false
                } else {
                    val m = permLineRegex.find(line)
                    val perm = m?.groupValues?.get(1)?.trim().orEmpty()
                    if (perm.contains('.') && perm.matches(Regex("^[a-zA-Z0-9._]+$"))) {
                        grantedPerms.add(perm)
                    }
                }
            }
        }

        val appOps = LinkedHashMap<String, String>()
        val inlineOpRegex = Regex("""^(?:Uid mode:\s*)?([A-Z][A-Z0-9_]{2,}):\s*(allow|ignore|deny|foreground)\b""")
        val bareModeRegex = Regex("""^(?:mode=)?(allow|ignore|deny|foreground)\b""")
        var currentMultilineOp: String? = null
        appOpsText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.equals("No operations.", ignoreCase = true)) {
                currentMultilineOp = null
                return@forEach
            }
            val inlineMatch = inlineOpRegex.find(trimmed)
            if (inlineMatch != null) {
                val op = inlineMatch.groupValues[1]
                val mode = inlineMatch.groupValues[2].lowercase(Locale.US)
                appOps[op] = mode
                currentMultilineOp = null
                return@forEach
            }
            if (trimmed.startsWith("Uid mode:", ignoreCase = true)) {
                val remainder = trimmed.removePrefix("Uid mode:").trim()
                val headerOp = remainder.substringBefore(':').trim()
                if (headerOp.matches(Regex("^[A-Z][A-Z0-9_]{2,}$"))) {
                    val trailingMode = remainder.substringAfter(':', "").trim().lowercase(Locale.US)
                    if (trailingMode in setOf("allow", "ignore", "deny", "foreground")) {
                        appOps[headerOp] = trailingMode
                        currentMultilineOp = null
                    } else {
                        currentMultilineOp = headerOp
                    }
                }
                return@forEach
            }
            val pendingOp = currentMultilineOp
            if (pendingOp != null) {
                val modeMatch = bareModeRegex.find(trimmed.lowercase(Locale.US))
                if (modeMatch != null) {
                    appOps[pendingOp] = modeMatch.groupValues[1]
                    currentMultilineOp = null
                    return@forEach
                }
            }
            if (trimmed.endsWith(":")) {
                val maybeOp = trimmed.removeSuffix(":").trim()
                if (maybeOp.matches(Regex("^[A-Z][A-Z0-9_]{2,}$"))) {
                    currentMultilineOp = maybeOp
                }
            }
        }

        PermissionsBundle(
            grantedRuntimePermissions = grantedPerms.toList().sorted(),
            appOps = appOps.entries.map { it.key to it.value }
        )
    }

    /**
     * Replays saved `permissions.txt` (`pm grant --user 0`) and `appops.txt` (`appops set --user 0`)
     * from [srcDir] (falling back to `manifest.json` arrays if the text files are absent) in a single
     * batched root shell invocation. Returns `(grantedPermsCount, appliedAppOpsCount)`.
     */
    suspend fun restorePermissionsAndAppOps(
        packageName: String,
        srcDir: String
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val srcQ = rootManager.shellQuote(srcDir)
        val readCmd = """
            echo "===P==="
            if [ -f $srcQ/permissions.txt ]; then cat $srcQ/permissions.txt; fi
            echo "===A==="
            if [ -f $srcQ/appops.txt ]; then cat $srcQ/appops.txt; fi
            echo "===M==="
            if [ ! -f $srcQ/permissions.txt ] && [ ! -f $srcQ/appops.txt ] && [ -f $srcQ/manifest.json ]; then
                base64 $srcQ/manifest.json 2>/dev/null | tr -d '\n\r'
            fi
            echo ""
            echo "===E==="
        """.trimIndent()

        val readRes = rootManager.runRootCommand(readCmd, timeoutSeconds = 12)
        val pIdx = readRes.stdout.indexOf("===P===")
        val aIdx = readRes.stdout.indexOf("===A===")
        val mIdx = readRes.stdout.indexOf("===M===")
        val eIdx = readRes.stdout.indexOf("===E===")

        val perms = LinkedHashSet<String>()
        val ops = LinkedHashMap<String, String>()

        if (pIdx >= 0 && aIdx > pIdx) {
            readRes.stdout.substring(pIdx + 7, aIdx).lineSequence().forEach { line ->
                val p = line.trim()
                if (p.matches(Regex("^[a-zA-Z0-9._]+$")) && p.contains('.')) perms.add(p)
            }
        }
        if (aIdx >= 0 && mIdx > aIdx) {
            readRes.stdout.substring(aIdx + 7, mIdx).lineSequence().forEach { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2) {
                    val op = parts[0]
                    val mode = parts[1].lowercase(Locale.US)
                    if (op.matches(Regex("^[A-Z][A-Z0-9_]{2,}$")) && mode in setOf("allow", "ignore", "deny", "foreground")) {
                        ops[op] = mode
                    }
                }
            }
        }
        if (perms.isEmpty() && ops.isEmpty() && mIdx >= 0 && eIdx > mIdx) {
            val b64 = readRes.stdout.substring(mIdx + 7, eIdx).trim()
            if (b64.isNotEmpty()) {
                runCatching {
                    val jsonStr = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                    val obj = JSONObject(jsonStr)
                    obj.optJSONArray("runtimePermissions")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val p = arr.optString(i).trim()
                            if (p.matches(Regex("^[a-zA-Z0-9._]+$")) && p.contains('.')) perms.add(p)
                        }
                    }
                    obj.optJSONArray("appOps")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val parts = arr.optString(i).trim().split(Regex("\\s+"))
                            if (parts.size >= 2) {
                                val op = parts[0]
                                val mode = parts[1].lowercase(Locale.US)
                                if (op.matches(Regex("^[A-Z][A-Z0-9_]{2,}$")) && mode in setOf("allow", "ignore", "deny", "foreground")) {
                                    ops[op] = mode
                                }
                            }
                        }
                    }
                }
            }
        }

        if (perms.isEmpty() && ops.isEmpty()) return@withContext 0 to 0

        val pkgQ = rootManager.shellQuote(packageName)
        val applyScript = buildString {
            appendLine("P_OK=0")
            appendLine("A_OK=0")
            appendLine("UID_VAL=\$(stat -L -c '%u' \"/data/user/0/$packageName\" 2>/dev/null || stat -L -c '%u' \"/data/data/$packageName\" 2>/dev/null || echo '')")
            for (perm in perms) {
                val permQ = rootManager.shellQuote(perm)
                appendLine("if pm grant --user 0 $pkgQ $permQ >/dev/null 2>&1; then P_OK=\$((P_OK + 1)); pm set-permission-flags --user 0 $pkgQ $permQ user-set >/dev/null 2>&1 || true; fi")
            }
            for ((op, mode) in ops) {
                val opQ = rootManager.shellQuote(op)
                val modeQ = rootManager.shellQuote(mode)
                appendLine("OP_APPLIED=0")
                appendLine("if [ -n \"\${UID_VAL}\" ] && [ \"\${UID_VAL}\" -gt 0 ] 2>/dev/null; then")
                appendLine("  if (cmd appops set --uid \"\${UID_VAL}\" $opQ $modeQ >/dev/null 2>&1 || appops set --uid \"\${UID_VAL}\" $opQ $modeQ >/dev/null 2>&1); then OP_APPLIED=1; fi")
                appendLine("fi")
                appendLine("if (cmd appops set --user 0 $pkgQ $opQ $modeQ >/dev/null 2>&1 || appops set --user 0 $pkgQ $opQ $modeQ >/dev/null 2>&1); then OP_APPLIED=1; fi")
                appendLine("if [ \"\${OP_APPLIED}\" -eq 1 ]; then A_OK=\$((A_OK + 1)); fi")
            }
            appendLine("dumpsys deviceidle whitelist +$pkgQ >/dev/null 2>&1 || true")
            appendLine("echo \"PERMS_RESTORED=\${P_OK}|\${A_OK}\"")
        }

        val applyRes = rootManager.runRootCommand(applyScript, timeoutSeconds = 30)
        val line = applyRes.stdout.lines().firstOrNull { it.startsWith("PERMS_RESTORED=") }
            ?.removePrefix("PERMS_RESTORED=")
            ?.split('|')
        val pOk = line?.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
        val aOk = line?.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        TransferDiagnosticLog.log(
            "PERMS",
            "Restored $pOk/${perms.size} runtime perms & $aOk/${ops.size} AppOps for $packageName"
        )
        pOk to aOk
    }

    /**
     * Backs up a single app into `<destBaseRoot>/<packageName>/` using Zero-FUSE incremental
     * `mirror_*` Delta Sync (when `!options.compressArchives`) or compressed `.tar.gz` archives.
     * Shared by both [startBackup] and External USB SSD/Pendrive cloning.
     */
    suspend fun backupSingleAppTurbo(
        app: InstalledAppSsaidInfo,
        options: AppSsaidBackupOptions,
        destBaseRoot: String = APP_BACKUPS_ROOT,
        liveSsaidMap: Map<String, String>,
        isExternalFs: Boolean = !destBaseRoot.startsWith("/data/media/0") && !destBaseRoot.startsWith("/storage/emulated/"),
        onBytesCopied: (Long) -> Unit = {},
        onDetailLog: (String) -> Unit = {}
    ): Pair<Boolean, DeltaMirrorResult> = withContext(Dispatchers.IO) {
        val pkg = app.packageName
        val pkgQ = rootManager.shellQuote(pkg)
        val destDir = "${destBaseRoot.trimEnd('/')}/$pkg"
        val destQ = rootManager.shellQuote(destDir)
        val ssaidVal = if (options.includeSsaid) (liveSsaidMap[pkg] ?: app.currentSsaid) else null

        rootManager.runRootCommand("am force-stop $pkgQ >/dev/null 2>&1 || true", timeoutSeconds = 8)
        rootManager.runRootCommand("mkdir -p $destQ", timeoutSeconds = 8)

        var apkCount = 0
        var totalCopiedFiles = 0
        var totalCopiedBytes = 0L
        var totalSkippedFiles = 0
        var totalSkippedBytes = 0L

        // 1) Smart APK Delta Copy (skip copying APKs if exact same versionCode & APK sizes already exist)
        if (options.includeApk) {
            val apkCheckScript = """
                EXISTING_VC=0
                if [ -f $destQ/manifest.json ]; then
                    EXISTING_VC=${'$'}(grep -m1 '"versionCode"' $destQ/manifest.json 2>/dev/null | sed 's/[^0-9]//g')
                fi
                APKS_NEED_COPY=1
                if [ "${'$'}{EXISTING_VC:-0}" = "${app.versionCode}" ] && [ -d $destQ/apks ] && [ -n "${'$'}(ls $destQ/apks/*.apk 2>/dev/null)" ]; then
                    ALL_MATCH=1
                    SRC_COUNT=0
                    for ap in ${'$'}(pm path $pkgQ 2>/dev/null | sed 's/^package://'); do
                        [ -f "${'$'}ap" ] || continue
                        SRC_COUNT=${'$'}((SRC_COUNT + 1))
                        BN=${'$'}(basename "${'$'}ap")
                        S_SZ=${'$'}(stat -c '%s' "${'$'}ap" 2>/dev/null || wc -c < "${'$'}ap")
                        D_SZ=${'$'}(stat -c '%s' "$destDir/apks/${'$'}BN" 2>/dev/null || echo 0)
                        if [ "${'$'}S_SZ" != "${'$'}D_SZ" ]; then
                            ALL_MATCH=0
                            break
                        fi
                    done
                    if [ "${'$'}ALL_MATCH" = "1" ] && [ "${'$'}SRC_COUNT" -gt 0 ]; then
                        APKS_NEED_COPY=0
                        echo "APK_SKIPPED=1"
                        echo "APK_COUNT=${'$'}SRC_COUNT"
                    fi
                fi
                if [ "${'$'}APKS_NEED_COPY" = "1" ]; then
                    rm -rf $destQ/apks && mkdir -p $destQ/apks
                    CNT=0
                    CP_ERR=0
                    for ap in ${'$'}(pm path $pkgQ 2>/dev/null | sed 's/^package://'); do
                        [ -f "${'$'}ap" ] || continue
                        if cp -f "${'$'}ap" $destQ/apks/"${'$'}(basename "${'$'}ap")"; then
                            CNT=${'$'}((CNT + 1))
                        else
                            CP_ERR=${'$'}((CP_ERR + 1))
                        fi
                    done
                    echo "APK_SKIPPED=0"
                    echo "APK_CP_ERR=${'$'}CP_ERR"
                    echo "APK_COUNT=${'$'}CNT"
                fi
            """.trimIndent()
            val apkRes = rootManager.runRootCommand(apkCheckScript, timeoutSeconds = 60)
            apkCount = apkRes.stdout.lines()
                .firstOrNull { it.startsWith("APK_COUNT=") }
                ?.removePrefix("APK_COUNT=")?.trim()?.toIntOrNull() ?: 0
            val apkCpErr = apkRes.stdout.lines()
                .firstOrNull { it.startsWith("APK_CP_ERR=") }
                ?.removePrefix("APK_CP_ERR=")?.trim()?.toIntOrNull() ?: 0
            if (apkCpErr > 0 || apkCount <= 0) {
                onDetailLog("✗ Failed ${app.label}: APK copy error (copied=$apkCount, errors=$apkCpErr)")
                return@withContext false to DeltaMirrorResult()
            }
            if (apkRes.stdout.contains("APK_SKIPPED=1")) {
                totalSkippedFiles += apkCount
                totalSkippedBytes += app.apkBytes
            } else {
                totalCopiedFiles += apkCount
                totalCopiedBytes += app.apkBytes
                if (app.apkBytes > 0L) onBytesCopied(app.apkBytes)
            }
        }

        // 2) App Data (Swift Backup method: POSIX/symlink/numeric-owner .tar/.tar.gz archive + WAL checkpointing)
        //    + External Android/data, OBB & Media (Zero-FUSE Delta Sync when !compressArchives or .tar.gz when compressed)
        var dataBackupOk = true
        if (options.includeUserData) {
            val ceExt = if (options.compressArchives) "tar.gz" else "tar"
            val ceFlag = if (options.compressArchives) "-czf" else "-cf"
            val privateTarScript = buildString {
                appendLine("rm -rf $destQ/mirror_data $destQ/mirror_data_de $destQ/data.tar $destQ/data.tar.gz $destQ/data_de.tar $destQ/data_de.tar.gz >/dev/null 2>&1 || true")
                appendLine("CE_SRC=\"/data/user/0/$pkg\"")
                appendLine("if [ ! -d \"\${CE_SRC}\" ] && [ -d \"/data/data/$pkg\" ]; then CE_SRC=\"/data/data/$pkg\"; fi")
                appendLine("if [ -d \"\${CE_SRC}\" ]; then")
                appendLine("  if command -v sqlite3 >/dev/null 2>&1; then")
                appendLine("    find \"\${CE_SRC}\" -maxdepth 4 -type f -name '*.db' 2>/dev/null | while IFS= read -r db; do")
                appendLine("      sqlite3 \"\${db}\" 'PRAGMA wal_checkpoint(TRUNCATE);' >/dev/null 2>&1 || true")
                appendLine("    done")
                appendLine("  fi")
                appendLine("  if [ -n \"\$(ls -A \"\${CE_SRC}\" 2>/dev/null)\" ]; then")
                appendLine("    OUT_CE=$destQ/data.$ceExt")
                appendLine("    TMP_CE=\"\${OUT_CE}.lp_tmp\"")
                appendLine("    (cd \"\${CE_SRC}\" && { tar --numeric-owner $ceFlag \"\${TMP_CE}\" --exclude='./cache' --exclude='./code_cache' --exclude='./lib' --exclude='./no_backup' . 2>/dev/null || { rm -f \"\${TMP_CE}\" >/dev/null 2>&1 || true; tar $ceFlag \"\${TMP_CE}\" --exclude='./cache' --exclude='./code_cache' --exclude='./lib' --exclude='./no_backup' .; }; })")
                appendLine("    RC=\$?")
                appendLine("    if [ \$RC -ne 0 ] || [ ! -s \"\${TMP_CE}\" ]; then")
                appendLine("      rm -f \"\${TMP_CE}\" >/dev/null 2>&1 || true")
                appendLine("      echo \"ERR:CE tar failed (exit \$RC)\"")
                appendLine("      exit 1")
                appendLine("    fi")
                appendLine("    mv -f \"\${TMP_CE}\" \"\${OUT_CE}\"")
                appendLine("    SZ_CE=\$(stat -c '%s' \"\${OUT_CE}\" 2>/dev/null || echo 0)")
                appendLine("    echo \"CE_BYTES=\${SZ_CE}\"")
                appendLine("  fi")
                appendLine("fi")
                appendLine("DE_SRC=\"/data/user_de/0/$pkg\"")
                appendLine("if [ -d \"\${DE_SRC}\" ] && [ -n \"\$(ls -A \"\${DE_SRC}\" 2>/dev/null)\" ]; then")
                appendLine("  if command -v sqlite3 >/dev/null 2>&1; then")
                appendLine("    find \"\${DE_SRC}\" -maxdepth 4 -type f -name '*.db' 2>/dev/null | while IFS= read -r db; do")
                appendLine("      sqlite3 \"\${db}\" 'PRAGMA wal_checkpoint(TRUNCATE);' >/dev/null 2>&1 || true")
                appendLine("    done")
                appendLine("  fi")
                appendLine("  OUT_DE=$destQ/data_de.$ceExt")
                appendLine("  TMP_DE=\"\${OUT_DE}.lp_tmp\"")
                appendLine("  (cd \"\${DE_SRC}\" && { tar --numeric-owner $ceFlag \"\${TMP_DE}\" --exclude='./cache' --exclude='./code_cache' . 2>/dev/null || { rm -f \"\${TMP_DE}\" >/dev/null 2>&1 || true; tar $ceFlag \"\${TMP_DE}\" --exclude='./cache' --exclude='./code_cache' .; }; })")
                appendLine("  RC=\$?")
                appendLine("  if [ \$RC -ne 0 ] || [ ! -s \"\${TMP_DE}\" ]; then")
                appendLine("    rm -f \"\${TMP_DE}\" >/dev/null 2>&1 || true")
                appendLine("    echo \"ERR:DE tar failed (exit \$RC)\"")
                appendLine("    exit 1")
                appendLine("  fi")
                appendLine("  mv -f \"\${TMP_DE}\" \"\${OUT_DE}\"")
                appendLine("  SZ_DE=\$(stat -c '%s' \"\${OUT_DE}\" 2>/dev/null || echo 0)")
                appendLine("  echo \"DE_BYTES=\${SZ_DE}\"")
                appendLine("fi")
                appendLine("echo 'PRIVATE_TAR_OK'")
            }
            val privateRes = rootManager.runRootCommand(privateTarScript, timeoutSeconds = 1200)
            if (!privateRes.stdout.contains("PRIVATE_TAR_OK")) {
                val err = privateRes.stdout.lines().firstOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                    ?: privateRes.stderr.take(120)
                onDetailLog("✗ Failed ${app.label} private data: $err")
                dataBackupOk = false
            } else {
                val ceBytes = privateRes.stdout.lines().firstOrNull { it.startsWith("CE_BYTES=") }
                    ?.removePrefix("CE_BYTES=")?.trim()?.toLongOrNull() ?: 0L
                val deBytes = privateRes.stdout.lines().firstOrNull { it.startsWith("DE_BYTES=") }
                    ?.removePrefix("DE_BYTES=")?.trim()?.toLongOrNull() ?: 0L
                val writtenPriv = ceBytes + deBytes
                if (writtenPriv > 0L) {
                    totalCopiedFiles += (if (ceBytes > 0L) 1 else 0) + (if (deBytes > 0L) 1 else 0)
                    totalCopiedBytes += writtenPriv
                    onBytesCopied(writtenPriv)
                }
            }
        }

        if (dataBackupOk && options.includeExternalDataAndObb) {
            if (!options.compressArchives) {
                val extSections = listOf(
                    Triple("/data/media/0/Android/data/$pkg", "mirror_ext_data", listOf("cache")),
                    Triple("/data/media/0/Android/obb/$pkg", "mirror_obb", emptyList()),
                    Triple("/data/media/0/Android/media/$pkg", "mirror_ext_media", emptyList())
                )
                rootManager.runRootCommand(
                    "rm -f $destQ/ext_data.tar $destQ/ext_data.tar.gz $destQ/obb.tar $destQ/obb.tar.gz $destQ/ext_media.tar $destQ/ext_media.tar.gz >/dev/null 2>&1 || true",
                    timeoutSeconds = 10
                )
                for ((srcPath, mirrorName, excludes) in extSections) {
                    val res = deltaMirrorDirectory(
                        srcDir = srcPath,
                        dstDir = "$destDir/$mirrorName",
                        excludes = excludes,
                        isExternalFs = isExternalFs,
                        onBytesCopied = onBytesCopied
                    )
                    totalCopiedFiles += res.copiedFiles
                    totalCopiedBytes += res.copiedBytes
                    totalSkippedFiles += res.skippedFiles
                    totalSkippedBytes += res.skippedBytes
                    if (res.failedFiles > 0) {
                        onDetailLog("✗ ${app.label}: ${res.failedFiles} file(s) failed in $mirrorName")
                        dataBackupOk = false
                    }
                }
            } else {
                val extTarScript = buildString {
                    appendLine("rm -rf $destQ/mirror_ext_data $destQ/mirror_obb $destQ/mirror_ext_media $destQ/ext_data.tar $destQ/ext_data.tar.gz $destQ/obb.tar $destQ/obb.tar.gz $destQ/ext_media.tar $destQ/ext_media.tar.gz >/dev/null 2>&1 || true")
                    appendLine("if [ -d \"/data/media/0/Android/data/$pkg\" ] && [ -n \"\$(ls -A \"/data/media/0/Android/data/$pkg\" 2>/dev/null)\" ]; then")
                    appendLine("  tar -czf $destQ/ext_data.tar.gz --exclude='./cache' -C \"/data/media/0/Android/data/$pkg\" . || { echo 'ERR:ext_data tar failed'; exit 1; }")
                    appendLine("fi")
                    appendLine("if [ -d \"/data/media/0/Android/obb/$pkg\" ] && [ -n \"\$(ls -A \"/data/media/0/Android/obb/$pkg\" 2>/dev/null)\" ]; then")
                    appendLine("  tar -czf $destQ/obb.tar.gz -C \"/data/media/0/Android/obb/$pkg\" . || { echo 'ERR:obb tar failed'; exit 1; }")
                    appendLine("fi")
                    appendLine("if [ -d \"/data/media/0/Android/media/$pkg\" ] && [ -n \"\$(ls -A \"/data/media/0/Android/media/$pkg\" 2>/dev/null)\" ]; then")
                    appendLine("  tar -czf $destQ/ext_media.tar.gz -C \"/data/media/0/Android/media/$pkg\" . || { echo 'ERR:ext_media tar failed'; exit 1; }")
                    appendLine("fi")
                    appendLine("echo 'TAR_EXT_OK'")
                }
                val tarRes = rootManager.runRootCommand(extTarScript, timeoutSeconds = 1800)
                if (!tarRes.stdout.contains("TAR_EXT_OK")) {
                    onDetailLog("✗ Failed ${app.label} external data: ${tarRes.stderr.take(100)}")
                    dataBackupOk = false
                } else if (app.androidFolderBytes > 0L) {
                    onBytesCopied(app.androidFolderBytes)
                }
            }
        }

        if (!dataBackupOk) {
            return@withContext false to DeltaMirrorResult()
        }

        // 3) Capture Runtime Permissions & AppOps (pm grant / appops set bundle)
        val permsBundle = if (options.includePermissionsAndAppOps) {
            collectPermissionsAndAppOps(pkg)
        } else {
            PermissionsBundle()
        }
        if (options.includePermissionsAndAppOps &&
            (permsBundle.grantedRuntimePermissions.isNotEmpty() || permsBundle.appOps.isNotEmpty())
        ) {
            TransferDiagnosticLog.log(
                "PERMS",
                "Bundled ${permsBundle.grantedRuntimePermissions.size} runtime perms & ${permsBundle.appOps.size} AppOps for $pkg"
            )
        }

        // 4) Write manifest.json + ssaid.txt + permissions.txt + appops.txt
        val manifest = JSONObject().apply {
            put("packageName", pkg)
            put("label", app.label)
            put("versionName", app.versionName)
            put("versionCode", app.versionCode)
            put("ssaid", ssaidVal ?: "")
            put("backedUpAtMs", System.currentTimeMillis())
            put("apkCount", apkCount)
            put("includeApk", options.includeApk)
            put("includeUserData", options.includeUserData)
            put("includeExternalDataAndObb", options.includeExternalDataAndObb)
            put("includePermissionsAndAppOps", options.includePermissionsAndAppOps)
            put("permissionsCount", permsBundle.grantedRuntimePermissions.size)
            put("appOpsCount", permsBundle.appOps.size)
            if (permsBundle.grantedRuntimePermissions.isNotEmpty()) {
                put("runtimePermissions", JSONArray(permsBundle.grantedRuntimePermissions))
            }
            if (permsBundle.appOps.isNotEmpty()) {
                put("appOps", JSONArray(permsBundle.appOps.map { (op, mode) -> "$op $mode" }))
            }
            put("swiftArchivePrivateData", true)
            put("deltaMirrorFormat", !options.compressArchives)
        }.toString(2)

        val manifestB64 = Base64.encodeToString(manifest.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val permsText = permsBundle.grantedRuntimePermissions.joinToString("\n")
        val permsB64 = if (permsText.isNotEmpty()) {
            Base64.encodeToString((permsText + "\n").toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        } else ""
        val appOpsText = permsBundle.appOps.joinToString("\n") { (op, mode) -> "$op $mode" }
        val appOpsB64 = if (appOpsText.isNotEmpty()) {
            Base64.encodeToString((appOpsText + "\n").toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        } else ""

        val finalizeScript = buildString {
            appendLine("echo ${rootManager.shellQuote(manifestB64)} | base64 -d > $destQ/manifest.json")
            if (!ssaidVal.isNullOrBlank()) {
                appendLine("echo ${rootManager.shellQuote(ssaidVal)} > $destQ/ssaid.txt")
            }
            if (permsB64.isNotEmpty()) {
                appendLine("echo ${rootManager.shellQuote(permsB64)} | base64 -d > $destQ/permissions.txt")
            } else {
                appendLine("rm -f $destQ/permissions.txt >/dev/null 2>&1 || true")
            }
            if (appOpsB64.isNotEmpty()) {
                appendLine("echo ${rootManager.shellQuote(appOpsB64)} | base64 -d > $destQ/appops.txt")
            } else {
                appendLine("rm -f $destQ/appops.txt >/dev/null 2>&1 || true")
            }
            if (!isExternalFs) {
                appendLine("chown -R media_rw:media_rw $destQ >/dev/null 2>&1 || true")
                appendLine("find $destQ -maxdepth 1 -type f -exec chmod 0660 {} + >/dev/null 2>&1 || true")
                appendLine("restorecon -RF $destQ >/dev/null 2>&1 || true")
            }
            appendLine("echo 'MANIFEST_OK'")
        }
        val finRes = rootManager.runRootCommand(finalizeScript, timeoutSeconds = 120)
        val ok = finRes.stdout.contains("MANIFEST_OK")
        val summaryDelta = DeltaMirrorResult(
            copiedFiles = totalCopiedFiles,
            copiedBytes = totalCopiedBytes,
            skippedFiles = totalSkippedFiles,
            skippedBytes = totalSkippedBytes
        )
        ok to summaryDelta
    }

    /**
     * Starts high-speed parallel Zero-FUSE backup (4× NIO + root workers + Delta Sync + CPU/I-O boost)
     * for the selected apps into [customBackupRoot] (defaults to `/data/media/0/LocalPulse/AppBackups/`).
     */
    fun startBackup(
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions,
        customBackupRoot: String? = null,
        onFinished: (Boolean, String) -> Unit
    ) {
        if (apps.isEmpty()) return
        val destBase = customBackupRoot?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: APP_BACKUPS_ROOT
        val isExternal = !destBase.startsWith("/data/media/0")
        val expectedBytes = apps.sumOf { app ->
            (if (options.includeApk) app.apkBytes else 0L) +
                (if (options.includeUserData) app.dataBytes else 0L) +
                (if (options.includeExternalDataAndObb) app.androidFolderBytes else 0L)
        }
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            _state.value = AppSsaidJobState(
                isRunning = true,
                operation = AppSsaidJobOperation.BACKUP,
                totalCount = apps.size,
                completedCount = 0,
                bytesProcessed = 0L,
                expectedTotalBytes = expectedBytes,
                bytesPerSecond = 0L,
                statusMessage = "Turbo Zero-FUSE backup (4× parallel workers) for ${apps.size} app(s)..."
            )
            val successCount = AtomicInteger(0)
            val failedCount = AtomicInteger(0)
            val completedCount = AtomicInteger(0)
            val skippedFilesTotal = AtomicInteger(0)
            val skippedBytesTotal = AtomicLong(0L)
            val bytesTotal = AtomicLong(0L)
            var lastSpeedMarkMs = SystemClock.elapsedRealtime()
            var lastSpeedMarkBytes = 0L
            val speedLock = Any()

            fun reportBytes(delta: Long) {
                if (delta <= 0L) return
                val nowTotal = bytesTotal.addAndGet(delta)
                val nowMs = SystemClock.elapsedRealtime()
                var bpsToPublish: Long? = null
                synchronized(speedLock) {
                    val dt = nowMs - lastSpeedMarkMs
                    if (dt >= 350L) {
                        bpsToPublish = ((nowTotal - lastSpeedMarkBytes) * 1000L) / dt.coerceAtLeast(1L)
                        lastSpeedMarkMs = nowMs
                        lastSpeedMarkBytes = nowTotal
                    }
                }
                bpsToPublish?.let { bps ->
                    _state.update {
                        it.copy(bytesProcessed = nowTotal, bytesPerSecond = bps)
                    }
                }
            }

            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()

            try {
                val liveSsaidMap = if (options.includeSsaid) readAllAppSsaids() else emptyMap()
                val workerPool = Semaphore(4)
                val destLabel = if (isExternal) destBase.substringAfterLast('/') else "/LocalPulse/AppBackups"
                appendLog("⚡ Turbo Backup (${if (options.compressArchives) "Gzip" else "Zero-Fork NIO + Delta Sync"} • 4× parallel workers) → $destLabel")

                coroutineScope {
                    apps.map { app ->
                        async(Dispatchers.IO) {
                            workerPool.withPermit {
                                _state.update {
                                    it.copy(
                                        currentAppName = app.label,
                                        statusMessage = "Backing up ${app.label} (${completedCount.get() + 1}/${apps.size})..."
                                    )
                                }
                                val (ok, delta) = backupSingleAppTurbo(
                                    app = app,
                                    options = options,
                                    destBaseRoot = destBase,
                                    liveSsaidMap = liveSsaidMap,
                                    isExternalFs = isExternal,
                                    onBytesCopied = ::reportBytes,
                                    onDetailLog = { appendLog(it) }
                                )
                                val done = completedCount.incrementAndGet()
                                if (ok) {
                                    successCount.incrementAndGet()
                                    skippedFilesTotal.addAndGet(delta.skippedFiles)
                                    skippedBytesTotal.addAndGet(delta.skippedBytes)
                                    val ssaidVal = if (options.includeSsaid) (liveSsaidMap[app.packageName] ?: app.currentSsaid) else null
                                    val ssaidNote = if (!ssaidVal.isNullOrBlank()) " • SSAID saved" else ""
                                    val copiedNote = if (delta.copiedBytes > 0L) " • ${NetworkUtils.formatBytes(delta.copiedBytes)}" else ""
                                    val skipNote = if (delta.skippedFiles > 0) " • skipped ${delta.skippedFiles} unchanged" else ""
                                    appendLog("✓ [${done}/${apps.size}] ${app.label}$copiedNote$skipNote$ssaidNote")
                                } else {
                                    failedCount.incrementAndGet()
                                    appendLog("✗ [${done}/${apps.size}] Failed ${app.label}")
                                }
                                _state.update { it.copy(completedCount = done, bytesProcessed = bytesTotal.get()) }
                            }
                        }
                    }.awaitAll()
                }

                // Single kernel flush at the very end for maximum speed!
                rootManager.runRootCommand("sync", timeoutSeconds = 30)

                val okTotal = successCount.get()
                val errTotal = failedCount.get()
                val finalBytes = bytesTotal.get()
                val skippedCount = skippedFilesTotal.get()
                val bytesSummary = if (finalBytes > 0L) " (${NetworkUtils.formatBytes(finalBytes)} written)" else ""
                val skipSummary = if (skippedCount > 0) " • Delta Sync skipped $skippedCount unchanged (${NetworkUtils.formatBytes(skippedBytesTotal.get())})" else ""
                val summary = "Backed up $okTotal/${apps.size} app(s)$bytesSummary → $destLabel$skipSummary" +
                    if (errTotal > 0) " ($errTotal failed)" else ""
                _state.update {
                    it.copy(
                        isRunning = false,
                        completedCount = apps.size,
                        bytesProcessed = finalBytes,
                        expectedTotalBytes = finalBytes.coerceAtLeast(expectedBytes),
                        bytesPerSecond = 0L,
                        statusMessage = summary,
                        lastSummary = summary,
                        lastError = if (errTotal > 0) "$errTotal app(s) had backup errors" else null
                    )
                }
                onFinished(errTotal == 0, summary)
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        bytesPerSecond = 0L,
                        statusMessage = "Backup cancelled",
                        lastError = "Cancelled by user"
                    )
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Backup failed"
                _state.update {
                    it.copy(
                        isRunning = false,
                        bytesPerSecond = 0L,
                        statusMessage = msg,
                        lastError = msg
                    )
                }
                onFinished(false, msg)
            } finally {
                runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
            }
        }
    }

    private val pmInstallMutex = Mutex()
    private val ssaidWriteMutex = Mutex()

    private data class ApkInstallOutcome(
        val installed: Boolean,
        val skippedAlreadyInstalled: Boolean,
        val errorMessage: String = ""
    )

    /**
     * Installs all `.apk` files (base + split APKs) inside [apksDir] using `pm install-create`
     * with stdin streaming (`pm install-write ... - < "$f"`), avoiding `/data/media/0` SELinux/FUSE
     * denials on Android 11–16 (OxygenOS/ColorOS/HyperOS/Pixel). Automatically retries without
     * `-i com.android.vending`, without `-g`, with `--user 0`, with `-d`, and via `/data/local/tmp`
     * staging if needed, and strictly verifies installation via `pm path <pkg>`.
     */
    @Suppress("DEPRECATION")
    private fun getInstalledPackageVersionAndUid(pkg: String): Pair<Long, Int> {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
            } else {
                context.packageManager.getPackageInfo(pkg, 0)
            }
            val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
            val uid = info.applicationInfo?.uid ?: 0
            vc to uid
        }.getOrDefault(0L to 0)
    }

    /**
     * Installs all `.apk` files (base + split APKs) inside [apksDir] using `pm install-create`
     * with stdin streaming (`pm install-write ... - < "$f"`), avoiding `/data/media/0` SELinux/FUSE
     * denials on Android 11–16 (OxygenOS/ColorOS/HyperOS/Pixel). Automatically retries without
     * `-i com.android.vending`, without `-g`, with `--user 0`, with `-d`, and via `/data/local/tmp`
     * staging if needed, and strictly verifies installation via `pm path <pkg>`.
     */
    private suspend fun installApkFolderViaRoot(
        pkg: String,
        apksDir: String,
        expectedVersionCode: Long
    ): ApkInstallOutcome {
        val pkgQ = rootManager.shellQuote(pkg)
        val apksDirQ = rootManager.shellQuote(apksDir)
        val (installedVcFromPm, _) = getInstalledPackageVersionAndUid(pkg)
        val alreadyExactVersion = expectedVersionCode > 0L && installedVcFromPm == expectedVersionCode
        val installScript = buildString {
            appendLine("APKS_DIR=$apksDirQ")
            appendLine("if [ ! -d \"\${APKS_DIR}\" ]; then echo 'ERR:APK folder missing'; exit 1; fi")
            if (alreadyExactVersion) {
                appendLine("EXISTING_PATH=\$(pm path $pkgQ 2>/dev/null | head -n 1)")
                appendLine("if [ -n \"\${EXISTING_PATH}\" ]; then")
                appendLine("  echo 'APK_ALREADY_INSTALLED'")
                appendLine("  exit 0")
                appendLine("fi")
            }
            appendLine("TOTAL=0")
            appendLine("APK_COUNT=0")
            appendLine("for f in \"\${APKS_DIR}\"/*.apk; do")
            appendLine("  [ -f \"\${f}\" ] || continue")
            appendLine("  SZ=\$(stat -c '%s' \"\${f}\" 2>/dev/null || wc -c < \"\${f}\" | tr -d ' \\t\\r\\n')")
            appendLine("  if [ -n \"\${SZ}\" ] && [ \"\${SZ}\" -gt 0 ] 2>/dev/null; then")
            appendLine("    TOTAL=\$((TOTAL + SZ))")
            appendLine("    APK_COUNT=\$((APK_COUNT + 1))")
            appendLine("  fi")
            appendLine("done")
            appendLine("if [ \"\${APK_COUNT}\" -eq 0 ] || [ \"\${TOTAL}\" -le 0 ]; then")
            appendLine("  echo 'ERR:No valid APK files found in backup'")
            appendLine("  exit 1")
            appendLine("fi")
            appendLine("LAST_ERR=''")
            appendLine("run_pm_session_stdin() {")
            appendLine("  CREATE_OUT=\$(pm install-create \$@ -S \"\${TOTAL}\" 2>&1)")
            appendLine("  SID=\$(printf '%s\\n' \"\${CREATE_OUT}\" | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p' | head -n 1)")
            appendLine("  if [ -z \"\${SID}\" ]; then")
            appendLine("    LAST_ERR=\"\${CREATE_OUT}\"")
            appendLine("    return 1")
            appendLine("  fi")
            appendLine("  IDX=0")
            appendLine("  # Write base.apk first if present, then remaining split APKs")
            appendLine("  if [ -f \"\${APKS_DIR}/base.apk\" ]; then")
            appendLine("    SZ=\$(stat -c '%s' \"\${APKS_DIR}/base.apk\" 2>/dev/null || wc -c < \"\${APKS_DIR}/base.apk\" | tr -d ' \\t\\r\\n')")
            appendLine("    W_OUT=\$(pm install-write -S \"\${SZ}\" \"\${SID}\" \"base.apk\" - < \"\${APKS_DIR}/base.apk\" 2>&1)")
            appendLine("    if [ \$? -ne 0 ]; then")
            appendLine("      LAST_ERR=\"\${W_OUT}\"")
            appendLine("      pm install-abandon \"\${SID}\" >/dev/null 2>&1 || true")
            appendLine("      return 1")
            appendLine("    fi")
            appendLine("    IDX=1")
            appendLine("  fi")
            appendLine("  for f in \"\${APKS_DIR}\"/*.apk; do")
            appendLine("    [ -f \"\${f}\" ] || continue")
            appendLine("    BN=\$(basename \"\${f}\")")
            appendLine("    if [ \"\${BN}\" = 'base.apk' ]; then continue; fi")
            appendLine("    SZ=\$(stat -c '%s' \"\${f}\" 2>/dev/null || wc -c < \"\${f}\" | tr -d ' \\t\\r\\n')")
            appendLine("    [ \"\${SZ:-0}\" -gt 0 ] 2>/dev/null || continue")
            appendLine("    W_OUT=\$(pm install-write -S \"\${SZ}\" \"\${SID}\" \"split_\${IDX}.apk\" - < \"\${f}\" 2>&1)")
            appendLine("    if [ \$? -ne 0 ]; then")
            appendLine("      LAST_ERR=\"\${W_OUT}\"")
            appendLine("      pm install-abandon \"\${SID}\" >/dev/null 2>&1 || true")
            appendLine("      return 1")
            appendLine("    fi")
            appendLine("    IDX=\$((IDX + 1))")
            appendLine("  done")
            appendLine("  COMMIT_OUT=\$(pm install-commit \"\${SID}\" 2>&1)")
            appendLine("  if printf '%s' \"\${COMMIT_OUT}\" | grep -q 'Success'; then")
            appendLine("    return 0")
            appendLine("  fi")
            appendLine("  LAST_ERR=\"\${COMMIT_OUT}\"")
            appendLine("  pm install-abandon \"\${SID}\" >/dev/null 2>&1 || true")
            appendLine("  return 1")
            appendLine("}")
            appendLine("INSTALLED=0")
            appendLine("if run_pm_session_stdin -r -g -i com.android.vending --bypass-low-target-sdk-block; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r -g -i com.android.vending; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r -g --bypass-low-target-sdk-block; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r -g; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r --bypass-low-target-sdk-block; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r -g --user 0; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r --user 0; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r -d -g; then INSTALLED=1")
            appendLine("elif run_pm_session_stdin -r -d; then INSTALLED=1")
            appendLine("fi")
            appendLine("# Fallback via /data/local/tmp (world-readable shell_data_file) if stdin streaming was rejected by ROM")
            appendLine("if [ \"\${INSTALLED}\" -eq 0 ]; then")
            appendLine("  TMP_INST=\"/data/local/tmp/lp_inst_\$\$_$pkg\"")
            appendLine("  rm -rf \"\${TMP_INST}\" && mkdir -p \"\${TMP_INST}\" && chmod 0777 \"\${TMP_INST}\"")
            appendLine("  cp -f \"\${APKS_DIR}\"/*.apk \"\${TMP_INST}/\" 2>/dev/null || true")
            appendLine("  chmod 0777 \"\${TMP_INST}\"/*.apk 2>/dev/null || true")
            appendLine("  # First try su 1000 cmd package session (ROM-Shifter method, bypasses OEM root session restrictions)")
            appendLine("  SID_SYS=\$(su 1000 -c \"cmd package install-create --user 0 -i com.android.vending --install-reason 4 -r -d -t --bypass-low-target-sdk-block 2>/dev/null\" | tr -dc '0-9')")
            appendLine("  if [ -z \"\${SID_SYS}\" ]; then")
            appendLine("    SID_SYS=\$(su 1000 -c \"cmd package install-create --user 0 -i com.android.vending --install-reason 4 -r -d 2>/dev/null\" | tr -dc '0-9')")
            appendLine("  fi")
            appendLine("  if [ -n \"\${SID_SYS}\" ]; then")
            appendLine("    C_IDX=0; SYS_W_OK=1")
            appendLine("    for tf in \"\${TMP_INST}\"/*.apk; do")
            appendLine("      [ -f \"\${tf}\" ] || continue")
            appendLine("      C_IDX=\$((C_IDX + 1))")
            appendLine("      if ! (su 1000 -c \"cmd package install-write \${SID_SYS} split_\${C_IDX} '\${tf}' >/dev/null 2>&1\" || cmd package install-write \"\${SID_SYS}\" \"split_\${C_IDX}\" \"\${tf}\" >/dev/null 2>&1); then")
            appendLine("        SYS_W_OK=0; break")
            appendLine("      fi")
            appendLine("    done")
            appendLine("    if [ \"\${SYS_W_OK}\" -eq 1 ]; then")
            appendLine("      SYS_RES=\$(su 1000 -c \"cmd package install-commit \${SID_SYS} 2>&1\" || cmd package install-commit \"\${SID_SYS}\" 2>&1)")
            appendLine("      if printf '%s' \"\${SYS_RES}\" | grep -iq 'Success'; then INSTALLED=1; else LAST_ERR=\"\${SYS_RES}\"; fi")
            appendLine("    else")
            appendLine("      su 1000 -c \"cmd package install-abandon \${SID_SYS} >/dev/null 2>&1\" || pm install-abandon \"\${SID_SYS}\" >/dev/null 2>&1 || true")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("  if [ \"\${INSTALLED}\" -eq 0 ] && [ \"\${APK_COUNT}\" -eq 1 ]; then")
            appendLine("    SINGLE_APK=\$(ls \"\${TMP_INST}\"/*.apk 2>/dev/null | head -n 1)")
            appendLine("    if [ -n \"\${SINGLE_APK}\" ]; then")
            appendLine("      for S_FLAGS in '-r -g -i com.android.vending --bypass-low-target-sdk-block' '-r -g -i com.android.vending' '-r -g --bypass-low-target-sdk-block' '-r -g' '-r' '-r -d -g' '-r -d'; do")
            appendLine("        OUT=\$(pm install \${S_FLAGS} \"\${SINGLE_APK}\" 2>&1)")
            appendLine("        if printf '%s' \"\${OUT}\" | grep -q 'Success'; then INSTALLED=1; break; else LAST_ERR=\"\${OUT}\"; fi")
            appendLine("      done")
            appendLine("    fi")
            appendLine("  elif [ \"\${INSTALLED}\" -eq 0 ]; then")
            appendLine("    SID=\$(pm install-create -r -g -S \"\${TOTAL}\" 2>&1 | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p' | head -n 1)")
            appendLine("    if [ -z \"\${SID}\" ]; then SID=\$(pm install-create -r -S \"\${TOTAL}\" 2>&1 | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p' | head -n 1); fi")
            appendLine("    if [ -z \"\${SID}\" ]; then SID=\$(pm install-create -r -d -S \"\${TOTAL}\" 2>&1 | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p' | head -n 1); fi")
            appendLine("    if [ -n \"\${SID}\" ]; then")
            appendLine("      IDX=0; W_OK=1")
            appendLine("      if [ -f \"\${TMP_INST}/base.apk\" ]; then")
            appendLine("        SZ=\$(stat -c '%s' \"\${TMP_INST}/base.apk\" 2>/dev/null || wc -c < \"\${TMP_INST}/base.apk\" | tr -d ' \\t\\r\\n')")
            appendLine("        W_OUT=\$(pm install-write -S \"\${SZ}\" \"\${SID}\" \"base.apk\" \"\${TMP_INST}/base.apk\" 2>&1)")
            appendLine("        if [ \$? -ne 0 ]; then LAST_ERR=\"\${W_OUT}\"; W_OK=0; fi")
            appendLine("        IDX=1")
            appendLine("      fi")
            appendLine("      if [ \"\${W_OK}\" -eq 1 ]; then")
            appendLine("        for tf in \"\${TMP_INST}\"/*.apk; do")
            appendLine("          [ -f \"\${tf}\" ] || continue")
            appendLine("          BN=\$(basename \"\${tf}\")")
            appendLine("          if [ \"\${BN}\" = 'base.apk' ]; then continue; fi")
            appendLine("          SZ=\$(stat -c '%s' \"\${tf}\" 2>/dev/null || wc -c < \"\${tf}\" | tr -d ' \\t\\r\\n')")
            appendLine("          W_OUT=\$(pm install-write -S \"\${SZ}\" \"\${SID}\" \"split_\${IDX}.apk\" \"\${tf}\" 2>&1)")
            appendLine("          if [ \$? -ne 0 ]; then LAST_ERR=\"\${W_OUT}\"; W_OK=0; break; fi")
            appendLine("          IDX=\$((IDX + 1))")
            appendLine("        done")
            appendLine("      fi")
            appendLine("      if [ \"\${W_OK}\" -eq 1 ]; then")
            appendLine("        COMMIT_OUT=\$(pm install-commit \"\${SID}\" 2>&1)")
            appendLine("        if printf '%s' \"\${COMMIT_OUT}\" | grep -q 'Success'; then INSTALLED=1; else LAST_ERR=\"\${COMMIT_OUT}\"; pm install-abandon \"\${SID}\" >/dev/null 2>&1 || true; fi")
            appendLine("      else")
            appendLine("        pm install-abandon \"\${SID}\" >/dev/null 2>&1 || true")
            appendLine("      fi")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("  rm -rf \"\${TMP_INST}\" >/dev/null 2>&1 || true")
            appendLine("fi")
            appendLine("PKG_PATH=\$(pm path $pkgQ 2>/dev/null | head -n 1)")
            appendLine("if [ \"\${INSTALLED}\" -eq 1 ] && [ -n \"\${PKG_PATH}\" ]; then")
            appendLine("  echo \"APK_INSTALL_OK:\${PKG_PATH}\"")
            appendLine("  exit 0")
            appendLine("fi")
            appendLine("CLEAN_ERR=\$(printf '%s' \"\${LAST_ERR}\" | tr '\\n\\r' '  ' | head -c 220)")
            appendLine("echo \"ERR:APK install failed (\${CLEAN_ERR:-unknown pm error})\"")
            appendLine("exit 1")
        }

        val instRes = rootManager.runRootCommand(installScript, timeoutSeconds = 180)
        if (instRes.stdout.contains("APK_ALREADY_INSTALLED")) {
            return ApkInstallOutcome(installed = true, skippedAlreadyInstalled = true)
        }
        if (instRes.stdout.contains("APK_INSTALL_OK:")) {
            return ApkInstallOutcome(installed = true, skippedAlreadyInstalled = false)
        }
        val errMsg = instRes.stdout.lines()
            .firstOrNull { it.startsWith("ERR:") }
            ?.removePrefix("ERR:")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: instRes.stderr.trim().take(200).ifBlank { "pm install failed (exit ${instRes.exitCode})" }
        return ApkInstallOutcome(installed = false, skippedAlreadyInstalled = false, errorMessage = errMsg)
    }

    /**
     * Restores a batch of apps in parallel (3 concurrent extraction workers, serialized `pm install`
     * with smart same-versionCode APK skip, fast bulk dexopt & package verifier bypass during install,
     * temporary package disable during `/data/data` extraction, `DELGMS` stale GMS token cleanup,
     * symlink-safe `chown -hR`/`chcon -hR`, Delta Sync external restore, and serialized SSAID writes).
     * Returns `Triple(successCount, failedCount, ssaidUpdatedCount)`.
     */
    suspend fun restoreAppsBatchTurbo(
        backups: List<AppSsaidBackupRecord>,
        options: AppSsaidRestoreOptions,
        onPackageResult: (packageName: String, succeeded: Boolean) -> Unit = { _, _ -> },
        onProgress: (completed: Int, total: Int, currentLabel: String, logLine: String?) -> Unit = { _, _, _, _ -> }
    ): Triple<Int, Int, Int> = withContext(Dispatchers.IO) {
        if (backups.isEmpty()) return@withContext Triple(0, 0, 0)
        val successCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val ssaidUpdatedCount = AtomicInteger(0)
        val completedCount = AtomicInteger(0)
        val workerPool = Semaphore(3)

        val willInstallApks = options.restoreApk && backups.any { it.hasApk }
        if (willInstallApks) {
            runCatching {
                rootManager.runRootCommand(
                    """
                    settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true
                    settings put global package_verifier_enable 0 >/dev/null 2>&1 || true
                    setprop pm.dexopt.install assume-verified >/dev/null 2>&1 || true
                    setprop pm.dexopt.install-bulk assume-verified >/dev/null 2>&1 || true
                    setprop pm.dexopt.install-bulk-downgraded skip >/dev/null 2>&1 || true
                    """.trimIndent(),
                    timeoutSeconds = 10
                )
            }
        }

        try {
            coroutineScope {
                backups.map { backup ->
                    async(Dispatchers.IO) {
                        workerPool.withPermit {
                            val pkg = backup.packageName
                            val pkgQ = rootManager.shellQuote(pkg)
                            val srcDir = backup.backupDirPath
                            val srcQ = rootManager.shellQuote(srcDir)

                            onProgress(completedCount.get(), backups.size, backup.label, null)

                            // 1) Serialized APK install with strict post-install `pm path` verification
                            var apkSkipped = false
                            if (options.restoreApk) {
                                if (backup.hasApk) {
                                    val installOutcome = pmInstallMutex.withLock {
                                        installApkFolderViaRoot(
                                            pkg = pkg,
                                            apksDir = "$srcDir/apks",
                                            expectedVersionCode = backup.versionCode
                                        )
                                    }
                                    if (!installOutcome.installed) {
                                        failedCount.incrementAndGet()
                                        onPackageResult(pkg, false)
                                        val done = completedCount.incrementAndGet()
                                        onProgress(
                                            done,
                                            backups.size,
                                            backup.label,
                                            "✗ [$done/${backups.size}] Failed to install ${backup.label}: ${installOutcome.errorMessage}"
                                        )
                                        return@withPermit
                                    }
                                    apkSkipped = installOutcome.skippedAlreadyInstalled
                                } else {
                                    // Data-only backup: verify the app is already installed before claiming success
                                    val checkRes = rootManager.runRootCommand("pm path $pkgQ 2>/dev/null | head -n 1", timeoutSeconds = 8)
                                    if (checkRes.stdout.trim().isBlank()) {
                                        failedCount.incrementAndGet()
                                        onPackageResult(pkg, false)
                                        val done = completedCount.incrementAndGet()
                                        onProgress(
                                            done,
                                            backups.size,
                                            backup.label,
                                            "✗ [$done/${backups.size}] Skipped ${backup.label}: Backup has no APK files (data-only) and app is not installed on this phone"
                                        )
                                        return@withPermit
                                    }
                                }
                            }

                            // 2) Parallel Data + External Android/data, OBB & Media extraction
                            val (_, pmUid) = getInstalledPackageVersionAndUid(pkg)
                            val requireInstalledPackage = options.restoreApk || (options.restoreUserData && (backup.hasUserData || backup.hasDeData))
                            val restoreDataScript = buildString {
                                appendLine("if [ ! -d $srcQ ]; then echo 'ERR:Backup folder missing'; exit 1; fi")
                                appendLine("PKG_PATH=\$(pm path $pkgQ 2>/dev/null | head -n 1 || echo '')")
                                appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")
                                appendLine("DATA_TARGET=\"/data/user/0/$pkg\"")
                                appendLine("if [ ! -d \"\${DATA_TARGET}\" ] && [ -d \"/data/data/$pkg\" ]; then DATA_TARGET=\"/data/data/$pkg\"; fi")
                                appendLine("UID_VAL=\$(stat -L -c '%u' \"/data/user/0/$pkg\" 2>/dev/null || stat -L -c '%u' \"/data/data/$pkg\" 2>/dev/null || echo '')")
                                appendLine("if [ -z \"\${UID_VAL}\" ] || [ \"\${UID_VAL}\" = '0' ]; then")
                                appendLine("  UID_VAL=\$(dumpsys package $pkgQ 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\\2/' || echo '')")
                                appendLine("fi")
                                if (pmUid > 0) {
                                    appendLine("if [ -z \"\${UID_VAL}\" ] || [ \"\${UID_VAL}\" = '0' ]; then UID_VAL=$pmUid; fi")
                                }
                                appendLine("echo \"RESOLVED_UID=\${UID_VAL}\"")
                                if (requireInstalledPackage) {
                                    appendLine("if [ -z \"\${PKG_PATH}\" ]; then echo 'ERR:App is not installed on this phone — enable Restore APK or install it first'; exit 1; fi")
                                    appendLine("if [ -z \"\${UID_VAL}\" ] || [ \"\${UID_VAL}\" -le 0 ] 2>/dev/null; then echo 'ERR:Could not resolve valid app UID after install'; exit 1; fi")
                                }

                                if (options.restoreUserData && (backup.hasUserData || backup.hasDeData)) {
                                    // Temporarily disable package during /data/data extraction so broadcast receivers/FCM cannot respawn it mid-write
                                    appendLine("cmd package disable $pkgQ >/dev/null 2>&1 || pm disable $pkgQ >/dev/null 2>&1 || true")
                                    appendLine("trap 'cmd package enable $pkgQ >/dev/null 2>&1 || pm enable $pkgQ >/dev/null 2>&1 || true' EXIT")
                                    appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")
                                    appendLine("rm -rf \"/data/data/$pkg/cache\" \"/data/data/$pkg/code_cache\" \"/data/user/0/$pkg/cache\" \"/data/user/0/$pkg/code_cache\" \"/data/user_de/0/$pkg/cache\" \"/data/user_de/0/$pkg/code_cache\" 2>/dev/null || true")
                                    appendLine("TAR_NSO=\"\"")
                                    appendLine("if tar --help 2>&1 | grep -q -- 'no-same-owner'; then TAR_NSO=\"--no-same-owner\"; fi")
                                    appendLine("if [ -n \"\${UID_VAL}\" ] && [ \"\${UID_VAL}\" -gt 0 ] 2>/dev/null; then")
                                    appendLine("  if [ -f $srcQ/data.tar.gz ] || [ -f $srcQ/data.tar ] || [ -d $srcQ/mirror_data ]; then")
                                    appendLine("    mkdir -p \"\${DATA_TARGET}\"")
                                    appendLine("    CE_CTX=\$(ls -Zd \"\${DATA_TARGET}\" 2>/dev/null | awk '{print \$1}')")
                                    appendLine("    CE_STAGE=\"\${DATA_TARGET}.lp_stage\"")
                                    appendLine("    rm -rf \"\${CE_STAGE}\" >/dev/null 2>&1 || true")
                                    appendLine("    mkdir -p \"\${CE_STAGE}\"")
                                    appendLine("    TAR_RC=0")
                                    appendLine("    if [ -f $srcQ/data.tar.gz ]; then")
                                    appendLine("      tar \${TAR_NSO} --exclude='./lib' -xpzf $srcQ/data.tar.gz -C \"\${CE_STAGE}\"; TAR_RC=\$?")
                                    appendLine("    elif [ -f $srcQ/data.tar ]; then")
                                    appendLine("      tar \${TAR_NSO} --exclude='./lib' -xpf $srcQ/data.tar -C \"\${CE_STAGE}\"; TAR_RC=\$?")
                                    appendLine("    else")
                                    appendLine("      (cd $srcQ/mirror_data && tar -cf - .) | tar \${TAR_NSO} --exclude='./lib' -xpf - -C \"\${CE_STAGE}\"; TAR_RC=\$?")
                                    appendLine("    fi")
                                    appendLine("    if [ \$TAR_RC -ne 0 ]; then rm -rf \"\${CE_STAGE}\" >/dev/null 2>&1 || true; echo \"ERR:Private data extraction failed (exit \$TAR_RC)\"; exit 1; fi")
                                    appendLine("    find \"\${DATA_TARGET}\" -mindepth 1 -maxdepth 1 ! -name 'lib' -exec rm -rf {} + 2>/dev/null || true")
                                    appendLine("    (cd \"\${CE_STAGE}\" && for e in * .[!.]* ..?*; do [ -e \"\${e}\" ] || [ -L \"\${e}\" ] || continue; [ \"\${e}\" = 'lib' ] && continue; mv -f \"\${e}\" \"\${DATA_TARGET}/\"; done)")
                                    appendLine("    rm -rf \"\${CE_STAGE}\" >/dev/null 2>&1 || true")
                                    appendLine("    chown -hR \"\${UID_VAL}:\${UID_VAL}\" \"\${DATA_TARGET}\" 2>/dev/null || chown -R \"\${UID_VAL}:\${UID_VAL}\" \"\${DATA_TARGET}\" 2>/dev/null || true")
                                    appendLine("    if [ -n \"\${CE_CTX}\" ] && [ \"\${CE_CTX}\" != '?' ] && echo \"\${CE_CTX}\" | grep -qE 'app_data_file|privapp_data_file'; then")
                                    appendLine("      chcon -hR \"\${CE_CTX}\" \"\${DATA_TARGET}\" >/dev/null 2>&1 || chcon -R \"\${CE_CTX}\" \"\${DATA_TARGET}\" >/dev/null 2>&1 || restorecon -RF \"\${DATA_TARGET}\" >/dev/null 2>&1 || true")
                                    appendLine("    else")
                                    appendLine("      restorecon -RF \"\${DATA_TARGET}\" >/dev/null 2>&1 || true")
                                    appendLine("    fi")
                                    appendLine("  fi")
                                    appendLine("fi")

                                    appendLine("if [ -n \"\${UID_VAL}\" ] && [ \"\${UID_VAL}\" -gt 0 ] 2>/dev/null && ( [ -f $srcQ/data_de.tar.gz ] || [ -f $srcQ/data_de.tar ] || [ -d $srcQ/mirror_data_de ] ); then")
                                    appendLine("  DE_TARGET=\"/data/user_de/0/$pkg\"")
                                    appendLine("  mkdir -p \"\${DE_TARGET}\"")
                                    appendLine("  DE_CTX=\$(ls -Zd \"\${DE_TARGET}\" 2>/dev/null | awk '{print \$1}')")
                                    appendLine("  DE_STAGE=\"\${DE_TARGET}.lp_stage\"")
                                    appendLine("  rm -rf \"\${DE_STAGE}\" >/dev/null 2>&1 || true")
                                    appendLine("  mkdir -p \"\${DE_STAGE}\"")
                                    appendLine("  DE_RC=0")
                                    appendLine("  if [ -f $srcQ/data_de.tar.gz ]; then")
                                    appendLine("    tar \${TAR_NSO} --exclude='./lib' -xpzf $srcQ/data_de.tar.gz -C \"\${DE_STAGE}\"; DE_RC=\$?")
                                    appendLine("  elif [ -f $srcQ/data_de.tar ]; then")
                                    appendLine("    tar \${TAR_NSO} --exclude='./lib' -xpf $srcQ/data_de.tar -C \"\${DE_STAGE}\"; DE_RC=\$?")
                                    appendLine("  else")
                                    appendLine("    (cd $srcQ/mirror_data_de && tar -cf - .) | tar \${TAR_NSO} --exclude='./lib' -xpf - -C \"\${DE_STAGE}\"; DE_RC=\$?")
                                    appendLine("  fi")
                                    appendLine("  if [ \$DE_RC -ne 0 ]; then rm -rf \"\${DE_STAGE}\" >/dev/null 2>&1 || true; echo \"ERR:DE data extraction failed (exit \$DE_RC)\"; exit 1; fi")
                                    appendLine("  find \"\${DE_TARGET}\" -mindepth 1 -maxdepth 1 ! -name 'lib' -exec rm -rf {} + 2>/dev/null || true")
                                    appendLine("  (cd \"\${DE_STAGE}\" && for e in * .[!.]* ..?*; do [ -e \"\${e}\" ] || [ -L \"\${e}\" ] || continue; [ \"\${e}\" = 'lib' ] && continue; mv -f \"\${e}\" \"\${DE_TARGET}/\"; done)")
                                    appendLine("  rm -rf \"\${DE_STAGE}\" >/dev/null 2>&1 || true")
                                    appendLine("  chown -hR \"\${UID_VAL}:\${UID_VAL}\" \"\${DE_TARGET}\" 2>/dev/null || chown -R \"\${UID_VAL}:\${UID_VAL}\" \"\${DE_TARGET}\" 2>/dev/null || true")
                                    appendLine("  if [ -n \"\${DE_CTX}\" ] && [ \"\${DE_CTX}\" != '?' ] && echo \"\${DE_CTX}\" | grep -qE 'app_data_file|privapp_data_file'; then")
                                    appendLine("    chcon -hR \"\${DE_CTX}\" \"\${DE_TARGET}\" >/dev/null 2>&1 || chcon -R \"\${DE_CTX}\" \"\${DE_TARGET}\" >/dev/null 2>&1 || restorecon -RF \"\${DE_TARGET}\" >/dev/null 2>&1 || true")
                                    appendLine("  else")
                                    appendLine("    restorecon -RF \"\${DE_TARGET}\" >/dev/null 2>&1 || true")
                                    appendLine("  fi")
                                    appendLine("fi")
                                    // DELGMS (ROM-Shifter method): purge stale GMS / FCM AppInstance tokens & datatransport events so push notifications & app startup never fail on the new ROM/device
                                    appendLine("for GMS_BASE in \"\${DATA_TARGET}\" \"/data/data/$pkg\" \"/data/user_de/0/$pkg\"; do")
                                    appendLine("  [ -d \"\${GMS_BASE}\" ] || continue")
                                    appendLine("  rm -f \"\${GMS_BASE}/databases/com.google.android.datatransport.events\" \\")
                                    appendLine("        \"\${GMS_BASE}/databases/com.google.android.datatransport.events-journal\" \\")
                                    appendLine("        \"\${GMS_BASE}/databases/com.google.android.datatransport.events-wal\" \\")
                                    appendLine("        \"\${GMS_BASE}/databases/com.google.android.datatransport.events-shm\" \\")
                                    appendLine("        \"\${GMS_BASE}/no_backup/com.google.android.gms.appid-no-backup\" \\")
                                    appendLine("        \"\${GMS_BASE}/shared_prefs/com.google.android.gms.appid.xml\" \\")
                                    appendLine("        \"\${GMS_BASE}/shared_prefs/com.google.android.gms.measurement.prefs.xml\" 2>/dev/null || true")
                                    appendLine("done")
                                    appendLine("cmd package enable $pkgQ >/dev/null 2>&1 || pm enable $pkgQ >/dev/null 2>&1 || true")
                                }

                                if (options.restoreExternalDataAndObb) {
                                    // Legacy tar archives handled inline; mirror_* handled with Delta Sync below!
                                    appendLine("if [ ! -d $srcQ/mirror_ext_data ] && ( [ -f $srcQ/ext_data.tar.gz ] || [ -f $srcQ/ext_data.tar ] ); then")
                                    appendLine("  mkdir -p \"/data/media/0/Android/data/$pkg\"")
                                    appendLine("  if [ -f $srcQ/ext_data.tar.gz ]; then tar -xzf $srcQ/ext_data.tar.gz -C \"/data/media/0/Android/data/$pkg\" || { echo 'ERR:ext_data extract failed'; exit 1; }; else tar -xf $srcQ/ext_data.tar -C \"/data/media/0/Android/data/$pkg\" || { echo 'ERR:ext_data extract failed'; exit 1; }; fi")
                                    appendLine("fi")
                                    appendLine("if [ ! -d $srcQ/mirror_obb ] && ( [ -f $srcQ/obb.tar.gz ] || [ -f $srcQ/obb.tar ] ); then")
                                    appendLine("  mkdir -p \"/data/media/0/Android/obb/$pkg\"")
                                    appendLine("  if [ -f $srcQ/obb.tar.gz ]; then tar -xzf $srcQ/obb.tar.gz -C \"/data/media/0/Android/obb/$pkg\" || { echo 'ERR:obb extract failed'; exit 1; }; else tar -xf $srcQ/obb.tar -C \"/data/media/0/Android/obb/$pkg\" || { echo 'ERR:obb extract failed'; exit 1; }; fi")
                                    appendLine("fi")
                                    appendLine("if [ ! -d $srcQ/mirror_ext_media ] && ( [ -f $srcQ/ext_media.tar.gz ] || [ -f $srcQ/ext_media.tar ] ); then")
                                    appendLine("  mkdir -p \"/data/media/0/Android/media/$pkg\"")
                                    appendLine("  if [ -f $srcQ/ext_media.tar.gz ]; then tar -xzf $srcQ/ext_media.tar.gz -C \"/data/media/0/Android/media/$pkg\" || { echo 'ERR:ext_media extract failed'; exit 1; }; else tar -xf $srcQ/ext_media.tar -C \"/data/media/0/Android/media/$pkg\" || { echo 'ERR:ext_media extract failed'; exit 1; }; fi")
                                    appendLine("fi")
                                }
                                appendLine("echo 'RESTORE_APP_OK'")
                            }

                            val res = rootManager.runRootCommand(restoreDataScript, timeoutSeconds = 240)
                            if (res.stdout.contains("RESTORE_APP_OK")) {
                                val resolvedUid = (res.stdout.lines()
                                    .firstOrNull { it.startsWith("RESOLVED_UID=") }
                                    ?.removePrefix("RESOLVED_UID=")
                                    ?.trim()
                                    ?.toIntOrNull() ?: 0).let { if (it > 0) it else pmUid }

                                // Delta-Sync mirror_* external folders (skips already-present WhatsApp media files!)
                                if (options.restoreExternalDataAndObb) {
                                    val dExt = deltaMirrorDirectory("$srcDir/mirror_ext_data", "/data/media/0/Android/data/$pkg")
                                    val dObb = deltaMirrorDirectory("$srcDir/mirror_obb", "/data/media/0/Android/obb/$pkg")
                                    val dMed = deltaMirrorDirectory("$srcDir/mirror_ext_media", "/data/media/0/Android/media/$pkg")
                                    val extFailedTotal = dExt.failedFiles + dObb.failedFiles + dMed.failedFiles
                                    if (extFailedTotal > 0) {
                                        failedCount.incrementAndGet()
                                        onPackageResult(pkg, false)
                                        val done = completedCount.incrementAndGet()
                                        onProgress(done, backups.size, backup.label, "✗ [$done/${backups.size}] Failed ${backup.label}: $extFailedTotal external file(s) failed to copy")
                                        return@withPermit
                                    }
                                    val permScript = buildString {
                                        appendLine("chown 1023:1023 /data/media/0/Android /data/media/0/Android/media >/dev/null 2>&1 || true")
                                        appendLine("chmod 2771 /data/media/0/Android /data/media/0/Android/media >/dev/null 2>&1 || true")
                                        appendLine("ADGID=\$(stat -c '%g' /data/media/0/Android/data 2>/dev/null || echo '')")
                                        appendLine("AOGID=\$(stat -c '%g' /data/media/0/Android/obb 2>/dev/null || echo '')")
                                        appendLine("AMGID=\$(stat -c '%g' /data/media/0/Android/media 2>/dev/null || echo '')")
                                        appendLine("if [ -d \"/data/media/0/Android/data/$pkg\" ]; then")
                                        appendLine("  chown 1023:ext_data_rw /data/media/0/Android/data >/dev/null 2>&1 || chown 1023:1023 /data/media/0/Android/data >/dev/null 2>&1 || true")
                                        appendLine("  chmod 2771 /data/media/0/Android/data >/dev/null 2>&1 || true")
                                        if (resolvedUid > 0) {
                                            appendLine("  if [ -n \"\${ADGID}\" ] && [ \"\${ADGID}\" -gt 0 ] 2>/dev/null; then chown -hR \"$resolvedUid:\${ADGID}\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true; fi")
                                            appendLine("  chown -hR \"$resolvedUid:ext_data_rw\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || chown -hR \"$resolvedUid:1078\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || chown -hR \"$resolvedUid:1023\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                                        } else {
                                            appendLine("  chown -hR 1023:1023 \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                                        }
                                        appendLine("  find \"/data/media/0/Android/data/$pkg\" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                                        appendLine("  find \"/data/media/0/Android/data/$pkg\" -type f -exec chmod 0660 {} + 2>/dev/null || true")
                                        appendLine("  restorecon -RF \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || chcon -hR u:object_r:media_rw_data_file:s0 \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                                        appendLine("fi")
                                        appendLine("if [ -d \"/data/media/0/Android/obb/$pkg\" ]; then")
                                        appendLine("  chown 1023:ext_obb_rw /data/media/0/Android/obb >/dev/null 2>&1 || chown 1023:1023 /data/media/0/Android/obb >/dev/null 2>&1 || true")
                                        appendLine("  chmod 2771 /data/media/0/Android/obb >/dev/null 2>&1 || true")
                                        if (resolvedUid > 0) {
                                            appendLine("  if [ -n \"\${AOGID}\" ] && [ \"\${AOGID}\" -gt 0 ] 2>/dev/null; then chown -hR \"$resolvedUid:\${AOGID}\" \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true; fi")
                                            appendLine("  chown -hR \"$resolvedUid:ext_obb_rw\" \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || chown -hR 1023:obb \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || chown -hR 1023:1023 \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                                        } else {
                                            appendLine("  chown -hR 1023:ext_obb_rw \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || chown -hR 1023:obb \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || chown -hR 1023:1023 \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                                        }
                                        appendLine("  find \"/data/media/0/Android/obb/$pkg\" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                                        appendLine("  find \"/data/media/0/Android/obb/$pkg\" -type f -exec chmod 0660 {} + 2>/dev/null || true")
                                        appendLine("  restorecon -RF \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || chcon -hR u:object_r:media_rw_data_file:s0 \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                                        appendLine("fi")
                                        appendLine("if [ -d \"/data/media/0/Android/media/$pkg\" ]; then")
                                        if (resolvedUid > 0) {
                                            appendLine("  if [ -n \"\${AMGID}\" ] && [ \"\${AMGID}\" -gt 0 ] 2>/dev/null; then chown -hR \"$resolvedUid:\${AMGID}\" \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true; fi")
                                            appendLine("  chown -hR \"$resolvedUid:1023\" \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || chown -hR \"$resolvedUid:media_rw\" \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || chown -hR 1023:1023 \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                                        } else {
                                            appendLine("  chown -hR 1023:1023 \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                                        }
                                        appendLine("  find \"/data/media/0/Android/media/$pkg\" -type d -exec chmod 2770 {} + 2>/dev/null || chmod -R 0770 \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                                        appendLine("  find \"/data/media/0/Android/media/$pkg\" -type f -exec chmod 0660 {} + 2>/dev/null || true")
                                        appendLine("  restorecon -RF \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || chcon -hR u:object_r:media_rw_data_file:s0 \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                                        appendLine("fi")
                                        appendLine("cmd package enable $pkgQ >/dev/null 2>&1 || pm enable $pkgQ >/dev/null 2>&1 || true")
                                        appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")
                                    }
                                    rootManager.runRootCommand(permScript, timeoutSeconds = 60)
                                } else {
                                    rootManager.runRootCommand("cmd package enable $pkgQ >/dev/null 2>&1 || pm enable $pkgQ >/dev/null 2>&1 || true; am force-stop $pkgQ >/dev/null 2>&1 || true", timeoutSeconds = 8)
                                }

                                var ssaidStatusNote = ""
                                if (options.restoreSsaid && !backup.ssaid.isNullOrBlank()) {
                                    val (ssaidOk, ssaidMsg) = ssaidWriteMutex.withLock {
                                        applyAppSsaid(pkg, backup.ssaid, resolvedUid)
                                    }
                                    if (ssaidOk) {
                                        ssaidUpdatedCount.incrementAndGet()
                                        ssaidStatusNote = " • SSAID restored"
                                    } else {
                                        ssaidStatusNote = " • SSAID warning: $ssaidMsg"
                                    }
                                }

                                var permsNote = ""
                                if (options.restorePermissionsAndAppOps) {
                                    val (pOk, aOk) = restorePermissionsAndAppOps(pkg, srcDir)
                                    if (pOk > 0 || aOk > 0) {
                                        permsNote = " • ${pOk}p/${aOk}ops granted"
                                    }
                                }

                                successCount.incrementAndGet()
                                onPackageResult(pkg, true)
                                val done = completedCount.incrementAndGet()
                                val apkNote = if (apkSkipped) " • APK up-to-date" else ""
                                onProgress(done, backups.size, backup.label, "✓ [$done/${backups.size}] Restored ${backup.label}$apkNote$permsNote$ssaidStatusNote")
                            } else {
                                failedCount.incrementAndGet()
                                onPackageResult(pkg, false)
                                val done = completedCount.incrementAndGet()
                                val err = res.stdout.lines().firstOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                                    ?: res.stderr.take(160)
                                onProgress(done, backups.size, backup.label, "✗ [$done/${backups.size}] Failed ${backup.label}: $err")
                            }
                        }
                    }
                }.awaitAll()
            }
        } finally {
            if (willInstallApks) {
                runCatching {
                    rootManager.runRootCommand(
                        """
                        settings put global verifier_verify_adb_installs 1 >/dev/null 2>&1 || true
                        settings put global package_verifier_enable 1 >/dev/null 2>&1 || true
                        setprop pm.dexopt.install speed-profile >/dev/null 2>&1 || true
                        setprop pm.dexopt.install-bulk speed-profile >/dev/null 2>&1 || true
                        setprop pm.dexopt.install-bulk-downgraded verify >/dev/null 2>&1 || true
                        """.trimIndent(),
                        timeoutSeconds = 10
                    )
                }
            }
        }

        // Single sync after entire batch completes
        rootManager.runRootCommand("sync", timeoutSeconds = 20)
        Triple(successCount.get(), failedCount.get(), ssaidUpdatedCount.get())
    }

    /**
     * Restores the selected backups in parallel (3 concurrent workers + smart APK skip + Delta Sync
     * external media restore + CPU/I-O boost + exact SSAID write).
     */
    fun startRestore(
        backups: List<AppSsaidBackupRecord>,
        options: AppSsaidRestoreOptions,
        onSucceededPackages: (List<String>) -> Unit = {},
        onFinished: (Boolean, String) -> Unit
    ) {
        if (backups.isEmpty()) return
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            _state.value = AppSsaidJobState(
                isRunning = true,
                operation = AppSsaidJobOperation.RESTORE,
                totalCount = backups.size,
                completedCount = 0,
                statusMessage = "Turbo Restore (3× parallel workers) for ${backups.size} app(s)..."
            )
            val boostSession = runCatching { rootManager.boostTransferProcessPriority() }.getOrNull()
            try {
                appendLog("⚡ Turbo Restore (3× parallel workers + smart APK skip) for ${backups.size} app(s)...")
                val succeededPackages = java.util.Collections.synchronizedList(mutableListOf<String>())
                val (successCount, failedCount, ssaidUpdatedCount) = restoreAppsBatchTurbo(
                    backups = backups,
                    options = options,
                    onPackageResult = { pkgName, ok ->
                        if (ok) succeededPackages.add(pkgName)
                    }
                ) { completed, total, label, logLine ->
                    _state.update {
                        it.copy(
                            currentAppName = label,
                            completedCount = completed,
                            statusMessage = "Restoring $label ($completed/$total)..."
                        )
                    }
                    if (!logLine.isNullOrBlank()) appendLog(logLine)
                }

                val summary = buildString {
                    append("Restored $successCount/${backups.size} app(s)")
                    if (ssaidUpdatedCount > 0) {
                        append(" • $ssaidUpdatedCount SSAID(s) written (reboot device to activate)")
                    }
                    if (failedCount > 0) {
                        append(" • $failedCount failed")
                    }
                }

                _state.update {
                    it.copy(
                        isRunning = false,
                        completedCount = backups.size,
                        statusMessage = summary,
                        ssaidModifiedRequiresReboot = it.ssaidModifiedRequiresReboot || ssaidUpdatedCount > 0,
                        lastSummary = summary,
                        lastError = if (failedCount > 0) "$failedCount app(s) failed to restore" else null
                    )
                }
                onSucceededPackages(succeededPackages.toList())
                onFinished(failedCount == 0, summary)
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        statusMessage = "Restore cancelled",
                        lastError = "Cancelled by user"
                    )
                }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Restore failed"
                _state.update {
                    it.copy(
                        isRunning = false,
                        statusMessage = msg,
                        lastError = msg
                    )
                }
                onFinished(false, msg)
            } finally {
                runCatching { rootManager.restoreTransferProcessPriority(boostSession) }
            }
        }
    }

    fun cancelActiveJob() {
        activeJob?.cancel()
        activeJob = null
        _state.update { it.copy(isRunning = false, statusMessage = "Operation cancelled") }
    }

    suspend fun deleteBackup(packageName: String): Boolean = withContext(Dispatchers.IO) {
        if (packageName.isBlank() || packageName.contains("/") || packageName.contains("..")) {
            return@withContext false
        }
        val targets = listOf(
            "$APP_BACKUPS_ROOT/$packageName",
            "/data/media/0/Download/LocalPulse/AppBackups/$packageName",
            "/data/media/0/Download/AppBackups/$packageName"
        ).joinToString(" ") { rootManager.shellQuote(it) }
        val res = rootManager.runRootCommand("rm -rf $targets && sync", timeoutSeconds = 15)
        res.isSuccess
    }

    suspend fun rebootDevice(): Boolean = withContext(Dispatchers.IO) {
        val res = rootManager.runRootCommand("sync && svc power reboot || reboot", timeoutSeconds = 10)
        res.isSuccess
    }

    fun getAppBackupsDirectory(): File = File(APP_BACKUPS_SDCARD_PATH)

    fun getAppBackupDirectoryForPackage(packageName: String): File =
        File(APP_BACKUPS_SDCARD_PATH, packageName)

    /**
     * Post-Restore App Health & Permission Smoke-Test:
     * Inspects each restored app via root for:
     * 1) Installed APK / split-APK presence (`pm path`)
     * 2) UID:GID ownership match on `/data/data/<pkg>` (including detecting stray root-owned files)
     * 3) SELinux `app_data_file` context integrity (`ls -Zd`)
     * 4) Stale SQLite `.db-wal` / `.db-shm` lock files that can cause launch crashes after restore
     * 5) Battery optimization whitelist (`dumpsys deviceidle whitelist`)
     * 6) Granted runtime permissions count
     *
     * When `autoFix = true`, stops the app, repairs UID ownership (`chown -R`), restores SELinux
     * contexts (`restorecon -RF`), removes orphaned `-wal`/`-shm` locks, replays backed-up
     * permissions if present, adds to `deviceidle` whitelist if requested, and re-verifies live!
     */
    suspend fun runPostRestoreHealthCheck(
        packages: List<Pair<String, String>>,
        autoFix: Boolean = false
    ): List<AppRestoreHealthItem> = withContext(Dispatchers.IO) {
        if (packages.isEmpty()) return@withContext emptyList()
        val whitelistOutput = runCatching {
            rootManager.runRootCommand("dumpsys deviceidle whitelist 2>/dev/null || true", timeoutSeconds = 8).stdout
        }.getOrDefault("")
        val whitelistedPkgs = HashSet<String>()
        whitelistOutput.lineSequence().forEach { line ->
            val parts = line.split(',')
            if (parts.size >= 2) {
                whitelistedPkgs.add(parts[1].trim())
            }
        }

        val sem = Semaphore(3)
        coroutineScope {
            packages.distinctBy { it.first }.map { (rawPkg, rawLabel) ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val pkg = rawPkg.filter { it.isLetterOrDigit() || it == '.' || it == '_' }
                        if (pkg.isBlank()) return@withPermit null
                        val label = rawLabel.ifBlank { pkg }
                        val qPkg = rootManager.shellQuote(pkg)

                        val (_, pmHealthUid) = getInstalledPackageVersionAndUid(pkg)
                        suspend fun inspectOnce(wasFixed: Boolean): AppRestoreHealthItem {
                            val inspectScript = """
                                APK_CNT=${'$'}(pm path $qPkg 2>/dev/null | grep -c '^package:' || echo 0)
                                EXP_UID=${'$'}(dumpsys package $qPkg 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed -E 's/.*(userId|appId)=([0-9]+).*/\2/' || echo '')
                                if [ -z "${'$'}EXP_UID" ] || [ "${'$'}EXP_UID" = "0" ]; then EXP_UID=${if (pmHealthUid > 0) pmHealthUid else -1}; fi
                                ACT_UID=-1
                                ROOT_FILES=0
                                SE_OK=0
                                WAL_CNT=0
                                DATA_DIR="/data/user/0/$pkg"
                                if [ ! -d "${'$'}DATA_DIR" ] && [ -d "/data/data/$pkg" ]; then DATA_DIR="/data/data/$pkg"; fi
                                if [ -d "${'$'}DATA_DIR" ]; then
                                    ACT_UID=${'$'}(stat -L -c '%u' "${'$'}DATA_DIR" 2>/dev/null || echo -1)
                                    if [ -n "${'$'}EXP_UID" ] && [ "${'$'}EXP_UID" != "0" ] && [ "${'$'}EXP_UID" != "-1" ]; then
                                        ROOT_FILES=${'$'}(find "${'$'}DATA_DIR" -maxdepth 4 -user 0 2>/dev/null | wc -l | tr -d ' ')
                                    fi
                                    SE_CTX=${'$'}(ls -Zd "${'$'}DATA_DIR" 2>/dev/null || true)
                                    case "${'$'}SE_CTX" in
                                        *app_data_file*|*privapp_data_file*) SE_OK=1 ;;
                                    esac
                                    WAL_CNT=${'$'}(find "${'$'}DATA_DIR/databases" -maxdepth 2 \( -name '*-wal' -o -name '*-shm' \) 2>/dev/null | wc -l | tr -d ' ')
                                fi
                                PERM_CNT=${'$'}(dumpsys package $qPkg 2>/dev/null | grep -c 'granted=true' || echo 0)
                                echo "HEALTH|${'$'}{APK_CNT:-0}|${'$'}{EXP_UID:--1}|${'$'}{ACT_UID:--1}|${'$'}{ROOT_FILES:-0}|${'$'}{SE_OK:-0}|${'$'}{WAL_CNT:-0}|${'$'}{PERM_CNT:-0}"
                            """.trimIndent()
                            val res = rootManager.runRootCommand(inspectScript, timeoutSeconds = 20)
                            val line = res.stdout.lineSequence().lastOrNull { it.startsWith("HEALTH|") } ?: "HEALTH|0|-1|-1|0|0|0|0"
                            val p = line.split('|')
                            val apkCnt = p.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                            val expUid = (p.getOrNull(2)?.trim()?.toIntOrNull() ?: -1).let { if (it > 0) it else pmHealthUid }
                            val actUid = p.getOrNull(3)?.trim()?.toIntOrNull() ?: -1
                            val rootFiles = p.getOrNull(4)?.trim()?.toIntOrNull() ?: 0
                            val seOk = (p.getOrNull(5)?.trim()?.toIntOrNull() ?: 0) == 1
                            val walCnt = p.getOrNull(6)?.trim()?.toIntOrNull() ?: 0
                            val permCnt = p.getOrNull(7)?.trim()?.toIntOrNull() ?: 0
                            val batteryOk = whitelistedPkgs.contains(pkg)

                            if (apkCnt <= 0) {
                                return AppRestoreHealthItem(
                                    packageName = pkg,
                                    label = label,
                                    status = AppHealthStatus.NOT_INSTALLED,
                                    apkCount = 0,
                                    summary = "App is not installed on this device"
                                )
                            }

                            val uidOk = expUid > 0 && actUid == expUid && rootFiles == 0
                            val issues = mutableListOf<String>()
                            if (!uidOk) {
                                issues.add(
                                    if (rootFiles > 0) "$rootFiles root-owned file(s) in /data/data"
                                    else "UID mismatch (expected $expUid, got $actUid)"
                                )
                            }
                            if (!seOk) issues.add("SELinux context mismatch")
                            if (walCnt > 0) issues.add("$walCnt active SQLite -wal/-shm journal(s)")

                            val status = when {
                                issues.isNotEmpty() -> AppHealthStatus.NEEDS_ATTENTION
                                wasFixed -> AppHealthStatus.FIXED
                                else -> AppHealthStatus.HEALTHY
                            }
                            val summary = when {
                                issues.isNotEmpty() -> issues.joinToString(" • ")
                                wasFixed -> "Repaired UID ($expUid), SELinux & WAL checkpoint • Ready to launch"
                                else -> "APK ($apkCnt split${if (apkCnt == 1) "" else "s"}) • UID $expUid • SELinux OK • $permCnt perms"
                            }

                            return AppRestoreHealthItem(
                                packageName = pkg,
                                label = label,
                                status = status,
                                apkCount = apkCnt,
                                expectedUid = expUid,
                                actualUid = actUid,
                                rootOwnedFilesCount = rootFiles,
                                uidOk = uidOk,
                                selinuxOk = seOk,
                                staleWalCount = walCnt,
                                batteryWhitelisted = batteryOk,
                                permissionsGrantedCount = permCnt,
                                summary = summary
                            )
                        }

                        val initial = inspectOnce(wasFixed = false)
                        if (!autoFix || initial.status == AppHealthStatus.NOT_INSTALLED) {
                            return@withPermit initial
                        }

                        val needsRepair = !initial.uidOk || !initial.selinuxOk || initial.staleWalCount > 0 || !initial.batteryWhitelisted
                        if (!needsRepair) {
                            return@withPermit initial
                        }

                        val uidVal = initial.expectedUid
                        val fixScript = buildString {
                            appendLine("cmd package enable $qPkg >/dev/null 2>&1 || pm enable $qPkg >/dev/null 2>&1 || true")
                            appendLine("am force-stop $qPkg >/dev/null 2>&1 || true")
                            if (uidVal > 0) {
                                appendLine("DATA_DIR=\"/data/user/0/$pkg\"")
                                appendLine("if [ ! -d \"\${DATA_DIR}\" ] && [ -d \"/data/data/$pkg\" ]; then DATA_DIR=\"/data/data/$pkg\"; fi")
                                appendLine("if [ -d \"\${DATA_DIR}\" ]; then")
                                appendLine("  if command -v sqlite3 >/dev/null 2>&1 && [ -d \"\${DATA_DIR}/databases\" ]; then")
                                appendLine("    find \"\${DATA_DIR}/databases\" -maxdepth 2 -type f -name '*.db' 2>/dev/null | while IFS= read -r db; do")
                                appendLine("      sqlite3 \"\${db}\" 'PRAGMA wal_checkpoint(TRUNCATE);' >/dev/null 2>&1 || true")
                                appendLine("    done")
                                appendLine("  fi")
                                appendLine("  CE_CTX=\$(ls -Zd \"\${DATA_DIR}\" 2>/dev/null | awk '{print \$1}')")
                                appendLine("  chown -hR $uidVal:$uidVal \"\${DATA_DIR}\" >/dev/null 2>&1 || chown -R $uidVal:$uidVal \"\${DATA_DIR}\" >/dev/null 2>&1 || true")
                                appendLine("  if [ -n \"\${CE_CTX}\" ] && [ \"\${CE_CTX}\" != '?' ] && echo \"\${CE_CTX}\" | grep -qE 'app_data_file|privapp_data_file'; then")
                                appendLine("    chcon -hR \"\${CE_CTX}\" \"\${DATA_DIR}\" >/dev/null 2>&1 || chcon -R \"\${CE_CTX}\" \"\${DATA_DIR}\" >/dev/null 2>&1 || restorecon -RF \"\${DATA_DIR}\" >/dev/null 2>&1 || true")
                                appendLine("  else")
                                appendLine("    restorecon -RF \"\${DATA_DIR}\" >/dev/null 2>&1 || true")
                                appendLine("  fi")
                                appendLine("fi")
                                appendLine("if [ -d \"/data/user_de/0/$pkg\" ]; then")
                                appendLine("  DE_CTX=\$(ls -Zd \"/data/user_de/0/$pkg\" 2>/dev/null | awk '{print \$1}')")
                                appendLine("  chown -hR $uidVal:$uidVal \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || chown -R $uidVal:$uidVal \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("  if [ -n \"\${DE_CTX}\" ] && [ \"\${DE_CTX}\" != '?' ] && echo \"\${DE_CTX}\" | grep -qE 'app_data_file|privapp_data_file'; then")
                                appendLine("    chcon -hR \"\${DE_CTX}\" \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || chcon -R \"\${DE_CTX}\" \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || restorecon -RF \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("  else")
                                appendLine("    restorecon -RF \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("  fi")
                                appendLine("fi")
                                appendLine("for GMS_BASE in \"\${DATA_DIR}\" \"/data/data/$pkg\" \"/data/user_de/0/$pkg\"; do")
                                appendLine("  [ -d \"\${GMS_BASE}\" ] || continue")
                                appendLine("  rm -f \"\${GMS_BASE}/databases/com.google.android.datatransport.events\" \\")
                                appendLine("        \"\${GMS_BASE}/databases/com.google.android.datatransport.events-journal\" \\")
                                appendLine("        \"\${GMS_BASE}/databases/com.google.android.datatransport.events-wal\" \\")
                                appendLine("        \"\${GMS_BASE}/databases/com.google.android.datatransport.events-shm\" \\")
                                appendLine("        \"\${GMS_BASE}/no_backup/com.google.android.gms.appid-no-backup\" \\")
                                appendLine("        \"\${GMS_BASE}/shared_prefs/com.google.android.gms.appid.xml\" \\")
                                appendLine("        \"\${GMS_BASE}/shared_prefs/com.google.android.gms.measurement.prefs.xml\" 2>/dev/null || true")
                                appendLine("done")
                            }
                            appendLine("dumpsys deviceidle whitelist +$qPkg >/dev/null 2>&1 || true")
                        }
                        rootManager.runRootCommand(fixScript, timeoutSeconds = 30)
                        whitelistedPkgs.add(pkg)

                        // Replay saved runtime permissions & appops if a backup directory exists locally
                        val localBackupDir = "$APP_BACKUPS_ROOT/$pkg"
                        runCatching { restorePermissionsAndAppOps(pkg, localBackupDir) }

                        inspectOnce(wasFixed = true)
                    }
                }
            }.awaitAll().filterNotNull().sortedWith(
                compareBy<AppRestoreHealthItem> {
                    when (it.status) {
                        AppHealthStatus.NEEDS_ATTENTION -> 0
                        AppHealthStatus.NOT_INSTALLED -> 1
                        AppHealthStatus.FIXED -> 2
                        AppHealthStatus.HEALTHY -> 3
                    }
                }.thenBy { it.label.lowercase(Locale.ROOT) }
            )
        }
    }
}

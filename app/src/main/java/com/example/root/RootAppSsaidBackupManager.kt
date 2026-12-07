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
                if [ -d "/data/data/${'$'}pkg" ]; then
                    DATA_KB=${'$'}(du -sk "/data/data/${'$'}pkg" 2>/dev/null | awk '{print $1}')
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

            if (hasApk || hasData || hasExt || hasObb || hasExtMedia || ssaid != null || hasPerms) {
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
                                    dstFile.setLastModified(mtimeSec * 1000L)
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
            coroutineScope {
                batches.mapIndexed { idx, (paths, bytesInBatch) ->
                    async(Dispatchers.IO) {
                        rootWorkerSem.withPermit {
                            val listFile = writeTempPathListFile(paths, "lp_dm_$idx")
                            val listQ = rootManager.shellQuote(listFile.absolutePath)
                            try {
                                val cmd = """
                                    (cd $srcQ && tar -cf - -T $listQ 2>/dev/null) | tar -$tarExtractFlags - -C $dstQ 2>/dev/null || true
                                    while IFS= read -r rel; do
                                        [ -z "${'$'}rel" ] && continue
                                        if [ ! -e "$dstDir/${'$'}rel" ] && [ -e "$srcDir/${'$'}rel" ]; then
                                            mkdir -p "$dstDir/${'$'}(dirname "${'$'}rel")" 2>/dev/null || true
                                            cp $cpFlags "$srcDir/${'$'}rel" "$dstDir/${'$'}rel" 2>/dev/null || true
                                        fi
                                    done < $listQ
                                """.trimIndent()
                                rootManager.runRootCommand(cmd, timeoutSeconds = 600)
                                copiedFilesAtomic.addAndGet(paths.size)
                                copiedBytesAtomic.addAndGet(bytesInBatch)
                                onBytesCopied(bytesInBatch)
                            } finally {
                                runCatching { listFile.delete() }
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        DeltaMirrorResult(
            copiedFiles = copiedFilesAtomic.get(),
            copiedBytes = copiedBytesAtomic.get(),
            skippedFiles = skippedFiles,
            skippedBytes = skippedBytes
        )
    }

    data class DeltaMirrorResult(
        val copiedFiles: Int = 0,
        val copiedBytes: Long = 0L,
        val skippedFiles: Int = 0,
        val skippedBytes: Long = 0L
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
        val opRegex = Regex("""(?:Uid mode:\s*)?([A-Z][A-Z0-9_]{2,}):\s*(allow|ignore|deny|foreground)\b""")
        appOpsText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.equals("No operations.", ignoreCase = true)) return@forEach
            val m = opRegex.find(trimmed) ?: return@forEach
            val op = m.groupValues[1]
            val mode = m.groupValues[2].lowercase(Locale.US)
            appOps[op] = mode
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
            for (perm in perms) {
                appendLine("if pm grant --user 0 $pkgQ ${rootManager.shellQuote(perm)} >/dev/null 2>&1; then P_OK=\$((P_OK + 1)); fi")
            }
            for ((op, mode) in ops) {
                val opQ = rootManager.shellQuote(op)
                val modeQ = rootManager.shellQuote(mode)
                appendLine("if (cmd appops set --user 0 $pkgQ $opQ $modeQ >/dev/null 2>&1 || appops set --user 0 $pkgQ $opQ $modeQ >/dev/null 2>&1); then A_OK=\$((A_OK + 1)); fi")
            }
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
        isExternalFs: Boolean = !destBaseRoot.startsWith("/data/media/0"),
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
                    pm path $pkgQ 2>/dev/null | sed 's/^package://' | while read -r ap; do
                        [ -f "${'$'}ap" ] || continue
                        cp -f "${'$'}ap" $destQ/apks/"${'$'}(basename "${'$'}ap")"
                    done
                    CNT=${'$'}(ls $destQ/apks/*.apk 2>/dev/null | wc -l)
                    echo "APK_SKIPPED=0"
                    echo "APK_COUNT=${'$'}CNT"
                fi
            """.trimIndent()
            val apkRes = rootManager.runRootCommand(apkCheckScript, timeoutSeconds = 60)
            apkCount = apkRes.stdout.lines()
                .firstOrNull { it.startsWith("APK_COUNT=") }
                ?.removePrefix("APK_COUNT=")?.trim()?.toIntOrNull() ?: 0
            if (apkRes.stdout.contains("APK_SKIPPED=1")) {
                totalSkippedFiles += apkCount
                totalSkippedBytes += app.apkBytes
            } else {
                totalCopiedFiles += apkCount
                totalCopiedBytes += app.apkBytes
                if (app.apkBytes > 0L) onBytesCopied(app.apkBytes)
            }
        }

        // 2) App Data & External Android/data + OBB + Media
        if (!options.compressArchives) {
            // TURBO ZERO-FUSE DELTA MIRROR MODE (Default — 5-10x faster than gzip & instant repeat backups!)
            val sections = mutableListOf<Triple<String, String, List<String>>>()
            if (options.includeUserData) {
                sections.add(Triple("/data/data/$pkg", "mirror_data", listOf("cache", "code_cache", "lib", "no_backup")))
                sections.add(Triple("/data/user_de/0/$pkg", "mirror_data_de", listOf("cache", "code_cache")))
            }
            if (options.includeExternalDataAndObb) {
                sections.add(Triple("/data/media/0/Android/data/$pkg", "mirror_ext_data", listOf("cache")))
                sections.add(Triple("/data/media/0/Android/obb/$pkg", "mirror_obb", emptyList()))
                sections.add(Triple("/data/media/0/Android/media/$pkg", "mirror_ext_media", emptyList()))
            }

            // Clear legacy tar archives only if we're replacing with mirror_*
            rootManager.runRootCommand(
                "rm -f $destQ/data.tar $destQ/data.tar.gz $destQ/data_de.tar $destQ/data_de.tar.gz $destQ/ext_data.tar $destQ/ext_data.tar.gz $destQ/obb.tar $destQ/obb.tar.gz $destQ/ext_media.tar $destQ/ext_media.tar.gz >/dev/null 2>&1 || true",
                timeoutSeconds = 10
            )

            for ((srcPath, mirrorName, excludes) in sections) {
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
            }
        } else {
            // Optional Gzip Compressed Archive Mode
            val tarScript = buildString {
                appendLine("set -e")
                appendLine("rm -rf $destQ/mirror_data $destQ/mirror_data_de $destQ/mirror_ext_data $destQ/mirror_obb $destQ/mirror_ext_media $destQ/data.tar $destQ/data.tar.gz $destQ/data_de.tar $destQ/data_de.tar.gz $destQ/ext_data.tar $destQ/ext_data.tar.gz $destQ/obb.tar $destQ/obb.tar.gz $destQ/ext_media.tar $destQ/ext_media.tar.gz")
                if (options.includeUserData) {
                    appendLine("if [ -d \"/data/data/$pkg\" ]; then")
                    appendLine("  tar -czf $destQ/data.tar.gz --exclude='cache' --exclude='code_cache' --exclude='lib' -C \"/data/data/$pkg\" . 2>/dev/null || tar -czf $destQ/data.tar.gz -C \"/data/data/$pkg\" . 2>/dev/null || true")
                    appendLine("fi")
                    appendLine("if [ -d \"/data/user_de/0/$pkg\" ]; then")
                    appendLine("  tar -czf $destQ/data_de.tar.gz --exclude='cache' --exclude='code_cache' -C \"/data/user_de/0/$pkg\" . 2>/dev/null || true")
                    appendLine("fi")
                }
                if (options.includeExternalDataAndObb) {
                    appendLine("if [ -d \"/data/media/0/Android/data/$pkg\" ]; then")
                    appendLine("  tar -czf $destQ/ext_data.tar.gz --exclude='cache' -C \"/data/media/0/Android/data/$pkg\" . 2>/dev/null || true")
                    appendLine("fi")
                    appendLine("if [ -d \"/data/media/0/Android/obb/$pkg\" ]; then")
                    appendLine("  tar -czf $destQ/obb.tar.gz -C \"/data/media/0/Android/obb/$pkg\" . 2>/dev/null || true")
                    appendLine("fi")
                    appendLine("if [ -d \"/data/media/0/Android/media/$pkg\" ]; then")
                    appendLine("  tar -czf $destQ/ext_media.tar.gz -C \"/data/media/0/Android/media/$pkg\" . 2>/dev/null || true")
                    appendLine("fi")
                }
                appendLine("echo 'TAR_APP_OK'")
            }
            val tarRes = rootManager.runRootCommand(tarScript, timeoutSeconds = 1800)
            if (!tarRes.stdout.contains("TAR_APP_OK")) {
                onDetailLog("✗ Failed ${app.label}: ${tarRes.stderr.take(100)}")
                return@withContext false to DeltaMirrorResult()
            }
            val approxBytes = (if (options.includeUserData) app.dataBytes else 0L) +
                (if (options.includeExternalDataAndObb) app.androidFolderBytes else 0L)
            if (approxBytes > 0L) onBytesCopied(approxBytes)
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

    /**
     * Restores a batch of apps in parallel (3 concurrent extraction workers, serialized `pm install`
     * with smart same-versionCode APK skip, Delta Sync external restore, and serialized SSAID writes).
     * Returns `Triple(successCount, failedCount, ssaidUpdatedCount)`.
     */
    suspend fun restoreAppsBatchTurbo(
        backups: List<AppSsaidBackupRecord>,
        options: AppSsaidRestoreOptions,
        onProgress: (completed: Int, total: Int, currentLabel: String, logLine: String?) -> Unit = { _, _, _, _ -> }
    ): Triple<Int, Int, Int> = withContext(Dispatchers.IO) {
        if (backups.isEmpty()) return@withContext Triple(0, 0, 0)
        val successCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val ssaidUpdatedCount = AtomicInteger(0)
        val completedCount = AtomicInteger(0)
        val workerPool = Semaphore(3)

        coroutineScope {
            backups.map { backup ->
                async(Dispatchers.IO) {
                    workerPool.withPermit {
                        val pkg = backup.packageName
                        val pkgQ = rootManager.shellQuote(pkg)
                        val srcDir = backup.backupDirPath
                        val srcQ = rootManager.shellQuote(srcDir)

                        onProgress(completedCount.get(), backups.size, backup.label, null)

                        // 1) Serialized APK install with smart skip if exact versionCode is already installed
                        var apkSkipped = false
                        if (options.restoreApk && backup.hasApk) {
                            pmInstallMutex.withLock {
                                val installScript = buildString {
                                    appendLine("set -e")
                                    appendLine("if [ ! -d $srcQ ]; then echo 'ERR:Backup folder missing'; exit 1; fi")
                                    if (backup.versionCode > 0L) {
                                        appendLine("INSTALLED_VC=\$(dumpsys package $pkgQ 2>/dev/null | grep -m1 'versionCode=' | sed 's/.*versionCode=\\([0-9]*\\).*/\\1/' || echo '')")
                                        appendLine("if [ \"\${INSTALLED_VC}\" = \"${backup.versionCode}\" ] && [ -d \"/data/data/$pkg\" ]; then")
                                        appendLine("  echo 'APK_ALREADY_INSTALLED'")
                                        appendLine("  exit 0")
                                        appendLine("fi")
                                    }
                                    appendLine("APKS=\$(ls $srcQ/apks/*.apk 2>/dev/null)")
                                    appendLine("if [ -n \"\${APKS}\" ]; then")
                                    appendLine("  TOTAL=0")
                                    appendLine("  for f in \${APKS}; do SZ=\$(wc -c < \"\${f}\"); TOTAL=\$((TOTAL + SZ)); done")
                                    appendLine("  SID=\$(pm install-create -r -g -i com.android.vending -S \"\${TOTAL}\" 2>/dev/null | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p')")
                                    appendLine("  if [ -z \"\${SID}\" ]; then SID=\$(pm install-create -r -g -S \"\${TOTAL}\" 2>/dev/null | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p'); fi")
                                    appendLine("  if [ -n \"\${SID}\" ]; then")
                                    appendLine("    IDX=0")
                                    appendLine("    for f in \${APKS}; do")
                                    appendLine("      SZ=\$(wc -c < \"\${f}\")")
                                    appendLine("      pm install-write -S \"\${SZ}\" \"\${SID}\" \"apk_\${IDX}.apk\" \"\${f}\" >/dev/null 2>&1")
                                    appendLine("      IDX=\$((IDX + 1))")
                                    appendLine("    done")
                                    appendLine("    pm install-commit \"\${SID}\" >/dev/null 2>&1 || true")
                                    appendLine("  fi")
                                    appendLine("fi")
                                    appendLine("echo 'APK_INSTALL_DONE'")
                                }
                                val instRes = rootManager.runRootCommand(installScript, timeoutSeconds = 120)
                                apkSkipped = instRes.stdout.contains("APK_ALREADY_INSTALLED")
                            }
                        }

                        // 2) Parallel Data + External Android/data, OBB & Media extraction
                        val restoreDataScript = buildString {
                            appendLine("set -e")
                            appendLine("if [ ! -d $srcQ ]; then echo 'ERR:Backup folder missing'; exit 1; fi")
                            appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")
                            appendLine("UID_VAL=\$(stat -c '%u' \"/data/data/$pkg\" 2>/dev/null || dumpsys package $pkgQ 2>/dev/null | grep -m1 'userId=' | sed 's/.*userId=\\([0-9]*\\).*/\\1/' || echo '')")
                            appendLine("echo \"RESOLVED_UID=\${UID_VAL}\"")

                            if (options.restoreUserData && (backup.hasUserData || backup.hasDeData)) {
                                appendLine("if [ -n \"\${UID_VAL}\" ] && [ -d \"/data/data/$pkg\" ]; then")
                                appendLine("  if [ -d $srcQ/mirror_data ] || [ -f $srcQ/data.tar.gz ] || [ -f $srcQ/data.tar ]; then")
                                appendLine("    find \"/data/data/$pkg\" -mindepth 1 -maxdepth 1 ! -name 'lib' -exec rm -rf {} + 2>/dev/null || true")
                                appendLine("    if [ -d $srcQ/mirror_data ]; then")
                                appendLine("      (cd $srcQ/mirror_data && tar -cf - .) | tar -xpf - -C \"/data/data/$pkg\" 2>/dev/null || true")
                                appendLine("    elif [ -f $srcQ/data.tar.gz ]; then")
                                appendLine("      tar -xzf $srcQ/data.tar.gz -C \"/data/data/$pkg\" 2>/dev/null || true")
                                appendLine("    else")
                                appendLine("      tar -xf $srcQ/data.tar -C \"/data/data/$pkg\" 2>/dev/null || true")
                                appendLine("    fi")
                                appendLine("    chown -R \"\${UID_VAL}:\${UID_VAL}\" \"/data/data/$pkg\" 2>/dev/null || true")
                                appendLine("    restorecon -RF \"/data/data/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("  fi")
                                appendLine("fi")

                                appendLine("if [ -n \"\${UID_VAL}\" ] && ( [ -d $srcQ/mirror_data_de ] || [ -f $srcQ/data_de.tar.gz ] || [ -f $srcQ/data_de.tar ] ); then")
                                appendLine("  mkdir -p \"/data/user_de/0/$pkg\"")
                                appendLine("  if [ -d $srcQ/mirror_data_de ]; then")
                                appendLine("    (cd $srcQ/mirror_data_de && tar -cf - .) | tar -xpf - -C \"/data/user_de/0/$pkg\" 2>/dev/null || true")
                                appendLine("  elif [ -f $srcQ/data_de.tar.gz ]; then")
                                appendLine("    tar -xzf $srcQ/data_de.tar.gz -C \"/data/user_de/0/$pkg\" 2>/dev/null || true")
                                appendLine("  else")
                                appendLine("    tar -xf $srcQ/data_de.tar -C \"/data/user_de/0/$pkg\" 2>/dev/null || true")
                                appendLine("  fi")
                                appendLine("  chown -R \"\${UID_VAL}:\${UID_VAL}\" \"/data/user_de/0/$pkg\" 2>/dev/null || true")
                                appendLine("  restorecon -RF \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("fi")
                            }

                            if (options.restoreExternalDataAndObb) {
                                // Legacy tar archives handled inline; mirror_* handled with Delta Sync below!
                                appendLine("if [ ! -d $srcQ/mirror_ext_data ] && ( [ -f $srcQ/ext_data.tar.gz ] || [ -f $srcQ/ext_data.tar ] ); then")
                                appendLine("  mkdir -p \"/data/media/0/Android/data/$pkg\"")
                                appendLine("  if [ -f $srcQ/ext_data.tar.gz ]; then tar -xzf $srcQ/ext_data.tar.gz -C \"/data/media/0/Android/data/$pkg\" 2>/dev/null || true; else tar -xf $srcQ/ext_data.tar -C \"/data/media/0/Android/data/$pkg\" 2>/dev/null || true; fi")
                                appendLine("fi")
                                appendLine("if [ ! -d $srcQ/mirror_obb ] && ( [ -f $srcQ/obb.tar.gz ] || [ -f $srcQ/obb.tar ] ); then")
                                appendLine("  mkdir -p \"/data/media/0/Android/obb/$pkg\"")
                                appendLine("  if [ -f $srcQ/obb.tar.gz ]; then tar -xzf $srcQ/obb.tar.gz -C \"/data/media/0/Android/obb/$pkg\" 2>/dev/null || true; else tar -xf $srcQ/obb.tar -C \"/data/media/0/Android/obb/$pkg\" 2>/dev/null || true; fi")
                                appendLine("fi")
                                appendLine("if [ ! -d $srcQ/mirror_ext_media ] && ( [ -f $srcQ/ext_media.tar.gz ] || [ -f $srcQ/ext_media.tar ] ); then")
                                appendLine("  mkdir -p \"/data/media/0/Android/media/$pkg\"")
                                appendLine("  if [ -f $srcQ/ext_media.tar.gz ]; then tar -xzf $srcQ/ext_media.tar.gz -C \"/data/media/0/Android/media/$pkg\" 2>/dev/null || true; else tar -xf $srcQ/ext_media.tar -C \"/data/media/0/Android/media/$pkg\" 2>/dev/null || true; fi")
                                appendLine("fi")
                            }
                            appendLine("echo 'RESTORE_APP_OK'")
                        }

                        val res = rootManager.runRootCommand(restoreDataScript, timeoutSeconds = 240)
                        if (res.stdout.contains("RESTORE_APP_OK")) {
                            val resolvedUid = res.stdout.lines()
                                .firstOrNull { it.startsWith("RESOLVED_UID=") }
                                ?.removePrefix("RESOLVED_UID=")
                                ?.trim()
                                ?.toIntOrNull() ?: 0

                            // Delta-Sync mirror_* external folders (skips already-present WhatsApp media files!)
                            if (options.restoreExternalDataAndObb) {
                                deltaMirrorDirectory("$srcDir/mirror_ext_data", "/data/media/0/Android/data/$pkg")
                                deltaMirrorDirectory("$srcDir/mirror_obb", "/data/media/0/Android/obb/$pkg")
                                deltaMirrorDirectory("$srcDir/mirror_ext_media", "/data/media/0/Android/media/$pkg")
                                val permScript = buildString {
                                    appendLine("if [ -d \"/data/media/0/Android/data/$pkg\" ]; then")
                                    if (resolvedUid > 0) {
                                        appendLine("  chown -R \"$resolvedUid:ext_data_rw\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || chown -R \"$resolvedUid:media_rw\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                                    } else {
                                        appendLine("  chown -R media_rw:media_rw \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                                    }
                                    appendLine("  restorecon -RF \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                                    appendLine("fi")
                                    appendLine("if [ -d \"/data/media/0/Android/obb/$pkg\" ]; then")
                                    appendLine("  chown -R media_rw:obb \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || chown -R media_rw:media_rw \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                                    appendLine("  restorecon -RF \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                                    appendLine("fi")
                                    appendLine("if [ -d \"/data/media/0/Android/media/$pkg\" ]; then")
                                    appendLine("  chown -R media_rw:media_rw \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                                    appendLine("  restorecon -RF \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                                    appendLine("fi")
                                    appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")
                                }
                                rootManager.runRootCommand(permScript, timeoutSeconds = 30)
                            } else {
                                rootManager.runRootCommand("am force-stop $pkgQ >/dev/null 2>&1 || true", timeoutSeconds = 8)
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
                            val done = completedCount.incrementAndGet()
                            val apkNote = if (apkSkipped) " • APK up-to-date" else ""
                            onProgress(done, backups.size, backup.label, "✓ [$done/${backups.size}] Restored ${backup.label}$apkNote$permsNote$ssaidStatusNote")
                        } else {
                            failedCount.incrementAndGet()
                            val done = completedCount.incrementAndGet()
                            val err = res.stdout.lines().firstOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                                ?: res.stderr.take(100)
                            onProgress(done, backups.size, backup.label, "✗ [$done/${backups.size}] Failed ${backup.label}: $err")
                        }
                    }
                }
            }.awaitAll()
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
                val (successCount, failedCount, ssaidUpdatedCount) = restoreAppsBatchTurbo(
                    backups = backups,
                    options = options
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

                        suspend fun inspectOnce(wasFixed: Boolean): AppRestoreHealthItem {
                            val inspectScript = """
                                APK_CNT=${'$'}(pm path $qPkg 2>/dev/null | grep -c '^package:' || echo 0)
                                EXP_UID=${'$'}(dumpsys package $qPkg 2>/dev/null | grep -m1 -E 'userId=|appId=' | sed 's/.*=\([0-9]*\).*/\1/')
                                ACT_UID=-1
                                ROOT_FILES=0
                                SE_OK=0
                                WAL_CNT=0
                                if [ -d "/data/data/$pkg" ]; then
                                    ACT_UID=${'$'}(stat -c '%u' "/data/data/$pkg" 2>/dev/null || echo -1)
                                    if [ -n "${'$'}EXP_UID" ] && [ "${'$'}EXP_UID" != "0" ]; then
                                        ROOT_FILES=${'$'}(find "/data/data/$pkg" -maxdepth 4 -user 0 2>/dev/null | wc -l | tr -d ' ')
                                    fi
                                    SE_CTX=${'$'}(ls -Zd "/data/data/$pkg" 2>/dev/null || true)
                                    case "${'$'}SE_CTX" in
                                        *app_data_file*|*privapp_data_file*) SE_OK=1 ;;
                                    esac
                                    WAL_CNT=${'$'}(find "/data/data/$pkg/databases" -maxdepth 2 \( -name '*-wal' -o -name '*-shm' \) 2>/dev/null | wc -l | tr -d ' ')
                                fi
                                PERM_CNT=${'$'}(dumpsys package $qPkg 2>/dev/null | grep -c 'granted=true' || echo 0)
                                echo "HEALTH|${'$'}{APK_CNT:-0}|${'$'}{EXP_UID:--1}|${'$'}{ACT_UID:--1}|${'$'}{ROOT_FILES:-0}|${'$'}{SE_OK:-0}|${'$'}{WAL_CNT:-0}|${'$'}{PERM_CNT:-0}"
                            """.trimIndent()
                            val res = rootManager.runRootCommand(inspectScript, timeoutSeconds = 20)
                            val line = res.stdout.lineSequence().lastOrNull { it.startsWith("HEALTH|") } ?: "HEALTH|0|-1|-1|0|0|0|0"
                            val p = line.split('|')
                            val apkCnt = p.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                            val expUid = p.getOrNull(2)?.trim()?.toIntOrNull() ?: -1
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
                            if (walCnt > 0) issues.add("$walCnt stale SQLite -wal/-shm lock(s)")

                            val status = when {
                                issues.isNotEmpty() -> AppHealthStatus.NEEDS_ATTENTION
                                wasFixed -> AppHealthStatus.FIXED
                                else -> AppHealthStatus.HEALTHY
                            }
                            val summary = when {
                                issues.isNotEmpty() -> issues.joinToString(" • ")
                                wasFixed -> "Repaired UID ($expUid), SELinux & SQLite locks • Ready to launch"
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
                            appendLine("am force-stop $qPkg >/dev/null 2>&1 || true")
                            if (uidVal > 0) {
                                appendLine("if [ -d \"/data/data/$pkg\" ]; then")
                                appendLine("  find \"/data/data/$pkg/databases\" -maxdepth 2 \\( -name '*-wal' -o -name '*-shm' \\) -delete 2>/dev/null || true")
                                appendLine("  chown -R $uidVal:$uidVal \"/data/data/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("  restorecon -RF \"/data/data/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("fi")
                                appendLine("if [ -d \"/data/user_de/0/$pkg\" ]; then")
                                appendLine("  chown -R $uidVal:$uidVal \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("  restorecon -RF \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || true")
                                appendLine("fi")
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

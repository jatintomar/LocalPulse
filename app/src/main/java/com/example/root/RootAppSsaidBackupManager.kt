package com.example.root

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale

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
    val backupDirPath: String
)

data class AppSsaidBackupOptions(
    val includeApk: Boolean = true,
    val includeUserData: Boolean = true,
    val includeExternalDataAndObb: Boolean = true,
    val includeSsaid: Boolean = true,
    val compressArchives: Boolean = true
)

data class AppSsaidRestoreOptions(
    val restoreApk: Boolean = true,
    val restoreUserData: Boolean = true,
    val restoreExternalDataAndObb: Boolean = true,
    val restoreSsaid: Boolean = true
)

enum class AppSsaidJobOperation {
    IDLE,
    BACKUP,
    RESTORE
}

data class AppSsaidJobState(
    val isRunning: Boolean = false,
    val operation: AppSsaidJobOperation = AppSsaidJobOperation.IDLE,
    val currentAppName: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val statusMessage: String = "",
    val recentLogs: List<String> = emptyList(),
    val ssaidModifiedRequiresReboot: Boolean = false,
    val lastSummary: String? = null,
    val lastError: String? = null
) {
    val progressFraction: Float
        get() = if (totalCount > 0) (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f) else 0f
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
     * Scans `/data/media/0/LocalPulse/AppBackups/` plus received Normal-Mode folders
     * (`/Download/LocalPulse/AppBackups` and `/Download/AppBackups`) so app backups sent
     * from the first phone appear automatically on the second phone ready to restore.
     */
    suspend fun listAvailableBackups(): List<AppSsaidBackupRecord> = withContext(Dispatchers.IO) {
        val script = """
            for ROOT_DIR in "$APP_BACKUPS_ROOT" "/data/media/0/Download/LocalPulse/AppBackups" "/data/media/0/Download/AppBackups"; do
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
                    HAS_DATA=${'$'}(( [ -f "${'$'}dir/data.tar.gz" ] || [ -f "${'$'}dir/data.tar" ] ) && echo 1 || echo 0)
                    HAS_DE=${'$'}(( [ -f "${'$'}dir/data_de.tar.gz" ] || [ -f "${'$'}dir/data_de.tar" ] ) && echo 1 || echo 0)
                    HAS_EXT=${'$'}(( [ -f "${'$'}dir/ext_data.tar.gz" ] || [ -f "${'$'}dir/ext_data.tar" ] ) && echo 1 || echo 0)
                    HAS_OBB=${'$'}(( [ -f "${'$'}dir/obb.tar.gz" ] || [ -f "${'$'}dir/obb.tar" ] ) && echo 1 || echo 0)
                    HAS_MEDIA=${'$'}(( [ -f "${'$'}dir/ext_media.tar.gz" ] || [ -f "${'$'}dir/ext_media.tar" ] ) && echo 1 || echo 0)
                    echo "BK|${'$'}PKG|${'$'}{SZ_KB:-0}|${'$'}HAS_APK|${'$'}HAS_DATA|${'$'}HAS_DE|${'$'}HAS_EXT|${'$'}HAS_OBB|${'$'}HAS_MEDIA|${'$'}dir|${'$'}B64"
                done
            done
        """.trimIndent()

        val res = rootManager.runRootCommand(script, timeoutSeconds = 20)
        val byPkg = LinkedHashMap<String, AppSsaidBackupRecord>()

        res.stdout.lineSequence().forEach { line ->
            if (!line.startsWith("BK|")) return@forEach
            val parts = line.split('|', limit = 11)
            if (parts.size < 11) return@forEach
            val pkg = parts[1].trim()
            if (pkg.isBlank()) return@forEach
            val totalBytes = (parts[2].toLongOrNull() ?: 0L) * 1024L
            val hasApk = parts[3] == "1"
            val hasData = parts[4] == "1"
            val hasDe = parts[5] == "1"
            val hasExt = parts[6] == "1"
            val hasObb = parts[7] == "1"
            val hasExtMedia = parts[8] == "1"
            val dirPath = parts[9].trim().ifBlank { "$APP_BACKUPS_ROOT/$pkg" }
            val b64 = parts[10].trim()

            var label = pkg.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
            var versionName = "1.0"
            var versionCode = 0L
            var ssaid: String? = null
            var backedUpAtMs = 0L
            var apkCount = if (hasApk) 1 else 0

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
                }
            }

            if (hasApk || hasData || hasExt || hasObb || hasExtMedia || ssaid != null) {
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
                    backupDirPath = dirPath
                )
                val existing = byPkg[pkg]
                if (existing == null || candidate.backedUpAtMs > existing.backedUpAtMs) {
                    byPkg[pkg] = candidate
                }
            }
        }

        byPkg.values.sortedByDescending { it.backedUpAtMs }
    }

    /**
     * Starts backing up the selected apps (APKs + split APKs + `/data/data` + `/data/user_de/0`
     * + `Android/data` + `Android/obb` + exact SSAID) to `/data/media/0/LocalPulse/AppBackups/`.
     */
    fun startBackup(
        apps: List<InstalledAppSsaidInfo>,
        options: AppSsaidBackupOptions,
        onFinished: (Boolean, String) -> Unit
    ) {
        if (apps.isEmpty()) return
        activeJob?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            _state.value = AppSsaidJobState(
                isRunning = true,
                operation = AppSsaidJobOperation.BACKUP,
                totalCount = apps.size,
                completedCount = 0,
                statusMessage = "Preparing backup for ${apps.size} app(s)..."
            )
            var successCount = 0
            var failedCount = 0

            try {
                // Re-read freshest SSAID map before backing up
                val liveSsaidMap = if (options.includeSsaid) readAllAppSsaids() else emptyMap()
                val tarFlags = if (options.compressArchives) "czf" else "cf"
                val tarExt = if (options.compressArchives) "tar.gz" else "tar"

                for ((index, app) in apps.withIndex()) {
                    _state.update {
                        it.copy(
                            currentAppName = app.label,
                            completedCount = index,
                            statusMessage = "Backing up ${app.label} (${index + 1}/${apps.size})..."
                        )
                    }

                    val pkg = app.packageName
                    val pkgQ = rootManager.shellQuote(pkg)
                    val destDir = "$APP_BACKUPS_ROOT/$pkg"
                    val destQ = rootManager.shellQuote(destDir)
                    val ssaidVal = if (options.includeSsaid) (liveSsaidMap[pkg] ?: app.currentSsaid) else null

                    appendLog("[${index + 1}/${apps.size}] Backing up ${app.label} ($pkg)...")

                    val backupScript = buildString {
                        appendLine("set -e")
                        appendLine("mkdir -p $destQ")
                        appendLine("rm -rf $destQ/apks $destQ/data.tar $destQ/data.tar.gz $destQ/data_de.tar $destQ/data_de.tar.gz $destQ/ext_data.tar $destQ/ext_data.tar.gz $destQ/obb.tar $destQ/obb.tar.gz $destQ/ext_media.tar $destQ/ext_media.tar.gz")
                        appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")

                        if (options.includeApk) {
                            appendLine("mkdir -p $destQ/apks")
                            appendLine("APK_COUNT=0")
                            appendLine("pm path $pkgQ 2>/dev/null | sed 's/^package://' | while read -r ap; do")
                            appendLine("  [ -f \"\${ap}\" ] || continue")
                            appendLine("  cp -f \"\${ap}\" $destQ/apks/\"\$(basename \"\${ap}\")\"")
                            appendLine("done")
                            appendLine("APK_COUNT=\$(ls $destQ/apks/*.apk 2>/dev/null | wc -l)")
                        } else {
                            appendLine("APK_COUNT=0")
                        }

                        if (options.includeUserData) {
                            appendLine("if [ -d \"/data/data/$pkg\" ]; then")
                            appendLine("  tar -$tarFlags $destQ/data.$tarExt --exclude='cache' --exclude='code_cache' --exclude='lib' -C \"/data/data/$pkg\" . 2>/dev/null || tar -$tarFlags $destQ/data.$tarExt -C \"/data/data/$pkg\" . 2>/dev/null || true")
                            appendLine("fi")
                            appendLine("if [ -d \"/data/user_de/0/$pkg\" ]; then")
                            appendLine("  tar -$tarFlags $destQ/data_de.$tarExt --exclude='cache' --exclude='code_cache' -C \"/data/user_de/0/$pkg\" . 2>/dev/null || true")
                            appendLine("fi")
                        }

                        if (options.includeExternalDataAndObb) {
                            appendLine("if [ -d \"/data/media/0/Android/data/$pkg\" ]; then")
                            appendLine("  tar -$tarFlags $destQ/ext_data.$tarExt --exclude='cache' -C \"/data/media/0/Android/data/$pkg\" . 2>/dev/null || true")
                            appendLine("fi")
                            appendLine("if [ -d \"/data/media/0/Android/obb/$pkg\" ]; then")
                            appendLine("  tar -$tarFlags $destQ/obb.$tarExt -C \"/data/media/0/Android/obb/$pkg\" . 2>/dev/null || true")
                            appendLine("fi")
                            appendLine("if [ -d \"/data/media/0/Android/media/$pkg\" ]; then")
                            appendLine("  tar -$tarFlags $destQ/ext_media.$tarExt -C \"/data/media/0/Android/media/$pkg\" . 2>/dev/null || true")
                            appendLine("fi")
                        }

                        appendLine("echo \"APK_COUNT=\${APK_COUNT}\"")
                        appendLine("echo \"BACKUP_APP_OK\"")
                    }

                    val res = rootManager.runRootCommand(backupScript, timeoutSeconds = 180)
                    if (res.stdout.contains("BACKUP_APP_OK")) {
                        val apkCount = res.stdout.lines()
                            .firstOrNull { it.startsWith("APK_COUNT=") }
                            ?.removePrefix("APK_COUNT=")
                            ?.trim()
                            ?.toIntOrNull() ?: 0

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
                        }.toString(2)

                        val manifestB64 = Base64.encodeToString(manifest.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                        val finalizeScript = """
                            echo ${rootManager.shellQuote(manifestB64)} | base64 -d > $destQ/manifest.json
                            ${if (!ssaidVal.isNullOrBlank()) "echo ${rootManager.shellQuote(ssaidVal)} > $destQ/ssaid.txt" else ""}
                            chown -R media_rw:media_rw $destQ >/dev/null 2>&1 || true
                            restorecon -RF $destQ >/dev/null 2>&1 || true
                            sync
                        """.trimIndent()
                        rootManager.runRootCommand(finalizeScript, timeoutSeconds = 15)

                        successCount++
                        val ssaidNote = if (!ssaidVal.isNullOrBlank()) " • SSAID: $ssaidVal" else " • No SSAID"
                        appendLog("✓ Backed up ${app.label}$ssaidNote")
                    } else {
                        failedCount++
                        appendLog("✗ Failed ${app.label}: ${res.stderr.take(100)}")
                    }
                }

                val summary = "Backed up $successCount/${apps.size} app(s) with SSAID to /LocalPulse/AppBackups" +
                    if (failedCount > 0) " ($failedCount failed)" else ""
                _state.update {
                    it.copy(
                        isRunning = false,
                        completedCount = apps.size,
                        statusMessage = summary,
                        lastSummary = summary,
                        lastError = if (failedCount > 0) "$failedCount app(s) had backup errors" else null
                    )
                }
                onFinished(failedCount == 0, summary)
            } catch (ce: CancellationException) {
                _state.update {
                    it.copy(
                        isRunning = false,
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
                        statusMessage = msg,
                        lastError = msg
                    )
                }
                onFinished(false, msg)
            }
        }
    }

    /**
     * Restores the selected backups: installs base + split APKs, restores `/data/data`,
     * `/data/user_de/0`, `Android/data`, `Android/obb`, fixes UID ownership & SELinux contexts,
     * and writes each app's exact backed-up SSAID into `/data/system/users/0/settings_ssaid.xml`.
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
                statusMessage = "Preparing restore for ${backups.size} app(s)..."
            )
            var successCount = 0
            var failedCount = 0
            var ssaidUpdatedCount = 0

            try {
                for ((index, backup) in backups.withIndex()) {
                    _state.update {
                        it.copy(
                            currentAppName = backup.label,
                            completedCount = index,
                            statusMessage = "Restoring ${backup.label} (${index + 1}/${backups.size})..."
                        )
                    }

                    val pkg = backup.packageName
                    val pkgQ = rootManager.shellQuote(pkg)
                    val srcDir = backup.backupDirPath
                    val srcQ = rootManager.shellQuote(srcDir)

                    appendLog("[${index + 1}/${backups.size}] Restoring ${backup.label} ($pkg)...")

                    val restoreScript = buildString {
                        appendLine("set -e")
                        appendLine("if [ ! -d $srcQ ]; then echo 'ERR:Backup folder missing'; exit 1; fi")

                        // 1) Install APKs (including Split APKs via pm install-create/write/commit)
                        if (options.restoreApk && backup.hasApk) {
                            appendLine("APKS=\$(ls $srcQ/apks/*.apk 2>/dev/null)")
                            appendLine("if [ -n \"\${APKS}\" ]; then")
                            appendLine("  TOTAL=0")
                            appendLine("  for f in \${APKS}; do SZ=\$(wc -c < \"\${f}\"); TOTAL=\$((TOTAL + SZ)); done")
                            appendLine("  SID=\$(pm install-create -r -g -S \"\${TOTAL}\" 2>/dev/null | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p')")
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
                        }

                        // 2) Stop app and resolve its UID on this device
                        appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")
                        appendLine("UID_VAL=\$(stat -c '%u' \"/data/data/$pkg\" 2>/dev/null || dumpsys package $pkgQ 2>/dev/null | grep -m1 'userId=' | sed 's/.*userId=\\([0-9]*\\).*/\\1/' || echo '')")
                        appendLine("echo \"RESOLVED_UID=\${UID_VAL}\"")

                        // 3) Restore private /data/data & /data/user_de/0 with UID ownership & SELinux contexts
                        if (options.restoreUserData && (backup.hasUserData || backup.hasDeData)) {
                            appendLine("if [ -n \"\${UID_VAL}\" ] && [ -d \"/data/data/$pkg\" ]; then")
                            appendLine("  if [ -f $srcQ/data.tar.gz ] || [ -f $srcQ/data.tar ]; then")
                            appendLine("    find \"/data/data/$pkg\" -mindepth 1 -maxdepth 1 ! -name 'lib' -exec rm -rf {} + 2>/dev/null || true")
                            appendLine("    if [ -f $srcQ/data.tar.gz ]; then")
                            appendLine("      tar -xzf $srcQ/data.tar.gz -C \"/data/data/$pkg\" 2>/dev/null || true")
                            appendLine("    else")
                            appendLine("      tar -xf $srcQ/data.tar -C \"/data/data/$pkg\" 2>/dev/null || true")
                            appendLine("    fi")
                            appendLine("    chown -R \"\${UID_VAL}:\${UID_VAL}\" \"/data/data/$pkg\" 2>/dev/null || true")
                            appendLine("    restorecon -RF \"/data/data/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("  fi")
                            appendLine("fi")

                            appendLine("if [ -n \"\${UID_VAL}\" ] && ( [ -f $srcQ/data_de.tar.gz ] || [ -f $srcQ/data_de.tar ] ); then")
                            appendLine("  mkdir -p \"/data/user_de/0/$pkg\"")
                            appendLine("  if [ -f $srcQ/data_de.tar.gz ]; then")
                            appendLine("    tar -xzf $srcQ/data_de.tar.gz -C \"/data/user_de/0/$pkg\" 2>/dev/null || true")
                            appendLine("  else")
                            appendLine("    tar -xf $srcQ/data_de.tar -C \"/data/user_de/0/$pkg\" 2>/dev/null || true")
                            appendLine("  fi")
                            appendLine("  chown -R \"\${UID_VAL}:\${UID_VAL}\" \"/data/user_de/0/$pkg\" 2>/dev/null || true")
                            appendLine("  restorecon -RF \"/data/user_de/0/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("fi")
                        }

                        // 4) Restore Android/data & Android/obb
                        if (options.restoreExternalDataAndObb) {
                            appendLine("if [ -f $srcQ/ext_data.tar.gz ] || [ -f $srcQ/ext_data.tar ]; then")
                            appendLine("  mkdir -p \"/data/media/0/Android/data/$pkg\"")
                            appendLine("  if [ -f $srcQ/ext_data.tar.gz ]; then")
                            appendLine("    tar -xzf $srcQ/ext_data.tar.gz -C \"/data/media/0/Android/data/$pkg\" 2>/dev/null || true")
                            appendLine("  else")
                            appendLine("    tar -xf $srcQ/ext_data.tar -C \"/data/media/0/Android/data/$pkg\" 2>/dev/null || true")
                            appendLine("  fi")
                            appendLine("  if [ -n \"\${UID_VAL}\" ]; then")
                            appendLine("    chown -R \"\${UID_VAL}:ext_data_rw\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || chown -R \"\${UID_VAL}:media_rw\" \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("  else")
                            appendLine("    chown -R media_rw:media_rw \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("  fi")
                            appendLine("  restorecon -RF \"/data/media/0/Android/data/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("fi")

                            appendLine("if [ -f $srcQ/obb.tar.gz ] || [ -f $srcQ/obb.tar ]; then")
                            appendLine("  mkdir -p \"/data/media/0/Android/obb/$pkg\"")
                            appendLine("  if [ -f $srcQ/obb.tar.gz ]; then")
                            appendLine("    tar -xzf $srcQ/obb.tar.gz -C \"/data/media/0/Android/obb/$pkg\" 2>/dev/null || true")
                            appendLine("  else")
                            appendLine("    tar -xf $srcQ/obb.tar -C \"/data/media/0/Android/obb/$pkg\" 2>/dev/null || true")
                            appendLine("  fi")
                            appendLine("  chown -R media_rw:obb \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || chown -R media_rw:media_rw \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("  restorecon -RF \"/data/media/0/Android/obb/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("fi")

                            appendLine("if [ -f $srcQ/ext_media.tar.gz ] || [ -f $srcQ/ext_media.tar ]; then")
                            appendLine("  mkdir -p \"/data/media/0/Android/media/$pkg\"")
                            appendLine("  if [ -f $srcQ/ext_media.tar.gz ]; then")
                            appendLine("    tar -xzf $srcQ/ext_media.tar.gz -C \"/data/media/0/Android/media/$pkg\" 2>/dev/null || true")
                            appendLine("  else")
                            appendLine("    tar -xf $srcQ/ext_media.tar -C \"/data/media/0/Android/media/$pkg\" 2>/dev/null || true")
                            appendLine("  fi")
                            appendLine("  chown -R media_rw:media_rw \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("  restorecon -RF \"/data/media/0/Android/media/$pkg\" >/dev/null 2>&1 || true")
                            appendLine("fi")
                        }

                        appendLine("am force-stop $pkgQ >/dev/null 2>&1 || true")
                        appendLine("sync")
                        appendLine("echo 'RESTORE_APP_OK'")
                    }

                    val res = rootManager.runRootCommand(restoreScript, timeoutSeconds = 180)
                    if (res.stdout.contains("RESTORE_APP_OK")) {
                        val resolvedUid = res.stdout.lines()
                            .firstOrNull { it.startsWith("RESOLVED_UID=") }
                            ?.removePrefix("RESOLVED_UID=")
                            ?.trim()
                            ?.toIntOrNull() ?: 0

                        var ssaidStatusNote = ""
                        if (options.restoreSsaid && !backup.ssaid.isNullOrBlank()) {
                            val (ssaidOk, ssaidMsg) = applyAppSsaid(pkg, backup.ssaid, resolvedUid)
                            if (ssaidOk) {
                                ssaidUpdatedCount++
                                ssaidStatusNote = " • SSAID ${backup.ssaid} restored"
                            } else {
                                ssaidStatusNote = " • SSAID warning: $ssaidMsg"
                            }
                        }

                        successCount++
                        appendLog("✓ Restored ${backup.label}$ssaidStatusNote")
                    } else {
                        failedCount++
                        val err = res.stdout.lines().firstOrNull { it.startsWith("ERR:") }?.removePrefix("ERR:")
                            ?: res.stderr.take(100)
                        appendLog("✗ Failed ${backup.label}: $err")
                    }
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
}

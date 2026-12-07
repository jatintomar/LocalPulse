package com.example.data

import android.Manifest
import android.app.role.RoleManager
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.example.root.RootTurboManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.TimeZone

data class PersonalDataDeviceCounts(
    val contactsCount: Int = 0,
    val smsCount: Int = 0,
    val callLogsCount: Int = 0,
    val calendarCount: Int = 0,
    val hasContactsPermission: Boolean = false,
    val hasSmsPermission: Boolean = false,
    val hasCallLogPermission: Boolean = false,
    val hasCalendarPermission: Boolean = false
)

data class PersonalBackupBundleStatus(
    val backupDirPath: String = "",
    val contactsBackedUp: Int = 0,
    val smsBackedUp: Int = 0,
    val callLogsBackedUp: Int = 0,
    val calendarBackedUp: Int = 0,
    val totalBundleBytes: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    val hasAnything: Boolean
        get() = contactsBackedUp > 0 || smsBackedUp > 0 || callLogsBackedUp > 0 || calendarBackedUp > 0
}

data class PersonalMigrationResult(
    val contactsCount: Int = 0,
    val smsCount: Int = 0,
    val callLogsCount: Int = 0,
    val calendarCount: Int = 0,
    val smsNeedsDefaultAppRole: Boolean = false,
    val warnings: List<String> = emptyList()
)

data class PersonalMigrationOptions(
    val includeContacts: Boolean = true,
    val includeSms: Boolean = true,
    val includeCallLogs: Boolean = true,
    val includeCalendar: Boolean = true
)

/**
 * Non-Root & Root Personal Data Migration Engine (Contacts, SMS/MMS, Call Logs, Calendar):
 *
 * Exports device records into `/storage/emulated/0/LocalPulse/PersonalBackup/` as structured
 * deduplicated JSON + standard `.vcf` vCard so they can be transferred over LAN/USB/Hotspot
 * to a new phone and cleanly restored with duplicate prevention.
 */
class PersonalDataMigrationEngine(
    private val context: Context,
    private val rootManager: RootTurboManager
) {
    companion object {
        const val CONTACTS_JSON = "contacts.json"
        const val CONTACTS_VCF = "contacts.vcf"
        const val SMS_JSON = "sms_messages.json"
        const val CALL_LOGS_JSON = "call_logs.json"
        const val CALENDAR_JSON = "calendar_events.json"
        const val META_JSON = "personal_meta.json"
    }

    private val _deviceCounts = MutableStateFlow(PersonalDataDeviceCounts())
    val deviceCounts: StateFlow<PersonalDataDeviceCounts> = _deviceCounts.asStateFlow()

    private val _bundleStatus = MutableStateFlow(PersonalBackupBundleStatus())
    val bundleStatus: StateFlow<PersonalBackupBundleStatus> = _bundleStatus.asStateFlow()

    fun getBackupDir(): File {
        val ext = Environment.getExternalStorageDirectory()
        val preferred = File(ext, "LocalPulse/PersonalBackup")
        if (runCatching { preferred.mkdirs(); preferred.canWrite() }.getOrDefault(false)) {
            return preferred
        }
        return File(context.filesDir, "LocalPulse/PersonalBackup").apply { mkdirs() }
    }

    fun getAllExportedFiles(): List<File> {
        val dir = getBackupDir()
        return listOf(CONTACTS_JSON, CONTACTS_VCF, SMS_JSON, CALL_LOGS_JSON, CALENDAR_JSON, META_JSON)
            .map { File(dir, it) }
            .filter { it.exists() && it.isFile && it.length() > 0L }
    }

    fun hasPermission(perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    fun isDefaultSmsApp(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            rm?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
        }
    }

    fun createRequestDefaultSmsIntent(): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                rm.createRequestRoleIntent(RoleManager.ROLE_SMS)
            } else {
                null
            }
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, context.packageName)
            }
        }
    }

    /**
     * On rooted devices, Android 13+ Restricted Settings can still silently block `READ_SMS`
     * for sideloaded APKs even after the user taps "Allow" on every popup. Clearing
     * `ACCESS_RESTRICTED_SETTINGS` and granting the runtime permissions via `pm grant`
     * + `appops` unblocks full SMS/Call/Contacts/Calendar access in one shot.
     */
    suspend fun tryGrantPersonalPermissionsViaRoot(): Boolean = withContext(Dispatchers.IO) {
        if (!rootManager.checkRootAccessFast()) return@withContext false
        val pkg = rootManager.shellQuote(context.packageName)
        val perms = listOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.WRITE_CALL_LOG,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        val appOps = listOf(
            "ACCESS_RESTRICTED_SETTINGS",
            "READ_CONTACTS",
            "WRITE_CONTACTS",
            "READ_SMS",
            "READ_CALL_LOG",
            "WRITE_CALL_LOG",
            "READ_CALENDAR",
            "WRITE_CALENDAR"
        )
        val script = buildString {
            appOps.forEach { op ->
                appendLine("cmd appops set $pkg $op allow >/dev/null 2>&1 || appops set $pkg $op allow >/dev/null 2>&1 || true")
            }
            perms.forEach { perm ->
                appendLine("pm grant $pkg $perm >/dev/null 2>&1 || true")
            }
            appendLine("echo ROOT_PERMS_DONE")
        }
        val res = rootManager.runRootCommand(script, timeoutSeconds = 12)
        res.stdout.contains("ROOT_PERMS_DONE")
    }

    private fun adoptLegacyNestedBundleIfPresent(canonicalDir: File) {
        val ext = Environment.getExternalStorageDirectory()
        val legacyNested = File(ext, "LocalPulse/LocalPulse/PersonalBackup")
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
        }
    }

    suspend fun refreshCountsAndBundleStatus(): Pair<PersonalDataDeviceCounts, PersonalBackupBundleStatus> =
        withContext(Dispatchers.IO) {
            var hasContacts = hasPermission(Manifest.permission.READ_CONTACTS)
            var hasSms = hasPermission(Manifest.permission.READ_SMS)
            var hasCalls = hasPermission(Manifest.permission.READ_CALL_LOG)
            var hasCal = hasPermission(Manifest.permission.READ_CALENDAR)

            if ((!hasContacts || !hasSms || !hasCalls || !hasCal) && rootManager.checkRootAccessFast()) {
                tryGrantPersonalPermissionsViaRoot()
                hasContacts = hasPermission(Manifest.permission.READ_CONTACTS)
                hasSms = hasPermission(Manifest.permission.READ_SMS)
                hasCalls = hasPermission(Manifest.permission.READ_CALL_LOG)
                hasCal = hasPermission(Manifest.permission.READ_CALENDAR)
            }

            val cCount = if (hasContacts) queryCount(ContactsContract.Contacts.CONTENT_URI) else 0
            val sCount = if (hasSms) queryCount(Telephony.Sms.CONTENT_URI) else 0
            val clCount = if (hasCalls) queryCount(CallLog.Calls.CONTENT_URI) else 0
            val calCount = if (hasCal) queryCount(CalendarContract.Events.CONTENT_URI) else 0

            val counts = PersonalDataDeviceCounts(
                contactsCount = cCount,
                smsCount = sCount,
                callLogsCount = clCount,
                calendarCount = calCount,
                hasContactsPermission = hasContacts,
                hasSmsPermission = hasSms,
                hasCallLogPermission = hasCalls,
                hasCalendarPermission = hasCal
            )
            _deviceCounts.value = counts

            val dir = getBackupDir()
            adoptLegacyNestedBundleIfPresent(dir)
            val cBacked = readJsonArrayCount(File(dir, CONTACTS_JSON))
            val sBacked = readJsonArrayCount(File(dir, SMS_JSON))
            val clBacked = readJsonArrayCount(File(dir, CALL_LOGS_JSON))
            val calBacked = readJsonArrayCount(File(dir, CALENDAR_JSON))
            val totalB = getAllExportedFiles().sumOf { it.length() }
            val updatedMs = getAllExportedFiles().maxOfOrNull { it.lastModified() } ?: 0L

            val bundle = PersonalBackupBundleStatus(
                backupDirPath = dir.absolutePath,
                contactsBackedUp = cBacked,
                smsBackedUp = sBacked,
                callLogsBackedUp = clBacked,
                calendarBackedUp = calBacked,
                totalBundleBytes = totalB,
                updatedAtMs = updatedMs
            )
            _bundleStatus.value = bundle
            counts to bundle
        }

    suspend fun exportPersonalData(options: PersonalMigrationOptions): PersonalMigrationResult =
        withContext(Dispatchers.IO) {
            val dir = getBackupDir().apply { mkdirs() }
            val warnings = mutableListOf<String>()
            var cCount = 0
            var sCount = 0
            var clCount = 0
            var calCount = 0

            if (options.includeContacts) {
                if (hasPermission(Manifest.permission.READ_CONTACTS)) {
                    cCount = exportContacts(File(dir, CONTACTS_JSON), File(dir, CONTACTS_VCF))
                } else {
                    warnings.add("Contacts permission not granted")
                }
            }

            if (options.includeSms) {
                if (hasPermission(Manifest.permission.READ_SMS)) {
                    sCount = exportSms(File(dir, SMS_JSON))
                } else {
                    warnings.add("SMS permission not granted")
                }
            }

            if (options.includeCallLogs) {
                if (hasPermission(Manifest.permission.READ_CALL_LOG)) {
                    clCount = exportCallLogs(File(dir, CALL_LOGS_JSON))
                } else {
                    warnings.add("Call Log permission not granted")
                }
            }

            if (options.includeCalendar) {
                if (hasPermission(Manifest.permission.READ_CALENDAR)) {
                    calCount = exportCalendar(File(dir, CALENDAR_JSON))
                } else {
                    warnings.add("Calendar permission not granted")
                }
            }

            val meta = JSONObject().apply {
                put("exportedAtMs", System.currentTimeMillis())
                put("contacts", cCount)
                put("sms", sCount)
                put("callLogs", clCount)
                put("calendar", calCount)
            }
            File(dir, META_JSON).writeText(meta.toString(2))
            refreshCountsAndBundleStatus()
            PersonalMigrationResult(
                contactsCount = cCount,
                smsCount = sCount,
                callLogsCount = clCount,
                calendarCount = calCount,
                warnings = warnings
            )
        }

    suspend fun restorePersonalData(options: PersonalMigrationOptions): PersonalMigrationResult =
        withContext(Dispatchers.IO) {
            val dir = getBackupDir()
            val warnings = mutableListOf<String>()
            var cRestored = 0
            var sRestored = 0
            var clRestored = 0
            var calRestored = 0
            var smsNeedsRole = false

            if (options.includeContacts) {
                val f = File(dir, CONTACTS_JSON)
                if (f.exists()) {
                    if (hasPermission(Manifest.permission.WRITE_CONTACTS)) {
                        cRestored = restoreContacts(f)
                    } else {
                        warnings.add("Contacts write permission not granted")
                    }
                }
            }

            if (options.includeCallLogs) {
                val f = File(dir, CALL_LOGS_JSON)
                if (f.exists()) {
                    if (hasPermission(Manifest.permission.WRITE_CALL_LOG)) {
                        clRestored = restoreCallLogs(f)
                    } else {
                        warnings.add("Call Log write permission not granted")
                    }
                }
            }

            if (options.includeCalendar) {
                val f = File(dir, CALENDAR_JSON)
                if (f.exists()) {
                    if (hasPermission(Manifest.permission.WRITE_CALENDAR)) {
                        calRestored = restoreCalendar(f)
                    } else {
                        warnings.add("Calendar write permission not granted")
                    }
                }
            }

            if (options.includeSms) {
                val f = File(dir, SMS_JSON)
                if (f.exists()) {
                    if (isDefaultSmsApp()) {
                        sRestored = restoreSmsViaProvider(f)
                    } else {
                        val rootCount = restoreSmsViaRootFallback(f)
                        if (rootCount > 0) {
                            sRestored = rootCount
                        } else {
                            smsNeedsRole = true
                            warnings.add("Set LocalPulse as temporary Default SMS app to restore SMS messages without root")
                        }
                    }
                }
            }

            refreshCountsAndBundleStatus()
            PersonalMigrationResult(
                contactsCount = cRestored,
                smsCount = sRestored,
                callLogsCount = clRestored,
                calendarCount = calRestored,
                smsNeedsDefaultAppRole = smsNeedsRole,
                warnings = warnings
            )
        }

    private fun queryCount(uri: android.net.Uri): Int {
        return runCatching {
            context.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { it.count } ?: 0
        }.getOrDefault(0)
    }

    private fun readJsonArrayCount(file: File): Int {
        if (!file.exists() || !file.isFile) return 0
        return runCatching { JSONArray(file.readText()).length() }.getOrDefault(0)
    }

    private fun exportContacts(jsonOut: File, vcfOut: File): Int {
        data class MutableContact(
            var name: String = "",
            val phones: MutableList<Pair<String, Int>> = mutableListOf(),
            val emails: MutableList<Pair<String, Int>> = mutableListOf(),
            var org: String = "",
            var note: String = ""
        )

        val map = LinkedHashMap<Long, MutableContact>()
        val cr = context.contentResolver

        cr.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.DISPLAY_NAME_PRIMARY,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
                ContactsContract.Data.DATA2
            ),
            null,
            null,
            "${ContactsContract.Data.CONTACT_ID} ASC"
        )?.use { cursor ->
            val idxId = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
            val idxName = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME_PRIMARY)
            val idxMime = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
            val idxD1 = cursor.getColumnIndex(ContactsContract.Data.DATA1)
            val idxD2 = cursor.getColumnIndex(ContactsContract.Data.DATA2)

            while (cursor.moveToNext()) {
                val cid = cursor.getLong(idxId)
                val mc = map.getOrPut(cid) { MutableContact() }
                val disp = cursor.getString(idxName).orEmpty()
                if (mc.name.isBlank() && disp.isNotBlank()) mc.name = disp
                val mime = cursor.getString(idxMime).orEmpty()
                val d1 = cursor.getString(idxD1).orEmpty().trim()
                val d2 = if (!cursor.isNull(idxD2)) cursor.getInt(idxD2) else 2
                if (d1.isBlank()) continue
                when (mime) {
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> {
                        if (mc.phones.none { it.first == d1 }) mc.phones.add(d1 to d2)
                    }
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                        if (mc.emails.none { it.first == d1 }) mc.emails.add(d1 to d2)
                    }
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                        if (mc.org.isBlank()) mc.org = d1
                    }
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> {
                        if (mc.note.isBlank()) mc.note = d1
                    }
                }
            }
        }

        val arr = JSONArray()
        val vcfSb = StringBuilder()
        map.values.filter { it.name.isNotBlank() || it.phones.isNotEmpty() || it.emails.isNotEmpty() }.forEach { c ->
            val obj = JSONObject().apply {
                put("name", c.name)
                put("org", c.org)
                put("note", c.note)
                put("phones", JSONArray().apply {
                    c.phones.forEach { (num, type) ->
                        put(JSONObject().apply {
                            put("number", num)
                            put("type", type)
                        })
                    }
                })
                put("emails", JSONArray().apply {
                    c.emails.forEach { (addr, type) ->
                        put(JSONObject().apply {
                            put("address", addr)
                            put("type", type)
                        })
                    }
                })
            }
            arr.put(obj)

            vcfSb.appendLine("BEGIN:VCARD")
            vcfSb.appendLine("VERSION:3.0")
            vcfSb.appendLine("FN:${c.name.ifBlank { c.phones.firstOrNull()?.first.orEmpty() }}")
            c.phones.forEach { (num, _) -> vcfSb.appendLine("TEL;TYPE=CELL:$num") }
            c.emails.forEach { (mail, _) -> vcfSb.appendLine("EMAIL:$mail") }
            if (c.org.isNotBlank()) vcfSb.appendLine("ORG:${c.org}")
            if (c.note.isNotBlank()) vcfSb.appendLine("NOTE:${c.note.replace("\n", "\\n")}")
            vcfSb.appendLine("END:VCARD")
        }

        jsonOut.writeText(arr.toString())
        vcfOut.writeText(vcfSb.toString())
        return arr.length()
    }

    private fun restoreContacts(jsonFile: File): Int {
        val arr = runCatching { JSONArray(jsonFile.readText()) }.getOrNull() ?: return 0
        val existingPhones = HashSet<String>()
        val existingNames = HashSet<String>()
        val cr = context.contentResolver

        cr.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val n = normalizePhone(c.getString(0).orEmpty())
                if (n.isNotEmpty()) existingPhones.add(n)
            }
        }
        cr.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val nm = c.getString(0).orEmpty().trim().lowercase()
                if (nm.isNotEmpty()) existingNames.add(nm)
            }
        }

        var inserted = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            val phones = obj.optJSONArray("phones") ?: JSONArray()
            val emails = obj.optJSONArray("emails") ?: JSONArray()
            val org = obj.optString("org", "").trim()
            val note = obj.optString("note", "").trim()

            var duplicate = false
            for (p in 0 until phones.length()) {
                val norm = normalizePhone(phones.optJSONObject(p)?.optString("number").orEmpty())
                if (norm.isNotEmpty() && norm in existingPhones) {
                    duplicate = true
                    break
                }
            }
            if (!duplicate && phones.length() == 0 && name.lowercase() in existingNames) {
                duplicate = true
            }
            if (duplicate) continue

            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null as String?)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null as String?)
                    .build()
            )
            if (name.isNotBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                        .build()
                )
            }
            for (p in 0 until phones.length()) {
                val po = phones.optJSONObject(p) ?: continue
                val num = po.optString("number", "").trim()
                if (num.isBlank()) continue
                val type = po.optInt("type", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, num)
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, type)
                        .build()
                )
                normalizePhone(num).takeIf { it.isNotEmpty() }?.let { existingPhones.add(it) }
            }
            for (e in 0 until emails.length()) {
                val eo = emails.optJSONObject(e) ?: continue
                val addr = eo.optString("address", "").trim()
                if (addr.isBlank()) continue
                val type = eo.optInt("type", ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, addr)
                        .withValue(ContactsContract.CommonDataKinds.Email.TYPE, type)
                        .build()
                )
            }
            if (org.isNotBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, org)
                        .build()
                )
            }
            if (note.isNotBlank()) {
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Note.NOTE, note)
                        .build()
                )
            }
            if (ops.size > 1 && runCatching { cr.applyBatch(ContactsContract.AUTHORITY, ops) }.isSuccess) {
                inserted++
            }
        }
        return inserted
    }

    private fun exportCallLogs(outFile: File): Int {
        val arr = JSONArray()
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION,
                CallLog.Calls.COUNTRY_ISO
            ),
            null,
            null,
            "${CallLog.Calls.DATE} DESC"
        )?.use { c ->
            while (c.moveToNext()) {
                val obj = JSONObject().apply {
                    put("number", c.getString(0).orEmpty())
                    put("name", c.getString(1).orEmpty())
                    put("type", c.getInt(2))
                    put("date", c.getLong(3))
                    put("duration", c.getLong(4))
                    put("countryIso", c.getString(5).orEmpty())
                }
                arr.put(obj)
            }
        }
        outFile.writeText(arr.toString())
        return arr.length()
    }

    private fun restoreCallLogs(jsonFile: File): Int {
        val arr = runCatching { JSONArray(jsonFile.readText()) }.getOrNull() ?: return 0
        val existingKeys = HashSet<String>()
        val cr = context.contentResolver
        cr.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                existingKeys.add("${normalizePhone(c.getString(0).orEmpty())}|${c.getLong(1)}")
            }
        }

        val batch = ArrayList<ContentValues>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val number = o.optString("number", "")
            val date = o.optLong("date", 0L)
            if (number.isBlank() || date <= 0L) continue
            val key = "${normalizePhone(number)}|$date"
            if (!existingKeys.add(key)) continue
            batch.add(
                ContentValues().apply {
                    put(CallLog.Calls.NUMBER, number)
                    o.optString("name", "").takeIf { it.isNotBlank() }?.let { put(CallLog.Calls.CACHED_NAME, it) }
                    put(CallLog.Calls.TYPE, o.optInt("type", CallLog.Calls.INCOMING_TYPE))
                    put(CallLog.Calls.DATE, date)
                    put(CallLog.Calls.DURATION, o.optLong("duration", 0L))
                    o.optString("countryIso", "").takeIf { it.isNotBlank() }?.let { put(CallLog.Calls.COUNTRY_ISO, it) }
                }
            )
        }
        if (batch.isEmpty()) return 0
        var total = 0
        batch.chunked(200).forEach { chunk ->
            total += runCatching { cr.bulkInsert(CallLog.Calls.CONTENT_URI, chunk.toTypedArray()) }.getOrDefault(0)
        }
        return total
    }

    private fun exportSms(outFile: File): Int {
        val arr = JSONArray()
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.SUBJECT
            ),
            null,
            null,
            "${Telephony.Sms.DATE} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val obj = JSONObject().apply {
                    put("address", c.getString(0).orEmpty())
                    put("body", c.getString(1).orEmpty())
                    put("date", c.getLong(2))
                    put("dateSent", c.getLong(3))
                    put("type", c.getInt(4))
                    put("read", c.getInt(5))
                    put("seen", c.getInt(6))
                    put("subject", c.getString(7).orEmpty())
                }
                arr.put(obj)
            }
        }
        outFile.writeText(arr.toString())
        return arr.length()
    }

    private fun restoreSmsViaProvider(jsonFile: File): Int {
        val arr = runCatching { JSONArray(jsonFile.readText()) }.getOrNull() ?: return 0
        val existingKeys = HashSet<String>()
        val cr = context.contentResolver
        cr.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.TYPE),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                existingKeys.add("${normalizePhone(c.getString(0).orEmpty())}|${c.getLong(1)}|${c.getInt(2)}")
            }
        }

        val batch = ArrayList<ContentValues>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val addr = o.optString("address", "")
            val body = o.optString("body", "")
            val date = o.optLong("date", 0L)
            val type = o.optInt("type", Telephony.Sms.MESSAGE_TYPE_INBOX)
            if (addr.isBlank() || date <= 0L) continue
            val key = "${normalizePhone(addr)}|$date|$type"
            if (!existingKeys.add(key)) continue
            batch.add(
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, addr)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.DATE, date)
                    put(Telephony.Sms.DATE_SENT, o.optLong("dateSent", date))
                    put(Telephony.Sms.TYPE, type)
                    put(Telephony.Sms.READ, o.optInt("read", 1))
                    put(Telephony.Sms.SEEN, o.optInt("seen", 1))
                    o.optString("subject", "").takeIf { it.isNotBlank() }?.let { put(Telephony.Sms.SUBJECT, it) }
                }
            )
        }
        if (batch.isEmpty()) return 0
        var count = 0
        batch.chunked(200).forEach { chunk ->
            count += runCatching { cr.bulkInsert(Telephony.Sms.CONTENT_URI, chunk.toTypedArray()) }.getOrDefault(0)
        }
        return count
    }

    private suspend fun restoreSmsViaRootFallback(jsonFile: File): Int {
        if (!rootManager.checkRootAccessFast()) return 0
        val arr = runCatching { JSONArray(jsonFile.readText()) }.getOrNull() ?: return 0
        if (arr.length() == 0) return 0
        val existingKeys = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    existingKeys.add("${normalizePhone(c.getString(0).orEmpty())}|${c.getLong(1)}|${c.getInt(2)}")
                }
            }
        }
        var totalInserted = 0
        val chunkSize = 400
        var start = 0
        while (start < arr.length()) {
            val end = minOf(start + chunkSize, arr.length())
            val script = buildString {
                appendLine("INSERTED=0")
                for (i in start until end) {
                    val o = arr.optJSONObject(i) ?: continue
                    val addr = o.optString("address", "")
                    val body = o.optString("body", "")
                    val date = o.optLong("date", 0L)
                    val dateSent = o.optLong("dateSent", date)
                    val type = o.optInt("type", Telephony.Sms.MESSAGE_TYPE_INBOX)
                    val read = o.optInt("read", 1)
                    val seen = o.optInt("seen", 1)
                    val subject = o.optString("subject", "")
                    if (addr.isBlank() || date <= 0L) continue
                    val key = "${normalizePhone(addr)}|$date|$type"
                    if (!existingKeys.add(key)) continue
                    val subjectBind = if (subject.isNotBlank()) " --bind subject:s:${rootManager.shellQuote(subject)}" else ""
                    appendLine(
                        "content insert --uri content://sms --bind address:s:${rootManager.shellQuote(addr)} " +
                            "--bind body:s:${rootManager.shellQuote(body)} " +
                            "--bind date:l:$date --bind date_sent:l:$dateSent --bind type:i:$type " +
                            "--bind read:i:$read --bind seen:i:$seen$subjectBind >/dev/null 2>&1 && INSERTED=\$((INSERTED + 1))"
                    )
                }
                appendLine("echo \$INSERTED")
            }
            val res = rootManager.runRootCommand(script, timeoutSeconds = 90)
            totalInserted += res.stdout.lines().lastOrNull()?.trim()?.toIntOrNull() ?: 0
            start = end
        }
        return totalInserted
    }

    private fun exportCalendar(outFile: File): Int {
        val arr = JSONArray()
        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DESCRIPTION,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.ALL_DAY,
                CalendarContract.Events.EVENT_TIMEZONE,
                CalendarContract.Events.RRULE
            ),
            null,
            null,
            "${CalendarContract.Events.DTSTART} DESC"
        )?.use { c ->
            while (c.moveToNext()) {
                val title = c.getString(0).orEmpty()
                if (title.isBlank()) continue
                val obj = JSONObject().apply {
                    put("title", title)
                    put("description", c.getString(1).orEmpty())
                    put("location", c.getString(2).orEmpty())
                    put("dtstart", c.getLong(3))
                    put("dtend", c.getLong(4))
                    put("allDay", c.getInt(5))
                    put("timezone", c.getString(6).orEmpty().ifBlank { TimeZone.getDefault().id })
                    put("rrule", c.getString(7).orEmpty())
                }
                arr.put(obj)
            }
        }
        outFile.writeText(arr.toString())
        return arr.length()
    }

    private fun restoreCalendar(jsonFile: File): Int {
        val arr = runCatching { JSONArray(jsonFile.readText()) }.getOrNull() ?: return 0
        val cr = context.contentResolver
        var targetCalId = -1L
        cr.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val access = c.getInt(1)
                if (access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    targetCalId = c.getLong(0)
                    break
                }
            }
        }
        if (targetCalId <= 0L) return 0

        val existingKeys = HashSet<String>()
        cr.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                existingKeys.add("${c.getString(0).orEmpty().trim()}|${c.getLong(1)}")
            }
        }

        var inserted = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title", "").trim()
            val dtStart = o.optLong("dtstart", 0L)
            if (title.isBlank() || dtStart <= 0L) continue
            if (!existingKeys.add("$title|$dtStart")) continue
            val dtEnd = o.optLong("dtend", dtStart + 3600_000L).coerceAtLeast(dtStart)
            val cv = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, targetCalId)
                put(CalendarContract.Events.TITLE, title)
                o.optString("description", "").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.DESCRIPTION, it) }
                o.optString("location", "").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
                put(CalendarContract.Events.DTSTART, dtStart)
                put(CalendarContract.Events.DTEND, dtEnd)
                put(CalendarContract.Events.ALL_DAY, o.optInt("allDay", 0))
                put(CalendarContract.Events.EVENT_TIMEZONE, o.optString("timezone", TimeZone.getDefault().id).ifBlank { TimeZone.getDefault().id })
                o.optString("rrule", "").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.RRULE, it) }
            }
            if (runCatching { cr.insert(CalendarContract.Events.CONTENT_URI, cv) }.getOrNull() != null) {
                inserted++
            }
        }
        return inserted
    }

    private fun normalizePhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }
}

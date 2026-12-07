package com.example.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.example.root.RootTurboManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class PrivilegedBridgeState(
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val shizukuUid: Int = -1,
    val rootGranted: Boolean = false
) {
    val canSilentBatchInstall: Boolean
        get() = rootGranted || (shizukuRunning && shizukuPermissionGranted)

    val modeLabel: String
        get() = when {
            rootGranted -> "Root Turbo (UID 0)"
            shizukuRunning && shizukuPermissionGranted -> "Shizuku Power Bridge (UID $shizukuUid)"
            shizukuRunning -> "Shizuku Ready (Tap to Grant)"
            shizukuInstalled -> "Shizuku Installed (Start service in Shizuku app)"
            else -> "Standard Non-Root Mode"
        }
}

/**
 * Unified Non-Root Power Bridge (Shizuku + Android PackageInstaller Multi-Split Sessions):
 *
 * Bridges the gap between standard unrooted phones and full Root:
 * - Detects & connects to Shizuku (`moe.shizuku.privileged.api`) for ADB-level silent multi-APK
 *   batch installs (`pm install-create -i com.android.vending`), runtime permission auto-grants
 *   (`pm grant`), Doze whitelisting, and `/Android/data` + `/Android/obb` migration without root.
 * - Provides standard Android `PackageInstaller.Session` multi-split APK installation when neither
 *   Root nor Shizuku is active (supporting modern App Bundles cleanly!).
 */
class PrivilegedBridgeManager(
    private val context: Context,
    private val rootManager: RootTurboManager
) {
    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_REQUEST_CODE = 5339
    }

    private val _state = MutableStateFlow(PrivilegedBridgeState())
    val state: StateFlow<PrivilegedBridgeState> = _state.asStateFlow()

    private val binderListener = Shizuku.OnBinderReceivedListener { refreshState() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { refreshState() }
    private val permListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_REQUEST_CODE) {
            refreshState()
        }
    }

    fun registerListeners() {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permListener)
        }
        refreshState()
    }

    fun unregisterListeners() {
        runCatching {
            Shizuku.removeBinderReceivedListener(binderListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permListener)
        }
    }

    fun refreshState(): PrivilegedBridgeState {
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)

        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = if (running) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        } else {
            false
        }
        val uid = if (running) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1

        val current = _state.value.copy(
            shizukuInstalled = installed,
            shizukuRunning = running,
            shizukuPermissionGranted = granted,
            shizukuUid = uid
        )
        _state.value = current
        return current
    }

    fun updateRootFlag(rootGranted: Boolean) {
        _state.value = _state.value.copy(rootGranted = rootGranted)
    }

    fun requestShizukuPermission(): Boolean {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            refreshState()
            return false
        }
        return runCatching {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                refreshState()
                true
            } else {
                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
                true
            }
        }.getOrDefault(false)
    }

    suspend fun runShizukuShellCommand(command: String, timeoutSeconds: Long = 30): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val s = refreshState()
            if (!s.shizukuRunning || !s.shizukuPermissionGranted) {
                return@withContext -1 to "Shizuku not granted"
            }
            runCatching {
                val binder = Shizuku.getBinder() ?: return@withContext -1 to "Shizuku binder unavailable"
                val service = IShizukuService.Stub.asInterface(binder)
                val remote = service.newProcess(arrayOf("sh", "-c", command), null, null)
                val process = ShizukuRemoteProcess::class.java
                    .getDeclaredConstructor(moe.shizuku.server.IRemoteProcess::class.java)
                    .apply { isAccessible = true }
                    .newInstance(remote)
                val stdoutBuf = StringBuilder()
                val outThread = Thread {
                    runCatching {
                        BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                            var line = reader.readLine()
                            while (line != null) {
                                stdoutBuf.appendLine(line)
                                line = reader.readLine()
                            }
                        }
                    }
                }.apply { isDaemon = true; start() }
                val errThread = Thread {
                    runCatching {
                        process.errorStream.use { it.readBytes() }
                    }
                }.apply { isDaemon = true; start() }
                val completed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
                } else {
                    val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
                    var done = false
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            process.exitValue()
                            done = true
                            break
                        } catch (_: IllegalThreadStateException) {
                            Thread.sleep(50L)
                        }
                    }
                    done
                }
                if (!completed) runCatching { process.destroy() }
                outThread.join(1000L)
                errThread.join(500L)
                val code = if (completed) runCatching { process.exitValue() }.getOrDefault(-1) else -1
                code to stdoutBuf.toString().trim()
            }.getOrElse { err ->
                -1 to (err.message ?: "Shizuku shell failed")
            }
        }

    /**
     * Installs single or split APK bundles using the best available engine:
     * 1) Root (`pm install-create -i com.android.vending`)
     * 2) Shizuku (`uid 2000` silent `pm install-create -i com.android.vending`)
     * 3) Android `PackageInstaller.Session` multi-split system prompt fallback
     */
    suspend fun installApkBundleBestAvailable(
        apkFiles: List<File>,
        packageNameHint: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val validApks = apkFiles
            .filter { it.exists() && it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
            .sortedWith(
                compareBy<File> { !it.name.equals("base.apk", ignoreCase = true) }
                    .thenBy { it.name.lowercase() }
            )
        if (validApks.isEmpty()) return@withContext false

        // 1) Root silent install with Play Store installer linking + OEM fallbacks (stdin streaming)
        if (rootManager.checkRootAccessFast()) {
            val totalSize = validApks.sumOf { it.length() }
            val script = buildString {
                appendLine("for FLAGS in \"-r -g -i com.android.vending --bypass-low-target-sdk-block\" \"-r -g -i com.android.vending\" \"-r -g --bypass-low-target-sdk-block\" \"-r -g\" \"-r\" \"-r -d\"; do")
                appendLine("  SID=\$(pm install-create \$FLAGS -S $totalSize 2>&1 | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p' | head -n 1)")
                appendLine("  [ -n \"\${SID}\" ] || continue")
                appendLine("  WOK=1")
                validApks.forEachIndexed { idx, file ->
                    val q = rootManager.shellQuote(file.absolutePath)
                    val entryName = if (file.name.equals("base.apk", ignoreCase = true)) "base.apk" else "split_$idx.apk"
                    appendLine("  if [ \"\${WOK}\" -eq 1 ]; then pm install-write -S ${file.length()} \"\${SID}\" \"$entryName\" - < $q >/dev/null 2>&1 || WOK=0; fi")
                }
                appendLine("  if [ \"\${WOK}\" -eq 1 ]; then")
                appendLine("    OUT=\$(pm install-commit \"\${SID}\" 2>&1)")
                appendLine("    if printf '%s' \"\${OUT}\" | grep -q 'Success'; then echo 'INSTALL_OK'; exit 0; fi")
                appendLine("  fi")
                appendLine("  pm install-abandon \"\${SID}\" >/dev/null 2>&1 || true")
                appendLine("done")
            }
            val res = rootManager.runRootCommand(script, timeoutSeconds = 120)
            if (res.stdout.contains("INSTALL_OK")) return@withContext true
        }

        // 2) Shizuku silent install (Non-root, stdin streaming + fallback without -i com.android.vending)
        val st = refreshState()
        if (st.shizukuRunning && st.shizukuPermissionGranted) {
            val totalSize = validApks.sumOf { it.length() }
            val cmd = buildString {
                append("for FLAGS in \"-r -g -i com.android.vending\" \"-r -g\" \"-r\" \"-r -d\"; do ")
                append("SID=\$(pm install-create \$FLAGS -S $totalSize 2>&1 | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p' | head -n 1); ")
                append("[ -n \"\$SID\" ] || continue; WOK=1; ")
                validApks.forEachIndexed { idx, file ->
                    val q = rootManager.shellQuote(file.absolutePath)
                    val entryName = if (file.name.equals("base.apk", ignoreCase = true)) "base.apk" else "split_$idx.apk"
                    append("if [ \"\$WOK\" -eq 1 ]; then pm install-write -S ${file.length()} \"\$SID\" \"$entryName\" - < $q >/dev/null 2>&1 || WOK=0; fi; ")
                }
                append("if [ \"\$WOK\" -eq 1 ]; then OUT=\$(pm install-commit \"\$SID\" 2>&1); if printf '%s' \"\$OUT\" | grep -q 'Success'; then echo INSTALL_OK; exit 0; fi; fi; ")
                append("pm install-abandon \"\$SID\" >/dev/null 2>&1 || true; done")
            }
            val (code, out) = runShizukuShellCommand(cmd, timeoutSeconds = 120)
            if (code == 0 && out.contains("INSTALL_OK")) return@withContext true
        }

        // 3) Standard non-root PackageInstaller multi-split session
        installViaPackageInstallerSession(validApks, packageNameHint)
    }

    private suspend fun installViaPackageInstallerSession(apkFiles: List<File>, packageNameHint: String?): Boolean {
        val installer = context.packageManager.packageInstaller
        var sessionId = -1
        var receiver: BroadcastReceiver? = null
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                packageNameHint?.takeIf { it.isNotBlank() }?.let { setAppPackageName(it) }
                setSize(apkFiles.sumOf { it.length() })
            }
            sessionId = installer.createSession(params)
            val action = "com.localpulse.app.INSTALL_COMMIT.$sessionId"
            val resultDeferred = CompletableDeferred<Boolean>()

            receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent == null) return
                    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                    when (status) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            @Suppress("DEPRECATION")
                            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                            } else {
                                intent.getParcelableExtra(Intent.EXTRA_INTENT)
                            }
                            if (confirmIntent != null) {
                                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { context.startActivity(confirmIntent) }
                                    .onFailure { resultDeferred.complete(false) }
                            } else {
                                resultDeferred.complete(false)
                            }
                        }
                        PackageInstaller.STATUS_SUCCESS -> resultDeferred.complete(true)
                        else -> resultDeferred.complete(false)
                    }
                }
            }

            val filter = IntentFilter(action)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }

            installer.openSession(sessionId).use { session ->
                apkFiles.forEachIndexed { idx, file ->
                    val entryName = if (file.name.equals("base.apk", ignoreCase = true)) "base.apk" else "split_$idx.apk"
                    session.openWrite(entryName, 0, file.length()).use { out ->
                        FileInputStream(file).use { inp -> inp.copyTo(out, 256 * 1024) }
                        session.fsync(out)
                    }
                }
                val intent = Intent(action).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                session.commit(pi.intentSender)
            }

            withTimeoutOrNull(180_000L) { resultDeferred.await() } ?: false
        } catch (_: Exception) {
            if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
            false
        } finally {
            receiver?.let { runCatching { context.unregisterReceiver(it) } }
        }
    }
}

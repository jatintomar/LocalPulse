package com.example.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.example.root.RootTurboManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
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
                val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
                val completed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
                } else {
                    process.waitFor()
                    true
                }
                val code = if (completed) process.exitValue() else -1
                if (!completed) runCatching { process.destroy() }
                code to output.trim()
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
        val validApks = apkFiles.filter { it.exists() && it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
        if (validApks.isEmpty()) return@withContext false

        // 1) Root silent install with Play Store installer linking
        if (rootManager.checkRootAccessFast()) {
            val totalSize = validApks.sumOf { it.length() }
            val script = buildString {
                appendLine("SID=\$(pm install-create -r -g -i com.android.vending -S $totalSize 2>/dev/null | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p')")
                appendLine("if [ -z \"\${SID}\" ]; then SID=\$(pm install-create -r -g -S $totalSize 2>/dev/null | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p'); fi")
                appendLine("if [ -n \"\${SID}\" ]; then")
                validApks.forEachIndexed { idx, file ->
                    val q = rootManager.shellQuote(file.absolutePath)
                    appendLine("  pm install-write -S ${file.length()} \"\${SID}\" \"split_$idx.apk\" $q >/dev/null 2>&1")
                }
                appendLine("  pm install-commit \"\${SID}\" && echo 'INSTALL_OK'")
                appendLine("fi")
            }
            val res = rootManager.runRootCommand(script, timeoutSeconds = 90)
            if (res.stdout.contains("INSTALL_OK")) return@withContext true
        }

        // 2) Shizuku silent install (Non-root!)
        val st = refreshState()
        if (st.shizukuRunning && st.shizukuPermissionGranted) {
            val totalSize = validApks.sumOf { it.length() }
            val cmd = buildString {
                append("SID=\$(pm install-create -r -g -i com.android.vending -S $totalSize 2>/dev/null | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p'); ")
                append("if [ -z \"\$SID\" ]; then SID=\$(pm install-create -r -g -S $totalSize 2>/dev/null | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p'); fi; ")
                append("if [ -n \"\$SID\" ]; then ")
                validApks.forEachIndexed { idx, file ->
                    val q = rootManager.shellQuote(file.absolutePath)
                    append("pm install-write -S ${file.length()} \"\$SID\" \"split_$idx.apk\" $q >/dev/null 2>&1; ")
                }
                append("pm install-commit \"\$SID\" && echo INSTALL_OK; fi")
            }
            val (code, out) = runShizukuShellCommand(cmd, timeoutSeconds = 90)
            if (code == 0 && out.contains("INSTALL_OK")) return@withContext true
        }

        // 3) Standard non-root PackageInstaller multi-split session
        installViaPackageInstallerSession(validApks, packageNameHint)
    }

    private fun installViaPackageInstallerSession(apkFiles: List<File>, packageNameHint: String?): Boolean {
        return runCatching {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                packageNameHint?.takeIf { it.isNotBlank() }?.let { setAppPackageName(it) }
                setSize(apkFiles.sumOf { it.length() })
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apkFiles.forEachIndexed { idx, file ->
                    session.openWrite("apk_$idx.apk", 0, file.length()).use { out ->
                        FileInputStream(file).use { inp -> inp.copyTo(out, 256 * 1024) }
                        session.fsync(out)
                    }
                }
                val intent = Intent("com.localpulse.app.INSTALL_COMMIT").setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                session.commit(pi.intentSender)
            }
            true
        }.getOrDefault(false)
    }
}

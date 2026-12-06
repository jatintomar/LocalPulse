package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AppSettings
import com.example.model.ColorPalettePreset
import com.example.model.ConflictPolicy
import com.example.model.SaveLocationMode
import com.example.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import kotlin.random.Random

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "localpulse_settings")

class SettingsStore(private val context: Context) {

    private object Keys {
        val ALIAS = stringPreferencesKey("alias")
        val FINGERPRINT = stringPreferencesKey("fingerprint")
        val PORT = intPreferencesKey("port")
        val QUICK_SAVE = booleanPreferencesKey("quick_save")
        val PIN = stringPreferencesKey("pin")
        val SAVE_LOCATION_MODE = stringPreferencesKey("save_location_mode")
        val SAVE_TREE_URI = stringPreferencesKey("save_tree_uri")
        val SAVE_FOLDER_DISPLAY = stringPreferencesKey("save_folder_display")
        val VERIFY_SHA256 = booleanPreferencesKey("verify_sha256")
        val AUTO_RETRY = booleanPreferencesKey("auto_retry")
        val HTTPS_ENABLED = booleanPreferencesKey("https_enabled")
        val MAX_PARALLEL_STREAMS = intPreferencesKey("max_parallel_streams")
        val ROOT_TURBO_ENABLED = booleanPreferencesKey("root_turbo_enabled")
        val USE_ROOT_IN_NORMAL_MODE = booleanPreferencesKey("use_root_in_normal_mode")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val COLOR_PALETTE = stringPreferencesKey("color_palette")
        val CONFLICT_POLICY = stringPreferencesKey("conflict_policy")
        val CHUNKED_LARGE_FILES = booleanPreferencesKey("chunked_large_files")
        val SMALL_FILE_BATCH = booleanPreferencesKey("small_file_batch")
        val DUAL_PATH_MULTIPATH = booleanPreferencesKey("dual_path_multipath")
        val ALLOW_REMOTE_BROWSE = booleanPreferencesKey("allow_remote_browse")
        val TRUSTED_FINGERPRINTS = stringSetPreferencesKey("trusted_fingerprints")
        val THERMAL_GUARD_ENABLED = booleanPreferencesKey("thermal_guard_enabled")
        val THERMAL_PAUSE_TEMP_C = intPreferencesKey("thermal_pause_temp_c")
        val EXCLUDE_RULES_ENABLED = booleanPreferencesKey("exclude_rules_enabled")
        val EXCLUDE_PATTERNS = stringPreferencesKey("exclude_patterns")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val treeUri = prefs[Keys.SAVE_TREE_URI]
        val defaultMode = if (!treeUri.isNullOrBlank()) {
            SaveLocationMode.CUSTOM_SAF
        } else {
            SaveLocationMode.DOWNLOADS_LOCALPULSE
        }
        val mode = runCatching {
            SaveLocationMode.valueOf(prefs[Keys.SAVE_LOCATION_MODE] ?: defaultMode.name)
        }.getOrDefault(defaultMode)

        val defaultDisplay = when (mode) {
            SaveLocationMode.DOWNLOADS_ROOT -> "Downloads"
            SaveLocationMode.DOWNLOADS_LOCALPULSE -> "Downloads/LocalPulse"
            SaveLocationMode.CUSTOM_SAF -> prefs[Keys.SAVE_FOLDER_DISPLAY] ?: "Custom Folder"
        }

        AppSettings(
            alias = prefs[Keys.ALIAS] ?: DEFAULT_ALIAS,
            fingerprint = prefs[Keys.FINGERPRINT] ?: "",
            port = prefs[Keys.PORT] ?: 53317,
            quickSave = prefs[Keys.QUICK_SAVE] ?: false,
            pin = prefs[Keys.PIN] ?: "",
            saveLocationMode = mode,
            saveTreeUri = treeUri,
            saveFolderDisplayName = prefs[Keys.SAVE_FOLDER_DISPLAY] ?: defaultDisplay,
            verifySha256 = prefs[Keys.VERIFY_SHA256] ?: true,
            autoRetryBackoff = prefs[Keys.AUTO_RETRY] ?: true,
            httpsEnabled = prefs[Keys.HTTPS_ENABLED] ?: false,
            maxParallelStreams = (prefs[Keys.MAX_PARALLEL_STREAMS] ?: 3).coerceIn(1, 6),
            rootTurboEnabled = prefs[Keys.ROOT_TURBO_ENABLED] ?: false,
            useRootInNormalMode = prefs[Keys.USE_ROOT_IN_NORMAL_MODE] ?: false,
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM),
            colorPalette = runCatching {
                ColorPalettePreset.valueOf(prefs[Keys.COLOR_PALETTE] ?: ColorPalettePreset.CYBER_MINT.name)
            }.getOrDefault(ColorPalettePreset.CYBER_MINT),
            conflictPolicy = runCatching {
                ConflictPolicy.valueOf(prefs[Keys.CONFLICT_POLICY] ?: ConflictPolicy.SKIP_IDENTICAL.name)
            }.getOrDefault(ConflictPolicy.SKIP_IDENTICAL),
            chunkedLargeFilesEnabled = prefs[Keys.CHUNKED_LARGE_FILES] ?: true,
            smallFileBatchEnabled = prefs[Keys.SMALL_FILE_BATCH] ?: true,
            dualPathMultipathEnabled = prefs[Keys.DUAL_PATH_MULTIPATH] ?: true,
            allowRemoteBrowse = prefs[Keys.ALLOW_REMOTE_BROWSE] ?: true,
            trustedFingerprints = prefs[Keys.TRUSTED_FINGERPRINTS] ?: emptySet(),
            thermalGuardEnabled = prefs[Keys.THERMAL_GUARD_ENABLED] ?: true,
            thermalPauseTempC = (prefs[Keys.THERMAL_PAUSE_TEMP_C] ?: 43).coerceIn(39, 48),
            excludeRulesEnabled = prefs[Keys.EXCLUDE_RULES_ENABLED] ?: true,
            excludePatterns = prefs[Keys.EXCLUDE_PATTERNS] ?: ExcludePatternMatcher.DEFAULT_PATTERNS
        )
    }

    suspend fun ensureInitialized(): AppSettings {
        val current = settingsFlow.first()
        if (current.fingerprint.isBlank() || current.alias == DEFAULT_ALIAS) {
            val generatedAlias = if (current.alias == DEFAULT_ALIAS) generateFriendlyAlias() else current.alias
            val generatedFp = current.fingerprint.ifBlank {
                UUID.randomUUID().toString().replace("-", "")
            }
            context.settingsDataStore.edit { prefs ->
                prefs[Keys.ALIAS] = generatedAlias
                prefs[Keys.FINGERPRINT] = generatedFp
            }
            return current.copy(alias = generatedAlias, fingerprint = generatedFp)
        }
        return current
    }

    suspend fun updateAlias(alias: String) {
        val clean = alias.trim().take(28).ifBlank { generateFriendlyAlias() }
        context.settingsDataStore.edit { it[Keys.ALIAS] = clean }
    }

    suspend fun randomizeAlias(): String {
        val next = generateFriendlyAlias()
        context.settingsDataStore.edit { it[Keys.ALIAS] = next }
        return next
    }

    suspend fun updatePort(port: Int) {
        val clamped = port.coerceIn(1024, 65535)
        context.settingsDataStore.edit { it[Keys.PORT] = clamped }
    }

    suspend fun updateQuickSave(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.QUICK_SAVE] = enabled }
    }

    suspend fun updatePin(pin: String) {
        val clean = pin.trim().take(8)
        context.settingsDataStore.edit { it[Keys.PIN] = clean }
    }

    suspend fun updateSaveLocationMode(mode: SaveLocationMode, treeUri: String? = null, displayName: String? = null) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.SAVE_LOCATION_MODE] = mode.name
            when (mode) {
                SaveLocationMode.DOWNLOADS_ROOT -> {
                    prefs.remove(Keys.SAVE_TREE_URI)
                    prefs[Keys.SAVE_FOLDER_DISPLAY] = "Downloads"
                }
                SaveLocationMode.DOWNLOADS_LOCALPULSE -> {
                    prefs.remove(Keys.SAVE_TREE_URI)
                    prefs[Keys.SAVE_FOLDER_DISPLAY] = "Downloads/LocalPulse"
                }
                SaveLocationMode.CUSTOM_SAF -> {
                    if (treeUri != null) {
                        prefs[Keys.SAVE_TREE_URI] = treeUri
                    }
                    prefs[Keys.SAVE_FOLDER_DISPLAY] = displayName ?: prefs[Keys.SAVE_FOLDER_DISPLAY] ?: "Custom Folder"
                }
            }
        }
    }

    suspend fun updateSaveFolder(treeUri: String?, displayName: String) {
        if (treeUri == null) {
            updateSaveLocationMode(SaveLocationMode.DOWNLOADS_LOCALPULSE)
        } else {
            updateSaveLocationMode(SaveLocationMode.CUSTOM_SAF, treeUri, displayName)
        }
    }

    suspend fun updateVerifySha256(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.VERIFY_SHA256] = enabled }
    }

    suspend fun updateAutoRetry(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_RETRY] = enabled }
    }

    suspend fun updateHttpsEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.HTTPS_ENABLED] = enabled }
    }

    suspend fun updateMaxParallelStreams(streams: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_PARALLEL_STREAMS] = streams.coerceIn(1, 6) }
    }

    suspend fun updateRootTurboEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ROOT_TURBO_ENABLED] = enabled }
    }

    suspend fun updateUseRootInNormalMode(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.USE_ROOT_IN_NORMAL_MODE] = enabled }
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun updateColorPalette(preset: ColorPalettePreset) {
        context.settingsDataStore.edit { it[Keys.COLOR_PALETTE] = preset.name }
    }

    suspend fun updateConflictPolicy(policy: ConflictPolicy) {
        context.settingsDataStore.edit { it[Keys.CONFLICT_POLICY] = policy.name }
    }

    suspend fun updateChunkedLargeFiles(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.CHUNKED_LARGE_FILES] = enabled }
    }

    suspend fun updateSmallFileBatch(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SMALL_FILE_BATCH] = enabled }
    }

    suspend fun updateDualPathMultipath(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.DUAL_PATH_MULTIPATH] = enabled }
    }

    suspend fun updateAllowRemoteBrowse(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ALLOW_REMOTE_BROWSE] = enabled }
    }

    suspend fun toggleTrustedFingerprint(fingerprint: String): Boolean {
        val clean = fingerprint.trim()
        if (clean.isBlank()) return false
        var nowTrusted = false
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.TRUSTED_FINGERPRINTS]?.toMutableSet() ?: mutableSetOf()
            nowTrusted = if (current.contains(clean)) {
                current.remove(clean)
                false
            } else {
                current.add(clean)
                true
            }
            prefs[Keys.TRUSTED_FINGERPRINTS] = current
        }
        return nowTrusted
    }

    suspend fun clearTrustedFingerprints() {
        context.settingsDataStore.edit { it.remove(Keys.TRUSTED_FINGERPRINTS) }
    }

    suspend fun updateThermalGuardEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.THERMAL_GUARD_ENABLED] = enabled }
    }

    suspend fun updateThermalPauseTempC(tempC: Int) {
        context.settingsDataStore.edit { it[Keys.THERMAL_PAUSE_TEMP_C] = tempC.coerceIn(39, 48) }
    }

    suspend fun updateExcludeRulesEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.EXCLUDE_RULES_ENABLED] = enabled }
    }

    suspend fun updateExcludePatterns(patterns: String) {
        val clean = ExcludePatternMatcher.formatPatterns(ExcludePatternMatcher.parsePatterns(patterns))
        context.settingsDataStore.edit { it[Keys.EXCLUDE_PATTERNS] = clean }
    }

    companion object {
        private const val DEFAULT_ALIAS = "Pulse Device"

        private val adjectives = listOf(
            "Swift", "Cobalt", "Amber", "Solar", "Nordic",
            "Signal", "Velvet", "Crisp", "Lunar", "Prism",
            "Breeze", "Slate", "Cedar", "Silver", "Coral"
        )
        private val nouns = listOf(
            "Falcon", "Heron", "Beacon", "Otter", "Finch",
            "Lynx", "Harbor", "Comet", "Kestrel", "Vortex",
            "Pebble", "Robin", "Summit", "Glider", "Spark"
        )

        fun generateFriendlyAlias(): String {
            val adj = adjectives[Random.nextInt(adjectives.size)]
            val noun = nouns[Random.nextInt(nouns.size)]
            return "$adj $noun"
        }
    }
}

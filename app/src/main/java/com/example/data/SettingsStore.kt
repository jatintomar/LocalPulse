package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AppSettings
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
        val SAVE_TREE_URI = stringPreferencesKey("save_tree_uri")
        val SAVE_FOLDER_DISPLAY = stringPreferencesKey("save_folder_display")
        val VERIFY_SHA256 = booleanPreferencesKey("verify_sha256")
        val AUTO_RETRY = booleanPreferencesKey("auto_retry")
        val THEME_MODE = stringPreferencesKey("theme_mode")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        AppSettings(
            alias = prefs[Keys.ALIAS] ?: DEFAULT_ALIAS,
            fingerprint = prefs[Keys.FINGERPRINT] ?: "",
            port = prefs[Keys.PORT] ?: 53317,
            quickSave = prefs[Keys.QUICK_SAVE] ?: false,
            pin = prefs[Keys.PIN] ?: "",
            saveTreeUri = prefs[Keys.SAVE_TREE_URI],
            saveFolderDisplayName = prefs[Keys.SAVE_FOLDER_DISPLAY] ?: "Downloads/LocalPulse",
            verifySha256 = prefs[Keys.VERIFY_SHA256] ?: true,
            autoRetryBackoff = prefs[Keys.AUTO_RETRY] ?: true,
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM)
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

    suspend fun updateSaveFolder(treeUri: String?, displayName: String) {
        context.settingsDataStore.edit { prefs ->
            if (treeUri == null) {
                prefs.remove(Keys.SAVE_TREE_URI)
            } else {
                prefs[Keys.SAVE_TREE_URI] = treeUri
            }
            prefs[Keys.SAVE_FOLDER_DISPLAY] = displayName
        }
    }

    suspend fun updateVerifySha256(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.VERIFY_SHA256] = enabled }
    }

    suspend fun updateAutoRetry(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_RETRY] = enabled }
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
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

package com.sae.waifucompanion

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "sae_settings")

data class ServerPreset(
    val id: String,
    val name: String,
    val ip: String,
    val port: String,
    val path: String = "",
    val isBuiltIn: Boolean = false
)

class SettingsRepository(private val context: Context) {
    companion object {
        val KEY_IP = stringPreferencesKey("server_ip")
        val KEY_PORT = stringPreferencesKey("server_port")
        val KEY_PATH = stringPreferencesKey("server_path")
        val KEY_SPEECH_ENGINE = stringPreferencesKey("speech_engine_id")
        val KEY_PAUSE_STT_PLAYBACK = booleanPreferencesKey("pause_stt_during_playback")
        val KEY_DARK_THEME = booleanPreferencesKey("is_dark_theme")
        val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val KEY_OVERLAY_OPACITY = floatPreferencesKey("overlay_opacity")
        val KEY_OVERLAY_PASS_THROUGH = booleanPreferencesKey("overlay_pass_through")
        val KEY_AUTO_OVERLAY_MINIMIZE = booleanPreferencesKey("auto_overlay_minimize")
        val KEY_CUSTOM_PRESETS = stringPreferencesKey("custom_server_presets")

        val BUILT_IN_PRESETS = listOf(
            ServerPreset(
                id = "builtin_localhost",
                name = "Localhost / Termux",
                ip = "127.0.0.1",
                port = "8000",
                path = "",
                isBuiltIn = true
            ),
            ServerPreset(
                id = "builtin_emulator",
                name = "Android Emulator",
                ip = "10.0.2.2",
                port = "8000",
                path = "",
                isBuiltIn = true
            )
        )

        fun normalizeServerPath(rawPath: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty() || trimmed == "/") return ""
            return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        }

        fun buildFrontendUrl(ip: String, port: String, path: String): String {
            val cleanIp = ip.trim().ifEmpty { "127.0.0.1" }
            val cleanPort = port.trim().ifEmpty { "8000" }
            val cleanPath = normalizeServerPath(path)
            return "http://$cleanIp:$cleanPort$cleanPath"
        }
    }

    val serverIpFlow: Flow<String> = context.dataStore.data.map { it[KEY_IP] ?: "127.0.0.1" }
    val serverPortFlow: Flow<String> = context.dataStore.data.map { it[KEY_PORT] ?: "8000" }
    val serverPathFlow: Flow<String> = context.dataStore.data.map { it[KEY_PATH] ?: "" }
    val selectedSpeechEngineFlow: Flow<String> = context.dataStore.data.map {
        it[KEY_SPEECH_ENGINE] ?: "android-builtin-stt"
    }
    val pauseSttDuringPlaybackFlow: Flow<Boolean> = context.dataStore.data.map {
        it[KEY_PAUSE_STT_PLAYBACK] ?: true
    }
    val isDarkThemeFlow: Flow<Boolean> = context.dataStore.data.map { it[KEY_DARK_THEME] ?: true }
    val keepScreenOnFlow: Flow<Boolean> = context.dataStore.data.map { it[KEY_KEEP_SCREEN_ON] ?: false }
    val overlayOpacityFlow: Flow<Float> = context.dataStore.data.map {
        (it[KEY_OVERLAY_OPACITY] ?: 1.0f).coerceIn(0.35f, 1.0f)
    }
    val overlayPassThroughFlow: Flow<Boolean> = context.dataStore.data.map {
        it[KEY_OVERLAY_PASS_THROUGH] ?: false
    }
    val autoOverlayOnMinimizeFlow: Flow<Boolean> = context.dataStore.data.map {
        it[KEY_AUTO_OVERLAY_MINIMIZE] ?: false
    }

    val customPresetsFlow: Flow<List<ServerPreset>> = context.dataStore.data.map { prefs ->
        decodePresets(prefs[KEY_CUSTOM_PRESETS].orEmpty())
    }

    suspend fun saveServerSettings(ip: String, port: String, path: String = "") {
        context.dataStore.edit {
            it[KEY_IP] = ip.trim()
            it[KEY_PORT] = port.trim()
            it[KEY_PATH] = normalizeServerPath(path)
        }
    }

    suspend fun setSelectedSpeechEngine(engineId: String) {
        context.dataStore.edit { it[KEY_SPEECH_ENGINE] = engineId }
    }

    suspend fun setPauseSttDuringPlayback(enabled: Boolean) {
        context.dataStore.edit { it[KEY_PAUSE_STT_PLAYBACK] = enabled }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.dataStore.edit { it[KEY_DARK_THEME] = enabled }
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        context.dataStore.edit { it[KEY_KEEP_SCREEN_ON] = enabled }
    }

    suspend fun setOverlayOpacity(opacity: Float) {
        context.dataStore.edit { it[KEY_OVERLAY_OPACITY] = opacity.coerceIn(0.35f, 1.0f) }
    }

    suspend fun setOverlayPassThrough(enabled: Boolean) {
        context.dataStore.edit { it[KEY_OVERLAY_PASS_THROUGH] = enabled }
    }

    suspend fun setAutoOverlayOnMinimize(enabled: Boolean) {
        context.dataStore.edit { it[KEY_AUTO_OVERLAY_MINIMIZE] = enabled }
    }

    suspend fun addCustomPreset(name: String, ip: String, port: String, path: String = "") {
        val cleanName = name.trim().replace("|", " ").replace("\n", " ")
        val cleanIp = ip.trim().replace("|", "").replace("\n", "")
        val cleanPort = port.trim().replace("|", "").replace("\n", "")
        val cleanPath = normalizeServerPath(path.replace("|", "").replace("\n", ""))
        if (cleanName.isEmpty() || cleanIp.isEmpty() || cleanPort.isEmpty()) return

        context.dataStore.edit { prefs ->
            val current = decodePresets(prefs[KEY_CUSTOM_PRESETS].orEmpty()).toMutableList()
            val newPreset = ServerPreset(
                id = "custom_${System.currentTimeMillis()}",
                name = cleanName,
                ip = cleanIp,
                port = cleanPort,
                path = cleanPath,
                isBuiltIn = false
            )
            current.removeAll { it.ip == cleanIp && it.port == cleanPort && it.path == cleanPath }
            current.add(0, newPreset)
            prefs[KEY_CUSTOM_PRESETS] = encodePresets(current.take(10))
        }
    }

    suspend fun removeCustomPreset(id: String) {
        context.dataStore.edit { prefs ->
            val updated = decodePresets(prefs[KEY_CUSTOM_PRESETS].orEmpty())
                .filterNot { it.id == id }
            prefs[KEY_CUSTOM_PRESETS] = encodePresets(updated)
        }
    }

    private fun encodePresets(presets: List<ServerPreset>): String {
        return presets.joinToString("\n") { "${it.id}|${it.name}|${it.ip}|${it.port}|${it.path}" }
    }

    private fun decodePresets(raw: String): List<ServerPreset> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size >= 4 && parts[2].isNotBlank() && parts[3].isNotBlank()) {
                ServerPreset(
                    id = parts[0],
                    name = parts[1],
                    ip = parts[2],
                    port = parts[3],
                    path = normalizeServerPath(parts.getOrElse(4) { "" }),
                    isBuiltIn = false
                )
            } else {
                null
            }
        }
    }
}
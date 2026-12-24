package com.agymobile.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.UUID

// Keep exact v0.1 DataStore filename and keys so in-place APK upgrades preserve saved URL & Token!
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "agy_mobile_settings")

@Serializable
data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val serverUrl: String,
    val authToken: String,
)

data class AppSettings(
    val serverUrl: String = "",
    val authToken: String = "",
    val lastSessionId: String = "",
    val profiles: List<ServerProfile> = emptyList(),
    val themeMode: String = "system", // system | light | dark
    val fontScale: String = "normal", // small | normal | large
    val notifyOnComplete: Boolean = true,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && authToken.isNotBlank()
}

fun normalizeServerUrl(raw: String): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        trimmed
    } else {
        "http://$trimmed"
    }
}

class SettingsStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val AUTH_TOKEN = stringPreferencesKey("auth_token")
        val LAST_SESSION_ID = stringPreferencesKey("last_session_id")
        val SERVER_PROFILES = stringPreferencesKey("server_profiles_json")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val FONT_SCALE = stringPreferencesKey("font_scale")
        val NOTIFY_ON_COMPLETE = booleanPreferencesKey("notify_on_complete")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data
        .catch { err ->
            if (err is IOException) emit(emptyPreferences()) else throw err
        }
        .map { prefs ->
            val url = prefs[Keys.SERVER_URL].orEmpty()
            val token = prefs[Keys.AUTH_TOKEN].orEmpty()
            val rawProfiles = prefs[Keys.SERVER_PROFILES].orEmpty()
            val parsedProfiles = runCatching {
                if (rawProfiles.isBlank()) emptyList()
                else json.decodeFromString<List<ServerProfile>>(rawProfiles)
            }.getOrDefault(emptyList())

            // Auto-migrate v0.1 single URL/Token into a profile seamlessly on upgrade
            val effectiveProfiles = if (parsedProfiles.isEmpty() && url.isNotBlank() && token.isNotBlank()) {
                listOf(ServerProfile(id = "default", name = "默认服务器", serverUrl = url, authToken = token))
            } else {
                parsedProfiles
            }

            AppSettings(
                serverUrl = url,
                authToken = token,
                lastSessionId = prefs[Keys.LAST_SESSION_ID].orEmpty(),
                profiles = effectiveProfiles,
                themeMode = prefs[Keys.THEME_MODE] ?: "system",
                fontScale = prefs[Keys.FONT_SCALE] ?: "normal",
                notifyOnComplete = prefs[Keys.NOTIFY_ON_COMPLETE] ?: true,
            )
        }

    suspend fun saveConnection(serverUrl: String, authToken: String, profileName: String? = null) {
        val normalized = normalizeServerUrl(serverUrl)
        val cleanToken = authToken.trim()
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[Keys.SERVER_URL] = normalized
                prefs[Keys.AUTH_TOKEN] = cleanToken

                val currentProfiles = runCatching {
                    val raw = prefs[Keys.SERVER_PROFILES].orEmpty()
                    if (raw.isBlank()) emptyList() else json.decodeFromString<List<ServerProfile>>(raw)
                }.getOrDefault(emptyList()).toMutableList()

                if (normalized.isNotBlank() && cleanToken.isNotBlank()) {
                    val label = profileName?.trim().takeUnless { it.isNullOrBlank() }
                        ?: normalized.removePrefix("http://").removePrefix("https://")
                    val existingIdx = currentProfiles.indexOfFirst { it.serverUrl == normalized }
                    if (existingIdx >= 0) {
                        currentProfiles[existingIdx] = currentProfiles[existingIdx].copy(
                            name = profileName?.trim()?.takeIf { it.isNotBlank() } ?: currentProfiles[existingIdx].name,
                            serverUrl = normalized,
                            authToken = cleanToken,
                        )
                    } else {
                        currentProfiles.add(
                            0,
                            ServerProfile(name = label, serverUrl = normalized, authToken = cleanToken),
                        )
                    }
                    prefs[Keys.SERVER_PROFILES] = json.encodeToString(currentProfiles)
                }
            }
        }
    }

    suspend fun selectProfile(profile: ServerProfile) {
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[Keys.SERVER_URL] = normalizeServerUrl(profile.serverUrl)
                prefs[Keys.AUTH_TOKEN] = profile.authToken.trim()
            }
        }
    }

    suspend fun deleteProfile(profileId: String) {
        runCatching {
            context.dataStore.edit { prefs ->
                val raw = prefs[Keys.SERVER_PROFILES].orEmpty()
                val current = runCatching {
                    if (raw.isBlank()) emptyList() else json.decodeFromString<List<ServerProfile>>(raw)
                }.getOrDefault(emptyList())
                val updated = current.filterNot { it.id == profileId }
                prefs[Keys.SERVER_PROFILES] = json.encodeToString(updated)
            }
        }
    }

    suspend fun saveAppearance(themeMode: String, fontScale: String, notifyOnComplete: Boolean) {
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[Keys.THEME_MODE] = themeMode
                prefs[Keys.FONT_SCALE] = fontScale
                prefs[Keys.NOTIFY_ON_COMPLETE] = notifyOnComplete
            }
        }
    }

    suspend fun saveLastSessionId(sessionId: String) {
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[Keys.LAST_SESSION_ID] = sessionId
            }
        }
    }
}

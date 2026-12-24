package com.agymobile.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "agy_mobile_settings")

data class AppSettings(
    val serverUrl: String = "",
    val authToken: String = "",
    val lastSessionId: String = "",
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
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val AUTH_TOKEN = stringPreferencesKey("auth_token")
        val LAST_SESSION_ID = stringPreferencesKey("last_session_id")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data
        .catch { err ->
            if (err is IOException) emit(emptyPreferences()) else throw err
        }
        .map { prefs ->
            AppSettings(
                serverUrl = prefs[Keys.SERVER_URL].orEmpty(),
                authToken = prefs[Keys.AUTH_TOKEN].orEmpty(),
                lastSessionId = prefs[Keys.LAST_SESSION_ID].orEmpty(),
            )
        }

    suspend fun saveConnection(serverUrl: String, authToken: String) {
        val normalized = normalizeServerUrl(serverUrl)
        val cleanToken = authToken.trim()
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[Keys.SERVER_URL] = normalized
                prefs[Keys.AUTH_TOKEN] = cleanToken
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

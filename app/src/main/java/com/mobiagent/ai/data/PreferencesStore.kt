package com.mobiagent.ai.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

data class UserPrefs(
    val darkTheme: Boolean = true,
    val ttsEnabled: Boolean = true,
    val responseLanguageTag: String = "en-US",
    val modelId: String = "gemini-3.5-flash-lite"
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "mobiagent_prefs")

/** Non-secret user preferences stored in Jetpack DataStore (docs/09). */
class PreferencesStore(private val context: Context) {
    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val LANGUAGE_TAG = stringPreferencesKey("response_language_tag")
        val MODEL_ID = stringPreferencesKey("gemini_model_id")
    }

    val prefs: Flow<UserPrefs> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { p ->
            UserPrefs(
                darkTheme = p[Keys.DARK_THEME] ?: true,
                ttsEnabled = p[Keys.TTS_ENABLED] ?: true,
                responseLanguageTag = p[Keys.LANGUAGE_TAG] ?: "en-US",
                modelId = p[Keys.MODEL_ID] ?: "gemini-3.5-flash-lite"
            )
        }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setTtsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TTS_ENABLED] = enabled }
    }

    suspend fun setLanguageTag(tag: String) {
        context.dataStore.edit { it[Keys.LANGUAGE_TAG] = tag }
    }

    suspend fun setModelId(modelId: String) {
        val normalized = modelId.trim().ifBlank { "gemini-3.5-flash-lite" }
        context.dataStore.edit { it[Keys.MODEL_ID] = normalized }
    }

    suspend fun clear() {
        context.dataStore.edit { it.clear() }
    }
}

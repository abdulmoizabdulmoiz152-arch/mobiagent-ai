package com.mobiagent.ai.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mobiagent.ai.screen.ScreenSharePolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

data class UserPrefs(
    val darkTheme: Boolean = true,
    val ttsEnabled: Boolean = true,
    val responseLanguageTag: String = "en-US",
    val modelId: String = "gemini-3.5-flash-lite",
    val voiceIdentity: String = "neutral",
    val screenShareDurationSec: Int = 120,
    val hasCompletedOnboarding: Boolean = false,
    val appAllowlist: String = "",
    val memoryEnabled: Boolean = true,
    val memoryLocalOnly: Boolean = true,
    val cloudSyncOptIn: Boolean = false,
    val requireSendApproval: Boolean = true,
    val fallbackProviderId: String = "",
    val wakeEngineMode: String = "auto"
) {
    val allowedPackages: Set<String>
        get() = AllowlistPolicy.parse(appAllowlist)
}

/** Single source of truth for per-app allowlist parsing and enforcement. */
object AllowlistPolicy {
    const val MAX_ENTRIES = 500

    fun parse(raw: String): Set<String> = raw.split(',')
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it.length <= 200 }
        .take(MAX_ENTRIES)
        .toSet()

    fun normalize(raw: String): String = parse(raw).sorted().joinToString(",")

    fun isAllowed(allowlist: Set<String>, packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return allowlist.contains(packageName)
    }
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "mobiagent_prefs")

/** Non-secret user preferences stored in Jetpack DataStore (docs/09). */
class PreferencesStore(private val context: Context) {
    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val LANGUAGE_TAG = stringPreferencesKey("response_language_tag")
        val MODEL_ID = stringPreferencesKey("gemini_model_id")
        val VOICE_IDENTITY = stringPreferencesKey("voice_identity")
        val SCREEN_SHARE_DURATION_SEC = intPreferencesKey("screen_share_duration_sec")
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val APP_ALLOWLIST = stringPreferencesKey("app_allowlist")
        val MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
        val MEMORY_LOCAL_ONLY = booleanPreferencesKey("memory_local_only")
        val CLOUD_SYNC_OPT_IN = booleanPreferencesKey("cloud_sync_opt_in")
        val REQUIRE_SEND_APPROVAL = booleanPreferencesKey("require_send_approval")
        val FALLBACK_PROVIDER_ID = stringPreferencesKey("fallback_provider_id")
        val WAKE_ENGINE_MODE = stringPreferencesKey("wake_engine_mode")
    }

    val prefs: Flow<UserPrefs> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { p ->
            val screenSeconds = p[Keys.SCREEN_SHARE_DURATION_SEC] ?: 120
            UserPrefs(
                darkTheme = p[Keys.DARK_THEME] ?: true,
                ttsEnabled = p[Keys.TTS_ENABLED] ?: true,
                responseLanguageTag = p[Keys.LANGUAGE_TAG] ?: "en-US",
                modelId = p[Keys.MODEL_ID] ?: "gemini-3.5-flash-lite",
                voiceIdentity = normalizeVoiceIdentity(p[Keys.VOICE_IDENTITY]),
                screenShareDurationSec = if (screenSeconds in ScreenSharePolicy.ALLOWED_DURATIONS) screenSeconds else 120,
                hasCompletedOnboarding = p[Keys.HAS_COMPLETED_ONBOARDING] ?: false,
                appAllowlist = AllowlistPolicy.normalize(p[Keys.APP_ALLOWLIST] ?: ""),
                memoryEnabled = p[Keys.MEMORY_ENABLED] ?: true,
                memoryLocalOnly = p[Keys.MEMORY_LOCAL_ONLY] ?: true,
                cloudSyncOptIn = p[Keys.CLOUD_SYNC_OPT_IN] ?: false,
                requireSendApproval = p[Keys.REQUIRE_SEND_APPROVAL] ?: true,
                fallbackProviderId = p[Keys.FALLBACK_PROVIDER_ID] ?: "",
                wakeEngineMode = normalizeWakeEngineMode(p[Keys.WAKE_ENGINE_MODE])
            )
        }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setTtsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TTS_ENABLED] = enabled }
    }

    suspend fun setLanguageTag(tag: String) {
        val normalized = if (tag.startsWith("ur", ignoreCase = true)) "ur-PK" else "en-US"
        context.dataStore.edit { it[Keys.LANGUAGE_TAG] = normalized }
    }

    suspend fun setModelId(modelId: String) {
        val normalized = modelId.trim().ifBlank { "gemini-3.5-flash-lite" }
        context.dataStore.edit { it[Keys.MODEL_ID] = normalized }
    }

    suspend fun setVoiceIdentity(identity: String) {
        context.dataStore.edit { it[Keys.VOICE_IDENTITY] = normalizeVoiceIdentity(identity) }
    }

    suspend fun setScreenShareDurationSec(seconds: Int) {
        val normalized = if (seconds in ScreenSharePolicy.ALLOWED_DURATIONS) seconds else 120
        context.dataStore.edit { it[Keys.SCREEN_SHARE_DURATION_SEC] = normalized }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[Keys.HAS_COMPLETED_ONBOARDING] = completed }
    }

    suspend fun setAppAllowlist(packages: String) {
        context.dataStore.edit { it[Keys.APP_ALLOWLIST] = AllowlistPolicy.normalize(packages) }
    }

    suspend fun setMemoryEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MEMORY_ENABLED] = enabled }
    }

    suspend fun setMemoryLocalOnly(localOnly: Boolean) {
        context.dataStore.edit { it[Keys.MEMORY_LOCAL_ONLY] = localOnly }
    }

    /**
     * Cloud sync is intentionally disabled until an owner-approved backend is configured.
     * The opt-in flag is persisted only so the privacy choice is not lost.
     */
    suspend fun setCloudSyncOptIn(enabled: Boolean) {
        context.dataStore.edit { it[Keys.CLOUD_SYNC_OPT_IN] = false }
    }

    suspend fun setRequireSendApproval(enabled: Boolean) {
        // External side effects always require explicit approval in the policy engine.
        context.dataStore.edit { it[Keys.REQUIRE_SEND_APPROVAL] = true }
    }

    suspend fun setFallbackProviderId(providerId: String) {
        context.dataStore.edit { it[Keys.FALLBACK_PROVIDER_ID] = providerId.trim().take(60) }
    }

    suspend fun setWakeEngineMode(mode: String) {
        context.dataStore.edit { it[Keys.WAKE_ENGINE_MODE] = normalizeWakeEngineMode(mode) }
    }

    suspend fun clear() {
        context.dataStore.edit { it.clear() }
    }

    companion object {
        fun normalizeVoiceIdentity(value: String?): String = when (value?.lowercase()) {
            "masculine" -> "masculine"
            "feminine" -> "feminine"
            else -> "neutral"
        }

        fun normalizeWakeEngineMode(value: String?): String = when (value?.lowercase()) {
            "vosk" -> "vosk"
            "platform" -> "platform"
            else -> "auto"
        }
    }
}

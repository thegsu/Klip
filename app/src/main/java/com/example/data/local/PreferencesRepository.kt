package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.DownloadMode
import com.example.model.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.klipDataStore: DataStore<Preferences> by preferencesDataStore(name = "klip_prefs")

class PreferencesRepository(private val context: Context) {

    val preferencesFlow: Flow<UserPreferences> = context.klipDataStore.data.map { prefs ->
        UserPreferences(
            defaultMode = DownloadMode.fromKey(prefs[KEY_DEFAULT_MODE]),
            defaultVideoQuality = prefs[KEY_DEFAULT_VIDEO_QUALITY] ?: "720",
            defaultAudioQuality = prefs[KEY_DEFAULT_AUDIO_QUALITY] ?: "192",
            customServerUrl = prefs[KEY_CUSTOM_SERVER_URL].orEmpty()
        )
    }

    suspend fun savePreferences(
        defaultMode: DownloadMode,
        defaultVideoQuality: String,
        defaultAudioQuality: String,
        customServerUrl: String
    ) {
        context.klipDataStore.edit { prefs ->
            prefs[KEY_DEFAULT_MODE] = defaultMode.storageKey
            prefs[KEY_DEFAULT_VIDEO_QUALITY] = defaultVideoQuality
            prefs[KEY_DEFAULT_AUDIO_QUALITY] = defaultAudioQuality
            prefs[KEY_CUSTOM_SERVER_URL] = customServerUrl
        }
    }

    companion object {
        private val KEY_DEFAULT_MODE = stringPreferencesKey("default_mode")
        private val KEY_DEFAULT_VIDEO_QUALITY = stringPreferencesKey("default_video_quality")
        private val KEY_DEFAULT_AUDIO_QUALITY = stringPreferencesKey("default_audio_quality")
        private val KEY_CUSTOM_SERVER_URL = stringPreferencesKey("custom_server_url")
    }
}

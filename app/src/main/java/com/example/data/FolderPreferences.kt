package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.DownloadHistoryItem
import com.example.model.RepeatModeState
import com.example.model.SortOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.sonaDataStore: DataStore<Preferences> by preferencesDataStore(name = "sona_prefs")

data class SavedPlayerPrefs(
    val folderTreeUri: String? = null,
    val folderDisplayPath: String = AudioLibraryScanner.DEFAULT_FOLDER_PATH,
    val sortOrder: SortOrder = SortOrder.RECENT,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeState = RepeatModeState.OFF,
    val customServerUrl: String = "",
    val downloadHistory: List<DownloadHistoryItem> = emptyList()
)

class FolderPreferences(private val context: Context) {

    private object Keys {
        val FOLDER_TREE_URI = stringPreferencesKey("folder_tree_uri")
        val FOLDER_DISPLAY_PATH = stringPreferencesKey("folder_display_path")
        val SORT_ORDER = stringPreferencesKey("sort_order")
        val SHUFFLE_ENABLED = booleanPreferencesKey("shuffle_enabled")
        val REPEAT_MODE = stringPreferencesKey("repeat_mode")
        val CUSTOM_SERVER_URL = stringPreferencesKey("custom_server_url")
        val DOWNLOAD_HISTORY = stringPreferencesKey("download_history_json")
    }

    val prefsFlow: Flow<SavedPlayerPrefs> = context.sonaDataStore.data.map { prefs ->
        val sortName = prefs[Keys.SORT_ORDER]
        val repeatName = prefs[Keys.REPEAT_MODE]
        SavedPlayerPrefs(
            folderTreeUri = prefs[Keys.FOLDER_TREE_URI],
            folderDisplayPath = prefs[Keys.FOLDER_DISPLAY_PATH]
                ?.takeIf { it.isNotBlank() }
                ?: AudioLibraryScanner.DEFAULT_FOLDER_PATH,
            sortOrder = SortOrder.entries.firstOrNull { it.name == sortName } ?: SortOrder.RECENT,
            shuffleEnabled = prefs[Keys.SHUFFLE_ENABLED] ?: false,
            repeatMode = RepeatModeState.entries.firstOrNull { it.name == repeatName }
                ?: RepeatModeState.OFF,
            customServerUrl = prefs[Keys.CUSTOM_SERVER_URL].orEmpty(),
            downloadHistory = decodeHistory(prefs[Keys.DOWNLOAD_HISTORY])
        )
    }

    suspend fun setCustomFolder(treeUri: String, displayPath: String) {
        context.sonaDataStore.edit { prefs ->
            prefs[Keys.FOLDER_TREE_URI] = treeUri
            prefs[Keys.FOLDER_DISPLAY_PATH] = displayPath.ifBlank {
                AudioLibraryScanner.DEFAULT_FOLDER_PATH
            }
        }
    }

    suspend fun resetToDefaultFolder() {
        context.sonaDataStore.edit { prefs ->
            prefs.remove(Keys.FOLDER_TREE_URI)
            prefs[Keys.FOLDER_DISPLAY_PATH] = AudioLibraryScanner.DEFAULT_FOLDER_PATH
        }
    }

    suspend fun setSortOrder(sortOrder: SortOrder) {
        context.sonaDataStore.edit { prefs ->
            prefs[Keys.SORT_ORDER] = sortOrder.name
        }
    }

    suspend fun setShuffleEnabled(enabled: Boolean) {
        context.sonaDataStore.edit { prefs ->
            prefs[Keys.SHUFFLE_ENABLED] = enabled
        }
    }

    suspend fun setRepeatMode(mode: RepeatModeState) {
        context.sonaDataStore.edit { prefs ->
            prefs[Keys.REPEAT_MODE] = mode.name
        }
    }

    suspend fun setCustomServerUrl(url: String) {
        context.sonaDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_SERVER_URL] = url
        }
    }

    suspend fun saveDownloadHistory(items: List<DownloadHistoryItem>) {
        val capped = items.take(MAX_HISTORY_ITEMS)
        context.sonaDataStore.edit { prefs ->
            prefs[Keys.DOWNLOAD_HISTORY] = encodeHistory(capped)
        }
    }

    companion object {
        private const val MAX_HISTORY_ITEMS = 40

        fun encodeHistory(items: List<DownloadHistoryItem>): String {
            val arr = JSONArray()
            for (item in items) {
                arr.put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("title", item.title)
                        put("artist", item.artist)
                        put("uri", item.uri)
                        item.thumbnailUrl?.let { put("thumbnailUrl", it) }
                        put("bitrateKbps", item.bitrateKbps)
                        put("timestampMs", item.timestampMs)
                    }
                )
            }
            return arr.toString()
        }

        fun decodeHistory(raw: String?): List<DownloadHistoryItem> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id")
                        val uri = obj.optString("uri")
                        if (id.isBlank() || uri.isBlank()) continue
                        add(
                            DownloadHistoryItem(
                                id = id,
                                title = obj.optString("title").ifBlank { "Track" },
                                artist = obj.optString("artist"),
                                uri = uri,
                                thumbnailUrl = obj.optString("thumbnailUrl").takeIf { it.isNotBlank() },
                                bitrateKbps = obj.optInt("bitrateKbps", 192),
                                timestampMs = obj.optLong("timestampMs", 0L)
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

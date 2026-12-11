package local.vkprototype.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

// Only one DataStore may own a file per process, so the screen and the playback service share this delegate.
internal val Context.settingsStore by preferencesDataStore("settings")
internal val themeKey = stringPreferencesKey("theme")
internal val autoDownloadKey = booleanPreferencesKey("auto_download")
internal val equalizerKey = stringPreferencesKey("equalizer")
// The applied VK Mix settings as VK takes them, and their names for the main screen.
internal val mixOptionsKey = stringPreferencesKey("mix_options")
internal val mixLabelKey = stringPreferencesKey("mix_label")

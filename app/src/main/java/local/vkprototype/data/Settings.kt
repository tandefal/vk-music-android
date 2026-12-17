package local.vkprototype.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

// Only one DataStore may own a file per process, so the screen and the playback service share this delegate.
internal val Context.settingsStore by preferencesDataStore("settings")
internal val themeKey = stringPreferencesKey("theme")
// The look of the app: the name of its style and of its accent color.
internal val styleKey = stringPreferencesKey("style")
internal val accentKey = stringPreferencesKey("accent")
// Whether the tabs at the bottom show only their icons.
internal val hideTabLabelsKey = booleanPreferencesKey("hide_tab_labels")
// Whether a new release downloads by itself and waits in a bar at the bottom to be installed.
internal val autoUpdateKey = booleanPreferencesKey("auto_update")
// Whether «Моя музыка» of VK shows the playlists of the account above its tracks.
internal val vkPlaylistsKey = booleanPreferencesKey("vk_playlists")
internal val autoDownloadKey = booleanPreferencesKey("auto_download")
internal val equalizerKey = stringPreferencesKey("equalizer")
// The applied VK Mix settings as VK takes them, and their names for the main screen.
internal val mixOptionsKey = stringPreferencesKey("mix_options")
internal val mixLabelKey = stringPreferencesKey("mix_label")
// The Yandex Music module: whether it is on, which service the tabs show, and the account token, kept only on the device.
internal val yandexEnabledKey = booleanPreferencesKey("yandex_enabled")
internal val yandexSelectedKey = booleanPreferencesKey("yandex_selected")
internal val yandexTokenKey = stringPreferencesKey("yandex_token")

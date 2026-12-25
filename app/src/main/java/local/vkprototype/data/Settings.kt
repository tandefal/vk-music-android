package local.vkprototype.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import local.vkprototype.modules.MusicService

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
// The folder new downloads go to, as the system's folder dialog names it; without one they stay in the app's own memory.
internal val saveFolderKey = stringPreferencesKey("save_folder")
internal val equalizerKey = stringPreferencesKey("equalizer")
// Whether the originals of censored tracks play instead of the audio of VK and Yandex Music; on until switched off.
internal val uncensoredKey = booleanPreferencesKey("uncensored")
// The applied VK Mix settings as VK takes them, and their names for the main screen.
internal val mixOptionsKey = stringPreferencesKey("mix_options")
internal val mixLabelKey = stringPreferencesKey("mix_label")
// The service the tabs show. Up to version 0.5.2 there were two, and the choice was a switch.
internal val serviceKey = stringPreferencesKey("service")
private val yandexSelectedKey = booleanPreferencesKey("yandex_selected")
// The Yandex account token, kept only on the device.
internal val yandexTokenKey = stringPreferencesKey("yandex_token")
// What the website of YouTube Music knows the account by; kept only on the device as well.
internal val youtubeCookieKey = stringPreferencesKey("youtube_cookie")

/** Whether the module of [service] is on, such as "yandex_enabled". */
internal fun enabledKey(service: MusicService) = booleanPreferencesKey(service.name.lowercase() + "_enabled")

/** VK and the services whose modules are on. */
internal val Preferences.services: List<MusicService>
    get() = MusicService.entries.filter { it == MusicService.VK || this[enabledKey(it)] == true }

/** The service the tabs show; VK while the module of the chosen one is off. */
internal val Preferences.service: MusicService
    get() = (this[serviceKey] ?: MusicService.YANDEX.name.takeIf { this[yandexSelectedKey] == true })
        .let { chosen -> services.find { it.name == chosen } } ?: MusicService.VK

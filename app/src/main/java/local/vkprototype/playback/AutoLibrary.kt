package local.vkprototype.playback

import android.content.ContentResolver
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import androidx.datastore.preferences.core.Preferences
import androidx.media.MediaBrowserServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import local.vkprototype.data.mixOptionsKey
import local.vkprototype.data.settingsStore
import local.vkprototype.data.yandexEnabledKey
import local.vkprototype.data.yandexSelectedKey
import local.vkprototype.vkweb.ListFailure
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkApiError
import local.vkprototype.vkweb.VkListLoginRequired
import local.vkprototype.vkweb.VkListPage
import local.vkprototype.vkweb.listFailure
import local.vkprototype.ymusic.YandexLoginRequired
import java.io.IOException

internal const val AUTO_ROOT = "root"
private const val VK = "vk"
private const val YANDEX = "yandex"
private const val DOWNLOADS = "downloads"
private const val LIST_STYLE = 1

/**
 * Android Auto's view of the music: a tab for each service and «Загрузки», their lists and a search over both.
 * A list id is the service, the list and its query, such as "vk:CHART:" or "yandex:COLLECTION:owner:kind";
 * a track id puts the track key in front of its list. A list stays for a minute, like on the screen,
 * so going back and forth in the car does not ask VK again.
 */
internal class AutoLibrary(private val service: PlaybackProbeService, private val scope: CoroutineScope) {
    private class Loaded(val page: VkListPage, val at: Long)

    private val lists = mutableMapOf<String, Loaded>()

    fun root(packageName: String, uid: Int, hints: Bundle?): MediaBrowserServiceCompat.BrowserRoot? {
        // System media resumption asks for the last track, which the app does not keep.
        if (hints?.getBoolean(MediaBrowserServiceCompat.BrowserRoot.EXTRA_RECENT) == true) return null
        // shortcut: only preinstalled apps such as Android Auto (built in since Android 10) may browse; its Play copy on Android 8–9 is refused.
        val trusted = uid == Process.myUid() || try {
            service.packageManager.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        return if (!trusted) null else MediaBrowserServiceCompat.BrowserRoot(AUTO_ROOT, Bundle().apply {
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", LIST_STYLE)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", LIST_STYLE)
        })
    }

    fun loadChildren(parentId: String, result: MediaBrowserServiceCompat.Result<List<MediaItem>>) = send(result) {
        when (parentId) {
            AUTO_ROOT -> {
                val services = listOfNotNull(folder(VK, "VK"), folder(YANDEX, "Яндекс").takeIf { preference(yandexEnabledKey) })
                // The service chosen in the app opens first.
                (if (preference(yandexSelectedKey)) services.reversed() else services) + folder(DOWNLOADS, "Загрузки")
            }
            VK -> listOf(playable("$VK:MIX:", "VK Микс"), folder("$VK:COLLECTION:", "Моя музыка"), folder("$VK:CHART:", "Чарт"))
            YANDEX -> listOf(playable("$YANDEX:MIX:", "Моя волна"), folder("$YANDEX:COLLECTION:", "Мне нравится")) +
                service.yandex.awaitPlaylists().map { folder("$YANDEX:COLLECTION:${it.id}", it.title, it.cover) } +
                folder("$YANDEX:CHART:", "Чарт")
            DOWNLOADS -> service.downloads().map { track ->
                item(autoTrackId(track.key, DOWNLOADS), track.title, track.artist, MediaItem.FLAG_PLAYABLE,
                    cover("download", track.cover?.parentFile?.name))
            }
            else -> list(parentId).rows.map { track(it, parentId) }
        }
    }

    /** Both services in one list under their names; a service that fails is left out unless both do. */
    fun search(query: String, result: MediaBrowserServiceCompat.Result<List<MediaItem>>) = send(result) {
        var failure: Exception? = null
        val found = searchLists(query).flatMap { id ->
            val rows = try {
                list(id).rows
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = failure ?: error
                emptyList()
            }
            rows.map { track(it, id, group = if (id.startsWith(YANDEX)) "Яндекс Музыка" else "VK") }
        }
        if (found.isEmpty()) failure?.let { throw it }
        found
    }

    fun play(mediaId: String) = perform { start(mediaId) }

    /** A voice request plays the first track found, in the service chosen in the app first; an empty one starts its mix. */
    fun playFromSearch(query: String) = perform {
        if (query.isBlank()) {
            start(if (preference(yandexSelectedKey) && preference(yandexEnabledKey)) "$YANDEX:MIX:" else "$VK:MIX:")
            return@perform
        }
        val found = searchLists(query).firstNotNullOfOrNull { id ->
            try {
                list(id).rows.firstOrNull()?.let { autoTrackId(it.key, id) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        }
        if (found != null) start(found) else service.reportError("Ничего не найдено")
    }

    private suspend fun start(mediaId: String) {
        val (key, id) = splitAutoTrackId(mediaId)
        if (id == DOWNLOADS) {
            service.downloads().firstOrNull { it.key == key }?.let(service::playOffline)
            return
        }
        val (name, source, query) = parseAutoList(id) ?: return
        if (name == YANDEX && !preference(yandexEnabledKey)) return
        if (source == MusicSource.MIX) {
            if (name == YANDEX) service.playMix("", yandexWave = true)
            else {
                service.vkSession()
                // VK Mix plays with the settings last chosen in the app.
                service.playMix(service.settingsStore.data.first()[mixOptionsKey].orEmpty())
            }
            return
        }
        // The queue is the list the car showed, even if it has been on screen for more than a minute.
        val page = lists[id]?.page ?: list(id)
        service.playOnline(source, query, page.rows.firstOrNull { it.key == key } ?: return, page)
    }

    /** The first page of a list; the queue loads the later ones as it plays on. */
    private suspend fun list(id: String): VkListPage {
        lists[id]?.takeIf { SystemClock.elapsedRealtime() - it.at < 60_000 }?.let { return it.page }
        val (name, source, query) = parseAutoList(id) ?: throw IOException("Unknown Android Auto list")
        val page = if (name == YANDEX) {
            if (!preference(yandexEnabledKey)) throw IOException("The Yandex module is off")
            service.yandex.loadQueuePage(MusicListKey(source, query), null)
        } else service.vkSession().loadQueuePage(MusicListKey.of(source, query), null)
        val now = SystemClock.elapsedRealtime()
        lists.values.removeAll { now - it.at >= 60_000 }
        lists[id] = Loaded(page, now)
        return page
    }

    private suspend fun searchLists(query: String): List<String> {
        val ids = listOfNotNull("$VK:SEARCH:$query", "$YANDEX:SEARCH:$query".takeIf { preference(yandexEnabledKey) })
        return if (preference(yandexSelectedKey)) ids.reversed() else ids
    }

    private suspend fun preference(key: Preferences.Key<Boolean>) = service.settingsStore.data.first()[key] == true

    private fun perform(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                service.reportError(failure(error).title)
            }
        }
    }

    private fun send(result: MediaBrowserServiceCompat.Result<List<MediaItem>>, items: suspend () -> List<MediaItem>) {
        result.detach()
        scope.launch {
            result.sendResult(try {
                items()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val (title, hint) = failure(error)
                // The car has no other place for the reason, so it shows as a row that does nothing.
                listOf(item("error", title, hint, 0))
            })
        }
    }

    private fun failure(error: Exception): ListFailure = when (error) {
        is VkListLoginRequired -> ListFailure("Войдите в VK", "Откройте MusicHub на телефоне")
        is YandexLoginRequired -> ListFailure("Войдите в Яндекс Музыку", "Откройте MusicHub на телефоне")
        is VkApiError -> listFailure(error)
        else -> ListFailure("Не удалось загрузить", "Проверьте подключение к интернету")
    }

    private fun folder(id: String, title: String, cover: String? = null) =
        item(id, title, null, MediaItem.FLAG_BROWSABLE, cover("url", cover))

    private fun playable(id: String, title: String) = item(id, title, null, MediaItem.FLAG_PLAYABLE)

    private fun track(row: MusicRow, list: String, group: String? = null) =
        item(autoTrackId(row.key, list), row.title, row.artist, MediaItem.FLAG_PLAYABLE, cover("url", row.cover), group)

    private fun item(id: String, title: String, subtitle: String?, flags: Int, cover: Uri? = null, group: String? = null) =
        MediaItem(MediaDescriptionCompat.Builder().setMediaId(id).setTitle(title).setSubtitle(subtitle).setIconUri(cover)
            .setExtras(group?.let { Bundle().apply { putString("android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT", it) } })
            .build(), flags)

    /** Android Auto shows only content: pictures in its lists, so web and saved covers go through [CoverProvider]. */
    private fun cover(parameter: String, value: String?): Uri? = value?.let {
        Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(service.packageName + ".covers")
            .appendQueryParameter(parameter, it).build()
    }
}

internal fun autoTrackId(key: String, list: String) = "$key|$list"

/** The track key and its list id; a track key never holds '|', while a search text in the list id may. */
internal fun splitAutoTrackId(id: String): Pair<String, String> = id.substringBefore('|', "") to id.substringAfter('|')

/** The service, list and query of a list id, or null for an id the app did not make. */
internal fun parseAutoList(id: String): Triple<String, MusicSource, String>? {
    val parts = id.split(':', limit = 3)
    if (parts.size != 3 || parts[0] != VK && parts[0] != YANDEX) return null
    val source = MusicSource.entries.find { it.name == parts[1] } ?: return null
    return Triple(parts[0], source, parts[2])
}

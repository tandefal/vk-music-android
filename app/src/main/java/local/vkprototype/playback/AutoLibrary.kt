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
import androidx.media.MediaBrowserServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import local.vkprototype.R
import local.vkprototype.data.mixOptionsKey
import local.vkprototype.data.service
import local.vkprototype.data.services
import local.vkprototype.data.settingsStore
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.ServiceLoginRequired
import local.vkprototype.modules.ServiceRefusal
import local.vkprototype.modules.service
import local.vkprototype.ui.tracksCount
import local.vkprototype.vkweb.ListFailure
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkApiError
import local.vkprototype.vkweb.VkCursor
import local.vkprototype.vkweb.VkListPage
import local.vkprototype.vkweb.listFailure
import java.io.IOException

internal const val AUTO_ROOT = "root"
private const val DOWNLOADS = "downloads"
private const val LIST_STYLE = 1
/** The rows of one folder: a longer answer may not fit into the half a megabyte Android passes to the car at once. */
private const val CAR_ROWS = 200

/** The service in the ids of its lists, such as "vk". */
private val MusicService.id: String get() = name.lowercase()

/**
 * Android Auto's view of the music: a tab for each service and «Загрузки», their lists and a search over all of them.
 * A list id is the service, the list and its query, such as "vk:CHART:" or "yandex:COLLECTION:owner:kind";
 * a track id puts the track key in front of its list. A list stays for a minute, like on the screen,
 * so going back and forth in the car does not ask VK again. The car does not load more as a list scrolls,
 * so a long list goes on in the folder «Показать ещё» at its end.
 */
internal class AutoLibrary(private val service: PlaybackProbeService, private val scope: CoroutineScope) {
    private class Loaded(val page: VkListPage, val at: Long)

    private val lists = mutableMapOf<String, Loaded>()

    fun root(packageName: String, uid: Int, hints: Bundle?): MediaBrowserServiceCompat.BrowserRoot? {
        // System media resumption would also put the last track into the phone's quick settings; only the car shows it.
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
        val (from, id) = splitAutoMoreId(parentId)
        when (id) {
            // Cars show no more than four tabs, so another service would need a tab shared with others.
            AUTO_ROOT -> services().map { folder(it.id, it.tab) } + folder(DOWNLOADS, "Загрузки")
            DOWNLOADS -> part(id, from, service.downloads()) { track ->
                item(autoTrackId(track.key, DOWNLOADS), track.title, track.artist, MediaItem.FLAG_PLAYABLE,
                    cover("download", track.cover?.parentFile?.name))
            }
            else -> services().find { it.id == id }?.let { tab(it) } ?: if (parseAutoList(id) == null) {
                // Android Auto opens a row it cannot play as a folder, so a row that only tells something opens an empty one.
                emptyList()
            } else {
                val page = list(id, from)
                part(id, from, page.rows, more = page.nextPage != null) { track(it, id) }
            }
        }
    }

    /** The services that are on; the one chosen in the app goes first. */
    private suspend fun services(): List<MusicService> =
        service.settingsStore.data.first().let { listOf(it.service) + (it.services - it.service) }

    private suspend fun tab(from: MusicService): List<MediaItem> {
        val module = service.module(from)
        val mix = playable("${from.id}:MIX:", from.mix)
        val chart = folder("${from.id}:CHART:", "Чарт")
        if (module == null) return listOf(mix, folder("${from.id}:COLLECTION:", "Моя музыка"), chart)
        val playlists = try {
            module.awaitPlaylists().map { folder("${from.id}:COLLECTION:${it.id}", it.title, it.cover) }
        } catch (error: IOException) {
            // The mix and the chart of a service that is open to guests play without the account.
            if (module.needsSignIn(MusicSource.CHART)) throw error
            emptyList()
        }
        return listOfNotNull(mix, folder("${from.id}:COLLECTION:", "Мне нравится").takeIf { module.signedIn }) + playlists + chart
    }

    /** The rows a folder shows of a list from row [from] on, with a folder for the ones after them. */
    private fun <T> part(id: String, from: Int, all: List<T>, more: Boolean = false, row: (T) -> MediaItem): List<MediaItem> {
        val next = minOf(from + CAR_ROWS, all.size)
        return all.drop(from).take(CAR_ROWS).map(row) +
            listOfNotNull(folder(autoMoreId(next, id), "Показать ещё").takeIf { next < all.size || more })
    }

    /** A folder of found tracks for each service; a service that found nothing or failed says so in its row. */
    fun search(query: String, result: MediaBrowserServiceCompat.Result<List<MediaItem>>) = send(result) {
        coroutineScope {
            // All at once: a service that is blocked here answers only with a timeout, and the car would wait for each in turn.
            services().map { from -> async { found(from, query) } }.awaitAll()
        }
    }

    private suspend fun found(from: MusicService, query: String): MediaItem {
        val id = searchList(from, query)
        return try {
            val found = list(id).rows.size
            if (found == 0) item(id, from.title, "Ничего не найдено", 0)
            else item(id, from.title, tracksCount(found), MediaItem.FLAG_BROWSABLE)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            item(id, from.title, failure(error).title, 0)
        }
    }

    fun play(mediaId: String) = perform { start(mediaId) }


    /** A voice request plays the first track found, in the service chosen in the app first; an empty one starts its mix. */
    fun playFromSearch(query: String) = perform {
        if (query.isBlank()) {
            start("${services().first().id}:MIX:")
            return@perform
        }
        val found = services().firstNotNullOfOrNull { from ->
            val id = searchList(from, query)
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
        val (from, source, query) = parseAutoList(id) ?: return
        if (from !in services()) return
        if (source == MusicSource.MIX) {
            if (from == MusicService.VK) {
                service.vkSession()
                // VK Mix plays with the settings last chosen in the app.
                service.playMix(from, service.settingsStore.data.first()[mixOptionsKey].orEmpty())
            } else service.playMix(from)
            return
        }
        // The queue is the list the car showed, even if it has been on screen for more than a minute.
        val page = lists[id]?.page ?: list(id)
        service.playOnline(source, query, page.rows.firstOrNull { it.key == key } ?: return, page)
    }

    /**
     * The pages of a list from its start until they reach past row [from]; the queue loads the later ones as it plays on.
     * A folder further down goes on with the pages already loaded, however old: the car still shows them.
     */
    private suspend fun list(id: String, from: Int = 0): VkListPage {
        var page = lists[id]?.takeIf { from > 0 || SystemClock.elapsedRealtime() - it.at < 60_000 }?.page
        while (page == null || page.rows.size <= from && page.nextPage != null) {
            val more = load(id, page?.nextPage)
            page = VkListPage((page?.rows.orEmpty() + more.rows).distinctBy { it.key }, more.nextPage)
            val now = SystemClock.elapsedRealtime()
            lists.values.removeAll { now - it.at >= 3_600_000 }
            lists[id] = Loaded(page, now)
        }
        return page
    }

    private suspend fun load(id: String, cursor: VkCursor?): VkListPage {
        val (from, source, query) = parseAutoList(id) ?: throw IOException("Unknown Android Auto list")
        if (from !in services()) throw IOException("The ${from.title} module is off")
        service.module(from)?.let { return it.loadQueuePage(MusicListKey(source, query), cursor) }
        val vk = service.vkSession()
        val key = MusicListKey.of(source, query)
        if (source != MusicSource.COLLECTION || cursor != null) return vk.loadQueuePage(key, cursor)
        return try {
            vk.loadQueuePage(key, VkCursor(0))
        } catch (_: VkApiError) {
            // The short pages of the phone's screen are the spare way to My Music.
            vk.loadQueuePage(key, null)
        }
    }

    private fun searchList(from: MusicService, query: String) = "${from.id}:SEARCH:$query"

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
                // The car has no other place for the reason, so it shows as a row, which opens an empty folder.
                listOf(item("error", title, hint, 0))
            })
        }
    }

    private fun failure(error: Exception): ListFailure = when (error) {
        is ServiceLoginRequired -> ListFailure(error.message.orEmpty(), "Откройте MusicHub на телефоне")
        is ServiceRefusal -> ListFailure(error.message.orEmpty(), "")
        is VkApiError -> listFailure(error)
        else -> ListFailure("Не удалось загрузить", "Проверьте подключение к интернету")
    }

    private fun folder(id: String, title: String, cover: String? = null) =
        item(id, title, null, MediaItem.FLAG_BROWSABLE, cover("url", cover))

    private fun playable(id: String, title: String) = item(id, title, null, MediaItem.FLAG_PLAYABLE)

    private fun track(row: MusicRow, list: String) =
        item(autoTrackId(row.key, list), row.title, row.artist, MediaItem.FLAG_PLAYABLE, cover("url", row.cover))

    private fun item(id: String, title: String, subtitle: String?, flags: Int, cover: Uri? = null) =
        MediaItem(MediaDescriptionCompat.Builder().setMediaId(id).setTitle(title).setSubtitle(subtitle).setIconUri(cover).build(), flags)

    /** Android Auto shows only content: pictures in its lists, so web and saved covers go through [CoverProvider]. */
    private fun cover(parameter: String, value: String?): Uri? = value?.let {
        Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(service.packageName + ".covers")
            .appendQueryParameter(parameter, it).build()
    }
}

internal fun autoTrackId(key: String, list: String) = "$key|$list"

/** The track key and its list id; a track key never holds '|', while a search text in the list id may. */
internal fun splitAutoTrackId(id: String): Pair<String, String> = id.substringBefore('|', "") to id.substringAfter('|')

/** The id of the folder that goes on with [list] from its row [from]. */
internal fun autoMoreId(from: Int, list: String) = "+$from|$list"

/** The row a folder starts from and its list id; every id but that of «Показать ещё» is a list from its first row. */
internal fun splitAutoMoreId(id: String): Pair<Int, String> =
    if (id.startsWith('+')) (id.drop(1).substringBefore('|').toIntOrNull() ?: 0) to id.substringAfter('|') else 0 to id

/** The service, list and query of a list id, or null for an id the app did not make. */
internal fun parseAutoList(id: String): Triple<MusicService, MusicSource, String>? {
    val parts = id.split(':', limit = 3)
    if (parts.size != 3) return null
    val service = MusicService.entries.find { it.id == parts[0] } ?: return null
    val source = MusicSource.entries.find { it.name == parts[1] } ?: return null
    return Triple(service, source, parts[2])
}

internal const val CAR_LIKE = "local.vkprototype.playback.LIKE"
internal const val CAR_SAVE = "local.vkprototype.playback.SAVE"
internal const val CAR_AUTO_DOWNLOAD = "local.vkprototype.playback.AUTO_DOWNLOAD"

/** A button of the car player next to play and skip; Android Auto shows its name when it moves into the overflow. */
internal data class CarAction(val action: String, val name: String, val icon: Int)

/**
 * The phone player's buttons for the car: a like or My Music and saving the track; a second tap undoes each.
 * [marked] is a like or a VK track in My Music; null, without an account to mark it in, leaves the first button out.
 */
internal fun carActions(row: MusicRow, marked: Boolean?, saved: Boolean) = listOfNotNull(
    when {
        marked == null -> null
        row.service != MusicService.VK -> if (marked) CarAction(CAR_LIKE, "Убрать из «Мне нравится»", R.drawable.ic_action_favorite)
            else CarAction(CAR_LIKE, "Мне нравится", R.drawable.ic_action_favorite_border)
        marked -> CarAction(CAR_LIKE, "Убрать из моей музыки", R.drawable.ic_action_check)
        else -> CarAction(CAR_LIKE, "В мою музыку", R.drawable.ic_action_add)
    },
    if (saved) CarAction(CAR_SAVE, "Удалить с телефона", R.drawable.ic_action_download_done)
    else CarAction(CAR_SAVE, "Скачать", R.drawable.ic_action_download),
)

/** «Скачивать при прослушивании» as a button: the car opens no settings screen of an app that is not from Google Play. */
internal fun autoDownloadAction(on: Boolean) =
    if (on) CarAction(CAR_AUTO_DOWNLOAD, "Выключить скачивание при прослушивании", R.drawable.ic_action_auto_download)
    else CarAction(CAR_AUTO_DOWNLOAD, "Включить скачивание при прослушивании", R.drawable.ic_action_auto_download_off)

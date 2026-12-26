package local.vkprototype.ymusic

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import local.vkprototype.data.yandexTokenKey
import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicModule
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Originals
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.ServiceLoginRequired
import local.vkprototype.modules.removed
import local.vkprototype.modules.serviceId
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSnapshot
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkCursor
import local.vkprototype.vkweb.VkListPage
import local.vkprototype.vkweb.VkStream
import java.io.IOException

private const val PAGE = 100

/**
 * Yandex Music, which opens nothing without an account: a playlist is "owner:kind", and the mix is My Wave. What it has
 * removed comes back from the base of originals: tracks and albums on the page of an artist, in an album and in a search.
 */
internal class YandexMusic(context: Context, scope: CoroutineScope, originals: () -> Originals?) :
    MusicModule<YandexMusicClient>(context, scope, MusicService.YANDEX, yandexTokenKey, { token -> token?.let { YandexMusicClient(it, originals) } }) {
    private var user: YandexAccount? = null
    private val ids = mutableMapOf<MusicListKey, YandexIds>()
    private var waveSession: String? = null
    private var waveQueue = emptyList<String>()

    override fun check(client: YandexMusicClient) {
        client.account()
    }

    override suspend fun readAccount(): List<Playlist> {
        val uid = currentUser().uid
        keepLikes(api { it.likedIds(uid) })
        return api { it.playlists(uid) }
    }

    override suspend fun loadQueuePage(key: MusicListKey, cursor: VkCursor?): VkListPage {
        val offset = cursor?.offset ?: 0
        return when (key.source) {
            MusicSource.MIX -> wavePage(offset)
            MusicSource.CHART -> VkListPage(api { it.chart() })
            MusicSource.SEARCH -> api { it.search(key.query) }
            // Playlists of Yandex Music are its collection with the playlist id.
            MusicSource.COLLECTION, MusicSource.PLAYLIST, MusicSource.ARTIST, MusicSource.ALBUM -> {
                val list = ids[key].takeIf { offset > 0 } ?: readIds(key)
                val rows = api { it.tracks(list.ids.drop(offset).take(PAGE)) }
                VkListPage(rows.mapIndexed { index, row -> row.copy(index = offset + index, cover = list.covers[row.serviceId] ?: row.cover) },
                    VkCursor(offset + PAGE).takeIf { it.offset < list.ids.size }, list.head)
            }
            MusicSource.PERSON, MusicSource.PEOPLE -> throw IOException("Yandex Music has no lists of people here")
        }
    }

    private suspend fun wavePage(offset: Int): VkListPage {
        val wave = try {
            api { it.wave(waveSession.takeIf { offset > 0 }, waveQueue) }
        } catch (error: ServiceLoginRequired) {
            throw error
        } catch (error: IOException) {
            // A wave session that Yandex has dropped is replaced with a new one.
            if (offset == 0) throw error
            api { it.wave(null, emptyList()) }
        }
        waveSession = wave.session
        waveQueue = ((if (offset > 0) waveQueue else emptyList()) + wave.rows.map { it.serviceId }).takeLast(20)
        return VkListPage(wave.rows.mapIndexed { index, row -> row.copy(index = offset + index) },
            VkCursor(offset + wave.rows.size.coerceAtLeast(1)))
    }

    private suspend fun readIds(key: MusicListKey): YandexIds {
        val playlist = key.query.split(':').mapNotNull(String::toLongOrNull).takeIf { it.size == 2 }
        return when {
            key.source == MusicSource.ARTIST -> api { it.artist(key.query) }
            key.source == MusicSource.ALBUM -> api { it.album(key.query) }
            playlist != null -> YandexIds(api { it.playlistIds(playlist[0], playlist[1]) })
            else -> currentUser().uid.let { uid -> YandexIds(api { it.likedIds(uid) }) }.also { keepLikes(it.ids) }
        }.also { ids[key] = it }
    }

    private fun keepLikes(all: List<String>) {
        liked = all.mapTo(mutableSetOf()) { service.prefix + it }
    }

    override suspend fun setLike(row: MusicRow, add: Boolean) {
        val uid = currentUser().uid
        api { it.like(uid, row.serviceId, add) }
    }

    /** The next page is counted in all liked ids, also of the tracks that cannot play and are not listed. */
    override fun likeShift(row: MusicRow, add: Boolean, list: MusicSnapshot?): Int {
        val key = MusicListKey(MusicSource.COLLECTION)
        val all = ids[key]?.ids ?: return 0
        val at = all.indexOf(row.serviceId)
        ids[key] = YandexIds(if (add) listOf(row.serviceId) + (all - row.serviceId) else all - row.serviceId)
        return when {
            add && at < 0 -> 1
            !add && at >= 0 && at < (list?.nextPage?.offset ?: Int.MAX_VALUE) -> -1
            else -> 0
        }
    }

    override fun clearLists() {
        super.clearLists()
        ids.clear()
    }

    override fun reset() {
        super.reset()
        user = null
        waveSession = null
        waveQueue = emptyList()
    }

    /** Yandex serves its own files, so unlike VK the stream has no expected duration (0) to check. */
    override suspend fun stream(row: MusicRow): VkStream =
        VkStream(api { it.audioUrl(row.serviceId) }, 0, YANDEX_USER_AGENT, YANDEX_HOSTS)

    /** Of a removed track only the base has the words, and it has been asked before. */
    override suspend fun lyrics(row: MusicRow): Lyrics? = if (row.removed) null else api { it.lyrics(row.serviceId) }

    private suspend fun currentUser(): YandexAccount = user ?: api { it.account() }.also { checked ->
        user = checked
        account = checked.login.ifEmpty { "Аккаунт Яндекса" } + " · " +
            if (checked.plus) "Плюс активен" else "без Плюса треки не играют"
    }
}

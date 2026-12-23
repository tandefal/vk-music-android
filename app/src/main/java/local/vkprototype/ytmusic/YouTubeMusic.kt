package local.vkprototype.ytmusic

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import local.vkprototype.data.youtubeCookieKey
import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicModule
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.serviceId
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkCursor
import local.vkprototype.vkweb.VkListPage
import local.vkprototype.vkweb.VkStream

/** The id of the playlist YouTube keeps the likes in. */
private const val LIKES = "LL"

/** YouTube. Guests search, listen to the chart and to a mix; an account adds its likes, playlists and a mix of its own. */
internal class YouTubeMusic(context: Context, scope: CoroutineScope) :
    MusicModule<YouTubeMusicClient>(context, scope, MusicService.YOUTUBE, youtubeCookieKey, { cookie -> YouTubeMusicClient(cookie) { uri -> YouTubeTransport.connection(context, uri) } }) {

    override fun needsSignIn(source: MusicSource): Boolean = source == MusicSource.COLLECTION || source == MusicSource.PLAYLIST

    override fun check(client: YouTubeMusicClient) {
        client.account()
    }

    override suspend fun readAccount(): List<Playlist> {
        account = api { it.account() }
        // Replaces the hearts known before, so a like taken back elsewhere goes.
        liked = page(MusicListKey(MusicSource.COLLECTION), null).rows.map { it.key }.toSet()
        return api { it.playlists() }
    }

    // shortcut: the hearts know the likes on the pages read so far; an older like shows an empty heart until its page is opened,
    // and one taken back elsewhere a full one until the next start.
    override val likedCount: Int? get() = null

    override suspend fun loadQueuePage(key: MusicListKey, cursor: VkCursor?): VkListPage {
        val offset = cursor?.offset ?: 0
        var start = if (cursor?.from != null) offset else 0
        var page = page(key, cursor?.from)
        // The queue kept from the last start knows its place only by number, so the list is read again up to there.
        while (key.source != MusicSource.MIX && start + page.rows.size <= offset) {
            val next = page.next ?: break
            start += page.rows.size
            page = page(key, next)
        }
        val first = if (key.source == MusicSource.MIX) offset else start
        val end = first + page.rows.size
        return VkListPage(page.rows.mapIndexed { index, row -> row.copy(index = first + index) },
            // The mix goes on with a new one when YouTube ends it.
            if (page.next != null || key.source == MusicSource.MIX) VkCursor(end, from = page.next) else null)
    }

    private suspend fun page(key: MusicListKey, next: String?): YouTubePage = when (key.source) {
        MusicSource.MIX -> api { it.mix(next) }
        MusicSource.CHART -> api { it.chart() }
        MusicSource.SEARCH -> api { it.search(key.query, next) }
        // Playlists of YouTube are its collection with the playlist id.
        MusicSource.COLLECTION, MusicSource.PLAYLIST -> api { it.playlist(key.query.ifEmpty { LIKES }, next) }.also { page ->
            if (key.query.isEmpty()) liked = liked + page.rows.map { it.key }
        }
    }

    override suspend fun setLike(row: MusicRow, add: Boolean) = api { it.like(row.serviceId, add) }

    override suspend fun stream(row: MusicRow): VkStream = stream(row, null)
    suspend fun stream(row: MusicRow, progress: YouTubeConnectionProgress?): VkStream =
        api { YouTubeTransport.withProgress(progress) { it.stream(row.serviceId) } }

    override suspend fun lyrics(row: MusicRow): Lyrics? = api { it.lyrics(row.serviceId) }
}

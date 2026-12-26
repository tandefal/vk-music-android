package local.vkprototype.vkweb

// A VK playlist is its own list, so taking a track out of My Music never mixes with a playlist; its query is the playlist key.
// The last four open as pages over the tabs. Their query is the id: for an album of VK, or a playlist of a person, the playlist
// key, and for PEOPLE what to look for among all people of VK, or empty for the friends.
internal enum class MusicSource { MIX, COLLECTION, CHART, SEARCH, PLAYLIST, ARTIST, ALBUM, PERSON, PEOPLE }

/** An artist as the service of the track knows it. */
internal data class MusicArtist(val id: String, val name: String)

/** A card that opens another list: an artist, an album, a playlist or a person. Without a [list] there is nothing to open. */
internal data class MusicCard(val list: MusicListKey?, val title: String, val note: String = "", val cover: String? = null)

/** What a list is, and the lists it leads to: a search brings artists, an artist brings albums, a person brings playlists. */
internal data class ListHead(val title: String? = null, val cover: String? = null, val cards: List<MusicCard> = emptyList())

internal data class MusicRow(
    val key: String,
    val index: Int,
    val title: String,
    val artist: String,
    val duration: String,
    val saved: Boolean? = null,
    val cover: String? = null,
    val accessKey: String? = null,
    val trackId: Long? = null,
    // Yandex gives the exact length, which checks the downloaded file; VK gives whole seconds.
    val durationMs: Long? = null,
    // Empty when the service names none, as for a track a user has uploaded.
    val artists: List<MusicArtist> = emptyList(),
)

internal data class OnlinePlayer(
    val title: String,
    val artist: String,
    val position: Float?,
    val buffered: Float?,
    val elapsed: String,
    val remaining: String,
    val canSeek: Boolean,
    val playing: Boolean,
    val expanded: Boolean,
    val cover: String?,
    val shuffle: Boolean?,
    val repeat: Boolean?,
    val durationMs: Long? = null,
    val positionMs: Long? = null,
    // The original of a censored track plays, from the network or from a download.
    val original: Boolean = false,
)

internal data class MusicSnapshot(
    val source: MusicSource?,
    val query: String,
    val rows: List<MusicRow>,
    val player: OnlinePlayer?,
    val nextPage: VkCursor? = null,
    val head: ListHead? = null,
)

internal const val CHART_PATH = "/music/playlist/-147845620_2735_c3c868612654f6a991"

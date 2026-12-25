package local.vkprototype.vkweb

// A VK playlist is its own list, so taking a track out of My Music never mixes with a playlist; its query is the playlist key.
internal enum class MusicSource { MIX, COLLECTION, CHART, SEARCH, PLAYLIST }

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
)

internal const val CHART_PATH = "/music/playlist/-147845620_2735_c3c868612654f6a991"

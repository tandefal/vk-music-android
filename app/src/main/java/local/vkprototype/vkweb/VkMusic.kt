package local.vkprototype.vkweb

import org.json.JSONObject

internal enum class MusicSource { MIX, COLLECTION, CHART, SEARCH }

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
    // Yandex gives the exact length, which checks the downloaded file; VK rows carry it in their audio data instead.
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
)

internal data class MusicSnapshot(
    val source: MusicSource?,
    val query: String,
    val rows: List<MusicRow>,
    val player: OnlinePlayer?,
    val nextPage: VkCursor? = null,
)

internal fun parseMusicSnapshot(json: JSONObject): MusicSnapshot {
    val source = MusicSource.entries.find { it.name == json.optString("source") }
    val tracks = json.optJSONArray("rows")
    val rows = buildList {
        for (index in 0 until (tracks?.length() ?: 0).coerceAtMost(1_000)) {
            val item = tracks?.optJSONObject(index) ?: continue
            val key = item.optString("key")
            val title = item.optString("title").trim()
            if (key.isBlank() || key.length > 200 || title.isBlank()) continue
            add(MusicRow(key, index, title.take(300), item.optString("artist").take(300),
                item.optString("duration").take(20), item.opt("saved") as? Boolean,
                item.optString("cover").takeIf { it.startsWith("https://") && it.length <= 2048 }))
        }
    }
    val player = json.optJSONObject("player")?.let { item ->
        val title = item.optString("title").trim()
        if (title.isEmpty()) return@let null
        fun fraction(key: String) = item.optDouble(key).takeIf { it in 0.0..1.0 }?.toFloat()
        OnlinePlayer(title.take(300), item.optString("artist").take(300), fraction("position"),
            fraction("buffered"), item.optString("elapsed").take(12), item.optString("remaining").take(12),
            item.optBoolean("canSeek"), item.optBoolean("playing"),
            item.optBoolean("expanded"), item.optString("cover").takeIf { it.isNotBlank() && it.length <= 2048 },
            item.opt("shuffle") as? Boolean, item.opt("repeat") as? Boolean,
            item.optLong("durationMs").takeIf { it > 0 }, item.optLong("positionMs", -1).takeIf { it >= 0 })
    }
    return MusicSnapshot(source, json.optString("query").take(160), rows, player)
}

internal const val CHART_PATH = "/music/playlist/-147845620_2735_c3c868612654f6a991"
internal const val MODERN_TRACK_BUTTON = "[data-testid=audiorow-tappable]"
internal val MODERN_TRACK_COMPONENTS = """
    function* modernTrackComponents(el) {
        const name = Object.keys(el).find(key => key.startsWith('__reactFiber'));
        for (let fiber = el[name], depth = 0; fiber && depth < 18; fiber = fiber.return, depth++) {
            yield fiber;
        }
    }
    const modernTrackModel = el => {
        for (const component of modernTrackComponents(el)) {
            const track = component.memoizedProps?.track;
            if (track?.entity) return track;
        }
        return null;
    };
""".trimIndent()

internal const val COLLECTION_ROWS = ".AudioBlock_music_audios .AudioPlaylistRoot > .audio_item[data-id]"

// Field 14 of a row's data-audio JSON holds comma-separated cover URLs.
private const val COVER_OF_AUDIO = """raw => {
    try {
        const track = JSON.parse(raw);
        return typeof track[14] === 'string' ? track[14].split(',').find(value => value.startsWith('https:')) || null : null;
    } catch (_) { return null; }
}"""

internal fun musicScript(body: String): String = """
    (() => {
        if (!['https://m.vk.ru', 'https://m.vk.com'].includes(location.origin) ||
            (location.pathname !== '$CHART_PATH' && !/^\/audio(?:s-?\d+)?\/?$/.test(location.pathname))) return false;
        const params = new URLSearchParams(location.search);
        const query = params.get('q') || '';
        const select = (s) => [...document.querySelectorAll(s)];
        const shown = (el) => !!el && el.getClientRects().length > 0;
        const enabled = (el) => shown(el) && !el.disabled && el.getAttribute('aria-disabled') !== 'true';
        const clean = (el) => (el?.textContent || '').trim().slice(0, 300);
        const chart = select('h1,h2,h3,[role=heading],.AudioPlaylistHeader__title')
            .some(el => clean(el) === 'Россия: Топ-100');
        const searchSelector = '[class*="MusicAudios__musicCell"]';
        const modernChart = location.pathname === '$CHART_PATH' &&
            document.querySelector('[data-testid=MusicPlaylistPage]')?.dataset.id === '$CHART_PATH'.split('/').at(-1);
        const modernCollection = params.get('section') === 'my_audios';
        const modernSearch = !!query && !!document.querySelector('[data-testid=AudioCatalogPageContent]');
        const modernList = modernChart || modernCollection || modernSearch;
        const chartRows = select('.AudioPlaylistRoot > .audio_item[data-id]');
        const source = modernChart || chart && chartRows.length > 0 ? 'CHART' : query ? 'SEARCH' :
            modernCollection || params.get('section') === 'my' ? 'COLLECTION' : null;
        const nodes = modernList ? select('$MODERN_TRACK_BUTTON').map(button => button.parentElement) :
            source === 'CHART' ? chartRows : source === 'COLLECTION' ?
            select('$COLLECTION_ROWS') :
            source === 'SEARCH' ? select(searchSelector) : [];
        $MODERN_TRACK_COMPONENTS
        const trackIds = window.vkAndroidTrackIds ??= new WeakMap();
        const modernTrackId = el => {
            if (trackIds.has(el)) return trackIds.get(el);
            // Modern VK rows omit data-id; the track component has the same owner_track key.
            for (const fiber of modernTrackComponents(el)) {
                if (/^-?\d+_\d+$/.test(fiber.key)) {
                    trackIds.set(el, fiber.key);
                    return fiber.key;
                }
            }
            return '';
        };
        const identify = (el, i) => el.dataset.id || (modernList ? modernTrackId(el) : 'result-' + i);
        const titleOf = el => clean(el.querySelector(modernList ?
            '[data-testid=MusicTrackCell_Info] [class*="vkuiHeadline__"]' : '.ai_title,[class~="vkit-doavFO"]'));
        const artistOf = el => clean(el.querySelector(modernList ?
            '[data-testid=MusicTrackCell_Info] .vkuiFootnote__host' : '.ai_artist,[class~="vkit-y0S8YC"]'));
        const click = (el) => { if (!enabled(el)) return false; el.click(); return true; };
        const searchMembership = window.vkAndroidSearchMembership ??= new WeakMap();
        $body
    })()
""".trimIndent()

internal fun musicSnapshotScript(generation: Int): String = musicScript("""
    if (!window.vkAndroidMusic) return false;
    const coverOfAudio = $COVER_OF_AUDIO;
    const covers = window.vkAndroidCovers ??= new WeakMap();
    const coverOf = el => {
        if (covers.has(el)) return covers.get(el);
        if (el.dataset.audio) {
            const url = coverOfAudio(el.dataset.audio);
            covers.set(el, url);
            return url;
        }
        const thumb = modernList ? modernTrackModel(el)?.entity?.apiAudio?.thumb : null;
        const image = el.querySelector('img');
        const url = thumb?.photo_300 || image?.currentSrc || image?.src || '';
        if (!url.startsWith('https:')) return null;
        covers.set(el, url);
        return url;
    };
    const rows = nodes.slice(0, 1000).map((el, i) =>
        source === 'COLLECTION' && el.classList.contains('ai_deleted') ? null : ({
        key: identify(el, i), title: titleOf(el), artist: artistOf(el), cover: coverOf(el),
        duration: clean(el.querySelector('.ai_dur,[data-testid=MusicTrackCell_Duration]')).slice(0, 20),
        saved: modernList ? modernTrackModel(el)?.like?.isActive :
            source === 'CHART' ? el.classList.contains('ai_added') :
            source === 'SEARCH' ? searchMembership.get(el) : undefined
    }));
    window.vkAndroidMusic.postMessage(JSON.stringify({
        version: 1, generation: $generation, source, query: query.slice(0, 160), rows,
    }));
    return true;
""")

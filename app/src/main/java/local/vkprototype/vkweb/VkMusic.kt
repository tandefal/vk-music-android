package local.vkprototype.vkweb

import org.json.JSONObject

internal enum class MusicSource { COLLECTION, CHART, SEARCH }

internal data class MusicRow(
    val key: String,
    val index: Int,
    val title: String,
    val artist: String,
    val duration: String,
    val saved: Boolean? = null,
    val cover: String? = null,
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
)

internal fun MusicSnapshot.currentRow(): MusicRow? {
    val player = player ?: return null
    return rows.singleOrNull { it.title == player.title && it.artist == player.artist }
}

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

internal const val COLLECTION_ROWS = ".AudioBlock_music_audios .AudioPlaylistRoot > .audio_item[data-id]"

// Field 14 of a row's data-audio JSON holds comma-separated cover URLs.
private const val COVER_OF_AUDIO = """raw => {
    try {
        const track = JSON.parse(raw);
        return typeof track[14] === 'string' ? track[14].split(',').find(value => value.startsWith('https:')) || null : null;
    } catch (_) { return null; }
}"""

internal fun fetchCollectionScript(generation: Int, more: Boolean = false, preview: Boolean = false): String = """
    (async () => {
        if (window.vkAndroidCollectionLoading) return;
        const more = $more;
        const snapshot = {version: 1, generation: $generation, collectionData: true, preview: $preview,
            more, source: 'COLLECTION', rows: []};
        const url = more ? window.vkAndroidCollectionNext : '/audio?section=my';
        if (!url) return;
        window.vkAndroidCollectionLoading = true;
        try {
            const response = await fetch(url, {
                method: 'POST', credentials: 'same-origin', redirect: 'error',
                headers: {'Content-Type': 'application/x-www-form-urlencoded', 'X-Requested-With': 'XMLHttpRequest'},
                body: more ? '_ajax=1' : 'section=my', signal: AbortSignal.timeout(6000)
            });
            if (!response.ok) return;
            const data = await response.json();
            const html = more ? data.data?.[0]?.[0] : data.html;
            if (typeof html !== 'string') return;
            const template = document.createElement('template');
            template.innerHTML = html;
            const text = (node, selector, limit) => (node.querySelector(selector)?.textContent || '').trim().slice(0, limit);
            const coverOfAudio = $COVER_OF_AUDIO;
            const selector = more ? '.audio_item[data-id]' : '$COLLECTION_ROWS';
            const audioRows = window.vkAndroidOfflineRows ??= new Map();
            if (!more && !$preview) audioRows.clear();
            snapshot.rows = Array.from(template.content.querySelectorAll(selector)).slice(0, 1000).map(el => {
                if (el.dataset.audio && audioRows.size < 1000) audioRows.set(el.dataset.id, el.dataset.audio);
                return {key: el.dataset.id, title: text(el, '.ai_title', 300),
                    artist: text(el, '.ai_artist', 300), duration: text(el, '.ai_dur', 20),
                    cover: coverOfAudio(el.dataset.audio)};
            });
            if (more) template.innerHTML = typeof data.data?.[0]?.[1] === 'string' ? data.data[0][1] : '';
            const href = template.content.querySelector('a.AudioSection__showMore--my')?.getAttribute('href');
            const next = href ? new URL(href, location.href) : null;
            if (!$preview) {
                window.vkAndroidCollectionNext = next?.origin === location.origin && /^\/audios\d+$/.test(next.pathname) &&
                    next.searchParams.get('section') === 'my' && next.searchParams.has('start_from') ? next.href : null;
            }
            snapshot.loaded = true;
        } catch (_) {
            snapshot.loaded = false;
        } finally {
            window.vkAndroidCollectionLoading = false;
            window.vkAndroidMusic.postMessage(JSON.stringify(snapshot));
        }
    })()
""".trimIndent()

internal fun musicScript(body: String): String = """
    (() => {
        if (!['https://m.vk.ru', 'https://m.vk.com'].includes(location.origin) ||
            !/^\/audio(?:s-?\d+)?\/?$/.test(location.pathname)) return false;
        const params = new URLSearchParams(location.search);
        const query = params.get('q') || '';
        const select = (s) => [...document.querySelectorAll(s)];
        const shown = (el) => !!el && el.getClientRects().length > 0;
        const enabled = (el) => shown(el) && !el.disabled && el.getAttribute('aria-disabled') !== 'true';
        const clean = (el) => (el?.textContent || '').trim().slice(0, 300);
        const chart = select('h1,h2,h3,[role=heading],.AudioPlaylistHeader__title')
            .some(el => clean(el) === 'Россия: Топ-100');
        const searchSelector = '[class*="MusicAudios__musicCell"]';
        const chartRows = select('.AudioPlaylistRoot > .audio_item[data-id]');
        const source = chart && chartRows.length > 0 ? 'CHART' : query ? 'SEARCH' :
            params.get('section') === 'my' ? 'COLLECTION' : null;
        const nodes = source === 'CHART' ? chartRows : source === 'COLLECTION' ?
            select('$COLLECTION_ROWS') :
            source === 'SEARCH' ? select(searchSelector) : [];
        const identify = (el, i) => el.dataset.id || 'result-' + i;
        const titleOf = (el) => clean(el.querySelector('.ai_title,[class~="vkit-doavFO"]'));
        const artistOf = (el) => clean(el.querySelector('.ai_artist,[class~="vkit-y0S8YC"]'));
        const expanded = (part) => select('.AudioPlayerBottom--expanded .AudioPlayerBottomExpanded__' + part).find(shown);
        const collapsed = (part) => select('.AudioPlayerBottom--collapsed .AudioPlayerBottomCollapsed__' + part).find(shown);
        const click = (el) => { if (!enabled(el)) return false; el.click(); return true; };
        const searchMembership = window.vkAndroidSearchMembership ??= new WeakMap();
        $body
    })()
""".trimIndent()

internal fun musicSnapshotScript(generation: Int): String = musicScript("""
    if (!window.vkAndroidMusic) return false;
    // VK's audio element is not in the DOM; remember it on play() so progress is known while VK's player is collapsed.
    if (!window.vkAndroidMediaHook) {
        window.vkAndroidMediaHook = true;
        const play = HTMLMediaElement.prototype.play;
        HTMLMediaElement.prototype.play = function () {
            window.vkAndroidMedia = this;
            return play.apply(this, arguments);
        };
    }
    const media = window.vkAndroidMedia;
    const mediaDuration = media && Number.isFinite(media.duration) && media.duration > 0 ? media.duration : null;
    const bar = expanded('progressBar');
    const slider = bar?.matches('[role=slider]') ? bar : bar?.querySelector('[role=slider]');
    const fraction = (el) => {
        const value = Number(el?.getAttribute('aria-valuenow'));
        const max = Number(el?.getAttribute('aria-valuemax'));
        return el && max > 0 && value >= 0 && value <= max ? value / max : null;
    };
    const mode = (el) => {
        const pressed = el?.getAttribute('aria-pressed');
        if (!el) return null;
        if (pressed === 'true' || pressed === 'false') return pressed === 'true';
        return [...el.classList].some(c => c.endsWith('--active'));
    };
    const title = clean(expanded('title') || collapsed('title'));
    const artist = clean(expanded('performer') || collapsed('performer'));
    const elapsed = clean(expanded('progressTimeListened'));
    const remaining = clean(expanded('progressTimeRemained'));
    const toSeconds = value => {
        value = value.replace(/^[-?]/, '');
        return /^\d{1,3}(?::[0-5]\d){1,2}$/.test(value) ?
            value.split(':').reduce((total, part) => total * 60 + Number(part), 0) : null;
    };
    const playedSeconds = toSeconds(elapsed);
    const remainingSeconds = toSeconds(remaining);
    const matchingRows = title ? nodes.filter(el => titleOf(el) === title && artistOf(el) === artist) : [];
    let activeTrack;
    try { if (matchingRows.length === 1) activeTrack = JSON.parse(matchingRows[0].dataset.audio); } catch (_) {}
    const knownDuration = playedSeconds !== null && remainingSeconds !== null ? playedSeconds + remainingSeconds :
        Number(activeTrack?.[5]) || mediaDuration;
    const durationMs = knownDuration > 0 ? Math.round(knownDuration * 1000) : null;
    const cover = expanded('photoImage')?.style.backgroundImage.match(/^url\(["']?(https:[^"')]+)["']?\)$/)?.[1] ||
        (typeof activeTrack?.[14] === 'string' ? activeTrack[14].split(',').find(value => value.startsWith('https:')) : null);
    const loaded = expanded('progressLoaded')?.style.width || '';
    const coverOfAudio = $COVER_OF_AUDIO;
    const covers = window.vkAndroidCovers ??= new WeakMap();
    const coverOf = el => {
        if (covers.has(el)) return covers.get(el);
        if (el.dataset.audio) {
            const url = coverOfAudio(el.dataset.audio);
            covers.set(el, url);
            return url;
        }
        const image = el.querySelector('img');
        const url = image?.currentSrc || image?.src || '';
        if (!url.startsWith('https:')) return null;
        covers.set(el, url);
        return url;
    };
    const rows = nodes.slice(0, 1000).map((el, i) =>
        source === 'COLLECTION' && el.classList.contains('ai_deleted') ? null : ({
        key: identify(el, i), title: titleOf(el), artist: artistOf(el), cover: coverOf(el),
        duration: clean(el.querySelector('.ai_dur')).slice(0, 20),
        saved: source === 'CHART' ? el.classList.contains('ai_added') :
            source === 'SEARCH' ? searchMembership.get(el) : undefined
    }));
    window.vkAndroidMusic.postMessage(JSON.stringify({
        version: 1, generation: $generation, source, query: query.slice(0, 160), rows,
        player: title ? {
            title, artist,
            position: fraction(slider) ?? (mediaDuration ? Math.min(1, media.currentTime / mediaDuration) : null),
            buffered: loaded.endsWith('%') ? Number.parseFloat(loaded) / 100 : null,
            elapsed, remaining, durationMs, positionMs: playedSeconds !== null ? playedSeconds * 1000 :
                mediaDuration ? Math.round(Math.min(media.currentTime, mediaDuration) * 1000) : null,
            canSeek: enabled(bar) && !bar.classList.contains('AudioPlayerBottomExpanded__progressBar--disabled'),
            playing: enabled(expanded('pause') || collapsed('pause')),
            expanded: !!expanded('handle'), cover, shuffle: mode(expanded('shuffle')), repeat: mode(expanded('repeat'))
        } : null
    }));
    return true;
""")

import { ask, clock, count, h, icon, menu, picture, setIcon, toast, tool } from './dom.js';
import { isCurrent, play, player, playNext, toggle } from './player.js';
import * as store from './store.js';
import { addToPlaylist, isLiked, keepPlaylists, likeable, removeSaved, save, savedOf, serviceOf, SERVICES, state, toggleLike } from './store.js';

/** The page cannot open YouTube by itself where providers close it, so its pictures come through the core. */
export const reachable = (link) => (link && /^https:\/\/[^/]*(ytimg|ggpht|googleusercontent)\.com\//.test(link) ? link.replace('https://', 'http://cover.localhost/') : link);

/** A saved track has its cover on the disk, which also works without the internet. */
export const coverOf = (track, large) => {
  const online = (large && track.coverLarge) || track.cover;
  return savedOf(track) && (state.settings.offline || !online) ? `http://cover.localhost/saved/${track.key}` : reachable(online);
};

/** A saved original stays one when «Без цензуры» is off. */
export const isOriginal = (track) => track.original && (state.settings.uncensored || !!track.file);
export const badge = (original) => (original ? h('span.badge', { title: 'Играет оригинал из базы F_ckCensor' }, 'без цензуры') : null);
export const mark = (service) => Object.assign(icon(service), { ariaHidden: null, ariaLabel: SERVICES[service].full });
/** A cover with the mark of its service on the corner, for places where the services meet. */
export const art = (cover, track) => h('div.art', cover, track && mark(serviceOf(track)));
/** Bars that dance while the track plays. */
export const beat = () => h('div.beat', h('i'), h('i'), h('i'));

/** The rows, the menus and the players know nothing of the pages, so the shell opens them. */
const open = (name, params) => store.emit('open', [name, params]);
const openArtist = (track, { id, name }) => open('artist', { service: serviceOf(track), source: 'artist', id, title: name });

/** The line of artists, where each one the service knows leads to a page. These are no buttons: a button that does not fit into
 *  its line is cut off as a whole, and a name should be cut like any text. */
export function artists(track) {
  let rest = track.artist;
  const line = [];
  // Tracks saved by older versions have no artists.
  for (const artist of track.artists ?? []) {
    const at = rest.indexOf(artist.name);
    if (at < 0) continue;
    line.push(rest.slice(0, at), h('a.artist', { role: 'link', tabIndex: 0, title: `К исполнителю ${artist.name}`,
      onclick: () => openArtist(track, artist), onkeydown: (event) => event.key === 'Enter' && event.target.click() }, artist.name));
    rest = rest.slice(at + artist.name.length);
  }
  return [...line, rest];
}

/** Rows on the screen redraw what can change in them. */
const rows = new Set();
export const forgetRows = () => rows.clear();
store.on('track state liked saved settings marks', () => rows.forEach((row) => row.refresh()));
store.on('progress', ({ detail }) => rows.forEach((row) => row.key === detail.key && row.refresh()));

function downloadButton(track) {
  const button = tool('download', 'Скачать', (event) => {
    if (savedOf(track)) downloadMenu(event, track);
    else save(track);
  });
  button.refresh = () => {
    const part = state.coming.get(track.key);
    button.classList.toggle('done', !!savedOf(track));
    if (part == null) return setIcon(button, savedOf(track) ? 'saved' : 'download', savedOf(track) ? 'Скачано' : 'Скачать');
    if (button.dataset.icon !== 'ring') {
      button.dataset.icon = 'ring';
      button.replaceChildren(h('span.ring'));
      button.title = button.ariaLabel = 'Скачивается';
    }
    button.firstChild.style.setProperty('--part', part);
  };
  button.refresh();
  return button;
}

const downloadItems = (track) => (savedOf(track) ? [
  { name: 'Показать в папке', icon: 'folder-open', run: () => store.invoke('reveal', { key: savedOf(track).key }).catch(store.complain) },
  { name: 'Удалить с компьютера', icon: 'trash-2', run: async () => {
    if (await ask({ title: 'Удалить файл?', text: `«${track.title}» исчезнет из папки загрузок. В сервисе трек останется.`, action: 'Удалить' })) removeSaved(track);
  } },
] : [{ name: 'Скачать', icon: 'download', run: () => save(track) }]);
const downloadMenu = (event, track) => menu(event, downloadItems(track));

const likeName = (track) => {
  const vk = serviceOf(track) === 'vk';
  return isLiked(track) ? (vk ? 'Убрать из «Моей музыки»' : 'Больше не нравится') : (vk ? 'Добавить в «Мою музыку»' : 'Мне нравится');
};

export function trackMenu(event, track, playlist) {
  const at = { clientX: event.clientX, clientY: event.clientY, target: event.currentTarget, preventDefault() {} };
  menu(event, [
    { name: 'Играть следующим', icon: 'list-end', run: () => playNext(track) },
    { name: 'Добавить в плейлист…', icon: 'list-plus', run: () => menu(at, [
      ...state.playlists.map((known) => ({ name: known.title, icon: 'list-music', run: () => addToPlaylist(known, track) })),
      ...(state.playlists.length ? [null] : []),
      { name: 'Новый плейлист', icon: 'plus', run: () => newPlaylist([track]) },
    ]) },
    playlist && { name: 'Убрать из плейлиста', icon: 'x', run: () => { playlist.tracks = playlist.tracks.filter((known) => known.key !== track.key); keepPlaylists(); } },
    likeable(track) && { name: likeName(track), icon: 'heart', run: () => toggleLike(track) },
    ...(track.artists ?? []).map((artist) => ({ name: `К исполнителю ${artist.name}`, icon: 'circle-user-round', run: () => openArtist(track, artist) })),
    !track.artists?.length && track.artist && { name: `Найти «${track.artist}»`, icon: 'search', run: () => open('search', { query: track.artist, tab: serviceOf(track) }) },
    ...downloadItems(track),
  ].filter(Boolean));
}

export async function newPlaylist(tracks = []) {
  const title = await ask({ title: 'Новый плейлист', value: 'Мой плейлист', action: 'Создать' });
  if (!title) return null;
  const playlist = { id: `my:${Date.now()}`, title, tracks };
  state.playlists.unshift(playlist);
  keepPlaylists();
  if (tracks.length) toast(`Трек добавлен в «${title}»`);
  return playlist;
}

/**
 * `tracks()` is the whole list the row stands in, which becomes the queue. `short` is the row of the search, `numbers` that
 * of a chart, `playlist` a playlist of MusicHub the track can be taken out of.
 */
export function row(track, at, { tracks, from, short, numbers, playlist, services }) {
  const overlay = h('span.state');
  const cover = picture(coverOf(track));
  cover.append(overlay);
  const title = h('span.title', h('span.cut', track.title));
  const heart = !short && likeable(track) && tool('heart', 'Мне нравится', () => toggleLike(track), 'button.ghost.heart');
  const load = !short && downloadButton(track);
  const add = short && likeable(track) && tool('plus', 'Добавить', () => toggleLike(track), 'button.add');
  const about = [numbers && h('span.number', at + 1), art(cover, services && track), h('div.names2', title, h('div.by.cut', artists(track)))];
  const node = h(short ? 'div.row.short' : 'div.row', {
    role: 'row',
    tabIndex: 0,
    onclick: (event) => {
      if (event.target.closest('button, a')) return;
      if (isCurrent(track)) return toggle();
      const all = tracks();
      play(all, Math.max(0, all.findIndex((other) => other.key === track.key)), from);
    },
    onkeydown: (event) => {
      if (event.target === node && event.key === 'Enter') node.click();
    },
    oncontextmenu: (event) => trackMenu(event, track, playlist),
  }, h('div.track', about), short ? [h('span.dimmer', clock(track.duration)), add] : [
    h('span.dimmer.cut', artists(track)), h('span.dimmer.cut', track.album ?? ''), h('span', track.duration ? clock(track.duration) : ''),
    h('div.actions', heart, load,
      tool('ellipsis', 'Ещё', (event) => trackMenu(event, track, playlist)))]);
  node.key = track.key;
  node.refresh = () => {
    const now = isCurrent(track);
    node.classList.toggle('playing', now);
    node.classList.toggle('away', !!state.settings.offline && !savedOf(track));
    if (overlay.dataset.playing !== `${now && player.playing}`) {
      overlay.dataset.playing = now && player.playing;
      overlay.replaceChildren(icon(now && player.playing ? 'pause' : 'play', true), beat());
    }
    const liked = isLiked(track);
    if (heart) {
      heart.classList.toggle('on', liked);
      setIcon(heart, 'heart', likeName(track), liked);
    }
    if (add) {
      add.classList.toggle('on', liked);
      setIcon(add, liked ? 'check' : 'plus', likeName(track));
    }
    load?.refresh?.();
    if (isOriginal(track) !== !!title.querySelector('.badge')) isOriginal(track) ? title.append(badge(true)) : title.lastChild.remove();
  };
  node.refresh();
  rows.add(node);
  return node;
}

/** YouTube may first need a way around the provider, and the wait explains itself after a few seconds. */
export const waiting = (service) => h('div', h('div.spin'), service === 'youtube' && h('div.note.late', 'Ищем путь к YouTube. В первый раз это занимает до минуты'));

/** What stands in place of a list that has nothing to show. */
export function empty(name, title, text, action, run) {
  return h('div.empty', icon(name), h('h2', title), text && h('p', text), action && h('button.main', { type: 'button', onclick: run }, action));
}

/** Why the list shows no tracks: offline, no sign-in or an error. Null while it has them or waits for them. */
export function trouble(list, go) {
  const { full, to } = SERVICES[list.service];
  if (state.settings.offline) return empty('wifi-off', 'Включён офлайн-режим', 'Сейчас играют только скачанные треки.', 'Открыть загрузки', () => go('downloads'));
  if (list.error?.kind === 'closed') return empty('circle-user-round', list.error.message, 'Владелец страницы открыл её не для всех.');
  if (list.error?.kind === 'login') return empty('log-in', `Войдите в ${to}`, 'Вход откроется в отдельном окне на странице сервиса. Пароль MusicHub не видит.', 'Войти', () => store.signIn(list.service));
  if (list.error) return empty('circle-alert', `${full} не отвечает`, list.error.message, 'Повторить', () => list.load());
  return null;
}

/**
 * A table that grows while it is scrolled. `source` is a list of a service or nothing for tracks that are all here, `view`
 * sorts and filters what is known, `grid` shows covers instead of rows, `nothing()` stands in place of an empty table. On the
 * way `back` the list stays as it was left.
 */
export function table({ source, view = (tracks) => tracks, all, page, go, listen, nothing, grid, back, ...options }) {
  const tracks = () => view(source ? source.tracks : all());
  const body = h(grid ? 'div.grid' : 'div', { role: 'rowgroup' });
  const foot = h('div');
  const names = !grid && !options.short && h('div.names', { role: 'row' },
    h('span', { style: options.numbers ? 'padding-left:40px' : '' }, 'Трек'), h('span', 'Исполнитель'), h('span', 'Альбом'), h('span', 'Длительность'));
  const host = h('div.table', { role: 'table' }, names, body, foot);
  const make = grid ? card : row;
  const wrap = h('div', host);
  let drawn = [];
  const grow = () => {
    const known = tracks();
    if (drawn.length < known.length) {
      const next = known.slice(drawn.length, drawn.length + 100);
      body.append(...next.map((track, at) => make(track, drawn.length + at, { ...options, tracks })));
      drawn = known.slice(0, drawn.length + next.length);
      watch();
    } else if (source && !source.error) source.load(true);
  };
  const draw = () => {
    const known = tracks();
    // A reload of the same list leaves the rows and the place on the screen alone.
    if (drawn.length > known.length || drawn.some((track, at) => track.key !== known[at].key)) {
      drawn = [];
      body.replaceChildren();
    }
    if (!drawn.length || drawn.length < 60) grow();
    const problem = source && !source.tracks.length ? trouble(source, go) : null;
    const blank = !problem && !known.length && !source?.loading && source?.next == null;
    if (problem || blank) return wrap.replaceChildren(problem ?? nothing());
    if (host.parentNode !== wrap) wrap.replaceChildren(host);
    foot.replaceChildren(...(source?.error ? [h('div.note', source.error.message, h('button.quiet', { type: 'button', onclick: () => source.load(true) }, 'Повторить'))]
      : source?.loading || (!known.length && source?.next != null) ? [waiting(source?.service)] : []));
    watch();
  };
  const observer = new IntersectionObserver((entries) => entries.at(-1).isIntersecting && grow(), { root: page, rootMargin: '900px' });
  // The observer tells only about changes, and the end of a short list stays in sight; asked anew, it answers again.
  const watch = () => {
    observer.unobserve(foot);
    observer.observe(foot);
  };
  if (source) listen('list', ({ detail }) => detail === source && draw());
  listen('settings playlists', draw);
  if (source && !source.fresh && !(back && source.tracks.length) && !state.settings.offline) source.load();
  draw();
  return Object.assign(wrap, { draw });
}

/** A square with a cover: a track, or a playlist with `count`. */
export function card(track, at, { tracks, from }) {
  const cover = picture(coverOf(track, true));
  const button = h('span.play');
  cover.append(button);
  const mark = badge(true);
  const start = () => {
    if (isCurrent(track)) return toggle();
    const all = tracks();
    play(all, Math.max(0, all.findIndex((other) => other.key === track.key)), from);
  };
  const node = h('div.card', { title: `${track.title} — ${track.artist}`, oncontextmenu: (event) => trackMenu(event, track) },
    h('button', { type: 'button', onclick: start }, cover, h('div.name.cut', track.title)), h('div.by.cut', artists(track)));
  node.key = track.key;
  node.refresh = () => {
    const now = isCurrent(track) && player.playing;
    node.classList.toggle('playing', isCurrent(track));
    // The name has little room here, so the badge lies on the cover.
    if (isOriginal(track) !== !!mark.parentNode) isOriginal(track) ? cover.append(mark) : mark.remove();
    if (button.dataset.playing === `${now}`) return;
    button.dataset.playing = now;
    button.replaceChildren(icon(now ? 'pause' : 'play', true));
  };
  node.refresh();
  rows.add(node);
  return node;
}

/** `kind` is «own» for a playlist of MusicHub, «new» for the button that makes one, «face» for an artist or a person, or the service
 *  whose likes it stands for. */
export function tile({ title, count: number, note, cover, closed, name = 'list-music', kind = '', onclick }) {
  const image = kind === 'face' ? picture(cover, 'circle-user-round')
    : cover ? h('img', { src: reachable(cover), alt: '', loading: 'lazy', referrerPolicy: 'no-referrer', onerror: (event) => event.target.remove() }) : icon(name, kind !== 'new' && name !== 'list-music');
  return h(`button.tile${kind && `.${kind}`}`, { type: 'button', onclick, title, disabled: closed }, image,
    h('span.name.cut', title), h('span.count', note ?? (number == null ? '' : count(number))));
}

/** A row of squares that scrolls to the sides. */
export function shelf(children) {
  const line = h('div.line', children);
  const turn = (to) => line.scrollBy({ left: to * line.clientWidth * 0.8 });
  const [back, next] = [tool('chevron-left', 'Назад', () => turn(-1), 'button.back'), tool('chevron-right', 'Вперёд', () => turn(1), 'button.next')];
  const check = () => {
    back.disabled = line.scrollLeft < 4;
    next.disabled = line.scrollLeft + line.clientWidth > line.scrollWidth - 8;
  };
  line.addEventListener('scroll', check, { passive: true });
  new ResizeObserver(check).observe(line);
  return h('div.shelf', back, line, next);
}

import { ask, count, h, icon, menu, picture, tool } from './dom.js';
import { banner } from './banner.js';
import { setLook } from './look.js';
import { play, player, playMix, toggle } from './player.js';
import * as store from './store.js';
import { enabled, folder, keepPlaylists, list, SERVICES, signIn, state } from './store.js';
import { card, empty, mark, newPlaylist, reachable, row, shelf, table, tile, trouble, waiting } from './tracks.js';

const head = (title, ...more) => h('div.head', h('h1', title), more);
const link = (title, onclick) => h('button.link', { type: 'button', onclick }, title, icon('chevron-right'));
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
/** Lists change while they are shown, so a part of a page is a box that is filled anew. */
const box = (draw, listen, names) => {
  const node = h('div');
  const run = () => node.replaceChildren(...[draw()].flat().filter(Boolean));
  listen(names, run);
  run();
  return node;
};

function hero({ go, listen }) {
  const slides = [...enabled().map((service) => ({ service, title: SERVICES[service].mix, text: SERVICES[service].about })),
    { chart: true, title: 'Чарт', text: 'Самое популярное сегодня, обновляется каждый день' }];
  let at = Math.max(0, slides.findIndex((slide) => slide.service === state.service));
  const [title, text, button, dots] = [h('h1'), h('p'), h('button.main', { type: 'button' }), h('div.dots')];
  const turn = (to) => { at = (to + slides.length) % slides.length; draw(); };
  let canvas = h('canvas');
  const node = h('section.hero', { 'aria-label': 'Рекомендации' }, canvas, h('div.words', title, text, button),
    slides.length > 1 && h('div.turn', tool('chevron-left', 'Назад', () => turn(at - 1), 'button'), tool('chevron-right', 'Вперёд', () => turn(at + 1), 'button')));
  let paint;
  const subject = () => slides[at].service ?? 'chart';
  /** Whether what plays now has come from this slide. */
  const sounds = (slide) => {
    const from = player.track && player.from?.list;
    return !!from && from.service === (slide.service ?? state.service) && from.source === (slide.service ? 'mix' : 'chart');
  };
  const draw = () => {
    const slide = slides[at];
    // YouTube plays its mix for guests too.
    const guest = slide.service && slide.service !== 'youtube' && state.accounts[slide.service] === null;
    title.textContent = slide.title;
    text.textContent = guest ? `Войдите в ${SERVICES[slide.service].to}, и здесь заиграет ваша музыка` : slide.text;
    const [name, picture] = guest ? ['Войти', 'log-in'] : sounds(slide) && player.playing ? ['Пауза', 'pause'] : ['Слушать', 'play'];
    button.replaceChildren(icon(picture, !guest), h('span', name));
    button.classList.toggle('guest', !!guest);
    button.classList.toggle('wait', sounds(slide) && player.waiting);
    button.title = name;
    button.onclick = async () => {
      if (guest) return signIn(slide.service);
      if (sounds(slide)) return toggle();
      if (slide.service) {
        button.disabled = true;
        await playMix(slide.service, slide.title);
        button.disabled = false;
        return;
      }
      const chart = list(state.service, 'chart');
      if (!chart.fresh) await chart.load();
      if (chart.tracks.length) play(chart.tracks, 0, { title: 'Чарт', list: chart });
      else go('charts');
    };
    dots.replaceChildren(...slides.map((other, place) => h(place === at ? 'button.on' : 'button', { type: 'button', title: other.title, 'aria-label': other.title, onclick: () => turn(place) })));
    paint?.(subject());
  };
  // A canvas keeps the painter it was given, so another theme gets a new one.
  const repaint = () => {
    const fresh = h('canvas');
    canvas.replaceWith(fresh);
    canvas = fresh;
    paint = banner(canvas, subject());
  };
  listen('accounts track state', draw);
  listen('look', repaint);
  draw();
  requestAnimationFrame(repaint);
  return [node, slides.length > 1 && dots];
}

function home(context) {
  const { page, go, listen } = context;
  if (state.settings.offline) return void page.append(trouble({ service: state.service }, go));
  const service = state.service;
  const mix = list(service, 'mix');
  const from = { title: SERVICES[service].mix, list: mix };
  const recommended = () => {
    if (mix.error?.kind === 'login') return null;
    const title = h('div.head', h('h2', 'Рекомендации для вас'), h('div.grow'), mix.tracks.length > 5 && link('Все', () => go('recommended')));
    if (mix.error) return [title, h('div.note', mix.error.message, h('button.quiet', { type: 'button', onclick: () => mix.load() }, 'Повторить'))];
    if (!mix.tracks.length) return [title, waiting(service)];
    return [title, shelf(mix.tracks.slice(0, 20).map((track, at) => card(track, at, { tracks: () => mix.tracks, from })))];
  };
  const recent = () => state.history.length > 0 && [
    h('div.head', h('h2', 'Недавно прослушанные'), h('div.grow'), state.history.length > 5 && link('Все', () => go('recent'))),
    shelf(state.history.slice(0, 20).map((track, at) => card(track, at, { tracks: () => state.history, from: { title: 'Недавно прослушанные' } }))),
  ];
  let shown = 0;
  page.append(...hero(context).filter(Boolean),
    // The queue asks for more of the mix, which is no reason to move the cards.
    box(() => (shown = mix.tracks.length, recommended()), (names, run) => listen(names, ({ detail }) => detail === mix && (!shown || mix.error) && run()), 'list'),
    box(recent, listen, 'history'));
  if (!mix.tracks.length && !mix.error) mix.load();
}

function recommended(context) {
  const mix = list(state.service, 'mix');
  context.page.append(head('Рекомендации для вас'), table({ ...context, source: mix, from: { title: SERVICES[state.service].mix, list: mix },
    nothing: () => empty('music-2', 'Рекомендаций пока нет', 'Попробуйте позже.') }));
}

function recent(context) {
  context.page.append(head('Недавно прослушанные'), table({ ...context, all: () => state.history, from: { title: 'Недавно прослушанные' }, services: true,
    nothing: () => empty('clock', 'Здесь пока пусто', 'Включите что-нибудь, и трек появится здесь.') }));
}

const SORTS = {
  date: ['По дате добавления'],
  title: ['По названию', (a, b) => a.title.localeCompare(b.title, 'ru')],
  artist: ['По исполнителю', (a, b) => a.artist.localeCompare(b.artist, 'ru') || a.title.localeCompare(b.title, 'ru')],
  duration: ['По длительности', (a, b) => a.duration - b.duration],
};

/** Artists and people are round. */
const isFace = (source) => source === 'artist' || source === 'person';
/** Tiles that open the lists of `cards`. */
const cardTiles = (go, service, cards) => cards.map((card) => tile({ ...card, kind: isFace(card.source) ? 'face' : '',
  note: card.closed ? 'Музыка закрыта' : card.source === 'artist' ? 'Исполнитель' : card.year, onclick: () => go(card.source, { service, ...card }) }));
/** The cards of a list, drawn anew only when they change: their shelf would lose its place while the list grows. */
const cardsOf = (source, draw, listen) => {
  let shown;
  return box(() => (shown = source.cards, shown.length > 0 && draw(shown)), (names, run) => listen(names, () => source.cards !== shown && run()), 'list');
};
const ownTile = (go, playlist) => tile({ title: playlist.title, count: playlist.tracks.length, cover: playlist.tracks.find((track) => track.cover)?.cover, name: 'star', kind: 'own',
  onclick: () => go('playlist', { id: playlist.id }) });
const newTile = (go) => tile({ title: 'Новый плейлист', name: 'plus', kind: 'new', onclick: async () => {
  const playlist = await newPlaylist();
  if (playlist) go('playlist', { id: playlist.id });
} });
const accountTiles = (go, service) => cardTiles(go, service, folder(service).items);

function library(context) {
  const { page, go, listen, search, alive } = context;
  const service = state.service;
  const mine = list(service, 'collection');
  const from = { title: SERVICES[service].likes, list: mine };
  const words = () => search().toLowerCase().split(/\s+/).filter(Boolean);
  let query = words();
  const view = (tracks) => {
    const found = query.length ? tracks.filter((track) => { const text = `${track.title} ${track.artist} ${track.album ?? ''}`.toLowerCase(); return query.every((word) => text.includes(word)); }) : tracks;
    const order = SORTS[state.look.sort]?.[1];
    return order ? [...found].sort(order) : found;
  };
  // Sorting and searching are about all tracks, so the pages left come one by one, with a pause for VK's limits.
  let gathering = false;
  const gather = async () => {
    if (gathering) return;
    gathering = true;
    while (alive() && (query.length || SORTS[state.look.sort]?.[1]) && !state.settings.offline) {
      if (!mine.loading && (mine.error || (mine.tracks.length && mine.next == null))) break;
      await (mine.loading ?? mine.load(mine.tracks.length > 0));
      await pause(400);
    }
    gathering = false;
  };

  const sort = h('button.quiet', { type: 'button', onclick: (event) => menu(event, Object.entries(SORTS).map(([name, [title]]) => ({
    name: title, icon: state.look.sort === name ? 'check' : null, run: () => { setLook({ sort: name }); rebuild(); gather(); },
  }))) });
  const views = [['list', 'Списком', 'list'], ['grid', 'Обложками', 'layout-grid']].map(([name, title, picture]) => {
    const button = tool(picture, title, () => { setLook({ view: name }); rebuild(); }, 'button.ghost.square');
    button.name = name;
    return button;
  });
  const place = h('div');
  let shown;
  const rebuild = () => {
    sort.replaceChildren(SORTS[state.look.sort][0], icon('chevron-down'));
    views.forEach((button) => button.classList.toggle('on', button.name === state.look.view));
    shown = table({ ...context, source: mine, view, from, grid: state.look.view === 'grid', nothing: () => query.length
      ? empty('search', 'Ничего не нашлось', 'В вашей музыке нет таких треков. Поиск по всем сервисам — на главной.')
      : empty('heart', 'Здесь пока пусто', 'Отмечайте треки сердцем, и они появятся здесь.') });
    place.replaceChildren(shown);
  };
  const tiles = () => {
    if (mine.error?.kind === 'login' || state.settings.offline) return null;
    return shelf([
      tile({ title: SERVICES[service].likes, count: mine.total, name: 'heart', kind: service, onclick: () => mine.tracks.length && play(view(mine.tracks), 0, from) }),
      service === 'vk' && tile({ title: 'Друзья', note: 'Их музыка', name: 'users', kind: service, onclick: () => go('friends') }),
      ...state.playlists.map((playlist) => ownTile(go, playlist)), newTile(go), ...accountTiles(go, service)]);
  };
  page.append(head('Моя музыка', h('div.tools', sort, views)), box(tiles, listen, 'folders playlists settings list'), place);
  rebuild();
  listen('query', () => { query = words(); shown.draw(); gather(); });
  gather();
}

function playlists({ page, go, listen }) {
  const service = state.service;
  page.append(head('Плейлисты'),
    box(() => h('div.grid', state.playlists.map((playlist) => ownTile(go, playlist)), newTile(go)), listen, 'playlists'),
    box(() => {
      const known = folder(service);
      const title = h('div.head', h('h2', `Плейлисты из ${service === 'vk' ? 'VK' : service === 'yandex' ? 'Яндекс Музыки' : 'YouTube'}`));
      if (known.items.length) return [title, h('div.grid', accountTiles(go, service))];
      if (known.loading) return [title, waiting(service)];
      return known.error || state.settings.offline ? [title, trouble({ service, error: known.error, load: () => { folder(service, true); store.emit('folders'); } }, go)]
        : [title, h('div.note', 'В этом аккаунте нет плейлистов')];
    }, listen, 'folders settings'));
}

/** The lists with a page of their own: their icon, how the player calls them and what stands in place of an empty one. */
const LISTS = {
  playlist: ['list-music', (title) => title, 'В плейлисте пока пусто'],
  album: ['list-music', (title) => `Альбом «${title}»`, 'Треков здесь нет'],
  artist: ['circle-user-round', (title) => `Исполнитель «${title}»`, 'Треков здесь нет'],
  person: ['circle-user-round', (title) => `Музыка: ${title}`, 'Треков здесь нет'],
};

/** One page for a playlist, an album, an artist and a person. */
function playlist(context) {
  const { page, params, go, listen } = context;
  const own = state.playlists.find((playlist) => playlist.id === params.id);
  if (!own && !params.service) return go('playlists');
  const source = !own && list(params.service, params.source, params.id);
  const [name, call, blank] = LISTS[own ? 'playlist' : params.source];
  const tracks = () => (own ? own.tracks : source.tracks);
  const title = () => own?.title ?? source.title ?? params.title;
  const from = () => ({ title: call(title()), list: source || undefined });
  page.append(
    box(() => {
      const cover = own ? own.tracks.find((track) => track.cover) : { cover: source.cover ?? params.cover };
      const total = own ? own.tracks.length : source.total ?? params.count;
      return h(isFace(params.source) ? 'div.album.face' : 'div.album', picture(reachable(cover?.coverLarge ?? cover?.cover), own ? 'star' : name), h('div',
        h('h1', title()),
        h('p.about', own ? 'Плейлист MusicHub' : SERVICES[params.service].full, params.year && ` · ${params.year}`, total != null && ` · ${count(total)}`),
        h('div.buttons',
          h('button.main', { type: 'button', disabled: !tracks().length, onclick: () => play(tracks(), 0, from()) }, icon('play', true), 'Слушать'),
          own && tool('pencil', 'Переименовать', async () => {
            own.title = await ask({ title: 'Название плейлиста', value: own.title, action: 'Сохранить' }) ?? own.title;
            keepPlaylists();
          }),
          own && tool('trash-2', 'Удалить плейлист', async () => {
            if (!await ask({ title: 'Удалить плейлист?', text: `«${own.title}» исчезнет, сами треки останутся в сервисах.`, action: 'Удалить' })) return;
            state.playlists = state.playlists.filter((other) => other !== own);
            go('playlists');
            keepPlaylists();
          }))));
    }, listen, 'list playlists'),
    source && cardsOf(source, (cards) => [h('div.head', h('h2', params.source === 'artist' ? 'Альбомы' : 'Плейлисты')), shelf(cardTiles(go, params.service, cards))], listen),
    table({ ...context, source, all: tracks, from: from(), playlist: own, services: !!own,
      nothing: () => empty(name, blank, own ? 'Добавляйте треки через меню «⋯» у трека. Подойдут треки из всех сервисов.' : null) }));
}

/** The friends in VK. The field at the top filters them, and with Enter or the button it looks among all people. */
function friends({ page, params, go, listen, search }) {
  listen('query', ({ detail: entered }) => { if (entered) params.asked = search().trim(); });
  page.append(box(() => {
    const text = search().trim();
    const everyone = !!text && params.asked === text;
    const ask = (again) => (everyone ? folder('vk', again, 'people', { text }) : folder('vk', again, 'friends', {}));
    const known = ask();
    const words = text.toLowerCase().split(/\s+/);
    const found = everyone ? known.items : known.items.filter(({ title }) => words.every((word) => title.toLowerCase().includes(word)));
    const more = text && !everyone && h('button.quiet', { type: 'button', onclick: () => store.emit('query', true) }, icon('search'), h('span.cut', `Искать «${text}» среди всех`));
    return [head(everyone ? 'Люди VK' : 'Друзья', h('div.tools', more)),
      found.length ? h('div.grid', cardTiles(go, 'vk', found))
        : known.loading ? waiting('vk')
        : trouble({ service: 'vk', error: known.error, load: () => { ask(true); store.emit('folders'); } }, go)
        ?? (everyone ? empty('search', 'Никого не нашли', 'Проверьте имя или ссылку.')
          : text ? h('div.note', 'Среди друзей никого не нашли')
          : empty('circle-user-round', 'Друзей пока нет', 'Поищите по имени или ссылке среди всех.'))];
  }, listen, 'query folders settings'));
}

function charts(context) {
  const chart = list(state.service, 'chart');
  const title = { vk: 'Чарт VK', yandex: 'Чарт Яндекс Музыки', youtube: 'Музыка на YouTube' }[state.service];
  context.page.append(head(title, h('div.tools', h('button.main', { type: 'button', onclick: () => chart.tracks.length && play(chart.tracks, 0, { title, list: chart }) }, icon('play', true), 'Слушать'))),
    table({ ...context, source: chart, numbers: state.service !== 'youtube', from: { title, list: chart }, nothing: () => empty('chart-column', 'Чарт пуст', 'Попробуйте позже.') }));
}

function downloads(context) {
  const all = () => [...state.saved.values()];
  const about = () => {
    const size = all().reduce((sum, saved) => sum + saved.size, 0) / 1024 / 1024;
    const text = size > 1024 ? `${(size / 1024).toLocaleString('ru', { maximumFractionDigits: 1 })} ГБ` : `${Math.ceil(size)} МБ`;
    return size > 0 && h('div.note', { style: 'padding:0;justify-content:start' }, `${count(state.saved.size)}, ${text}`);
  };
  const shown = table({ ...context, all, from: { title: 'Загрузки' }, services: true,
    nothing: () => empty('download', 'Загрузок пока нет', 'Нажмите стрелку у любого трека, и он будет играть без интернета.') });
  context.page.append(head('Загрузки', h('div.tools', h('button.quiet', { type: 'button', onclick: () => store.invoke('reveal', { key: null }).catch(store.complain) }, icon('folder-open'), 'Открыть папку'))),
    box(about, context.listen, 'saved'), shown);
  context.listen('saved', shown.draw);
}

/** Words that find nothing on the first page of a service still find something among the downloads. */
const matching = (tracks, query) => tracks.filter((track) => query.toLowerCase().split(/\s+/).every((word) => `${track.title} ${track.artist}`.toLowerCase().includes(word)));

function search(context) {
  const { page, go, listen, params } = context;
  const query = params.query;
  if (state.settings.offline) {
    return void page.append(table({ ...context, short: true, from: { title: `Поиск: ${query}` }, all: () => matching([...state.saved.values()], query),
      nothing: () => empty('wifi-off', 'В загрузках такого нет', 'Включён офлайн-режим, поэтому поиск идёт только по скачанным трекам.') }));
  }
  const tabs = ['all', ...enabled()];
  const open = tabs.includes(params.tab) ? params.tab : 'all';
  const from = (service) => ({ title: `Поиск: ${query}`, list: list(service, 'search', query) });
  const artists = (service) => (cards) => shelf(cardTiles(go, service, cards));
  const group = (service) => {
    const found = list(service, 'search', query);
    const title = h('h2', mark(service), SERVICES[service].name, found.tracks.length > 3 && h('button.link', { type: 'button', onclick: () => go('search', { query, tab: service }) }, 'Все'));
    const rows = found.tracks.slice(0, 3).map((track, at) => row(track, at, { tracks: () => found.tracks, from: from(service), short: true }));
    const body = rows.length || found.cards.length ? rows : found.loading ? waiting(service) : h('div.note', found.error?.message ?? 'Ничего не нашлось',
      found.error?.kind === 'login' ? h('button.quiet', { type: 'button', onclick: () => signIn(service) }, 'Войти') : found.error && h('button.quiet', { type: 'button', onclick: () => found.load() }, 'Повторить'));
    return h('section.group', title, found.cards.length > 0 && artists(service)(found.cards), body);
  };
  page.append(h('div.tabs', { role: 'tablist' }, tabs.map((tab) => h(tab === open ? 'button.on' : 'button', { type: 'button', role: 'tab', ariaSelected: tab === open, onclick: () => go('search', { query, tab }) },
    tab === 'all' ? 'Все' : SERVICES[tab].name))));
  if (open !== 'all') {
    const found = list(open, 'search', query);
    return void page.append(cardsOf(found, artists(open), listen), table({ ...context, source: found, short: true, from: from(open),
      nothing: () => (found.cards.length ? h('div') : empty('search', 'Ничего не нашлось', 'Проверьте запрос или поищите в другом сервисе.')) }));
  }
  for (const service of enabled()) {
    const found = list(service, 'search', query);
    page.append(box(() => group(service), (names, run) => listen(names, ({ detail }) => detail === found && run()), 'list'));
    if (!found.fresh) found.load();
  }
}

export const pages = { home, library, playlists, charts, downloads, search, playlist, album: playlist, artist: playlist, person: playlist, friends, recent, recommended };
/** The pages that show the chosen service. */
export const OF_SERVICE = ['home', 'library', 'playlists', 'charts', 'recommended'];

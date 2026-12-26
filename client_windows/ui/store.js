import { toast } from './dom.js';

const { invoke } = window.__TAURI__.core;
export { invoke };
export const listen = window.__TAURI__.event.listen;

export const SERVICES = {
  vk: { name: 'VK', full: 'VK Музыка', to: 'VK', mix: 'VK Микс', about: 'Персональные рекомендации на каждый день', likes: 'Мне нравится' },
  yandex: { name: 'Яндекс', full: 'Яндекс Музыка', to: 'Яндекс Музыку', mix: 'Моя волна', about: 'Бесконечный поток, который подстраивается под вас', likes: 'Мне нравится' },
  youtube: { name: 'YouTube', full: 'YouTube Music', to: 'YouTube', mix: 'YouTube Микс', about: 'Радио из музыки, которую сейчас слушают', likes: 'Понравившиеся' },
};

export const serviceOf = (track) => ({ ym: 'yandex', yt: 'youtube' })[track.key.split(':')[0]] ?? 'vk';

const read = (name, fallback) => {
  try {
    return JSON.parse(localStorage[name]) ?? fallback;
  } catch {
    return fallback;
  }
};
/** Kept for the next start. */
export const write = (name, value) => { localStorage[name] = JSON.stringify(value); };

export const state = {
  version: '',
  settings: {},
  /** The name of the account, null for a guest and undefined until the service has answered. */
  accounts: {},
  service: read('service', 'vk'),
  /** Saved tracks by key and how much of the coming ones is here. */
  saved: new Map(),
  coming: new Map(),
  liked: new Set(),
  playlists: [],
  history: read('history', []),
  /** The theme, whether it is dark or light, the accent of each theme and how lists are shown. */
  look: { style: 'glass', theme: 'dark', accents: { glass: 'Синий', neon: 'Фиолетовый' }, view: 'list', sort: 'date', ...read('look', {}) },
  stored: read('player', null),
};

const bus = new EventTarget();
/** Returns what stops listening; the pages use it when they go. */
export function on(names, run) {
  for (const name of names.split(' ')) bus.addEventListener(name, run);
  return () => names.split(' ').forEach((name) => bus.removeEventListener(name, run));
}
export const emit = (name, detail) => bus.dispatchEvent(new CustomEvent(name, { detail }));

export const enabled = () => Object.keys(SERVICES).filter((service) => state.settings[service]);

export function complain(error, retry) {
  if (error?.kind === 'login' && error.service) toast(error.message, 'Войти', () => signIn(error.service));
  else toast(error?.message ?? String(error), retry && 'Повторить', retry);
}

/** One list of a service, which grows page by page. An artist has a `title`, a `cover` and `cards` of albums, a search `cards` of artists. */
export class List {
  tracks = [];
  title = null;
  cover = null;
  cards = [];
  next = null;
  total = null;
  error = null;
  loading = null;
  at = 0;

  constructor(service, source, query = '') {
    Object.assign(this, { service, source, query });
  }

  /** VK answers too many requests with a captcha, so a loaded list serves for a minute. */
  get fresh() {
    return !this.error && Date.now() - this.at < 60_000;
  }

  load(more = false) {
    if (this.loading) return this.loading;
    if (more && this.next == null) return Promise.resolve();
    this.loading = this.#ask(more).finally(() => {
      this.loading = null;
      emit('list', this);
    });
    emit('list', this);
    return this.loading;
  }

  async #ask(more) {
    const { service, source, query } = this;
    try {
      const page = await invoke('list', { service, source, query, cursor: more ? this.next : null });
      const known = more ? this.tracks : [];
      const seen = new Set(known.map((track) => track.key));
      this.tracks = [...known, ...page.tracks.filter((track) => !seen.has(track.key))];
      this.next = page.next;
      this.total = page.total ?? this.total;
      this.error = null;
      if (!more) Object.assign(this, { title: page.title, cover: page.cover, cards: page.cards, at: Date.now() });
      page.tracks.filter((track) => track.liked || source === 'collection').flatMap(marks).forEach((mark) => state.liked.add(mark));
    } catch (error) {
      this.error = { ...error, service };
      if (error.kind === 'login' && state.accounts[service]) {
        state.accounts[service] = null;
        emit('accounts');
      }
    }
  }

  /** The player goes on with the list even when the page has loaded it anew. */
  copy() {
    return Object.assign(new List(this.service, this.source, this.query), { tracks: this.tracks, next: this.next });
  }
}

const lists = new Map();
export function list(service, source, query = '') {
  const name = `${service}|${source}|${query}`;
  if (!lists.has(name)) {
    if (source === 'search') [...lists.keys()].filter((known) => known.includes('|search|') && !known.endsWith(`|${query}`)).forEach((known) => lists.delete(known));
    lists.set(name, new List(service, source, query));
  }
  return lists.get(name);
}

/** Tiles of a service: the playlists of an account, its friends or the people found. { items, loading, error }. After an error only
 *  `again` asks at once: the pages draw them often. */
const folders = new Map();
export function folder(service, again, command = 'playlists', args = { service }) {
  const name = `${service}|${command}|${args.text}`;
  const known = folders.get(name);
  if (state.settings.offline || (known && (known.loading || (!again && Date.now() - known.at < 60_000)))) return known ?? { items: [] };
  const fresh = { items: known?.items ?? [], loading: true, error: null, at: Date.now() };
  folders.set(name, fresh);
  invoke(command, args)
    .then((items) => { fresh.items = items; }, (error) => { fresh.error = { ...error, service }; fresh.items = []; })
    .finally(() => { fresh.loading = false; emit('folders'); });
  return fresh;
}

function forgetLists(service) {
  for (const known of [lists, folders]) [...known.keys()].filter((name) => name.startsWith(service)).forEach((name) => known.delete(name));
}

/** VK keeps a liked track as a copy with a key of its own, so its shared id counts too. */
const marks = (track) => (track.trackId ? [track.key, `vk#${track.trackId}`] : [track.key]);
export const same = (a, b) => marks(a).some((mark) => marks(b).includes(mark));
export const isLiked = (track) => marks(track).some((mark) => state.liked.has(mark));
/** Yandex takes no likes for a track it has removed; the base of the originals numbers those with 15 digits. */
export const likeable = (track) => !/^ym:\d{13,}$/.test(track.key);

export async function toggleLike(track) {
  const service = serviceOf(track);
  const add = !isLiked(track);
  const mark = (on) => {
    marks(track).forEach((mark) => state.liked[on ? 'add' : 'delete'](mark));
    emit('liked');
  };
  const mine = list(service, 'collection');
  mark(add);
  try {
    await invoke('like', { track, copy: mine.tracks.find((saved) => same(saved, track))?.key ?? null, add });
    mine.at = 0;
  } catch (error) {
    mark(!add);
    complain({ ...error, service });
  }
}

export const savedOf = (track) => state.saved.get(track.key) ?? (track.trackId ? [...state.saved.values()].find((saved) => same(saved, track)) : undefined);

export async function refreshSaved(saved) {
  state.saved = new Map((saved ?? await invoke('saved')).map((track) => [track.key, track]));
  emit('saved');
}

/** One at a time: the sound that plays should not wait. */
let saving = Promise.resolve();
export function save(track) {
  if (savedOf(track) || state.coming.has(track.key)) return;
  state.coming.set(track.key, 0);
  emit('saved');
  saving = saving.then(async () => {
    try {
      const saved = await invoke('save', { track });
      state.saved = new Map([[saved.key, saved], ...state.saved]);
    } catch (error) {
      complain({ ...error, service: serviceOf(track), message: `«${track.title}» не скачан. ${error.message}` });
    }
    state.coming.delete(track.key);
    emit('saved');
  });
}

export async function removeSaved(track) {
  try {
    await invoke('remove', { key: savedOf(track).key });
    await refreshSaved();
  } catch (error) {
    complain(error);
  }
}

export async function change(settings) {
  const before = state.settings;
  state.settings = { ...before, ...settings };
  try {
    await invoke('change', { settings: state.settings });
  } catch (error) {
    state.settings = before;
    complain(error);
  }
  // Only now: those who hear it ask the core at once, and it has to know the new settings by then.
  emit('settings');
  if ('uncensored' in settings) markOriginals();
}

export function setService(service) {
  state.service = service;
  write('service', service);
  emit('service');
}

/** Tracks already on the screen learn that the base of originals has come or was switched off. */
export async function markOriginals() {
  // The base also puts back what Yandex has removed, so these lists are asked for anew. Without the base nothing of that stays.
  lists.forEach((list, name) => { if (/^yandex\|(search|artist|album)\|/.test(name)) Object.assign(list, { at: 0 }, !state.settings.uncensored && { tracks: [], cards: [] }); });
  const all = [...lists.values()].flatMap((list) => list.tracks).concat(state.history, state.playlists.flatMap((playlist) => playlist.tracks));
  const found = await invoke('mark', { tracks: all });
  all.forEach((track, at) => { track.original = found[at]; });
  emit('marks');
}

const checks = {};
/** No connection says nothing about the sign-in, so without an answer the question is asked again, each time after a longer `wait`. */
async function checkAccount(service, wait = 5_000) {
  clearTimeout(checks[service]);
  try {
    state.accounts[service] = await invoke('account', { service });
  } catch {
    if (!state.settings.offline) checks[service] = setTimeout(checkAccount, wait, service, Math.min(wait * 2, 300_000));
  }
  emit('accounts');
  if (state.accounts[service] == null) return;
  const liked = await invoke('likes', { service }).catch(() => []);
  liked.forEach((key) => state.liked.add(key));
  emit('liked');
}
export const checkAccounts = (services = enabled()) => services.forEach((service) => checkAccount(service));

/** Who is signed in, or why it is not known. */
export const signedAs = (service) => state.accounts[service] ?? (state.accounts[service] === null ? 'вход не выполнен'
  : state.settings.offline ? 'вход не проверен: офлайн-режим' : 'проверяем вход…');

export async function signIn(service) {
  try {
    if (!(await invoke('sign_in', { service }))) return;
    forgetLists(service);
    delete state.accounts[service];
    await checkAccount(service);
    emit('signed');
  } catch (error) {
    complain(error);
  }
}

export async function signOut(service) {
  try {
    await invoke('sign_out', { service });
    state.accounts[service] = null;
    forgetLists(service);
    state.liked = new Set([...state.liked].filter((mark) => serviceOf({ key: mark }) !== service));
    emit('accounts');
    emit('signed');
  } catch (error) {
    complain(error);
  }
}

/** Playlists of MusicHub: { id, title, tracks }. They mix the services and stay on this computer. */
export function keepPlaylists() {
  emit('playlists');
  invoke('keep_playlists', { playlists: state.playlists }).catch(complain);
}

export function addToPlaylist(playlist, track) {
  if (playlist.tracks.some((known) => same(known, track))) return toast(`Этот трек уже есть в «${playlist.title}»`);
  playlist.tracks.unshift(track);
  keepPlaylists();
  toast(`Добавлено в «${playlist.title}»`);
}

export function remember(track) {
  state.history = [track, ...state.history.filter((known) => !same(known, track))].slice(0, 100);
  write('history', state.history);
  emit('history');
}

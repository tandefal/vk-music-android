/** Stands in for Rust: the tracks of the concept and answers like those of the services. `?guest` has no accounts, `?long` has long names. */
(() => {
  const NOBODY = 'Неизвестный исполнитель';
  const cover = (hue) => `data:image/svg+xml,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="hsl(${hue} 60% 45%)"/><circle cx="5" cy="5" r="2.500" fill="#ffd9c0"/></svg>`)}`;
  const track = (key, title, seconds = 180, more = {}) => ({ key, title, artist: NOBODY, album: 'Альбом', cover: cover((title.length * 47) % 360), coverLarge: null, duration: seconds * 1000, accessKey: null, trackId: null, original: false, liked: false, ...more });
  const many = (count, name, prefix) => Array.from({ length: count }, (_, at) => track(`${prefix}${at}`, `${name} ${at}`, 120 + (at % 90)));

  const mine = [['Вечное лето', 204], ['Город за окном', 252], ['Новый день', 225], ['Там, где свет', 260], ['Путь домой', 197], ['Далеко', 301], ['Ау', 163]]
    .map(([title, seconds], at) => track(`1_${at + 1}`, title, seconds, { original: title === 'Ау' })).concat(many(193, 'Трек', '1_1000'));
  const found = { vk: [track('2_1', 'Ночная тишина'), track('2_2', 'Ночь')], yandex: many(4, 'Ночь', 'ym:'), youtube: [track('yt:aaaaaaaaaaa', 'Ночь')] };
  const guest = location.search.includes('guest');
  const accounts = guest ? { vk: null, yandex: null, youtube: null }
    : location.search.includes('long') ? { vk: 'Константин Константинопольский', yandex: 'konstantinopolskiy1990 · без Плюса треки не играют', youtube: 'Александр Покровский' }
    : { vk: 'Иван Иванов', yandex: 'ivan · Плюс активен', youtube: null };
  const refuse = (kind, message) => { throw { kind, message }; };
  const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  const listeners = {};
  let settings = { vk: true, yandex: true, youtube: true, folder: 'C:\\Users\\User\\MusicHub\\Downloads', uncensored: true, offline: false, tray: true, autoUpdate: true, miniFade: 0 };
  /** Every call of the page, the key of a track that does not open, a newer version on GitHub and what answers from there. */
  window.calls = [];
  window.brokenKey = null;
  window.newer = null;
  window.tell = (name, payload) => listeners[name]?.({ payload });

  const core = {
    start: () => ({
      version: '0.0.0',
      settings,
      saved: [{ ...mine[2], file: 'C:\\3.mp3', size: 8e6, added: 1 }],
      playlists: JSON.parse(sessionStorage.playlists ?? 'null') ?? [{ id: 'my:1', title: 'Избранное', tracks: mine.slice(0, 3) }],
    }),
    account: ({ service }) => (settings.offline ? refuse('refusal', 'Включён офлайн-режим') : accounts[service]),
    async list({ service, source, query, cursor }) {
      await wait(40);
      if (accounts[service] === null && ['collection', 'playlist'].includes(source)) refuse('login', 'Войдите');
      const at = Number(cursor ?? 0);
      if (source === 'search' && query === 'страницы') return { tracks: many(20, `Видео ${at}`, `yt:${at}-`), next: at < 80 ? `${at + 20}` : null, total: null };
      if (source === 'search') return { tracks: found[service], next: null, total: null };
      if (source === 'mix') return { tracks: many(20, 'Микс', `3_${at}000`), next: `${at + 20}`, total: null };
      if (source === 'collection') return at ? { tracks: many(300, 'Ещё трек', '1_9000'), next: null, total: 500 } : { tracks: mine, next: '200', total: 500 };
      return { tracks: mine.slice(0, 100), next: null, total: 100 };
    },
    mark: ({ tracks }) => tracks.map((track) => track.original),
    playlists: ({ service }) => (accounts[service] ? [{ id: 'p1', title: 'В дорогу', count: 121, cover: null }] : refuse('login', 'Войдите')),
    async prepare({ track }) {
      await wait(80);
      return track.key === window.brokenKey ? refuse('fault', 'Трек недоступен') : { url: '/sound.wav', original: track.original, file: false };
    },
    async save({ track }) {
      for (let part = 1; part <= 5; part++) {
        await wait(120);
        listeners.progress?.({ payload: { key: track.key, part: part / 5 } });
      }
      return { ...track, file: 'C:\\new.mp3', size: 5e6, added: Date.now() };
    },
    keep_playlists: ({ playlists }) => { sessionStorage.playlists = JSON.stringify(playlists); },
    likes: () => [], lyrics: () => [{ text: 'Новый день, новые мечты', start: 0 }, { text: 'Впереди только свет', start: 4000 }], saved: () => [],
    like: () => null, remove: () => null,
    async change(change) {
      await wait(30);
      settings = change.settings;
    },
    set_mini: () => null, fade: () => null, report: () => null, restart: () => null,
    check_update: () => window.newer,
    async load_update() {
      for (let part = 1; part <= 4; part++) {
        await wait(60);
        window.tell('update', part / 4);
      }
    },
    playing: () => true, choose: () => null,
    plan: () => ({ folder: 'C:\\Users\\User\\AppData\\Roaming\\MusicHub', size: 18.4 * 2 ** 20 }), pick_folder: () => 'D:\\Программы',
    install: ({ shortcut }) => (shortcut ? null : refuse('refusal', 'В эту папку установить не получилось. Выберите другую')), finish: () => null,
    async sign_in({ service }) {
      await wait(60);
      accounts[service] = 'Иван Иванов';
      return true;
    },
  };
  const frame = new Proxy({}, { get: (_, name) => async () => ({ isFullscreen: false, isMaximized: false })[name] });
  window.__TAURI__ = {
    core: { invoke: async (name, args = {}) => { window.calls.push([name, args]); return core[name](args); } },
    event: { listen: async (name, run) => { listeners[name] = run; } },
    window: { getCurrentWindow: () => frame },
  };
})();

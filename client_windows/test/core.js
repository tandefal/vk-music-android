/** Stands in for Rust: the tracks of the concept and answers like those of the services. `?guest` has no accounts, `?long` has long names. */
(() => {
  const NOBODY = 'Неизвестный исполнитель';
  const cover = (hue) => `data:image/svg+xml,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="hsl(${hue} 60% 45%)"/><circle cx="5" cy="5" r="2.500" fill="#ffd9c0"/></svg>`)}`;
  const track = (key, title, seconds = 180, more = {}) => ({ key, title, artist: NOBODY, album: 'Альбом', cover: cover((title.length * 47) % 360), coverLarge: null, duration: seconds * 1000, accessKey: null, trackId: null, original: false, liked: false, artists: [], ...more });
  const many = (count, name, prefix) => Array.from({ length: count }, (_, at) => track(`${prefix}${at}`, `${name} ${at}`, 120 + (at % 90)));

  const mine = [['Вечное лето', 204], ['Город за окном', 252], ['Новый день', 225], ['Там, где свет', 260], ['Путь домой', 197], ['Далеко', 301], ['Ау', 163]]
    .map(([title, seconds], at) => track(`1_${at + 1}`, title, seconds, { original: title === 'Ау' })).concat(many(193, 'Трек', '1_1000'));
  const found = { vk: [track('2_1', 'Ночная тишина'), track('2_2', 'Ночь')], yandex: many(4, 'Ночь', 'ym:'), youtube: [track('yt:aaaaaaaaaaa', 'Ночь')] };

  /** Two artists with pages of their own. Of the first one Yandex has removed two tracks and an album. */
  const [BIRDS, FROST] = [{ id: '11', name: 'Снегири' }, { id: '12', name: 'Мороз, Воевода' }];
  const card = (source, id, title, more = {}) => ({ source, id, title, count: null, cover: cover((title.length * 71) % 360), year: null, closed: false, ...more });
  const both = { artist: 'Снегири feat. Мороз, Воевода', artists: [BIRDS, FROST] };
  const birds = (count, name, prefix) => many(count, name, prefix).map((known) => ({ ...known, artist: BIRDS.name, artists: [BIRDS] }));
  const removed = [track('ym:600000001000001', 'Снегопад', 190, { original: true, ...both }), track('ym:600000001000002', 'Метель', 200, { original: true, artist: BIRDS.name, artists: [BIRDS] })];
  const albums = [['Зимовка', 2024], ['Проталины', 2021], ['Первый снег', 2019], ['Гнездо', 2018], ['Иней', 2016], ['Стая', 2014], ['Рябина', 2012], ['Кормушка', 2010], ['Полёт', 2009], ['Лёд', 2007]]
    .map(([title, year], at) => card('album', `a${at}`, title, { year, count: 12 }));
  /** Friends and strangers are invented. Of a stranger VK may not say that the music is closed. */
  const friends = [['21', 'Анна Примерова'], ['22', 'Борис Пустой'], ['23', 'Вера Неизвестная'], ['24', 'Анна Закрытая', { closed: true }], ['25', 'Глеб Удалённый', { closed: true, cover: null }]]
    .map(([id, title, more]) => card('person', id, title, more));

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
  /** The command VK does not answer. */
  window.silent = null;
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
    async list(asked) {
      await wait(40);
      return { next: null, total: null, title: null, cover: null, cards: [], ...core.page(asked) };
    },
    page({ service, source, query, cursor }) {
      if (accounts[service] === null && (['collection', 'playlist'].includes(source) || (service === 'vk' && ['artist', 'album', 'person'].includes(source)))) refuse('login', 'Войдите в VK');
      const at = Number(cursor ?? 0);
      const back = service === 'yandex' && settings.uncensored ? removed : [];
      if (source === 'search' && query.toLowerCase().startsWith('снег')) {
        const cards = service === 'youtube' ? [] : [card('artist', BIRDS.id, BIRDS.name), card('artist', '13', 'Снежная королева и её очень длинное имя', { cover: null })];
        return { tracks: [...back.slice(0, 1), ...birds(20, 'Снег', `${{ vk: '7_1', yandex: 'ym:7', youtube: 'yt:snegsneg' }[service]}`)], cards };
      }
      if (source === 'artist') {
        if (cursor && window.silent === 'list') refuse('network', 'Нет связи. Проверьте подключение к интернету');
        const tracks = cursor ? birds(80, 'Зимняя', service === 'vk' ? '8_2' : 'ym:82') : [...back, ...birds(100, 'Песня', service === 'vk' ? '8_1' : 'ym:81')];
        return { tracks, next: cursor ? null : '100', total: service === 'vk' ? null : 180 + back.length, title: BIRDS.name, cover: cover(210), cards: service === 'vk' || back.length ? albums : albums.filter(({ id }) => id !== 'a2') };
      }
      if (source === 'album' && query === 'a2' && service === 'yandex' && !back.length) return { tracks: [], total: 0 };
      if (source === 'album') return { tracks: [...back, ...birds(10, 'С альбома', service === 'vk' ? '9_1' : 'ym:91')], total: 10 + back.length, title: 'Первый снег', cover: cover(150) };
      if (source === 'person') {
        if (query === '23') refuse('closed', 'Музыка закрыта');
        return query === '22' ? { tracks: [], total: 0 } : { tracks: many(30, 'Любимая', '21_1'), total: 30, cards: [card('playlist', '21_5', 'Для пробежки', { count: 14 })] };
      }
      if (source === 'search' && query === 'страницы') return { tracks: many(20, `Видео ${at}`, `yt:${at}-`), next: at < 80 ? `${at + 20}` : null, total: null };
      if (source === 'search') return { tracks: found[service], next: null, total: null };
      if (source === 'mix') return { tracks: many(20, 'Микс', `3_${at}000`), next: `${at + 20}`, total: null };
      if (source === 'collection') return at ? { tracks: many(300, 'Ещё трек', '1_9000'), next: null, total: 500 } : { tracks: mine, next: '200', total: 500 };
      return { tracks: mine.slice(0, 100), next: null, total: 100 };
    },
    mark: ({ tracks }) => tracks.map((track) => track.original),
    playlists: ({ service }) => (accounts[service] ? [card('playlist', 'p1', 'В дорогу', { count: 121, cover: null })] : refuse('login', 'Войдите')),
    async friends() {
      await wait(40);
      return window.silent === 'friends' ? refuse('refusal', 'VK не ответил (HTTP 502)') : accounts.vk ? friends : refuse('login', 'Войдите в VK');
    },
    async people({ text }) {
      await wait(40);
      if (text.startsWith('vk.com/')) return [card('person', '31', 'Полина Поссылке')];
      return text === 'Анна' ? [card('person', '32', 'Анна Посторонняя'), card('person', '33', 'Анна Тайная', { closed: true })] : [];
    },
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

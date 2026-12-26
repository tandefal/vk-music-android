/** What stands around the pages: settings, the player at the bottom and the player over the whole window. */
import { clock, h, icon, picture, setIcon, tool } from './dom.js';
import { accent, accents, setLook, STYLES } from './look.js';
import * as sound from './player.js';
import { player } from './player.js';
import { change, checkAccounts, invoke, likeable, on, savedOf, save, serviceOf, SERVICES, signedAs, signIn, signOut, state } from './store.js';
import { art, artists, badge, beat, coverOf, isOriginal, mark, trackMenu } from './tracks.js';
import * as update from './update.js';
import { wave } from './wave.js';

export function settings(host, { close }) {
  const flag = (title, checked, onchange) => h('input.switch', { type: 'checkbox', role: 'switch', checked, 'aria-label': title, onchange: (event) => onchange(event.target.checked) });
  const service = (name) => {
    const { full } = SERVICES[name];
    const account = state.accounts[name];
    const act = (title, run) => h('button.link', { type: 'button', onclick: run }, title);
    const line = !state.settings[name] ? null : account ? [h('span.cut', { title: account }, account), act('Выйти', () => signOut(name))] : account === null ? ['Вход не выполнен', act('Войти', () => signIn(name))] : signedAs(name).replace(/^./, (letter) => letter.toUpperCase());
    return h('div.set', icon(name), h('div', full, line && h('small.line', line)), flag(full, state.settings[name], (checked) => {
      change({ [name]: checked });
      if (checked) checkAccounts([name]);
    }));
  };
  const option = (name, picture, title, text) => h('div.set', h('span.spot', icon(picture)), h('div', title, h('small', text)), flag(title, state.settings[name], (checked) => change({ [name]: checked })));
  /** A choice of one: `options` are [value, title, icon]. */
  const choice = (title, options, chosen, onchoose) => h('div.choice', { role: 'group', 'aria-label': title }, options.map(([value, name, picture]) =>
    h(value === chosen ? 'button.on' : 'button', { type: 'button', 'aria-pressed': `${value === chosen}`, onclick: () => onchoose(value) }, picture && icon(picture), name)));
  /** While the slider moves, this window shows on itself how much of what is behind will be seen. */
  const fading = () => {
    const title = 'Прозрачность маленького плеера';
    const level = h('span.level');
    const show = (percent) => { level.textContent = `${percent} %`; line.style.setProperty('--done', `${percent / 0.8}%`); };
    const line = h('input', { type: 'range', min: 0, max: 80, step: 5, value: state.settings.miniFade, 'aria-label': title,
      oninput: () => { show(line.value); invoke('fade', { percent: Number(line.value) }); },
      onchange: () => { invoke('fade', { percent: 0 }); change({ miniFade: Number(line.value) }); } });
    show(state.settings.miniFade);
    return h('div.fading', h('div', title, level), line);
  };
  const draw = () => {
    const { style, theme } = state.look;
    const focused = host.contains(document.activeElement) && document.activeElement.getAttribute('aria-label');
    const top = host.lastChild?.scrollTop;
    host.replaceChildren(h('div.head', { 'data-tauri-drag-region': 'deep' }, h('h2', 'Настройки'), h('div.grow'), tool('x', 'Закрыть настройки', close)), h('div.scroll', h('div.box',
      h('section', h('h3', 'Подключённые сервисы'), h('div.group', Object.keys(SERVICES).map(service))),
      h('section', h('h3', 'Внешний вид'), choice('Тема', Object.entries(STYLES), style, (style) => setLook({ style })),
        choice('Цветовая схема', [['dark', 'Тёмная тема', 'moon'], ['light', 'Светлая тема', 'sun']], theme, (theme) => setLook({ theme })), fading()),
      h('section', h('h3', 'Акцентный цвет'), h('div.accents', accents().map(({ name, color }) =>
        h(name === accent() ? 'button.on' : 'button', { type: 'button', title: name, 'aria-label': name, 'aria-pressed': `${name === accent()}`, style: `--dot:${color}`,
          onclick: () => setLook({ accents: { ...state.look.accents, [style]: name } }) }, icon('check'))))),
      h('section', h('h3', 'Папка для загрузок'), h('div.path', h('div.where.cut', { title: `${state.settings.folder}\nСкачанные раньше треки остаются на своём месте` }, h('bdi', state.settings.folder)),
        tool('folder', 'Выбрать папку', async () => {
          const folder = await invoke('pick_folder', { title: 'Папка для загрузок' });
          if (folder) change({ folder });
        }))),
      h('section', h('div.group', option('uncensored', 'music-2', 'Без цензуры', 'Вместо зацензуренных треков VK и Яндекса играют оригиналы'),
        option('offline', 'wifi-off', 'Офлайн-режим', 'Слушайте музыку без интернета'),
        option('tray', 'tray', 'Сворачивать в трей при закрытии', 'Музыка играет дальше, а окно открывает значок у часов'))),
      h('section', h('h3', 'О приложении'), h('div.group', option('autoUpdate', 'downloading', 'Автообновление', 'Новая версия скачивается сама и предлагается к установке'), update.row)))));
    host.lastChild.scrollTop = top;
    if (focused) host.querySelector(`[aria-label="${CSS.escape(focused)}"]`)?.focus();
  };
  on('settings look accounts', () => host.hidden || draw());
  return draw;
}

/** The slider of the time with what has passed on the left and the length on the right. */
function seekLine(long) {
  const text = (ms) => (long && state.look.style === 'neon' ? clock(ms).padStart(5, '0') : clock(ms));
  const [now, all] = [h('span'), h('span')];
  let held = false;
  const line = h('input', { type: 'range', min: 0, max: 1000, value: 0, 'aria-label': 'Перемотка',
    oninput: () => { held = true; show((line.value / 1000) * player.duration); hills.draw(); },
    onchange: () => { held = false; sound.seek((line.value / 1000) * player.duration); } });
  const part = (ms) => (player.duration ? Math.min(1, ms / player.duration) : 0);
  // Between the reports of the player the thumb of the hills glides by itself.
  const hills = wave(long, () => (held ? line.value / 1000 : part(player.position)));
  const show = (ms) => {
    line.style.setProperty('--done', `${part(ms) * 100}%`);
    // Glass counts down, as the app on the phone does.
    all.textContent = state.look.style === 'glass' ? `−${text(Math.max(0, player.duration - ms))}` : text(player.duration);
    if (now.textContent !== text(ms)) {
      now.textContent = text(ms);
      line.setAttribute('aria-valuetext', text(ms));
    }
  };
  const draw = () => {
    if (held) return;
    line.value = Math.round(part(player.position) * 1000);
    show(player.position);
  };
  on('time track state look', draw);
  return h('div.seek', now, h('div.slider', hills.canvas, line), all);
}

/** The icon turns the sound off and on, the slider and the wheel set how loud it is. */
function volume() {
  // After a slider at zero there is no level to come back to, so it is the middle.
  const button = tool('volume-2', 'Выключить звук', () => sound.setVolume(player.volume || 0.5, player.volume > 0 && !player.muted));
  const line = h('input', { type: 'range', min: 0, max: 100, 'aria-label': 'Громкость', oninput: () => sound.setVolume(line.value / 100) });
  const draw = () => {
    const level = player.muted ? 0 : player.volume;
    line.value = level * 100;
    line.style.setProperty('--done', `${level * 100}%`);
    setIcon(button, level === 0 ? 'volume-x' : level < 0.5 ? 'volume-1' : 'volume-2', level === 0 ? 'Включить звук' : 'Выключить звук');
  };
  const node = h('div.volume', { onwheel: (event) => sound.setVolume(Math.max(0, Math.min(100, line.value - Math.sign(event.deltaY) * 5)) / 100) }, button, line);
  on('volume', draw);
  draw();
  return node;
}

/** The buttons both players share; they follow the player by themselves. */
function keys() {
  const all = {
    shuffle: tool('shuffle', 'Перемешать', sound.toggleShuffle),
    back: tool('skip-back', 'Предыдущий трек', sound.previous, 'button.ghost', { solid: true }),
    play: tool('play', 'Играть', sound.toggle, 'button.round', { solid: true }),
    next: tool('skip-forward', 'Следующий трек', () => sound.next(), 'button.ghost', { solid: true }),
    repeat: tool('repeat', 'Повторять', sound.turnRepeat),
    heart: tool('heart', 'Мне нравится', sound.likeCurrent, 'button.ghost.heart'),
    save: tool('download', 'Скачать', () => save(player.track)),
  };
  const draw = () => {
    const { track } = player;
    if (!track) return;
    setIcon(all.play, player.playing ? 'pause' : 'play', player.playing ? 'Пауза' : 'Играть', true);
    all.play.classList.toggle('wait', player.waiting);
    all.shuffle.classList.toggle('on', player.shuffle);
    all.repeat.classList.toggle('on', player.repeat !== 'off');
    setIcon(all.repeat, player.repeat === 'one' ? 'repeat-1' : 'repeat', { off: 'Повторять очередь', all: 'Повторять один трек', one: 'Не повторять' }[player.repeat]);
    all.heart.hidden = !likeable(track);
    all.heart.classList.toggle('on', sound.currentLiked());
    setIcon(all.heart, 'heart', sound.currentLiked() ? 'Больше не нравится' : 'Мне нравится', sound.currentLiked());
    const part = state.coming.get(track.key);
    all.save.disabled = part != null || !!savedOf(track);
    if (part != null) {
      if (all.save.dataset.icon !== 'ring') all.save.replaceChildren(h('span.ring'));
      all.save.dataset.icon = 'ring';
      all.save.firstChild.style.setProperty('--part', part);
    } else setIcon(all.save, savedOf(track) ? 'saved' : 'download', savedOf(track) ? 'Скачано' : 'Скачать');
    all.save.classList.toggle('done', !!savedOf(track));
  };
  on('track state queue liked saved progress', draw);
  draw();
  return all;
}

const title = () => [h('span.cut', player.track.title), badge(player.original)];

export function bar(host, { open, mini }) {
  const names = h('div.texts');
  const cover = h('div');
  const { shuffle, back, play, next, repeat, heart, save } = keys();
  for (const button of [shuffle, repeat]) button.classList.add('extra');
  // Not a button, for there are links in it; the keyboard has the button at the end of the bar.
  const now = h('div.now', { title: 'Открыть плеер', onclick: (event) => event.target.closest('a') || open(), oncontextmenu: (event) => trackMenu(event, player.track) }, cover, names);
  host.append(now, h('div.middle', h('div.keys', shuffle, back, play, next, repeat), seekLine()), h('div.right', heart, save, volume(), tool('picture-in-picture-2', 'Маленький плеер поверх окон', mini), tool('maximize-2', 'Открыть плеер', open)));
  on('track marks', () => {
    const { track } = player;
    host.hidden = !track;
    if (!track) return;
    cover.replaceChildren(art(picture(coverOf(track)), track));
    names.replaceChildren(h('div.title', title()), h('div.by.cut', artists(track)));
  });
}

function spectrum() {
  const canvas = h('canvas', { ariaHidden: 'true' });
  const COUNT = 58;
  let heights = new Array(COUNT).fill(0);
  const draw = () => {
    // The glass theme has the hills of the slider instead.
    if (!canvas.clientWidth) return;
    requestAnimationFrame(draw);
    const [width, height] = [canvas.clientWidth, canvas.clientHeight].map((side) => Math.round(side * devicePixelRatio));
    if (canvas.width !== width || canvas.height !== height) Object.assign(canvas, { width, height });
    const wanted = sound.spectrum(COUNT);
    // The bars fall softer than they rise.
    heights = heights.map((value, at) => Math.max(wanted[at], value * 0.9));
    const paint = canvas.getContext('2d');
    const accent = getComputedStyle(canvas).getPropertyValue('--accent');
    const colors = paint.createLinearGradient(0, 0, width, 0);
    colors.addColorStop(0, `color-mix(in srgb, ${accent} 85%, #d9a6ff)`);
    colors.addColorStop(1, '#2f7be8');
    paint.clearRect(0, 0, width, height);
    paint.fillStyle = colors;
    const step = width / COUNT;
    const thick = step * 0.52;
    heights.forEach((value, at) => {
      const tall = Math.max(thick, value * height);
      paint.beginPath();
      paint.roundRect(at * step, height - tall, thick, tall, thick / 2);
      paint.fill();
    });
  };
  return { canvas, start: () => requestAnimationFrame(draw) };
}

function lyrics() {
  const host = h('div.words-of-song');
  const known = new Map();
  let lines = null;
  let key = null;
  let at = -1;
  let touched = 0;
  host.addEventListener('wheel', () => {
    touched = Date.now();
    host.classList.add('held');
  }, { passive: true });
  const follow = () => {
    if (!lines?.[0] || lines.every((line) => line.start == null)) return;
    const now = lines.findLastIndex((line) => line.start != null && line.start <= player.position + 150);
    if (now === at) return;
    host.children[at]?.classList.remove('on');
    at = now;
    const line = host.children[at];
    line?.classList.add('on');
    // On glass the lines melt away with the distance; the next one with words stays as sharp as this one.
    const next = lines.findIndex((other, place) => place > at && other.text);
    [...host.children].forEach((other, place) => other.style.setProperty('--away', place >= at && place <= next ? 0 : Math.min(4, Math.abs(place - at))));
    // The user reads another place for a while.
    if (Date.now() - touched < 4000) return;
    host.classList.remove('held');
    host.scrollTo({ top: line ? line.offsetTop - host.offsetTop - 12 : 0, behavior: 'smooth' });
  };
  const draw = () => {
    const timed = lines?.some((line) => line.start != null);
    at = -1;
    host.className = `words-of-song ${timed ? 'timed' : 'plain'}`;
    host.replaceChildren(...(lines ?? []).map((line) => h('p', { onclick: timed && (() => sound.seek(line.start)) }, line.text || '♪')));
    host.scrollTop = 0;
    follow();
  };
  const load = async () => {
    const { track } = player;
    if (!track || track.key === key) return;
    key = track.key;
    lines = known.get(key) ?? null;
    draw();
    if (known.has(key)) return;
    try {
      const found = await invoke('lyrics', { track });
      known.set(track.key, found);
      if (key !== track.key) return;
      lines = found;
      draw();
    } catch {
      // Without its words the track plays all the same; the next opening asks again.
      if (key === track.key) key = null;
    }
  };
  return { host, load, follow };
}

function queue() {
  const host = h('ol.ahead');
  const draw = () => host.replaceChildren(...player.queue.slice(player.at, player.at + 100).map((track, step) => {
    const place = player.at + step;
    return h(step ? 'li' : 'li.on', { tabIndex: 0, onclick: (event) => !event.target.closest('button, a') && (step ? sound.jump(place) : sound.toggle()), onkeydown: (event) => event.key === 'Enter' && event.target === event.currentTarget && event.target.click(), oncontextmenu: (event) => trackMenu(event, track) },
      picture(coverOf(track)), h('div.texts', h('div.title', h('span.cut', track.title), badge(isOriginal(track))), h('div.by.cut', artists(track))),
      step ? tool('x', 'Убрать из очереди', () => sound.removeAt(player.queue.indexOf(track))) : beat());
  }));
  return { host, draw };
}

function equalizer() {
  const host = h('div.pop.sound', { hidden: true });
  const draw = () => {
    const { on: active, gains } = player.equalizer;
    const set = (change) => { sound.setEqualizer({ on: true, ...change }); draw(); };
    host.replaceChildren(
      h('div.set', h('div', 'Эквалайзер'), h('input.switch', { type: 'checkbox', role: 'switch', checked: active, 'aria-label': 'Эквалайзер', onchange: (event) => { sound.setEqualizer({ on: event.target.checked }); draw(); } })),
      h('div.bands', sound.BANDS.map((band, at) => h('label', h('span', `${gains[at] > 0 ? '+' : ''}${gains[at]}`),
        h('input', { type: 'range', min: -12, max: 12, step: 1, value: gains[at], style: `--done:${((gains[at] + 12) / 24) * 100}%`, 'aria-label': `${band} Гц`,
          oninput: (event) => {
            event.target.style.setProperty('--done', `${((Number(event.target.value) + 12) / 24) * 100}%`);
            sound.setEqualizer({ on: true, gains: player.equalizer.gains.map((gain, other) => (other === at ? Number(event.target.value) : gain)) });
            event.target.previousSibling.textContent = `${event.target.value > 0 ? '+' : ''}${event.target.value}`;
          }, onchange: draw }), h('span', band < 1000 ? band : `${band / 1000}к`)))),
      h('div.presets', Object.entries(sound.PRESETS).map(([name, preset]) => h(active && preset.every((gain, at) => gain === gains[at]) ? 'button.on' : 'button', { type: 'button', onclick: () => set({ gains: [...preset] }) }, name))));
  };
  return { host, toggle: () => { host.hidden = !host.hidden; if (!host.hidden) draw(); } };
}

export function full(host, { close, mini, screen }) {
  const { shuffle, back, play, next, repeat, heart, save } = keys();
  const [backdrop, name, artist, from] = [h('div.backdrop'), h('h1'), h('div.by.cut'), h('div.from')];
  let cover = picture();
  const [bars, words, ahead, tones] = [spectrum(), lyrics(), queue(), equalizer()];
  const list = h('aside.queue', { 'aria-label': 'Очередь', 'data-tauri-drag-region': true }, h('div.head', { 'data-tauri-drag-region': 'deep' }, h('h2', 'Далее по очереди'), tool('list-x', 'Очистить очередь', sound.clearAhead)), ahead.host,
    h('div.corner', tool('picture-in-picture-2', 'Маленький плеер поверх окон', mini), tool('maximize-2', 'На весь экран', screen)));
  const drag = { 'data-tauri-drag-region': true };
  host.append(backdrop, h('div.stage', drag, h('div.grip.only-mini', { title: 'Перетащить' }, icon('grip')),
    h('div.top', drag, h('div.brand', drag, h('img', { src: 'logo.png', alt: '' }), h('span', 'MusicHub')), tool('picture-in-picture-2', 'Вернуть большое окно', mini, 'button.ghost.only-mini'), tool('chevron-down', 'Свернуть плеер', close)),
    h('div.big', drag, cover, h('div.info', drag, name, artist, from, bars.canvas, seekLine(true),
      h('div.keys', h('div.extra', shuffle), h('div', back, play, next), h('div.extra', repeat), h('div.only-mini', volume()), h('div', heart, save, tool('ellipsis', 'Ещё', (event) => trackMenu(event, player.track), 'button.ghost.extra')))), words.host),
    h('div.bottom', tool('sliders-vertical', 'Эквалайзер', tones.toggle), volume()), tones.host), list);
  // The small player is dragged by any place, so the names lead nowhere there.
  const sign = () => artist.replaceChildren(...(document.body.classList.contains('mini') ? [player.track.artist] : artists(player.track)));
  const draw = () => {
    const { track } = player;
    if (!track || host.hidden) return;
    const large = coverOf(track, true);
    // A URL escapes the quotes that would end the string of the style.
    backdrop.style.backgroundImage = large ? `url("${new URL(large).href}")` : '';
    const fresh = picture(large);
    cover.replaceWith(fresh);
    cover = fresh;
    name.replaceChildren(...title().filter(Boolean));
    sign();
    from.replaceChildren(mark(serviceOf(track)), player.from?.title ?? SERVICES[serviceOf(track)].full);
    ahead.draw();
    words.load();
  };
  on('track marks', () => draw());
  on('mini', sign);
  on('queue', () => host.hidden || ahead.draw());
  on('time', () => host.hidden || words.follow());
  addEventListener('pointerdown', (event) => {
    if (!tones.host.hidden && !tones.host.contains(event.target) && !event.target.closest('.bottom')) tones.toggle();
  });
  on('look', () => host.hidden || bars.start());
  return () => { draw(); bars.start(); };
}

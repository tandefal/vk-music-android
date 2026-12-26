import { h, icon, menu, setIcon, tool } from './dom.js';
import { setLook } from './look.js';
import * as panels from './panels.js';
import { OF_SERVICE, pages } from './pages.js';
import * as sound from './player.js';
import { player } from './player.js';
import { checkAccounts, complain, emit, enabled, invoke, listen, markOriginals, on, refreshSaved, serviceOf, SERVICES, setService, signedAs, state } from './store.js';
import { forgetRows } from './tracks.js';
import * as update from './update.js';

const frame = window.__TAURI__.window.getCurrentWindow();
const $ = (id) => document.getElementById(id);
const [page, query, settings, full] = ['page', 'query', 'settings', 'full'].map($);

/* Pages */
const MENU = { home: ['Главная', 'house'], library: ['Моя музыка', 'music-2'], playlists: ['Плейлисты', 'list-music'], charts: ['Чарты', 'chart-column'], downloads: ['Загрузки', 'download'] };
/** The pages inside of a section keep it marked in the menu. */
const SECTION = { recommended: 'home', recent: 'home', playlist: 'playlists', friends: 'library', person: 'library' };
/** What the field at the top does on the pages it filters; elsewhere it searches for music. */
const FILTERED = { library: 'Поиск в моей музыке...', friends: 'Имя или ссылка на страницу' };
let current = {};
let leave = [];
const visited = [];

function go(name, params = {}) {
  if (current.name && !(current.name === 'search' && name === 'search')) visited.push({ ...current, typed: query.value, top: page.scrollTop });
  if (FILTERED[name]) query.value = '';
  current = { name, params };
  show();
}

/** To the page before, as it was left: with the words in the field and at the same place. */
function goBack() {
  const last = visited.pop();
  if (!last) return;
  query.value = last.typed;
  current = last;
  show(last.top, true);
}

function show(top = 0, back = false) {
  leave.forEach((stop) => stop());
  leave = [];
  forgetRows();
  page.replaceChildren();
  const { name, params } = current;
  const mine = current;
  if (name !== 'search' && !FILTERED[name]) query.value = '';
  query.placeholder = query.ariaLabel = FILTERED[name] ?? 'Поиск музыки...';
  $('clear').hidden = !query.value;
  if (name !== 'search' && !MENU[name]) page.append(h('div.head', { style: 'margin:0 0 6px -8px' }, tool('chevron-left', 'Назад', goBack)));
  pages[name]({ page, params, back, go, search: () => query.value, alive: () => current === mine, listen: (names, run) => leave.push(on(names, run)) });
  drawSide();
  // A long table draws its rows in steps, so the place may come into being only some frames later.
  let [tall, still] = [0, 0];
  const reach = () => {
    if (current !== mine) return;
    page.scrollTop = top;
    still = page.scrollHeight > tall ? 0 : still + 1;
    tall = page.scrollHeight;
    if (still < 10 && page.scrollTop < top - 1) requestAnimationFrame(reach);
  };
  reach();
}

on('open', ({ detail: [name, params] }) => {
  openFull(false);
  // The rows of an artist lead to the page they stand on.
  if (name === 'artist' && current.name === name && current.params.id === params.id) return;
  go(name, params);
  if (name === 'search') {
    query.value = params.query;
    $('clear').hidden = false;
  }
});
// The base of originals has come or was switched off, and these pages have what Yandex has removed.
on('marks', () => ['search', 'artist', 'album'].includes(current.name) && show(page.scrollTop));

/** The button beside «О приложении» shows the scheme it turns on. */
const scheme = tool('sun', '', () => setLook({ theme: state.look.theme === 'dark' ? 'light' : 'dark' }), 'button.scheme');
on('look', () => (state.look.theme === 'dark' ? setIcon(scheme, 'sun', 'Светлая тема') : setIcon(scheme, 'moon', 'Тёмная тема')));

function drawSide() {
  const section = SECTION[current.name] ?? current.name;
  const button = (name, title, picture, active, onclick) => h(active ? 'button.on' : 'button', { type: 'button', title, 'aria-current': active ? 'page' : null, onclick }, icon(picture), title);
  $('pages').replaceChildren(...Object.entries(MENU).map(([name, [title, picture]]) => button(name, title, picture, section === name && settings.hidden, () => {
    query.value = '';
    go(name);
  })));
  $('services').hidden = enabled().length < 2;
  $('services').replaceChildren(...enabled().map((name) => {
    const chosen = name === state.service;
    return tool(name, SERVICES[name].full, () => {
      setService(name);
      if (!OF_SERVICE.includes(current.name)) go('home');
    }, chosen ? 'button.on' : 'button', { 'aria-pressed': `${chosen}` });
  }));
  $('more').replaceChildren(button('settings', 'Настройки', 'settings', !settings.hidden, () => openSettings(settings.hidden)), h('div.foot', button('about', 'О приложении', 'info', false, about), scheme));
}

on('service', () => {
  if (OF_SERVICE.includes(current.name)) show();
  else drawSide();
});
// Another account changes any page: the search shows its results and errors too.
on('signed', () => show());
on('settings', () => {
  // The service that was switched off falls silent and gives its place to another one.
  if (player.playing && !state.settings[serviceOf(player.track)]) sound.toggle();
  if (!state.settings[state.service] && enabled().length) setService(enabled()[0]);
  drawSide();
});
let offline;
on('settings', () => {
  if (offline !== undefined && offline !== state.settings.offline) {
    if (!state.settings.offline) checkAccounts();
    show();
  }
  offline = state.settings.offline;
});

/* Search: some pages are filtered while the user types, elsewhere the services are asked once the typing stops. */
let typing;
function find(entered) {
  clearTimeout(typing);
  const text = query.value.trim();
  if (FILTERED[current.name]) emit('query', entered);
  else if (text.length > 1 && (current.name !== 'search' || current.params.query !== text)) go('search', { query: text, tab: current.params.tab });
}
query.addEventListener('input', () => {
  $('clear').hidden = !query.value;
  clearTimeout(typing);
  if (!query.value && current.name === 'search') goBack();
  else typing = setTimeout(find, FILTERED[current.name] ? 120 : 700);
});
query.addEventListener('keydown', (event) => {
  if (event.key === 'Enter') find(true);
  if (event.key === 'Escape') $('clear').click();
});
$('clear').onclick = () => {
  query.value = '';
  query.dispatchEvent(new Event('input'));
  query.focus();
};

/* Settings and accounts */
const drawSettings = panels.settings(settings, { close: () => openSettings(false) });
function openSettings(open) {
  settings.hidden = !open;
  if (open) drawSettings();
  drawSide();
}
$('profile').onclick = (event) => menu(event, [
  ...enabled().map((name) => ({ name: `${SERVICES[name].name}: ${signedAs(name)}`, icon: name, run: () => openSettings(true) })),
  null, { name: 'Настройки', icon: 'settings', run: () => openSettings(true) }]);

function about() {
  const dialog = h('dialog', { 'aria-label': 'О приложении', onclose: () => dialog.remove() }, h('form.about-app', { method: 'dialog' },
    h('img', { src: 'logo.png', alt: '' }), h('h2', { style: 'margin:0' }, `MusicHub ${state.version}`), h('p', 'VK, Яндекс Музыка и YouTube в одном окне'),
    h('p', { style: 'font-size:12.5px;color:var(--dim)' }, 'Неофициальный клиент. Оригиналы без цензуры — из открытой базы F_ckCensor, иконки — Material Symbols и Lucide.'),
    h('div.buttons', h('button.quiet', { type: 'button', onclick: () => invoke('open_page').catch(complain) }, icon('external-link'), 'Страница проекта'), h('button.main', 'Закрыть'))));
  document.body.append(dialog);
  dialog.showModal();
}

/* Players */
const drawFull = panels.full(full, { close: () => openFull(false), mini: () => setMini(!document.body.classList.contains('mini')), screen: async () => frame.setFullscreen(!(await frame.isFullscreen())) });
async function openFull(open) {
  full.hidden = !open;
  if (open) drawFull();
  else if (await frame.isFullscreen()) frame.setFullscreen(false);
}
panels.bar($('bar'), { open: () => openFull(true), mini: () => setMini(true) });

/** The small player is the player over the whole window, made small; from the bar it opens and closes together with it. */
let overPages = false;
const isMini = () => document.body.classList.contains('mini');
async function setMini(on) {
  if (on) overPages = full.hidden;
  if (on && overPages) await openFull(true);
  document.body.classList.toggle('mini', on);
  emit('mini');
  await invoke('set_mini', { on }).catch(complain);
  if (!on && overPages) openFull(false);
}
// All of it can be dragged, but for the buttons, and a double click brings the big window back.
addEventListener('mousedown', (event) => {
  if (!isMini() || event.button || event.target.closest('button, input')) return;
  event.stopImmediatePropagation();
  event.preventDefault();
  if (event.detail === 2) setMini(false);
  else frame.startDragging();
}, true);

/* Window and keys */
$('minimize').onclick = () => frame.minimize();
$('maximize').onclick = () => frame.toggleMaximize();
$('close').onclick = () => frame.close();
addEventListener('contextmenu', (event) => event.target.matches('input') || event.preventDefault());
addEventListener('keydown', (event) => {
  const { key, ctrlKey } = event;
  const free = !event.target.closest('input, button, dialog, [tabindex="0"]');
  if (ctrlKey && key === 'f') {
    if (isMini()) setMini(false);
    openFull(false);
    query.focus();
    query.select();
  } else if (ctrlKey && key === 'ArrowRight' && event.target !== query) sound.next();
  else if (ctrlKey && key === 'ArrowLeft' && event.target !== query) sound.previous();
  else if (key === ' ' && free) sound.toggle();
  else if (key === 'Escape' && !full.hidden && !document.querySelector('dialog, .menu')) isMini() ? setMini(false) : openFull(false);
  // The browser would reload or print the app.
  else if (key !== 'F5' && !(ctrlKey && ['r', 'p', 'j', 'g', 'u', 's'].includes(key))) return;
  event.preventDefault();
});
on('state', () => document.body.classList.toggle('paused', !player.playing));
on('state track', () => invoke('report', { playing: player.track ? player.playing : null }));
listen('toggle', sound.toggle);
on('track', () => {
  sound.describe();
  const { track } = player;
  frame.setTitle(track ? `${track.title} — ${track.artist}` : 'MusicHub');
});

/* Start */
setLook({});
const kept = await invoke('start', { agent: navigator.userAgent });
Object.assign(state, { version: kept.version, settings: kept.settings, playlists: kept.playlists });
await refreshSaved(kept.saved);
sound.restore();
emit('settings');
go('home');
listen('progress', ({ payload }) => {
  state.coming.set(payload.key, payload.part);
  emit('progress', payload);
});
listen('saved', () => refreshSaved());
listen('originals', markOriginals);
markOriginals();
if (!state.settings.offline) checkAccounts();
update.watch();

/** New versions, as in the Android app: looked for by itself, downloaded quietly and then offered in a card. */
import { h, icon, toast } from './dom.js';
import { player, toggle } from './player.js';
import { invoke, listen, on, state } from './store.js';

const LABELS = {
  idle: () => 'Проверить обновление', checking: () => 'Проверяем обновления…', found: () => `Скачать обновление ${version}`,
  loading: () => `Скачиваем обновление… ${Math.round(part * 100)} %`, ready: () => 'Обновить и перезапустить',
};
const RUNS = { idle: () => check(true), found: () => load(true), ready: restart };
let stage = 'idle';
let version = null;
let part = 0;

const label = h('span');
/** The row of the settings; one for all their drawings, so the progress goes on in it. */
export const row = h('button.set', { type: 'button', onclick: () => RUNS[stage]?.() }, h('span.spot', icon('update')), h('div', label, h('small')));

function turn(next) {
  stage = next;
  label.textContent = LABELS[stage]();
  row.querySelector('small').textContent = `Версия ${state.version}`;
  row.disabled = !RUNS[stage];
}

/** By hand every outcome gets a word. By itself the app says nothing about a missing connection and tries again later. */
async function check(byHand) {
  turn('checking');
  try {
    version = await invoke('check_update');
    turn(version ? 'found' : 'idle');
    if (byHand && !version) toast('Обновлений нет');
    return true;
  } catch (error) {
    turn('idle');
    if (byHand) toast(error.kind === 'network' ? error.message : 'Не удалось проверить обновление');
    return false;
  }
}

async function load(byHand) {
  part = 0;
  turn('loading');
  try {
    await invoke('load_update');
    turn('ready');
    offer();
  } catch {
    turn('found');
    if (byHand) toast('Не удалось скачать или проверить обновление');
  }
}

/** «Позже» hides the card until the next start; the settings still have the button. */
function offer() {
  const card = h('div.update', h('span.spot', icon('update')), h('div', h('b', 'Обновление готово к установке'), h('small', `Версия ${version} уже скачана`)),
    h('button.link', { type: 'button', onclick: () => card.remove() }, 'Позже'), h('button.main', { type: 'button', onclick: restart }, 'Обновить'));
  document.getElementById('toasts').prepend(card);
}

function restart() {
  // A pause writes down the place in the track, and the next start goes on from it.
  if (player.playing) toggle();
  setTimeout(() => invoke('restart').catch((error) => toast(error.message)), 300);
}

const REST = 6 * 60 * 60_000;
export function watch() {
  let last = -REST;
  const look = async () => {
    if (!state.settings.autoUpdate || state.settings.offline || !['idle', 'found'].includes(stage) || performance.now() - last < REST) return;
    if (!await check()) return;
    last = performance.now();
    if (stage === 'found') load();
  };
  turn('idle');
  listen('update', ({ payload }) => { part = payload; turn('loading'); });
  on('settings', look);
  // The app may stay in the tray for days.
  setInterval(look, 15 * 60_000);
  look();
}

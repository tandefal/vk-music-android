/** The menu of the icon near the clock, in a window of its own: src/tray.rs shows it at the pointer. */
import { arrows, h, icon } from './dom.js';
import { setLook } from './look.js';
import { invoke, listen } from './store.js';

const menu = document.getElementById('menu');
const choose = (choice) => invoke('choose', { choice });
const item = (name, picture, choice, more) => h('button', { type: 'button', role: 'menuitem', onclick: () => choose(choice), ...more }, icon(picture, choice === 'toggle'), h('span.cut', name));

/** `playing` is null while the player is empty. */
function draw(playing) {
  menu.replaceChildren(item('Открыть', 'maximize-2', 'open'), h('hr'),
    playing ? item('Пауза', 'pause', 'toggle') : item('Продолжить', 'play', 'toggle', { disabled: playing === null }), h('hr'), item('Выход', 'power', 'quit'));
}

setLook({});
// The window of the player keeps the look; what it changes comes here at once.
addEventListener('storage', ({ key }) => key === 'look' && setLook(JSON.parse(localStorage.look)));
addEventListener('keydown', (event) => {
  if (event.key === 'Escape') choose('none');
  else arrows(event, menu);
});
addEventListener('contextmenu', (event) => event.preventDefault());
listen('playing', ({ payload }) => draw(payload));
draw(await invoke('playing'));

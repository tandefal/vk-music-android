/** How the app looks: two themes, each with its own icons, accents and styles in `glass.css` and `style.css`. */
import { sprite } from './dom.js';
import { emit, state, write } from './store.js';

/** «Жидкое стекло» is the default style of the Android app, «Неон» follows the concept picture. */
export const STYLES = { glass: 'Жидкое стекло', neon: 'Неон' };

/** The shade for the dark scheme and the one for the light scheme. Those of the glass are the accents of the Android app. */
const ACCENTS = {
  glass: {
    Синий: ['#3a80fa', '#2f6fe8'], Фиолетовый: ['#9b6bff', '#6e40e0'], Розовый: ['#ff5c9a', '#d6336c'], Красный: ['#ff5a52', '#d32f2f'],
    Оранжевый: ['#ff8a3d', '#e0661a'], Жёлтый: ['#ffcc00', '#b88a00'], Зелёный: ['#3dd68c', '#1e9e5a'], Бирюзовый: ['#2ec4c9', '#00838f'],
  },
  neon: {
    Фиолетовый: ['#7b5cfe', '#7b5cfe'], Синий: ['#1782fd', '#1782fd'], Розовый: ['#fe2977', '#fe2977'], Оранжевый: ['#f5820b', '#f5820b'],
    Зелёный: ['#0db662', '#0db662'], Голубой: ['#00b4e0', '#00b4e0'],
  },
};

const shade = (pair) => pair[state.look.theme === 'light' ? 1 : 0];
export const accents = () => Object.entries(ACCENTS[state.look.style]).map(([name, pair]) => ({ name, color: shade(pair) }));
export const accent = () => state.look.accents[state.look.style];

/** How bright a colour looks, from 0 to 1. */
const luminance = (color) => [1, 3, 5].map((at) => parseInt(color.slice(at, at + 2), 16) / 255)
  .map((part) => (part <= 0.04045 ? part / 12.92 : ((part + 0.055) / 1.055) ** 2.4))
  .reduce((sum, part, at) => sum + part * [0.2126, 0.7152, 0.0722][at], 0);

export function setLook(change) {
  Object.assign(state.look, change);
  write('look', state.look);
  const root = document.documentElement;
  const color = shade(ACCENTS[state.look.style][accent()]);
  Object.assign(root.dataset, { style: state.look.style, theme: state.look.theme });
  root.style.setProperty('--accent', color);
  // Bright accents get dark letters.
  root.style.setProperty('--on-accent', luminance(color) > 0.36 ? '#000' : '#fff');
  for (const use of document.querySelectorAll('use')) use.setAttribute('href', use.getAttribute('href').replace(/^[^#]*/, sprite()));
  emit('look');
}

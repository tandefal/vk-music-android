const SVG = 'http://www.w3.org/2000/svg';

/** h('button.main', { onclick }, icon('play'), 'Слушать'). Strings become text and never markup: titles come from the services. */
export function h(spec, props, ...children) {
  const [tag, ...classes] = spec.split('.');
  const node = document.createElement(tag);
  if (classes.length) node.className = classes.join(' ');
  if (props == null || props instanceof Node || typeof props !== 'object' || Array.isArray(props)) {
    children.unshift(props);
    props = {};
  }
  for (const [name, value] of Object.entries(props)) {
    if (value == null || value === false) continue;
    if (name.startsWith('on')) node.addEventListener(name.slice(2), value);
    else if (name === 'style') node.style.cssText = value;
    else if (name in node) node[name] = value;
    else node.setAttribute(name, value === true ? '' : value);
  }
  node.append(...children.flat(Infinity).filter((child) => child != null && child !== false));
  return node;
}

/** Each theme has a set of icons of its own under the same names. */
export const sprite = () => (document.documentElement.dataset.style === 'glass' ? 'icons-glass.svg' : 'icons.svg');

export function icon(name, solid) {
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('class', 'icon');
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(SVG, 'use');
  use.setAttribute('href', `${sprite()}#${name}${solid ? '-solid' : ''}`);
  svg.append(use);
  return svg;
}

/** A round or square button with only an icon needs words for the tooltip and the screen reader. */
export const tool = (name, title, onclick, spec = 'button.ghost', { solid, ...more } = {}) => h(spec, { type: 'button', title, 'aria-label': title, onclick, ...more }, icon(name, solid));

export function setIcon(button, name, title, solid) {
  if (button.dataset.icon === `${name}${solid}`) return;
  button.dataset.icon = `${name}${solid}`;
  button.replaceChildren(icon(name, solid));
  if (title) button.title = button.ariaLabel = title;
}

export function picture(link, name = 'music-2') {
  const image = link && h('img', { src: link, alt: '', loading: 'lazy', decoding: 'async', referrerPolicy: 'no-referrer', draggable: false });
  image?.addEventListener('error', () => image.remove());
  return h('div.cover', icon(name), image);
}

export const clock = (ms) => {
  const seconds = Math.floor((ms || 0) / 1000);
  const [hours, minutes] = [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60];
  const tail = String(seconds % 60).padStart(2, '0');
  return hours ? `${hours}:${String(minutes).padStart(2, '0')}:${tail}` : `${minutes}:${tail}`;
};

const plural = new Intl.PluralRules('ru');
export const count = (number, one = 'трек', few = 'трека', many = 'треков') =>
  `${number.toLocaleString('ru')} ${{ one, few }[plural.select(number)] ?? many}`;

export function toast(message, action, run) {
  const node = h('div', message, action && h('button', { type: 'button', onclick: () => { node.remove(); run(); } }, action));
  const host = document.getElementById('toasts');
  if (host.lastChild?.firstChild?.textContent === message) host.lastChild.remove();
  host.append(node);
  setTimeout(() => node.remove(), action ? 8000 : 4500);
}

/** The arrow keys walk over the buttons of a menu. Returns whether the key was one of them. */
export function arrows(event, node) {
  const step = { ArrowDown: 1, ArrowUp: -1 }[event.key];
  if (!step) return false;
  const all = [...node.querySelectorAll('button:enabled')];
  const at = all.indexOf(document.activeElement);
  all.at((at < 0 && step < 0 ? -1 : at + step) % all.length).focus();
  event.preventDefault();
  return true;
}

/** items: { name, icon, run } or null for a line. */
export function menu(event, items) {
  event.preventDefault();
  document.querySelector('.menu')?.remove();
  const node = h('div.menu.pop', { role: 'menu' }, items.map((item) => item
    ? h('button', { type: 'button', role: 'menuitem', onclick: () => { close(); item.run(); } }, item.icon ? icon(item.icon) : null, h('span.cut', item.name))
    : h('hr')));
  const close = () => { node.remove(); removeEventListener('pointerdown', outside, true); removeEventListener('keydown', keys, true); };
  const outside = (event) => node.contains(event.target) || close();
  const keys = (event) => {
    if (event.key === 'Escape') close();
    else if (!arrows(event, node)) return;
    event.preventDefault();
    event.stopPropagation();
  };
  document.body.append(node);
  // From the keyboard there is no pointer, so the menu opens at the button.
  const from = event.clientX ? { x: event.clientX, y: event.clientY } : event.target.getBoundingClientRect();
  node.style.left = `${Math.max(8, Math.min(from.x, innerWidth - node.offsetWidth - 8))}px`;
  node.style.top = `${Math.max(8, Math.min(from.y, innerHeight - node.offsetHeight - 8))}px`;
  node.querySelector('button')?.focus({ preventScroll: true });
  addEventListener('pointerdown', outside, true);
  addEventListener('keydown', keys, true);
}

/** Resolves with the text of the input, with true without one, or with null when cancelled. */
export function ask({ title, text, value, action }) {
  return new Promise((resolve) => {
    const input = value != null && h('input', { type: 'text', value, maxLength: 80, required: true, 'aria-label': title });
    const form = h('form', { method: 'dialog' }, h('h2', title), text && h('p', text), input, h('div.buttons',
      h('button.quiet', { type: 'button', onclick: () => dialog.close() }, 'Отмена'), h('button.main', { value: 'yes' }, action)));
    const dialog = h('dialog', { onclose: () => {
      dialog.remove();
      resolve(dialog.returnValue === 'yes' ? (input ? input.value.trim() || null : true) : null);
    } }, form);
    document.body.append(dialog);
    dialog.showModal();
    input?.select?.();
  });
}

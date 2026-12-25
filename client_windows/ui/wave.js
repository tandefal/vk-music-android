/** The seek bar of the Android app, `WaveSlider`: hills of light stand on the played part, drift to the thumb and swell with
 *  the bass while the music sounds, and lie down in a pause. It only draws; the slider over it does the rest. */
import { h } from './dom.js';
import { bass, player } from './player.js';
import { on } from './store.js';

/** Back to front: the height, the width as a share of the played part and how fast the hill rises and falls by itself. */
const HILLS = [[1, 0.2, 3], [0.9, 0.17, 4.2], [1, 0.19, 2.2], [0.85, 0.15, 3.5], [0.75, 0.13, 2.7], [0.6, 0.2, 4.8]];
/** A dark and a light veil, the accent lightened, salmon, a warmer turn of it and peach. */
const SHADES = ['rgb(0 0 0 / .28)', 'rgb(255 255 255 / .3)', 'color-mix(in srgb, color-mix(in srgb, var(--accent), white 20%) 90%, transparent)',
  'color-mix(in srgb, color-mix(in srgb, var(--accent), white 45%) 85%, transparent)', 'hsl(from var(--accent) calc(h + 27) calc(s * .8) max(l, 66%) / .9)',
  'color-mix(in srgb, color-mix(in srgb, var(--accent), white 70%) 80%, transparent)'];

const clamp = (value) => Math.max(0, Math.min(1, value));
const ease = (value) => clamp(value) ** 2 * (3 - 2 * clamp(value));

/** `place` tells where the thumb stands, from 0 to 1; `long` is the bar of the big player with its high hills. */
export function wave(long, place) {
  const canvas = h('canvas.wave', { ariaHidden: 'true' });
  const [radius, line, rise] = long ? [9, 4, 44] : [7, 3, 13];
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
  let colors;
  let [up, peak, swell, time, last] = [0, 0, 0, 0, 0];
  let running = false;

  const draw = () => {
    const [width, height] = [canvas.clientWidth, canvas.clientHeight];
    // The other theme has a plain slider.
    if (!width) return;
    if (!colors) {
      const read = (color) => { canvas.style.color = color; return getComputedStyle(canvas).color; };
      colors = { hills: SHADES.map(read), accent: read('var(--accent)'), glow: read('color-mix(in srgb, var(--accent) 45%, transparent)'), none: read('color-mix(in srgb, var(--accent) 0%, transparent)'), rest: read('color-mix(in srgb, var(--text) 20%, transparent)') };
    }
    const scale = devicePixelRatio;
    if (canvas.width !== Math.round(width * scale) || canvas.height !== Math.round(height * scale)) Object.assign(canvas, { width: width * scale, height: height * scale });
    const paint = canvas.getContext('2d');
    paint.setTransform(scale, 0, 0, scale, 0, 0);
    paint.clearRect(0, 0, width, height);
    paint.lineCap = 'round';
    const y = height - radius * 1.8;
    const end = radius + (width - 2 * radius) * clamp(place());
    const stroke = (from, to, thick, color) => {
      if (to <= from) return;
      Object.assign(paint, { lineWidth: thick, strokeStyle: color });
      paint.beginPath();
      paint.moveTo(from, y);
      paint.lineTo(to, y);
      paint.stroke();
    };
    // The rest starts a little past the thumb; what is loaded already shows brighter.
    stroke(end + radius + 4, width - radius, line * 0.8, colors.rest);
    stroke(end + radius + 4, radius + (width - 2 * radius) * player.buffered, line * 0.8, colors.rest);

    const lift = still ? (player.playing ? 0.8 : 0) : up * (0.35 + 0.85 * swell);
    const played = end - radius;
    // Near the start the hills are lower, and each thins out at both ends of the line.
    // At the strongest beat they reach a fifth higher than `rise`, and the small window has less room for them.
    const top = Math.min(rise, y / 1.25) * lift * Math.min(1, played / 80);
    const taper = Math.min(24, played * 0.2);
    HILLS.forEach(([high, wide, speed], index) => {
      const at = ((index + 0.5) / HILLS.length + time / 5) % 1;
      const tall = top * high * ease(at / 0.15) * ease((1 - at) / 0.15) * (0.6 + 0.4 * Math.sin(time * speed + index * 1.7));
      if (tall < 0.5) return;
      const center = played * at;
      const sigma = Math.max(6, Math.min(long ? 64 : 48, played * wide));
      const [from, to] = [Math.max(0, center - 3 * sigma), Math.min(played, center + 3 * sigma)];
      paint.fillStyle = colors.hills[index];
      paint.beginPath();
      paint.moveTo(radius + from, y - line / 2);
      for (let step = 0; step <= 32; step++) {
        const x = from + ((to - from) * step) / 32;
        paint.lineTo(radius + x, y - line / 2 - tall * Math.exp(-(((x - center) / sigma) ** 2)) * ease(x / taper) * ease((played - x) / taper));
      }
      paint.lineTo(radius + to, y - line / 2);
      paint.fill();
    });
    stroke(radius, end, line, colors.accent);

    const light = paint.createRadialGradient(end, y, 0, end, y, radius * 1.8);
    light.addColorStop(0, colors.glow);
    light.addColorStop(1, colors.none);
    for (const [size, color] of [[radius * 1.8, light], [radius, colors.accent]]) {
      paint.fillStyle = color;
      paint.beginPath();
      paint.arc(end, y, size, 0, 2 * Math.PI);
      paint.fill();
    }
    Object.assign(paint, { lineWidth: radius * 0.2, strokeStyle: '#fff' });
    paint.beginPath();
    paint.arc(end, y, radius * 0.64, 0, 2 * Math.PI);
    paint.stroke();
  };

  const move = (now) => {
    const step = Math.min(0.05, (now - last) / 1000);
    last = now;
    const heard = player.playing && !player.waiting;
    // The hills rise within a second and lie down within a third of it; the swell jumps with a hit and drops fast.
    up = clamp(up + (heard ? step : -3 * step));
    peak = Math.max(heard ? bass() : 0, peak - step * 4);
    swell += (peak - swell) * Math.min(1, step * 14);
    time += step;
    draw();
    running = canvas.clientWidth > 0 && (player.playing || up > 0);
    if (running) requestAnimationFrame(move);
  };
  const run = () => {
    draw();
    if (running || still || !player.playing || !canvas.clientWidth) return;
    running = true;
    last = performance.now();
    requestAnimationFrame(move);
  };
  on('state track time', run);
  on('look', () => { colors = null; run(); });
  new ResizeObserver(run).observe(canvas);
  return { canvas, draw };
}

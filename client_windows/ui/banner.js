/** The living picture of the main page. Each theme paints it in its own way, and both swell with the bass. */
import { bass, player } from './player.js';
import { state } from './store.js';

const HEAD = `
precision highp float;
uniform vec2 size;
uniform float time, pulse;
uniform vec3 colors[7];

// The corners are numbered with whole numbers, so each gets the same value from all four of its cells on any GPU.
float hash(float n) { return fract(sin(n) * 43758.5453); }
float noise(vec2 p) {
  vec2 i = floor(p), f = fract(p), u = f * f * (3. - 2. * f);
  float n = i.x + 157. * i.y;
  return mix(mix(hash(n), hash(n + 1.), u.x), mix(hash(n + 157.), hash(n + 158.), u.x), u.y);
}
`;

/** «Неон»: threads of silk in smoke, from the first colour to the second. */
const SILK = `${HEAD}
float fbm(vec2 p) {
  float v = 0., a = .5;
  for (int i = 0; i < 4; i++) { v += a * noise(p); p = mat2(1.6, -1.2, 1.2, 1.6) * p + 11.; a *= .5; }
  return v;
}
// A veil of silk: threads side by side, each a little later along the same wave than the one before it.
vec2 veil(vec2 uv, float seed, float t, float tilt, float mid, float wide) {
  float light = 0., haze = 0.;
  for (int i = 0; i < 26; i++) {
    float s = float(i) / 25.;
    float x = uv.x * 2.6 + seed;
    float bend = noise(vec2(x + s * .55, seed + t + s * .9)) - .5;
    float fold = noise(vec2(x * 2.1 - s * 1.3, seed * 3. - t * 1.4 + s * 1.7)) - .5;
    float y = mid + tilt * (uv.x - .7) + .95 * bend + .34 * fold + (s - .5) * wide * (.35 + 1.3 * noise(vec2(x * 1.2, seed + 7. + t)));
    float d = abs(uv.y - y);
    light += .0016 / (d + .0022);
    haze += exp(-d * d * 90.);
  }
  return vec2(light, haze) / 26.;
}
void main() {
  vec3 near = colors[0], far = colors[1];
  vec2 uv = gl_FragCoord.xy / size;
  float t = time * .03;
  // The air is not still: it bends the threads into curls.
  vec2 warp = vec2(fbm(uv * vec2(3.4, 1.5) + t), fbm(uv * vec2(3.4, 1.5) + 9. - t)) - .5;
  vec2 curl = vec2(fbm(uv * vec2(7., 3.) + 2.5 * warp - t), fbm(uv * vec2(7., 3.) + 2.5 * warp + 5.)) - .5;
  vec2 p = uv + .22 * warp + .1 * curl;
  float left = smoothstep(.17, .52, uv.x + .35 * warp.x + .1 * curl.y);
  vec2 a = veil(p, 3.7, t, -.35, .52, .5), b = veil(p, 11.3, -t * .8, .5, .5, .42), c = veil(p, 23.1, t * 1.2, .1, .48, .8);
  float turn = uv.x + .45 * warp.y;
  vec3 deep = near * near, sea = far * far;
  vec3 tint = mix(deep, sea, smoothstep(.48, .74, turn)), other = mix(deep, sea, smoothstep(.6, .9, turn));
  float air = fbm(uv * vec2(5., 2.4) + 3. * warp + 3. + t);
  air = .12 + 3.6 * air * air;
  vec3 light = tint * (a.x * 4.6 + a.y * 1.05) + other * (b.x * 4.2 + b.y * .95) + mix(deep, tint, .5) * (c.x * 2.4 + c.y * .4);
  light *= left * air * (1. + .8 * pulse);
  light += mix(mix(near, far, smoothstep(.48, .74, turn)), vec3(1.), .3) * pow((a.x + b.x) * left * air, 2.) * (4. + 4. * pulse);
  vec2 cell = floor(gl_FragCoord.xy / 2.);
  float spark = step(.9994, hash(cell.x + cell.y * 311.)) * (.5 + .5 * sin(time * .8 + cell.x));
  light += tint * spark * smoothstep(.05, .4, uv.x);
  // Bright places melt together instead of burning out.
  gl_FragColor = vec4(vec3(.018, .025, .07) + 1. - exp(-light * 1.45), 1.);
}`;

/** «Жидкое стекло»: the drifting lights and the glowing lines of the Mix of the Android app, `MixBackdrop` and `LINES_SHADER`. */
const LINES = `${HEAD}
uniform float dark;

float fbm(vec2 p) {
  float v = 0., a = .5;
  for (int i = 0; i < 4; i++) { v += a * noise(p); p = vec2(1.6 * p.x + 1.2 * p.y, -1.2 * p.x + 1.6 * p.y); a *= .5; }
  return v;
}
// A light is brightest in the middle and has under a half of it left half way to its edge.
vec4 glow(vec4 under, vec2 p, vec3 color, vec2 at, float radius, float speed, float phase, float beat) {
  float angle = time * speed + phase, swell = pulse * beat;
  at += vec2(.3 * cos(angle), .16 * sin(angle * 1.3));
  float d = length((p - at) * vec2(.62, 1.)) / (radius * (1.12 + .06 * sin(time * 1.7 + phase) + .35 * swell));
  float a = d < .5 ? mix(1., .45, d * 2.) : mix(.45, 0., min(1., d * 2. - 1.));
  a *= min(1., mix(.5, .75, dark) * (.8 + .4 * swell));
  return vec4(color * a, a) + under * (1. - a);
}
void main() {
  vec2 uv = vec2(gl_FragCoord.x, size.y - gl_FragCoord.y) / size;
  // The phone has the lights in the middle of the screen, here they stand beside the words.
  vec2 p = (uv - vec2(.64, .5)) * vec2(size.x / size.y, 1.);
  vec4 light = glow(vec4(0.), p, colors[0], vec2(-.62, -.16), .55, .6, 0., 1.);
  light = glow(light, p, colors[1], vec2(.72, -.06), .5, .46, 1.7, .6);
  light = glow(light, p, colors[2], vec2(.2, .2), .56, .37, 3.4, .85);
  light = glow(light, p, colors[3], vec2(-.22, .06), .46, .66, 5.1, .5);

  // Noise folded into itself flows like smoke; thin lines along its level curves are the lines of light.
  float a = time * .05235988;
  vec2 s = p * vec2(1.05, 2.2);
  vec2 drift1 = 2.5 * vec2(cos(a), sin(a)), drift2 = 2. * vec2(cos(2. * a + 1.), sin(3. * a));
  vec2 q = vec2(fbm(s + drift1), fbm(s + vec2(5.2, 1.3) - drift1));
  vec2 r = vec2(fbm(s + 3.5 * q + vec2(1.7, 9.2) + drift2), fbm(s + 3.5 * q + vec2(8.3, 2.8) - drift2));
  float f = fbm(s + 3. * r);
  float d = (p.y - .18 * sin(p.x * 2.5 + 2. * a) - .5 * (q.x - .5)) / .4;
  float band = exp(-d * d);
  float haze = smoothstep(.35, .85, f) * band;
  float w = sin((p.y + 1.1 * (q.y - .5) + 1.6 * (r.x - .5)) * 24. + 3. * a);
  float strands = pow(1. - abs(w), 14.) * smoothstep(.3, .7, f) * band;
  float alpha = clamp((.6 * haze + strands) * mix(.7, 1., dark) * (1. + .8 * pulse), 0., 1.);
  vec3 smoke = mix(mix(colors[4], colors[5], smoothstep(.3, .7, r.y)), colors[6], clamp(strands * 2., 0., 1.));
  light = vec4(smoke * alpha, alpha) + light * (1. - alpha);

  gl_FragColor = light * smoothstep(.1, .46, uv.x) * smoothstep(0., .2, uv.y) * (1. - smoothstep(.8, 1., uv.y));
}`;

/** Per theme and service. The glass ones are those of the app: four lights, the haze, its second colour and the lines. */
const COLORS = {
  neon: { vk: ['#8a35ff', '#1c8dff'], yandex: ['#ff7a14', '#ff2f86'], youtube: ['#ff2a48', '#8a35ff'], chart: ['#10b8c4', '#5a57ff'] },
  glass: {
    vk: ['#b548c6', '#1fa67a', '#3a80fa', '#7b4dff', '#7b4dff', '#b548c6', '#7fd8ff', '#5b2fe0'],
    yandex: ['#ffcc00', '#ff7a00', '#ff3d6e', '#b548c6', '#ff7a00', '#ff3d6e', '#ffe08a', '#e0440e'],
    youtube: ['#ff0033', '#ff6a3d', '#d5006d', '#7b2ff7', '#ff0033', '#d5006d', '#ffb3a7', '#c4002b'],
    chart: ['#2ec4c9', '#3a80fa', '#1fa67a', '#7b4dff', '#3a80fa', '#2ec4c9', '#a8f0ff', '#00838f'],
  },
};

const rgb = (color) => [1, 3, 5].map((at) => parseInt(color.slice(at, at + 2), 16) / 255);

/** Returns a function that shows another subject, a service or «chart». It stops by itself when the canvas leaves the page. */
export function banner(canvas, subject) {
  const { style, theme } = state.look;
  const glass = style === 'glass';
  const palette = (subject) => {
    const colors = [...COLORS[style][subject]];
    // The lines have a shade of their own on a light window.
    if (glass) colors[6] = colors[theme === 'light' ? 7 : 6];
    return Array.from({ length: 7 }, (_, at) => rgb(colors[at] ?? colors[0])).flat();
  };
  const gl = canvas.getContext('webgl', { antialias: false, depth: false, powerPreference: 'low-power' });
  // Without a GPU the banner keeps its plain background.
  if (!gl) return () => {};
  const program = gl.createProgram();
  for (const [type, text] of [[gl.VERTEX_SHADER, 'attribute vec2 at; void main() { gl_Position = vec4(at, 0., 1.); }'], [gl.FRAGMENT_SHADER, glass ? LINES : SILK]]) {
    const shader = gl.createShader(type);
    gl.shaderSource(shader, text);
    gl.compileShader(shader);
    if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) console.error(gl.getShaderInfoLog(shader));
    gl.attachShader(program, shader);
  }
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) return () => {};
  gl.useProgram(program);
  gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
  gl.enableVertexAttribArray(0);
  gl.vertexAttribPointer(gl.getAttribLocation(program, 'at'), 2, gl.FLOAT, false, 0, 0);
  const uniform = Object.fromEntries(['size', 'time', 'pulse', 'colors', 'dark'].map((name) => [name, gl.getUniformLocation(program, name)]));
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches;

  let target = palette(subject);
  let colors = target;
  let last = 0;
  let time = 160;
  let beat = 0;
  const draw = (now) => {
    if (!canvas.isConnected) return gl.getExtension('WEBGL_lose_context')?.loseContext();
    if (!still) requestAnimationFrame(draw);
    // The picture is soft: half of the points at half of the frames look the same and spare the battery.
    if (now - last < 30) return;
    const step = Math.min(0.1, (now - last) / 1000);
    last = now;
    const [width, height] = [canvas.clientWidth, canvas.clientHeight].map((side) => Math.round(side * Math.min(devicePixelRatio, 1.5) * (glass ? 0.8 : 0.6)));
    if (!width || !height) return;
    if (canvas.width !== width || canvas.height !== height) Object.assign(canvas, { width, height });
    beat = Math.max(bass() ** 2 * 1.4, beat * 0.9);
    // On glass the lights nearly stop without music and rush along with a hit, as on the phone.
    time += still ? 0 : step * (glass ? (player.playing ? 1 : 0.25) * (1 + 2 * beat) : 1);
    colors = colors.map((value, at) => value + (target[at] - value) * (still ? 1 : 0.09));
    gl.viewport(0, 0, width, height);
    gl.uniform2f(uniform.size, width, height);
    gl.uniform1f(uniform.time, time);
    gl.uniform1f(uniform.pulse, still ? 0 : beat);
    gl.uniform1f(uniform.dark, theme === 'light' ? 0 : 1);
    gl.uniform3fv(uniform.colors, colors);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  };
  // Those who asked Windows for less motion get a picture, drawn anew only when something changes.
  if (still) new ResizeObserver(() => draw(last + 100)).observe(canvas);
  else requestAnimationFrame(draw);
  return (subject) => {
    target = palette(subject);
    if (still) draw(last + 100);
  };
}

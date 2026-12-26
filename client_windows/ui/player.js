import { complain, emit, invoke, isLiked, List, list, remember, serviceOf, state, toggleLike, write } from './store.js';

/** Bands and presets are those of the Android app. */
export const BANDS = [60, 230, 910, 3600, 14000];
export const PRESETS = {
  Обычный: [0, 0, 0, 0, 0], Бас: [6, 4, 0, 0, 0], Вокал: [-2, 0, 3, 3, 1], Рок: [4, 2, -2, 2, 4], Поп: [-1, 2, 3, 1, -1], Электроника: [4, 1, 0, 2, 4],
};
/** A queue of an endless mix keeps this many tracks. */
const LONGEST_MIX = 100;

const audio = new Audio();
audio.crossOrigin = 'anonymous';
audio.preload = 'auto';

export const player = {
  queue: [],
  at: -1,
  /** Where the queue comes from: its title and the list that goes on after the queue. */
  from: null,
  shuffle: false,
  /** off, all or one */
  repeat: 'off',
  waiting: false,
  original: false,
  volume: 1,
  muted: false,
  equalizer: { on: false, gains: PRESETS.Обычный },
  ...state.stored?.sound,
  get track() { return this.queue[this.at]; },
  get playing() { return !audio.paused; },
  get position() { return pending ?? audio.currentTime * 1000; },
  /** The length from the service: a file without an index only guesses its own. */
  get duration() { return this.track?.duration || (Number.isFinite(audio.duration) ? audio.duration * 1000 : 0); },
  /** The part of the track that is loaded, from 0 to 1. */
  get buffered() { return this.duration && audio.buffered.length ? Math.min(1, (audio.buffered.end(audio.buffered.length - 1) * 1000) / this.duration) : 0; },
};

/** The order before the shuffle. */
let plain = null;
/** The place a restored track starts from, in milliseconds, until it is opened. */
let pending = null;
let opened = false;
let turn = 0;
let skipped = 0;
let losses = 0;
let primed = null;
/** The next track when it could not be opened ahead of time. */
let broken = null;
/** Whether the user has chosen the track, or the queue came to it by itself. */
let chosen = true;

export const isCurrent = (track) => player.track?.key === track.key;

const shuffled = (tracks) => {
  const order = [...tracks];
  for (let at = order.length - 1; at > 0; at--) {
    const other = Math.floor(Math.random() * (at + 1));
    [order[at], order[other]] = [order[other], order[at]];
  }
  return order;
};

/** Plays the track of `tracks` at the place `at`. `from` is { title, list }. */
export function play(tracks, at, from) {
  player.from = { title: from.title, list: from.list?.copy() };
  const mix = from.list?.source === 'mix';
  plain = player.shuffle && !mix ? [...tracks] : null;
  player.queue = plain ? [tracks[at], ...shuffled(tracks.filter((_, place) => place !== at))] : [...tracks];
  player.at = plain ? 0 : at;
  return open({ byHand: true });
}

async function open({ at = 0, start = true, fresh = false, byHand = false } = {}) {
  const track = player.track;
  const mine = ++turn;
  audio.pause();
  Object.assign(player, { waiting: true, original: !!track.original });
  opened = false;
  pending = at || null;
  if (!fresh) chosen = byHand;
  if (byHand) skipped = 0;
  if (start) wire();
  emit('track');
  try {
    const sound = await invoke('prepare', { track, fresh });
    if (mine !== turn) return;
    player.original = sound.original;
    audio.src = sound.url;
    // The user may have moved the slider meanwhile.
    audio.currentTime = (pending ?? 0) / 1000;
    opened = true;
    pending = null;
    if (start) await audio.play();
    if (mine !== turn) return;
    if (start && !at) remember(track);
  } catch (error) {
    if (mine !== turn) return;
    // The player has an event of its own for a sound it cannot play.
    if (error instanceof DOMException) return;
    // A track the queue reached by itself is passed over; what would meet every next track too stops the queue.
    if (!chosen && error.kind === 'fault' && skipped++ < 10) return void next(true);
    pending = at || null;
    complain({ ...error, service: serviceOf(track) }, () => open({ at, byHand: true }));
  } finally {
    if (mine === turn) {
      player.waiting = false;
      emit('track');
      keep();
    }
  }
}

export function toggle() {
  if (!player.track) return;
  if (!opened) {
    if (!player.waiting) open({ at: pending ?? 0, byHand: true });
  } else if (audio.paused) {
    wire();
    audio.play().catch(() => {});
  } else audio.pause();
}

export async function next(auto = false) {
  const { track } = player;
  if (player.at + 1 >= player.queue.length) await grow(true);
  // Another track may have been chosen while the page was loading.
  if (!track || player.track !== track) return;
  if (auto && player.queue[player.at + 1]?.key === broken && player.at + 2 < player.queue.length) player.at += 2;
  else if (player.at + 1 < player.queue.length) player.at++;
  else if (player.repeat === 'all' || !auto) player.at = 0;
  else return seek(0), audio.pause();
  return open({ byHand: !auto });
}

export function previous() {
  if (audio.currentTime > 4 || player.at === 0) return seek(0);
  player.at--;
  open({ byHand: true });
}

export function jump(at) {
  player.at = at;
  open({ byHand: true });
}

export function seek(ms) {
  if (opened) audio.currentTime = ms / 1000;
  else pending = ms;
  emit('time');
  keep();
}

/** Adds the next page of the list to the queue. The mix never ends, so pages of repeats stop after a few. */
let growing = null;
let rested = 0;
function grow(atOnce) {
  // The player asks several times a second, and a service that has just refused gets a pause.
  if (!atOnce && Date.now() < rested) return growing;
  growing ??= (async () => {
    const source = player.from?.list;
    for (let tries = 0; tries < 3 && source?.next != null && !state.settings.offline; tries++) {
      await source.load(true);
      if (source.error) rested = Date.now() + 15_000;
      if (player.from?.list !== source || source.error) break;
      const known = new Set(player.queue.map((track) => track.key));
      const added = source.tracks.filter((track) => !known.has(track.key));
      if (!added.length) continue;
      append(added);
      if (source.source === 'mix' && player.queue.length > LONGEST_MIX) {
        const extra = Math.min(player.at, player.queue.length - LONGEST_MIX);
        player.queue.splice(0, extra);
        player.at -= extra;
      }
      emit('queue');
      break;
    }
  })().finally(() => { growing = null; });
  return growing;
}

function append(tracks) {
  if (!plain) return void player.queue.push(...tracks);
  plain.push(...tracks);
  const ahead = shuffled([...player.queue.splice(player.at + 1), ...tracks]);
  player.queue.push(...ahead);
}

export function playNext(track) {
  if (!player.track) return play([track], 0, { title: 'Очередь' });
  const known = player.queue.findIndex((other, at) => at !== player.at && other.key === track.key);
  if (known >= 0) removeAt(known);
  if (isCurrent(track)) return;
  player.queue.splice(player.at + 1, 0, track);
  plain?.push(track);
  emit('queue');
}

export function removeAt(at) {
  const [track] = player.queue.splice(at, 1);
  if (at < player.at) player.at--;
  plain = plain?.filter((other) => other.key !== track.key) ?? null;
  emit('queue');
}

/** Leaves only what has played and the current track. */
export function clearAhead() {
  player.queue.splice(player.at + 1);
  player.from = { title: player.from?.title };
  plain = null;
  emit('queue');
}

export function toggleShuffle() {
  player.shuffle = !player.shuffle;
  const { track } = player;
  if (player.shuffle && track) {
    plain = [...player.queue];
    player.queue.push(...shuffled(player.queue.splice(player.at + 1)));
  } else if (plain) {
    player.queue = plain;
    player.at = Math.max(0, plain.findIndex((other) => other.key === track.key));
    plain = null;
  }
  emit('queue');
}

export function turnRepeat() {
  player.repeat = { off: 'all', all: 'one', one: 'off' }[player.repeat];
  emit('queue');
}

/* The sound: equalizer and spectrum. The context needs a click of the user, so it is made at the first play. */
let context, filters, before, analyser, bins;

function wire() {
  if (context) return void context.resume();
  context = new AudioContext({ latencyHint: 'playback' });
  before = context.createGain();
  filters = BANDS.map((frequency, at) => new BiquadFilterNode(context, { type: ['lowshelf', , , , 'highshelf'][at] ?? 'peaking', frequency, Q: 0.9 }));
  analyser = new AnalyserNode(context, { fftSize: 4096, smoothingTimeConstant: 0.78, minDecibels: -82, maxDecibels: -18 });
  bins = new Uint8Array(analyser.frequencyBinCount);
  [context.createMediaElementSource(audio), before, ...filters, analyser, context.destination].reduce((from, to) => from.connect(to));
  setEqualizer({});
}

export function setEqualizer(change) {
  player.equalizer = { ...player.equalizer, ...change };
  const gains = player.equalizer.on ? player.equalizer.gains : PRESETS.Обычный;
  filters?.forEach((filter, at) => { filter.gain.value = gains[at]; });
  // Boosted bands would clip a loud track.
  if (before) before.gain.value = 10 ** (-Math.max(0, ...gains) / 20);
  keep();
}

export function setVolume(volume, muted = false) {
  Object.assign(player, { volume, muted });
  // The ear hears loudness by ratios, so the middle of the slider is a quarter of the power.
  audio.volume = muted ? 0 : volume ** 2;
  emit('volume');
  keep();
}

/** `count` heights from 0 to 1 over the tones people hear, the low ones first. */
export function spectrum(count) {
  if (!analyser || audio.paused) return new Array(count).fill(0);
  analyser.getByteFrequencyData(bins);
  const place = (at) => (40 * 350 ** (at / count)) / (context.sampleRate / analyser.fftSize);
  return Array.from({ length: count }, (_, at) => {
    const from = Math.floor(place(at));
    const to = Math.max(from + 1, Math.ceil(place(at + 1)));
    let top = 0;
    for (let bin = from; bin < to && bin < bins.length; bin++) top = Math.max(top, bins[bin]);
    // High tones are quieter in any music.
    return Math.min(1, (top / 255) * (0.75 + (0.6 * at) / count));
  });
}

/** How strong the bass is now, from 0 to 1. */
export const bass = () => (analyser && !audio.paused ? spectrum(24).slice(1, 5).reduce((sum, value) => sum + value, 0) / 4 : 0);

/* What happens to the sound by itself */
for (const name of ['play', 'pause', 'waiting', 'playing']) {
  audio.addEventListener(name, () => {
    if (name === 'waiting' || name === 'playing') player.waiting = name === 'waiting';
    emit('state');
    if (name === 'pause') keep();
  });
}

audio.addEventListener('ended', () => {
  if (player.repeat !== 'one') return void next(true);
  audio.currentTime = 0;
  audio.play();
});

audio.addEventListener('timeupdate', () => {
  emit('time');
  if (audio.currentTime > 10) losses = skipped = 0;
  const left = player.duration - player.position;
  const { source } = player.from?.list ?? {};
  if (player.queue.length - player.at <= 3 && (source === 'mix' || left < 40_000)) grow();
  // The next track opens while this one ends, so there is no pause between them.
  const after = player.queue[player.at + 1];
  if (after && left < 25_000 && primed !== after.key && player.repeat !== 'one') {
    primed = after.key;
    invoke('prepare', { track: after, fresh: false }).catch((error) => { if (error.kind === 'fault') broken = after.key; });
  }
});

/** A lost connection or an expired link: the track goes on from its place with a new link. */
audio.addEventListener('error', () => {
  if (!opened) return;
  const at = audio.currentTime * 1000;
  const mine = turn;
  player.waiting = true;
  emit('state');
  if (losses >= 3) {
    losses = 0;
    opened = player.waiting = false;
    pending = at;
    emit('state');
    if (!chosen && at < 1000 && skipped++ < 10) return void next(true);
    return complain({ message: 'Трек прервался, продолжить не получилось' }, () => open({ at, fresh: true, byHand: true }));
  }
  setTimeout(() => mine === turn && open({ at, fresh: true }), [500, 3000, 7000][losses++]);
});

/* Media keys and the card of Windows */
const session = navigator.mediaSession;
const keys = { play: () => audio.paused && toggle(), pause: () => audio.pause(), stop: () => audio.pause(), nexttrack: () => next(), previoustrack: previous, seekto: ({ seekTime }) => seek(seekTime * 1000) };
for (const [name, run] of Object.entries(keys)) session?.setActionHandler(name, run);

export function describe() {
  const { track } = player;
  if (!session || !track) return;
  const artwork = [track.coverLarge ?? track.cover].filter(Boolean).map((src) => ({ src }));
  session.metadata = new MediaMetadata({ title: track.title, artist: track.artist, album: track.album ?? '', artwork });
}

export function likeCurrent() {
  if (player.track) toggleLike(player.track);
}
export const currentLiked = () => !!player.track && isLiked(player.track);

/* What is left for the next start */
function keep() {
  const { queue, at, from, shuffle, repeat, volume, muted, equalizer } = player;
  // Of a long queue the part around the track is enough: the list gives the others again.
  const first = Math.max(0, at - 50);
  const { service, source, query, next } = from?.list ?? {};
  write('player', {
    sound: { shuffle, repeat, volume, muted, equalizer },
    queue: queue.slice(first, at + 200),
    at: at - first,
    position: player.position,
    from: from && { title: from.title, list: service && { service, source, query, next } },
  });
}
setInterval(() => player.playing && keep(), 10_000);

export function restore() {
  const kept = state.stored;
  if (kept?.queue?.[kept.at]) {
    const source = kept.from?.list;
    Object.assign(player, { queue: kept.queue, at: kept.at });
    player.from = kept.from && { title: kept.from.title, list: source && Object.assign(new List(source.service, source.source, source.query), { next: source.next }) };
    pending = kept.position || null;
    player.original = !!player.track.original;
    emit('track');
  }
  // The last step: it also writes the player down, and before the queue is back that would erase it.
  setVolume(player.volume, player.muted);
}

/** «Слушать» on the main page. The tracks of the page and the mix are one batch, so VK is asked once. */
export async function playMix(service, title) {
  const mix = list(service, 'mix');
  if (!mix.tracks.length || mix.error) await mix.load();
  if (mix.error) return complain(mix.error);
  if (mix.tracks.length) await play(mix.tracks, 0, { title, list: mix });
}

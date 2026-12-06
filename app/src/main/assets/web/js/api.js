'use strict';
/* Xtream Codes API client + persistent storage */

// Three ways to run: Electron (`window.astra` from preload.js), the standalone exe (local service on 127.0.0.1),
// or a plain browser for testing.
const enc = encodeURIComponent;
const HttpBridge = {
  standalone: true,
  async httpJson(url, t, ua, slim) {
    try {
      const r = await fetch('/api/json?url=' + enc(url) + (t ? '&t=' + t : '') + (ua ? '&ua=' + enc(ua) : '') + (slim ? '&slim=' + slim : ''));
      return await r.json();
    } catch (e) { return { ok: false, error: 'Astra Play service is not responding. Restart the app.' }; }
  },
  async cacheGet(k) { try { return await (await fetch('/api/cache?key=' + enc(k))).json(); } catch { return null; } },
  async cacheSet(k, v) { try { await fetch('/api/cache?key=' + enc(k), { method: 'POST', body: JSON.stringify(v) }); return true; } catch { return false; } },
  async cacheClear() { try { await fetch('/api/cache/clear'); } catch { /* ignore */ } return true; },
  async profilesLoad() { try { return await (await fetch('/api/profiles')).json(); } catch { return []; } },
  async profilesSave(list) { try { await fetch('/api/profiles', { method: 'POST', body: JSON.stringify(list) }); return true; } catch { return false; } },
  async setUserAgent(ua) { try { await fetch('/api/ua?ua=' + enc(ua || '')); } catch { /* ignore */ } },
  async openExternal(u) { try { await fetch('/api/open?url=' + enc(u)); } catch { /* ignore */ } },
  async externalPlayer(exe, u) { try { return (await (await fetch('/api/external?exe=' + enc(exe) + '&url=' + enc(u))).json()).ok; } catch { return false; } },
  async appInfo() { try { return await (await fetch('/api/info')).json(); } catch { return { version: '1.0.0' }; } },
  onFullscreen() {},
  streamUrl(u) { return location.origin + '/proxy?url=' + enc(u); },
  imgBase: '',
  imageUrl(u, w) { return `${this.imgBase}/img?w=${w}&u=${enc(u)}`; },
  async shortcutStatus() { try { return await (await fetch('/api/shortcut')).json(); } catch { return { supported: false }; } },
  async createShortcut(where) { try { return await (await fetch('/api/shortcut?where=' + where, { method: 'POST' })).json(); } catch (e) { return { ok: false, error: e.message }; } }
};
const isStandalone = !window.astra && location.protocol === 'http:' && location.hostname === '127.0.0.1' && location.port === '38291';
if (isStandalone) {
  document.documentElement.classList.add('standalone');
  const ping = () => fetch('/api/ping', { cache: 'no-store' }).catch(() => {});
  ping();
  setInterval(ping, 5000);
  window.addEventListener('pagehide', () => { try { navigator.sendBeacon('/api/bye'); } catch { /* ignore */ } });
  // Pictures load from a second local address so they never queue behind video streams
  const probe = new Image();
  probe.onload = () => { HttpBridge.imgBase = `http://img.localhost:${location.port}`; };
  probe.src = `http://img.localhost:${location.port}/img?ping=1&t=${Date.now()}`;
}

// Android app: the page is served by the app itself (same origin), small writes go through window.AstraNative
const isAndroid = !!window.AstraNative;
if (isAndroid) {
  document.documentElement.classList.add('android');
  try { if (AstraNative.isTv()) document.documentElement.classList.add('tv'); } catch { /* phone */ }
}
const AndroidBridge = Object.assign({}, HttpBridge, {
  android: true,
  async cacheSet(k, v) { try { AstraNative.cacheSet(k, JSON.stringify(v)); return true; } catch { return false; } },
  async cacheClear() { try { AstraNative.cacheClear(); } catch { /* ignore */ } return true; },
  async profilesSave(list) { try { AstraNative.profilesSave(JSON.stringify(list)); return true; } catch { return false; } },
  async openExternal(u) { try { AstraNative.openUrl(u); } catch { /* ignore */ } },
  async externalPlayer(exe, u) { try { return AstraNative.openInPlayer(u); } catch { return false; } },
  shortcutStatus: undefined,
  createShortcut: undefined,
  imageUrl(u, w) { return `/img?w=${w}&u=${enc(u)}`; }
});

const Bridge = window.astra || (isAndroid ? AndroidBridge : null) || (isStandalone ? HttpBridge : null) || (() => {
  const mem = new Map();
  return {
    isBrowser: true,
    async httpJson(url) {
      try {
        const r = await fetch(url);
        if (!r.ok) return { ok: false, error: 'Server answered HTTP ' + r.status };
        return { ok: true, data: await r.json() };
      } catch (e) { return { ok: false, error: e.message }; }
    },
    async cacheGet(k) { return mem.get(k) || null; },
    async cacheSet(k, v) { mem.set(k, v); return true; },
    async cacheClear() { mem.clear(); return true; },
    async profilesLoad() { return LS.get('astra:profiles', []); },
    async profilesSave(list) { LS.set('astra:profiles', list); return true; },
    async setUserAgent() { return ''; },
    async openExternal(u) { window.open(u, '_blank'); },
    async externalPlayer() { return false; },
    async appInfo() { return { version: '1.0.0', platform: 'browser' }; },
    onFullscreen() {}
  };
})();

/** Accepts "host:port", "http://host:port/", or a full M3U link with username/password in it. */
function normalizeServer(input) {
  let s = String(input || '').trim();
  if (!s) return { server: '' };
  if (!/^https?:\/\//i.test(s)) s = 'http://' + s;
  let u;
  try { u = new URL(s); } catch { return { server: '' }; }
  const username = u.searchParams.get('username') || '';
  const password = u.searchParams.get('password') || '';
  let p = u.pathname.replace(/\/+$/, '');
  if (/\.php$/i.test(p) || /\/(get|player_api|xmltv|panel_api)$/i.test(p)) p = p.replace(/\/[^/]*$/, '');
  return { server: (u.origin + p).replace(/\/+$/, ''), username, password };
}

class Xtream {
  constructor({ server, username, password, ua }) {
    this.server = server;
    this.ua = ua || '';
    this.username = username;
    this.password = password;
  }
  get creds() {
    return `username=${encodeURIComponent(this.username)}&password=${encodeURIComponent(this.password)}`;
  }
  async call(action, params = {}, timeout, slim) {
    let url = `${this.server}/player_api.php?${this.creds}`;
    if (action) url += '&action=' + action;
    for (const [k, v] of Object.entries(params)) url += `&${k}=${encodeURIComponent(v)}`;
    const r = await Bridge.httpJson(url, timeout, this.ua || '', slim || '');
    if (!r.ok) throw new Error(r.error || 'Request failed');
    return r.data;
  }
  auth() { return this.call('', {}, 20000); }
  path(kind, id, ext) {
    const u = encodeURIComponent(this.username), p = encodeURIComponent(this.password);
    return `${this.server}/${kind}/${u}/${p}/${id}.${ext}`;
  }
  liveUrl(id, ext) { return this.path('live', id, ext); }
  vodUrl(id, ext) { return this.path('movie', id, ext || 'mp4'); }
  episodeUrl(id, ext) { return this.path('series', id, ext || 'mp4'); }
}

/* ---------- Settings (global) ---------- */
const SETTINGS_DEFAULTS = {
  liveFormat: 'auto',      // auto | ts | m3u8
  movieEngine: 'vlc',
  liveEngine: 'exo',       // Android: exo (Android engine, default) | vlc (live TV)      // Android: vlc | exo (movies and series)
  liveBuffer: 'large',     // small | normal | large
  autoNext: true,
  resume: true,
  aspect: 'contain',
  accent: 'violet',
  hideAdult: true,
  pin: '',
  userAgent: '',
  externalPlayer: '',
  volume: 1,
  muted: false,
  autoLogin: true,
  heroAutoplay: true,
  audioLang: '',
  subLang: '',
  subSize: 'medium'
};

const Settings = {
  data: Object.assign({}, SETTINGS_DEFAULTS, LS.get('astra:settings', {})),
  get(k) { return this.data[k]; },
  set(k, v) { this.data[k] = v; LS.set('astra:settings', this.data); }
};

/* ---------- Per-account data: favourites, watch progress, recent channels ---------- */
const Store = {
  pid: null,
  fav: { live: [], vod: [], series: [] },
  progress: {},
  recentLive: [],
  init(pid) {
    this.pid = pid;
    this.fav = Object.assign({ live: [], vod: [], series: [] }, LS.get(this.k('fav'), {}));
    this.progress = LS.get(this.k('progress'), {});
    this.recentLive = LS.get(this.k('recentLive'), []);
  },
  k(n) { return `astra:${this.pid}:${n}`; },
  isFav(kind, id) { return this.fav[kind].includes(String(id)); },
  toggleFav(kind, id) {
    id = String(id);
    const a = this.fav[kind];
    const i = a.indexOf(id);
    if (i >= 0) a.splice(i, 1); else a.unshift(id);
    LS.set(this.k('fav'), this.fav);
    return i < 0;
  },
  getProgress(key) { return this.progress[key]; },
  setProgress(key, data) {
    this.progress[key] = Object.assign({}, this.progress[key], data, { ts: Date.now() });
    const keys = Object.keys(this.progress);
    if (keys.length > 400) {
      keys.sort((a, b) => this.progress[a].ts - this.progress[b].ts).slice(0, keys.length - 400).forEach((k) => delete this.progress[k]);
    }
    LS.set(this.k('progress'), this.progress);
  },
  removeProgress(key) { delete this.progress[key]; LS.set(this.k('progress'), this.progress); },
  clearHistory() { this.progress = {}; this.recentLive = []; LS.set(this.k('progress'), {}); LS.set(this.k('recentLive'), []); },
  clearFavs() { this.fav = { live: [], vod: [], series: [] }; LS.set(this.k('fav'), this.fav); },
  continueList() {
    const seenSeries = new Set();
    return Object.entries(this.progress)
      .filter(([, v]) => v.dur > 60 && v.pos / v.dur > 0.01 && v.pos / v.dur < 0.95)
      .sort((a, b) => b[1].ts - a[1].ts)
      .filter(([, v]) => {
        if (v.kind !== 'episode') return true;
        if (seenSeries.has(v.seriesId)) return false;
        seenSeries.add(v.seriesId);
        return true;
      });
  },
  pushRecentLive(id) {
    id = String(id);
    this.recentLive = [id, ...this.recentLive.filter((x) => x !== id)].slice(0, 30);
    LS.set(this.k('recentLive'), this.recentLive);
  }
};

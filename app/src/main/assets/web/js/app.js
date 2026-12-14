'use strict';
/* Astra Play - application controller */

const CACHE_TTL = 6 * 60 * 60 * 1000; // library refreshes automatically every 6 hours
const ADULT_RE = /(adult|xxx|18\s*\+|\+\s*18|porn|for adults)/i;
const ACCENTS = {
  violet: ['#8b5cf6', '#22d3ee', '#c4b5fd'],
  crimson: ['#e50914', '#ff7a59', '#ff8a8a'],
  ocean: ['#3b82f6', '#06b6d4', '#93c5fd'],
  emerald: ['#10b981', '#a3e635', '#6ee7b7'],
  sunset: ['#f59e0b', '#ef4444', '#fcd34d'],
  rose: ['#ec4899', '#a855f7', '#f9a8d4']
};
const PAGE = 72;

const S = {
  profile: null, api: null, user: null, serverInfo: null,
  live: null, vod: null, series: null,
  view: 'home', prevView: 'home',
  built: {},
  infoCache: new Map(),
  epgCache: new Map(),
  liveCat: 'all', liveList: [], liveCurrent: null,
  browse: { movies: { cat: 'all', sort: 'added', q: '' }, series: { cat: 'all', sort: 'added', q: '' } },
  heroItems: [], heroIdx: 0, heroTimer: null,
  adultUnlocked: false
};

const player = new AstraPlayer();
const IS_TV = document.documentElement.classList.contains('tv');
/** Android app with the built-in native video engine (ExoPlayer): all playback goes there. */
const NATIVE = !!(window.AstraNative && typeof window.AstraNative.nativePlay === 'function');
let nativeCb = null;
let nativeAt = 0;
function nativePlay(payload, onDone) {
  if (nativeCb && Date.now() - nativeAt < 2500) return true; // a player is already opening (double tap)
  nativeAt = Date.now();
  nativeCb = onDone || null;
  const full = Object.assign({
    ua: (S.profile && S.profile.ua) || Settings.get('userAgent') || '',
    aspect: Settings.get('aspect') || 'contain',
    audioLang: Settings.get('audioLang') || '',
    subLang: Settings.get('subLang') || '',
    liveBuffer: AstraPlayer.liveBuffer().delay,
    engine: Settings.get('movieEngine') || 'vlc',
    liveEngine: Settings.get('liveEngine') || 'exo'
  }, payload);
  try { window.AstraNative.nativePlay(JSON.stringify(full)); return true; } catch (e) { nativeCb = null; console.error(e); return false; }
}
window.astraNativeDone = (json) => {
  const cb = nativeCb;
  nativeCb = null;
  let r = null;
  try { r = typeof json === 'string' ? JSON.parse(json) : json; } catch { /* ignore */ }
  if (!r) return;
  if (r.audioLang) Settings.set('audioLang', r.audioLang);
  if ('subLang' in r) Settings.set('subLang', r.subLang || '');
  try { if (cb) cb(r); } catch (e) { console.error(e); }
  if (S.view === 'home') refreshContinueRow();
};

/* ======================================================================
   Boot
   ====================================================================== */
document.addEventListener('DOMContentLoaded', boot);

async function boot() {
  applyAccent(Settings.get('accent'));
  $$('.logo-mark').forEach((n) => { n.innerHTML = logoSvg(); });
  $$('[data-icon]').forEach((n) => { n.innerHTML = icon(n.dataset.icon); });
  $('.search-ic').innerHTML = icon('search');
  $('#search-clear').innerHTML = icon('close');
  $('#pw-toggle').innerHTML = icon('eye');
  $('.slot-ic').innerHTML = icon('tv');
  $('.pin-ic').innerHTML = icon('lock');
  if (Settings.get('userAgent')) Bridge.setUserAgent(Settings.get('userAgent'));

  if (Bridge.android) { const rl = $('#f-remember').parentElement; rl.lastChild.textContent = 'Remember this playlist on this device'; }
  bindLogin();
  bindShell();
  buildLoginMosaic();

  player.onBack = () => {
    if (S.view === 'live' && player.isLive && S.built.live) player.mount($('#live-player-slot'));
    else player.close();
  };
  player.onRequestFull = () => player.openFull();

  const profiles = await Bridge.profilesLoad();
  const last = LS.get('astra:lastProfile', null);
  const auto = Settings.get('autoLogin') && profiles.find((p) => p.id === last);
  if (auto && await fastLogin(auto)) return;
  if (auto) {
    setSplash('Signing in to ' + auto.name + '…', 0.08);
    const ok = await login(auto, { remember: true, fromSplash: true });
    if (ok) return;
  }
  await showLogin();
}

function showScreen(id) {
  $$('.screen').forEach((s) => s.classList.toggle('active', s.id === id));
}

function setSplash(text, frac) {
  showScreen('splash');
  $('.splash-text').textContent = text;
  if (frac != null) $('.splash-fill').style.width = Math.round(frac * 100) + '%';
}

function applyAccent(name) {
  const a = ACCENTS[name] || ACCENTS.violet;
  const r = document.documentElement.style;
  r.setProperty('--accent', a[0]);
  r.setProperty('--accent-2', a[1]);
  r.setProperty('--accent-light', a[2]);
  const n = parseInt(a[0].slice(1), 16);
  r.setProperty('--accent-rgb', `${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}`);
}

/** Android back button / TV remote Back. Returns true when the app handled it. */
window.astraBack = function () {
  const ae = document.activeElement;
  if (!$('#pin-modal').classList.contains('hidden')) { $('#pin-cancel').click(); return true; }
  if (player.mode === 'full') {
    if (ae && ae !== player.root && player.root.contains(ae)) { player.hidePanels(); player.root.focus(); return true; }
    player.back();
    return true;
  }
  if (!$('#modal').classList.contains('hidden')) { closeModal(); return true; }
  if (!$('#profile-drop').classList.contains('hidden')) { $('#profile-drop').classList.add('hidden'); return true; }
  if ($('#search-input').value) { clearSearch(); return true; }
  if (ae && ae.matches && ae.matches('input')) { ae.blur(); return true; }
  if ($('#shell').classList.contains('active') && S.view !== 'home') { go('home'); return true; }
  return false;
};

/* ======================================================================
   Login & profiles
   ====================================================================== */
function bindLogin() {
  $('#login-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const n = normalizeServer($('#f-server').value);
    const username = $('#f-user').value.trim() || n.username;
    const password = $('#f-pass').value || n.password;
    if (!n.server) return loginError('Please enter the server URL, for example http://example.com:8080');
    if (!username || !password) {
      if (n.username) { $('#f-user').value = n.username; $('#f-pass').value = n.password; }
      return loginError('Please enter your username and password.');
    }
    const host = n.server.replace(/^https?:\/\//, '');
    const profile = {
      id: hashStr(n.server + '|' + username),
      name: $('#f-name').value.trim() || host.split(/[:/]/)[0],
      server: n.server, username, password
    };
    await login(profile, { remember: $('#f-remember').checked });
  });

  $('#f-server').addEventListener('blur', () => {
    const n = normalizeServer($('#f-server').value);
    if (n.username && !$('#f-user').value) $('#f-user').value = n.username;
    if (n.password && !$('#f-pass').value) $('#f-pass').value = n.password;
    if (n.server && n.username) $('#f-server').value = n.server;
  });

  $('#pw-toggle').addEventListener('click', () => {
    const i = $('#f-pass');
    i.type = i.type === 'password' ? 'text' : 'password';
  });
}

function loginError(msg) {
  const e = $('#login-error');
  e.textContent = msg;
  e.classList.toggle('hidden', !msg);
}

function loginBusy(on) {
  $('#login-btn').classList.toggle('busy', on);
  $('#login-btn').disabled = on;
  $('.btn-label', $('#login-btn')).textContent = on ? 'Connecting…' : 'Sign in';
}

async function showLogin(error) {
  showScreen('login');
  loginBusy(false);
  loginError(error || '');
  const profiles = await Bridge.profilesLoad();
  const list = $('#profile-list');
  list.innerHTML = '';
  $('#profiles-block').classList.toggle('hidden', !profiles.length);
  $('#login-title').textContent = profiles.length ? 'Add a playlist' : 'Sign in to your playlist';
  profiles.forEach((p) => {
    const card = el('div', { class: 'profile-card', tabindex: 0 },
      el('div', { class: 'profile-av', style: { '--h': hueOf(p.id) }, text: initials(p.name) }),
      el('div', { class: 'profile-text' }, el('b', { text: p.name }), el('span', { text: p.username + ' · ' + p.server.replace(/^https?:\/\//, '') })),
      el('button', { class: 'profile-del', title: 'Remove', html: icon('close') }));
    card.addEventListener('click', (e) => {
      if (e.target.closest('.profile-del')) return;
      login(p, { remember: true });
    });
    $('.profile-del', card).addEventListener('click', async () => {
      const rest = (await Bridge.profilesLoad()).filter((x) => x.id !== p.id);
      await Bridge.profilesSave(rest);
      if (LS.get('astra:lastProfile') === p.id) LS.del('astra:lastProfile');
      showLogin();
    });
    list.append(card);
  });
}

const ALT_UAS = ['VLC/3.0.20 LibVLC/3.0.20', 'okhttp/4.12.0', 'IPTVSmartersPlayer', 'Lavf/58.76.100'];
const ALT_PORTS = ['8080', '80', '25461', '8000', '8880', '2095', '2086', '8081', '2052', '8443', '443'];

function serverCandidates(server) {
  let u;
  try { u = new URL(server); } catch { return []; }
  const out = [];
  const add = (s) => { if (s !== server && !out.includes(s)) out.push(s); };
  const path = u.pathname.replace(/\/+$/, '');
  const paths = path ? [path, ''] : [''];
  const protos = u.protocol === 'https:' ? ['https:', 'http:'] : ['http:', 'https:'];
  for (const pr of protos) {
    for (const pa of paths) {
      const ports = u.port ? [u.port, ''] : ['', ...ALT_PORTS];
      for (const po of ports) {
        const def = (pr === 'http:' && po === '80') || (pr === 'https:' && po === '443');
        add(`${pr}//${u.hostname}${po && !def ? ':' + po : ''}${pa}`);
      }
    }
  }
  return out;
}

/** Signs in, automatically trying http/https, common ports and app user-agents when the first try fails. */
async function connect(profile, status) {
  const tried = [];
  let wrongPass = false;
  const attempt = async (server, ua, timeout) => {
    const api = new Xtream({ server, username: profile.username, password: profile.password, ua });
    try {
      const data = await api.call('', {}, timeout);
      const ui = data && data.user_info;
      if (!ui || typeof ui !== 'object') throw new Error('Not an IPTV (Xtream Codes) server.');
      if (Number(ui.auth) === 0 || ui.auth === false) { wrongPass = true; throw new Error('Wrong username or password.'); }
      return { api, data, server, ua };
    } catch (e) {
      tried.push({ server, ua, error: e.message });
      throw e;
    }
  };
  const race = (jobs) => new Promise((resolve) => {
    let left = jobs.length;
    if (!left) return resolve(null);
    jobs.forEach((j) => j().then((r) => resolve(r), () => { if (--left === 0) resolve(null); }));
  });

  // 1. exactly what was typed (or saved)
  try { return await attempt(profile.server, profile.ua || '', 20000); } catch { /* keep trying */ }
  if (wrongPass) throw new Error('Wrong username or password. Please check them and try again.');

  // A 403/401 means the server answered but refused: don't hammer it (panels ban IPs that retry too fast)
  const firstErr = (tried[0] && tried[0].error) || '';
  if (/HTTP 40[13]/.test(firstErr)) {
    status('Trying app compatibility mode…');
    for (const ua of ALT_UAS) {
      if (ua === profile.ua) continue;
      await new Promise((r) => setTimeout(r, 800));
      try { return await attempt(profile.server, ua, 15000); } catch { /* next */ }
      if (wrongPass) throw new Error('Wrong username or password. Please check them and try again.');
    }
    const err = new Error('The server refused the connection (HTTP 403).\n\nThis usually means one of these:\n' +
      '• Your provider blocks your country or network. Turn your VPN on (or switch to another VPN location) and try again.\n' +
      '• Too many sign-in attempts. Wait 10–15 minutes, then try once.\n' +
      '• Your account is locked to another device or app. Ask your provider.\n\n' +
      'Tip: check whether the same login works in another IPTV app on this PC.');
    err.tried = tried;
    throw err;
  }

  // 2. other addresses for the same domain
  status('Trying other connection settings…');
  let r = await race(serverCandidates(profile.server).map((s) => () => attempt(s, profile.ua || '', 12000)));
  if (r) return r;
  if (wrongPass) throw new Error('Wrong username or password. Please check them and try again.');

  // 3. servers that only accept known IPTV apps
  status('Trying app compatibility mode…');
  const servers = [profile.server, ...serverCandidates(profile.server).slice(0, 3)];
  r = await race(servers.flatMap((s) => ALT_UAS.map((ua) => () => attempt(s, ua, 15000))));
  if (r) return r;
  if (wrongPass) throw new Error('Wrong username or password. Please check them and try again.');

  const first = tried.find((t) => t.server === profile.server) || tried[0];
  const err = new Error((first ? first.error : 'Could not connect.') +
    '\n\nPlease check:\n• The server URL is exactly as your provider gave it, including the port (for example http://domain.com:8080)\n• Your internet connection is working');
  err.tried = tried;
  throw err;
}

async function login(profile, { remember, fromSplash } = {}) {
  loginError('');
  loginBusy(true);
  let res;
  try {
    res = await connect(profile, (msg) => {
      $('.btn-label', $('#login-btn')).textContent = msg;
      if (fromSplash) setSplash(msg, 0.08);
    });
    const ui = res.data.user_info;
    if (ui.status && !/^active$/i.test(ui.status)) throw new Error(`Your subscription status is "${ui.status}". Contact your provider.`);
  } catch (e) {
    if (e.tried) console.warn('Login attempts', e.tried);
    if (fromSplash) { await showLogin(e.message); } else { loginBusy(false); loginError(e.message); }
    return false;
  }
  profile.server = res.server;
  if (res.ua) profile.ua = res.ua; else delete profile.ua;
  await Bridge.setUserAgent(profile.ua || Settings.get('userAgent') || '');
  const api = res.api;
  const data = res.data;

  S.profile = profile;
  S.api = api;
  S.user = data.user_info;
  S.serverInfo = data.server_info || {};
  S.built = {};
  S.heroItems = [];
  S.infoCache.clear();
  S.epgCache.clear();
  S.adultUnlocked = false;
  Store.init(profile.id);
  LS.set('astra:user:' + profile.id, { user: S.user, server: S.serverInfo, ts: Date.now() });

  if (remember) {
    const list = (await Bridge.profilesLoad()).filter((p) => p.id !== profile.id);
    list.unshift(profile);
    await Bridge.profilesSave(list.slice(0, 12));
    LS.set('astra:lastProfile', profile.id);
  }

  const need = await initLibrary();
  enterShell();
  if (need.length) loadLibraryInBackground(need, false);
  return true;
}

/**
 * Instant start: open straight away with the saved library and account details,
 * then check the account in the background. Falls back to a normal sign-in if nothing is saved.
 */
async function fastLogin(profile) {
  const cu = LS.get('astra:user:' + profile.id, null);
  if (!cu || !cu.user) return false;
  S.profile = profile;
  S.api = new Xtream({ server: profile.server, username: profile.username, password: profile.password, ua: profile.ua || '' });
  S.user = cu.user;
  S.serverInfo = cu.server || {};
  S.built = {};
  S.heroItems = [];
  S.infoCache.clear();
  S.epgCache.clear();
  S.adultUnlocked = false;
  Store.init(profile.id);
  await Bridge.setUserAgent(profile.ua || Settings.get('userAgent') || '');
  const need = await initLibrary();
  if (KIND_ORDER.every((k) => S.load[k] !== 'ready')) return false; // nothing saved yet: do a normal sign-in
  const gen = S.gen;
  enterShell();
  connect(profile, () => {}).then(async (res) => {
    if (S.gen !== gen || S.profile !== profile) return;
    const ui = res.data.user_info;
    if (ui.status && !/^active$/i.test(ui.status)) { await showLogin(`Your subscription status is "${ui.status}". Contact your provider.`); return; }
    const changed = res.server !== profile.server || (res.ua || '') !== (profile.ua || '');
    profile.server = res.server;
    if (res.ua) profile.ua = res.ua; else delete profile.ua;
    if (changed) {
      await Bridge.setUserAgent(profile.ua || Settings.get('userAgent') || '');
      const list = (await Bridge.profilesLoad()).filter((p) => p.id !== profile.id);
      list.unshift(profile);
      await Bridge.profilesSave(list.slice(0, 12));
    }
    S.api = res.api;
    S.user = ui;
    S.serverInfo = res.data.server_info || {};
    LS.set('astra:user:' + profile.id, { user: S.user, server: S.serverInfo, ts: Date.now() });
    if (need.length) loadLibraryInBackground(need, false);
  }).catch(async (e) => {
    if (S.gen !== gen || S.profile !== profile) return;
    if (/Wrong username/.test(e.message)) { await showLogin(e.message); return; }
    toast('Could not reach your server right now. Showing your saved library.', 'error');
  });
  return true;
}

function buildLoginMosaic() {
  const m = $('.login-mosaic');
  for (let i = 0; i < 36; i++) m.append(el('div', { class: 'tile', style: { '--h': (i * 37) % 360, animationDelay: (i % 9) * -1.7 + 's' } }));
}

/* ======================================================================
   Library (channels, movies, series)
   ====================================================================== */
function normItem(kind, r) {
  const id = String(kind === 'series' ? r.series_id : r.stream_id);
  const name = String(r.name || r.title || 'Untitled').trim();
  let rating = parseFloat(r.rating);
  if (!isFinite(rating) || rating <= 0) rating = (parseFloat(r.rating_5based) || 0) * 2;
  const yr = String(r.year || r.releaseDate || r.release_date || '').match(/(19|20)\d{2}/) || name.match(/[([]((?:19|20)\d{2})[)\]]/);
  return {
    kind, id, name,
    icon: r.stream_icon || r.cover || '',
    cat: String(r.category_id ?? ''),
    added: Number(r.added || r.last_modified || 0),
    rating: Math.min(10, rating || 0),
    year: yr ? (yr[1] && yr[1].length === 4 ? yr[1] : yr[0]) : '',
    ext: r.container_extension || 'mp4',
    num: Number(r.num) || 0,
    plot: r.plot || '',
    genre: r.genre || '',
    lname: name.toLowerCase()
  };
}

function indexKind(kind, payload) {
  const cats = (payload.cats || []).map((c) => ({ id: String(c.category_id), name: String(c.category_name || 'Other'), adult: ADULT_RE.test(c.category_name || '') }));
  const catMap = new Map(cats.map((c) => [c.id, c]));
  const items = (payload.items || []).filter(Boolean).map((r) => normItem(kind, r));
  if (kind === 'live') items.sort((a, b) => (a.num || 1e9) - (b.num || 1e9));
  const byId = new Map(items.map((i) => [i.id, i]));
  S[kind] = { cats, catMap, items, byId, byCat: new Map(), visible: [], visibleCats: [] };
  refreshVisible(kind);
}

function refreshVisible(kind) {
  const K = S[kind];
  if (!K) return;
  const hide = Settings.get('hideAdult') && !S.adultUnlocked;
  K.visible = hide ? K.items.filter((i) => { const c = K.catMap.get(i.cat); return !(c && c.adult); }) : K.items.slice();
  K.byCat = new Map();
  for (const it of K.visible) {
    if (!K.byCat.has(it.cat)) K.byCat.set(it.cat, []);
    K.byCat.get(it.cat).push(it);
  }
  K.visibleCats = K.cats.filter((c) => !(hide && c.adult) && K.byCat.has(c.id));
  K.sortCache = new Map();
}

/* Library loading: one list at a time, with retries, cached copy shown instantly, rest loads in the background. */
const KIND_DEF = {
  live: { label: 'Live TV', cats: 'get_live_categories', items: 'get_live_streams', views: ['live'] },
  vod: { label: 'Movies', cats: 'get_vod_categories', items: 'get_vod_streams', views: ['movies'] },
  series: { label: 'Series', cats: 'get_series_categories', items: 'get_series', views: ['series'] }
};
const KIND_ORDER = ['live', 'vod', 'series'];
S.load = { live: 'idle', vod: 'idle', series: 'idle' };
S.loadErr = {};
S.gen = 0;
let loadQueue = [];
let loadRunning = false;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const toArr = (x) => (Array.isArray(x) ? x : (x && typeof x === 'object' ? Object.values(x) : []));
const cacheKey = (kind) => `${S.profile.id}_${kind}_v2`;

/** Reads the saved library (any age) so the app opens instantly. Returns the kinds that need downloading. */
async function initLibrary() {
  S.gen++;
  loadQueue = [];
  const need = [];
  await Promise.all(KIND_ORDER.map(async (kind) => {
    const c = await Bridge.cacheGet(cacheKey(kind));
    if (c && c.data && Array.isArray(c.data.items)) {
      indexKind(kind, c.data);
      S.load[kind] = 'ready';
      if (Date.now() - c.ts > CACHE_TTL) need.push(kind);
    } else {
      indexKind(kind, { cats: [], items: [] });
      S.load[kind] = 'waiting';
      need.push(kind);
    }
  }));
  return KIND_ORDER.filter((k) => need.includes(k));
}

async function fetchKind(kind) {
  const d = KIND_DEF[kind];
  let lastErr;
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      const cats = await S.api.call(d.cats, {}, 90000);
      const items = await S.api.call(d.items, {}, 600000, kind);
      return { cats: toArr(cats), items: toArr(items) };
    } catch (e) {
      lastErr = e;
      if (/HTTP 40[13]|Wrong username/.test(e.message)) break;
      await sleep(attempt === 0 ? 2500 : 6000);
    }
  }
  throw lastErr;
}

function loadLibraryInBackground(kinds, force) {
  const gen = S.gen;
  kinds.forEach((k) => {
    if (!loadQueue.includes(k)) loadQueue.push(k);
    if (S.load[k] !== 'ready' || force) S.load[k] = S.load[k] === 'ready' ? 'refreshing' : 'waiting';
  });
  updateLoadPill();
  if (loadRunning) return;
  loadRunning = true;
  (async () => {
    while (loadQueue.length && gen === S.gen) {
      // load what the user is looking at first
      const want = { live: 'live', movies: 'vod', series: 'series' }[S.view];
      const i = want && loadQueue.includes(want) ? loadQueue.indexOf(want) : 0;
      const kind = loadQueue.splice(i, 1)[0];
      const hadData = S[kind] && S[kind].items.length > 0;
      S.load[kind] = hadData ? 'refreshing' : 'loading';
      updateLoadPill();
      refreshIfWaiting(kind);
      try {
        const payload = await fetchKind(kind);
        if (gen !== S.gen) break;
        indexKind(kind, payload);
        S.load[kind] = 'ready';
        delete S.loadErr[kind];
        Bridge.cacheSet(cacheKey(kind), { ts: Date.now(), data: payload });
        onKindReady(kind, hadData);
      } catch (e) {
        if (gen !== S.gen) break;
        S.load[kind] = hadData ? 'ready' : 'error';
        S.loadErr[kind] = e.message;
        if (hadData) toast(`Couldn't update ${KIND_DEF[kind].label}. Showing your saved list.`, 'error');
        else refreshIfWaiting(kind);
      }
      updateLoadPill();
    }
    loadRunning = false;
    updateLoadPill();
  })();
}

function retryKind(kind) { loadLibraryInBackground([kind], true); }

/** Re-renders the visible screen when it was waiting for this list. */
function refreshIfWaiting(kind) {
  const views = KIND_DEF[kind].views.concat(['home']);
  views.forEach((v) => { S.built[v] = false; });
  if (!$('#shell').classList.contains('active') || !views.includes(S.view) || player.mode === 'full') return;
  if (S.view === 'live' && player.mode === 'inline') return;
  rerender(S.view);
}

function onKindReady(kind, hadData) {
  const views = KIND_DEF[kind].views.concat(['home', 'mylist']);
  views.forEach((v) => { S.built[v] = false; });
  if (hadData) return; // quiet background refresh: new data shows next time the screen opens
  if (!$('#shell').classList.contains('active') || !views.includes(S.view) || player.mode === 'full') return;
  if (S.view === 'live' && player.mode === 'inline') return;
  rerender(S.view);
}

function rerender(view) {
  const top = $('#content').scrollTop;
  const builders = { home: renderHome, live: renderLive, movies: () => renderBrowse('movies'), series: () => renderBrowse('series'), mylist: renderMyList };
  if (!builders[view]) return;
  builders[view]();
  S.built[view] = true;
  if (view === 'home') { refreshContinueRow(); $('#content').scrollTop = top; }
}

function updateLoadPill() {
  const pill = $('#load-pill');
  if (!pill) return;
  const busy = KIND_ORDER.filter((k) => ['loading', 'refreshing', 'waiting'].includes(S.load[k]));
  const failed = KIND_ORDER.filter((k) => S.load[k] === 'error');
  pill.className = 'load-pill';
  pill.onclick = null;
  if (busy.length) {
    const cur = KIND_ORDER.find((k) => S.load[k] === 'loading' || S.load[k] === 'refreshing') || busy[0];
    const doneCount = KIND_ORDER.filter((k) => S.load[k] === 'ready' || S.load[k] === 'error').length;
    pill.innerHTML = `<span class="mini-spin"></span><span>${S.load[cur] === 'refreshing' ? 'Updating' : 'Loading'} ${esc(KIND_DEF[cur].label)}… <em>${doneCount + 1}/3</em></span>`;
    pill.title = 'Your library is loading. You can already watch what is shown.';
  } else if (failed.length) {
    pill.classList.add('error');
    pill.innerHTML = `${icon('refresh')}<span>${failed.map((k) => KIND_DEF[k].label).join(' & ')} failed · Retry</span>`;
    pill.title = S.loadErr[failed[0]] || '';
    pill.onclick = () => loadLibraryInBackground(failed, true);
  } else {
    pill.classList.add('hidden');
  }
}

/** Placeholder shown in a screen whose list is still loading or failed. */
function kindState(kind, ic) {
  const st = S.load[kind];
  const label = KIND_DEF[kind].label;
  if (st === 'error') {
    return emptyState('wifi', `Couldn't load ${label}`, (S.loadErr[kind] || 'The server did not answer.') + ' Your connection or VPN may be slow. Try again.',
      el('button', { class: 'btn btn-primary', html: icon('refresh') + '<span>Try again</span>', onclick: () => retryKind(kind) }));
  }
  return el('div', { class: 'loading-state' },
    el('div', { class: 'ring' }),
    el('h3', { text: `Loading ${label}…` }),
    el('p', { text: st === 'waiting' ? 'Waiting for the other lists to finish. Big libraries can take a minute.' : 'Big libraries can take a minute, especially over a VPN.' }));
}

function isPending(kind) { return S[kind] && !S[kind].items.length && S.load[kind] !== 'ready'; }

/* ======================================================================
   Shell, navigation, top bar
   ====================================================================== */
function enterShell() {
  showScreen('shell');
  const av = $('#profile-btn');
  av.textContent = initials(S.profile.name);
  av.style.setProperty('--h', hueOf(S.profile.id));
  S.built = {};
  go('home', true);
}

function bindShell() {
  $$('.nav-btn, .tab-btn').forEach((b) => b.addEventListener('click', () => { clearSearch(); go(b.dataset.view); }));
  $('#brand-home').addEventListener('click', () => { clearSearch(); go('home'); });

  const content = $('#content');
  content.addEventListener('scroll', () => $('#topbar').classList.toggle('solid', content.scrollTop > 30), { passive: true });

  const si = $('#search-input');
  si.addEventListener('input', debounce(() => onSearch(si.value), 220));
  si.addEventListener('keydown', (e) => { if (e.key === 'Escape') { clearSearch(); si.blur(); } });
  $('#search-clear').addEventListener('click', () => { clearSearch(); });

  $('#profile-btn').addEventListener('click', (e) => { e.stopPropagation(); toggleProfileMenu(); });
  document.addEventListener('click', (e) => { if (!e.target.closest('.profile-menu')) $('#profile-drop').classList.add('hidden'); });

  $('#modal').addEventListener('click', (e) => { if (e.target.closest('[data-close]')) closeModal(); });

  document.addEventListener('keydown', (e) => {
    if (player.mode === 'full') return;
    if (!$('#pin-modal').classList.contains('hidden')) return;
    if (e.key === 'Escape' && !$('#modal').classList.contains('hidden')) { closeModal(); return; }
    if ((e.ctrlKey && e.key.toLowerCase() === 'f') || (e.key === '/' && !e.target.matches('input, textarea'))) {
      if ($('#shell').classList.contains('active')) { e.preventDefault(); si.focus(); si.select(); }
      return;
    }
    if (S.view === 'live' && !IS_TV && !e.target.matches('input, textarea, select') && $('#modal').classList.contains('hidden')) {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); stepLive(e.key === 'ArrowDown' ? 1 : -1); }
      else if (e.key === 'Enter' && S.liveCurrent) { e.preventDefault(); if (NATIVE) nativeLive(S.liveCurrent, S.liveList); else player.openFull(); }
    }
  });

  if (Bridge.onFullscreen) Bridge.onFullscreen((on) => document.body.classList.toggle('win-fullscreen', on));
}

function go(view, force) {
  if (view !== 'search') S.prevView = view;
  if (S.view === 'live' && view !== 'live' && player.mode === 'inline') player.close();
  S.view = view;
  $$('.view').forEach((v) => v.classList.toggle('active', v.id === 'view-' + view));
  $$('.nav-btn, .tab-btn').forEach((b) => b.classList.toggle('active', b.dataset.view === view));
  $('#content').scrollTop = 0;
  $('#topbar').classList.toggle('solid', view !== 'home');
  $('#shell').dataset.view = view;
  const builders = { home: renderHome, live: renderLive, movies: () => renderBrowse('movies'), series: () => renderBrowse('series'), mylist: renderMyList, settings: renderSettings };
  const alwaysRebuild = { mylist: 1, settings: 1 };
  if (builders[view] && (force || !S.built[view] || alwaysRebuild[view])) { builders[view](); S.built[view] = true; }
  if (view === 'home') refreshContinueRow();
  if (view === 'live' && S.liveCurrent && player.mode === 'hidden') { if (NATIVE) { highlightLive(S.liveCurrent.id); renderLiveInfo(S.liveCurrent); } else previewChannel(S.liveCurrent); }
}

function toggleProfileMenu() {
  const d = $('#profile-drop');
  if (!d.classList.contains('hidden')) { d.classList.add('hidden'); return; }
  const exp = Number(S.user.exp_date) ? new Date(Number(S.user.exp_date) * 1000).toLocaleDateString() : 'Unlimited';
  d.innerHTML = '';
  d.append(...[
    el('div', { class: 'drop-head' },
      el('div', { class: 'avatar sm', style: { '--h': hueOf(S.profile.id) }, text: initials(S.profile.name) }),
      el('div', {}, el('b', { text: S.profile.name }), el('span', { text: `${S.user.username} · expires ${exp}` }))),
    dropItem('gear', 'Settings', () => { clearSearch(); go('settings'); }),
    dropItem('refresh', 'Refresh library', refreshLibrary),
    Bridge.createShortcut ? dropItem('plus', 'Add desktop shortcut', () => makeShortcut('desktop')) : null,
    dropItem('user', 'Switch playlist', switchProfile),
    dropItem('logout', 'Sign out', signOut)
  ].filter(Boolean));
  d.classList.remove('hidden');
}

function dropItem(ic, label, fn) {
  return el('button', { class: 'drop-item', html: icon(ic) + `<span>${esc(label)}</span>`, onclick: () => { $('#profile-drop').classList.add('hidden'); fn(); } });
}

function refreshLibrary() {
  toast('Updating your library in the background…');
  loadLibraryInBackground(KIND_ORDER, true);
}

function switchProfile() {
  S.gen++;
  loadQueue = [];
  player.close();
  closeModal();
  clearInterval(S.heroTimer);
  showLogin();
}

function signOut() {
  LS.del('astra:lastProfile');
  switchProfile();
}

/* ======================================================================
   Cards & rows
   ====================================================================== */
function metaLine(item) {
  const parts = [];
  if (item.rating) parts.push(`<span class="rate">${icon('star')}${item.rating.toFixed(1)}</span>`);
  if (item.year) parts.push(`<span>${esc(item.year)}</span>`);
  return parts.join('<i class="sep"></i>');
}

function posterCard(item) {
  const pr = item.kind === 'vod' ? Store.getProgress('vod:' + item.id) : null;
  const pct = pr && pr.dur ? Math.min(100, pr.pos / pr.dur * 100) : 0;
  const c = el('div', { class: 'card poster', tabindex: 0, style: { '--h': hueOf(item.id) }, title: item.name },
    el('div', { class: 'ph' }, el('span', { text: initials(item.name) })),
    imgEl(item.icon, '', 300),
    Store.isFav(item.kind, item.id) ? el('div', { class: 'card-fav', html: icon('bookmark') }) : null,
    el('div', { class: 'card-info' },
      el('div', { class: 'card-title', text: item.name }),
      el('div', { class: 'card-meta', html: metaLine(item) })),
    el('div', { class: 'card-play', html: icon('play') }),
    pct > 1 && pct < 95 ? el('div', { class: 'card-progress' }, el('i', { style: { width: pct + '%' } })) : null);
  c.addEventListener('click', () => openDetail(item.kind, item.id));
  c.addEventListener('keydown', (e) => { if (e.key === 'Enter') openDetail(item.kind, item.id); });
  let hov;
  c.addEventListener('mouseenter', () => { hov = setTimeout(() => prefetchInfo(item), 250); });
  c.addEventListener('mouseleave', () => clearTimeout(hov));
  return c;
}

/* Loads details (and the backdrop picture) before the click so the info page opens instantly. */
let prefetchBusy = 0;
function prefetchInfo(item) {
  if (prefetchBusy >= 2 || S.infoCache.has(item.kind + ':' + item.id)) return;
  prefetchBusy++;
  getInfo(item.kind, item.id).then((info) => {
    if (info && info.backdrop) { const im = new Image(); im.src = pic(info.backdrop, 1280); }
  }).catch(() => {}).finally(() => { prefetchBusy--; });
}

function channelCard(item, list) {
  const c = el('div', { class: 'card channel', tabindex: 0, style: { '--h': hueOf(item.id) }, title: item.name },
    el('div', { class: 'ch-logo' }, imgEl(item.icon, '', 220) || el('span', { class: 'ch-ini', text: initials(item.name) })),
    el('div', { class: 'ch-name', text: item.name }),
    el('div', { class: 'live-pill', html: '<span class="dot"></span>LIVE' }));
  c.addEventListener('click', () => playLiveFull(item, list || [item]));
  c.addEventListener('keydown', (e) => { if (e.key === 'Enter') playLiveFull(item, list || [item]); });
  return c;
}

function continueCard([key, v]) {
  const pct = Math.min(100, (v.pos / v.dur) * 100);
  const left = Math.max(0, v.dur - v.pos);
  const c = el('div', { class: 'card wide', tabindex: 0, style: { '--h': hueOf(key) } },
    el('div', { class: 'ph' }, el('span', { text: initials(v.title) })),
    imgEl(v.backdrop || v.poster, v.backdrop ? '' : 'cover-top', 640),
    el('div', { class: 'wide-shade' }),
    el('div', { class: 'card-play big', html: icon('play') }),
    el('button', { class: 'wide-remove', title: 'Remove from Continue Watching', html: icon('close') }),
    el('div', { class: 'wide-info' },
      el('div', { class: 'card-title', text: v.title }),
      el('div', { class: 'card-meta', text: (v.kind === 'episode' ? `S${v.season}:E${v.episode} · ` : '') + fmtMinutes(left) + ' left' })),
    el('div', { class: 'card-progress' }, el('i', { style: { width: pct + '%' } })));
  c.addEventListener('click', (e) => {
    if (e.target.closest('.wide-remove')) { e.stopPropagation(); Store.removeProgress(key); c.remove(); refreshContinueRow(); return; }
    resumeEntry(v);
  });
  return c;
}

function row(title, cards, opts = {}) {
  if (!cards.length) return null;
  const track = el('div', { class: 'row-track' + (opts.wide ? ' wide' : '') + (opts.channels ? ' channels' : '') }, cards);
  const sec = el('section', { class: 'row', 'data-row': opts.id || '' },
    el('div', { class: 'row-head' },
      el('h2', { text: title }),
      opts.onAll ? el('button', { class: 'row-all', html: `Explore all ${icon('right')}`, onclick: opts.onAll }) : null),
    el('div', { class: 'row-body' },
      el('button', { class: 'row-arrow left', html: icon('left'), onclick: () => track.scrollBy({ left: -track.clientWidth * 0.85, behavior: 'smooth' }) }),
      track,
      el('button', { class: 'row-arrow right', html: icon('right'), onclick: () => track.scrollBy({ left: track.clientWidth * 0.85, behavior: 'smooth' }) })));
  const upd = () => {
    sec.classList.toggle('at-start', track.scrollLeft < 8);
    sec.classList.toggle('at-end', track.scrollLeft + track.clientWidth >= track.scrollWidth - 8);
  };
  track.addEventListener('scroll', upd, { passive: true });
  requestAnimationFrame(upd);
  return sec;
}

function emptyState(ic, title, text, action) {
  return el('div', { class: 'empty' },
    el('div', { class: 'empty-ic', html: icon(ic) }),
    el('h3', { text: title }),
    el('p', { text }),
    action || null);
}

/* ======================================================================
   Home
   ====================================================================== */
function topBy(list, key, n, filter) {
  if (!filter && (key === 'added' || key === 'rating')) {
    const K = list.length && S[list[0].kind];
    if (K && list === K.visible) return sortedList(K, 'all', key).slice(0, n);
  }
  const arr = filter ? list.filter(filter) : list.slice();
  return arr.sort((a, b) => b[key] - a[key]).slice(0, n);
}

function renderHome() {
  const rows = $('#home-rows');
  rows.innerHTML = '';
  setupHero();

  const vod = S.vod.visible, ser = S.series.visible, live = S.live.visible;
  const add = (r) => { if (r) rows.append(r); };

  add(el('div', { id: 'shortcut-slot' }));
  add(el('div', { id: 'continue-slot' }));

  const recentLive = Store.recentLive.map((id) => S.live.byId.get(id)).filter(Boolean);
  add(row('Recently Watched Channels', recentLive.map((c) => channelCard(c, recentLive)), { channels: true }));
  const favLive = Store.fav.live.map((id) => S.live.byId.get(id)).filter(Boolean);
  add(row('Your Favorite Channels', favLive.map((c) => channelCard(c, favLive)), { channels: true }));

  if (isPending('vod')) add(loadingRow('Movies', 'vod'));
  if (isPending('series')) add(loadingRow('Series', 'series'));
  if (isPending('live')) add(loadingRow('Live TV', 'live'));
  add(row('New Movies', topBy(vod, 'added', 30).map(posterCard), { onAll: () => go('movies') }));
  add(row('New Episodes & Series', topBy(ser, 'added', 30).map(posterCard), { onAll: () => go('series') }));
  add(row('Top Rated Movies', topBy(vod, 'rating', 30, (i) => i.rating > 0).map(posterCard)));

  const firstLiveCat = S.live.visibleCats[0];
  if (firstLiveCat) {
    const chs = (S.live.byCat.get(firstLiveCat.id) || []).slice(0, 24);
    add(row('Live Now · ' + firstLiveCat.name, chs.map((c) => channelCard(c, chs)), { channels: true, onAll: () => { S.liveCat = firstLiveCat.id; go('live'); selectLiveCat(firstLiveCat.id); } }));
  }

  add(row('Top Rated Series', topBy(ser, 'rating', 30, (i) => i.rating > 0).map(posterCard)));

  const catRows = (kind, n, viewName) => S[kind].visibleCats
    .filter((c) => (S[kind].byCat.get(c.id) || []).length >= 4)
    .slice(0, n)
    .forEach((c) => add(row(c.name, topBy(S[kind].byCat.get(c.id), 'added', 30).map(posterCard), {
      onAll: () => { S.browse[viewName].cat = c.id; S.built[viewName] = false; go(viewName); }
    })));
  catRows('vod', 8, 'movies');
  catRows('series', 5, 'series');

  if (!vod.length && !ser.length && !live.length && KIND_ORDER.every((k) => S.load[k] === 'ready')) {
    rows.append(emptyState('wifi', 'Your library is empty', 'The server did not return any channels, movies or series for this account.',
      el('button', { class: 'btn btn-primary', html: icon('refresh') + '<span>Refresh library</span>', onclick: refreshLibrary })));
  }
  refreshContinueRow();
  showShortcutBanner();
}

/* ---------- Desktop / Start menu shortcut ---------- */
async function makeShortcut(where) {
  if (!Bridge.createShortcut) { toast('Shortcuts are created by the installer in this version.'); return false; }
  const r = await Bridge.createShortcut(where);
  if (r && r.ok) {
    toast(where === 'startmenu' ? 'Astra Play added to the Start menu' : 'Astra Play icon added to your desktop', 'success');
    return true;
  }
  toast('Could not create the shortcut: ' + ((r && r.error) || 'unknown error'), 'error');
  return false;
}

async function showShortcutBanner() {
  const slot = $('#shortcut-slot');
  if (!slot || !Bridge.shortcutStatus || LS.get('astra:shortcutDismissed', false)) return;
  const st = await Bridge.shortcutStatus();
  if (!st.supported || st.desktop) return;
  slot.innerHTML = '';
  const close = () => { LS.set('astra:shortcutDismissed', true); slot.innerHTML = ''; };
  slot.append(el('div', { class: 'sc-banner' },
    el('div', { class: 'sc-ic logo-mark', html: logoSvg() }),
    el('div', { class: 'sc-text' }, el('b', { text: 'Put Astra Play on your desktop' }), el('span', { text: 'Open the app with one double-click next time. No need to look for the file.' })),
    el('button', { class: 'btn btn-primary', html: icon('plus') + '<span>Create desktop shortcut</span>', onclick: async () => { if (await makeShortcut('desktop')) close(); } }),
    el('button', { class: 'btn btn-glass', text: 'Also Start menu', onclick: () => makeShortcut('startmenu') }),
    el('button', { class: 'sc-close', title: 'Not now', html: icon('close'), onclick: close })));
}

function loadingRow(title, kind) {
  const failed = S.load[kind] === 'error';
  const sec = el('section', { class: 'row loading-row' },
    el('div', { class: 'row-head' }, el('h2', { text: failed ? `${title} couldn't load` : `Loading ${title}…` }),
      failed ? el('button', { class: 'row-all show', html: `${icon('refresh')} Try again`, onclick: () => retryKind(kind) }) : el('span', { class: 'mini-spin' })),
    el('div', { class: 'row-track' + (kind === 'live' ? ' channels' : '') },
      Array.from({ length: 10 }, () => el('div', { class: 'card skel-card ' + (kind === 'live' ? 'channel' : 'poster') }, el('div', { class: 'skeleton fill' })))));
  return sec;
}

function refreshContinueRow() {
  const slot = $('#continue-slot');
  if (!slot) return;
  slot.innerHTML = '';
  const items = Store.continueList().slice(0, 20);
  const r = row('Continue Watching', items.map(continueCard), { wide: true });
  if (r) slot.append(r);
}

function setupHero() {
  const hero = $('#hero');
  if (S.heroItems.length && hero.querySelector('.hero-bg') && S.heroItems.every((i) => S[i.kind].byId.get(i.id) === i)) return;
  clearInterval(S.heroTimer);
  hero.innerHTML = '';
  let pool = topBy(S.vod.visible, 'added', 60, (i) => i.icon);
  if (pool.length < 3) pool = pool.concat(topBy(S.series.visible, 'added', 40, (i) => i.icon));
  S.heroItems = shuffle(pool).slice(0, 6);
  if (!S.heroItems.length && (isPending('vod') || isPending('series'))) {
    hero.classList.add('compact');
    hero.append(el('div', { class: 'hero-content' },
      el('div', { class: 'hero-kicker', html: `${icon('sparkle')}<span>Welcome, ${esc(S.profile.name)}</span>` }),
      el('h1', { class: 'hero-title', text: 'Getting your library ready…' }),
      el('p', { class: 'hero-desc', text: S.live.items.length ? 'Live TV is ready. Movies and series appear here as soon as they finish loading.' : 'Channels, movies and series load one after another. You can start watching as soon as each one is ready.' }),
      el('div', { class: 'hero-actions' }, S.live.items.length ? el('button', { class: 'btn btn-primary btn-lg', html: icon('tv') + '<span>Watch Live TV</span>', onclick: () => go('live') }) : null)));
    return;
  }
  if (!S.heroItems.length) {
    hero.classList.add('compact');
    hero.append(el('div', { class: 'hero-content' }, el('h1', { class: 'hero-title', text: 'Welcome to Astra Play' }),
      el('p', { class: 'hero-desc', text: 'Browse live channels, or open Settings to manage your account.' }),
      el('div', { class: 'hero-actions' }, el('button', { class: 'btn btn-primary btn-lg', html: icon('tv') + '<span>Watch Live TV</span>', onclick: () => go('live') }))));
    return;
  }
  hero.classList.remove('compact');
  hero.append(
    el('div', { class: 'hero-bg' }),
    el('div', { class: 'hero-grad' }),
    el('div', { class: 'hero-content' }),
    el('div', { class: 'hero-dots' }, S.heroItems.map((_, i) => el('button', { class: 'hero-dot', onclick: () => showHero(i, true) }))));
  showHero(0);
  S.heroTimer = setInterval(() => {
    if (S.view !== 'home' || player.mode !== 'hidden' || !$('#modal').classList.contains('hidden') || document.hidden) return;
    if (!Settings.get('heroAutoplay')) return;
    showHero((S.heroIdx + 1) % S.heroItems.length);
  }, 10000);
}

async function showHero(i) {
  S.heroIdx = i;
  const item = S.heroItems[i];
  const hero = $('#hero');
  const bg = $('.hero-bg', hero);
  const content = $('.hero-content', hero);
  $$('.hero-dot', hero).forEach((d, j) => d.classList.toggle('active', j === i));

  const layer = el('div', { class: 'hero-layer poster-mode', style: { backgroundImage: `url("${pic(item.icon, 300)}")` } });
  bg.append(layer);
  requestAnimationFrame(() => layer.classList.add('in'));
  setTimeout(() => { $$('.hero-layer', bg).slice(0, -1).forEach((n) => n.remove()); }, 900);

  const kindLabel = item.kind === 'vod' ? 'Movie' : 'Series';
  content.innerHTML = '';
  content.append(
    el('div', { class: 'hero-kicker', html: `${icon('sparkle')}<span>New on Astra · ${kindLabel}</span>` }),
    el('h1', { class: 'hero-title', text: item.name }),
    el('div', { class: 'hero-meta', html: metaLine(item) }),
    el('p', { class: 'hero-desc', text: item.plot || ' ' }),
    el('div', { class: 'hero-actions' },
      el('button', { class: 'btn btn-white btn-lg', html: icon('play') + '<span>Play</span>', onclick: () => item.kind === 'vod' ? playMovie(item) : openDetail(item.kind, item.id) }),
      el('button', { class: 'btn btn-glass btn-lg', html: icon('info') + '<span>More info</span>', onclick: () => openDetail(item.kind, item.id) })));
  content.classList.remove('in'); void content.offsetWidth; content.classList.add('in');

  const info = await getInfo(item.kind, item.id).catch(() => null);
  if (!info || S.heroItems[S.heroIdx] !== item) return;
  if (info.backdrop) {
    const pre = new Image();
    pre.onload = () => { if (S.heroItems[S.heroIdx] !== item) return; layer.style.backgroundImage = `url("${pic(info.backdrop, 1600)}")`; layer.classList.remove('poster-mode'); };
    pre.src = pic(info.backdrop, 1600);
  }
  if (info.plot) $('.hero-desc', content).textContent = info.plot;
  const meta = [metaLine(item), info.genre ? `<span>${esc(info.genre.split(/[,/]/).slice(0, 3).join(' · '))}</span>` : '', info.duration ? `<span>${esc(info.duration)}</span>` : ''].filter(Boolean);
  $('.hero-meta', content).innerHTML = meta.join('<i class="sep"></i>');
}

/* ======================================================================
   Details (movies / series info)
   ====================================================================== */
function fmtDuration(info) {
  if (info.duration_secs) return fmtMinutes(Number(info.duration_secs));
  if (info.duration && /\d+:\d+/.test(info.duration)) {
    const [h, m] = info.duration.split(':').map(Number);
    return h ? `${h}h ${m}m` : `${m}m`;
  }
  if (info.episode_run_time) return info.episode_run_time + 'm';
  return info.duration || '';
}

async function getInfo(kind, id) {
  const key = kind + ':' + id;
  if (S.infoCache.has(key)) return S.infoCache.get(key);
  const p = (async () => {
    const ck = `${S.profile.id}_info_${kind}_${id}`;
    let d = null;
    const c = await Bridge.cacheGet(ck);
    if (c && c.d && Date.now() - c.ts < 24 * 3600 * 1000) d = c.d;
    if (!d) {
      d = kind === 'vod' ? await S.api.call('get_vod_info', { vod_id: id }) : await S.api.call('get_series_info', { series_id: id });
      if (d && typeof d === 'object') Bridge.cacheSet(ck, { ts: Date.now(), d });
    }
    const info = (d && d.info && !Array.isArray(d.info)) ? d.info : {};
    const bd = Array.isArray(info.backdrop_path) ? info.backdrop_path[0] : info.backdrop_path;
    const out = {
      raw: d,
      backdrop: bd || '',
      poster: info.movie_image || info.cover_big || info.cover || '',
      plot: info.plot || info.description || '',
      cast: info.cast || info.actors || '',
      director: info.director || '',
      genre: info.genre || '',
      release: info.releasedate || info.release_date || info.releaseDate || '',
      duration: fmtDuration(info),
      rating: parseFloat(info.rating) || 0,
      trailer: info.youtube_trailer || '',
      ext: (d && d.movie_data && d.movie_data.container_extension) || ''
    };
    if (kind === 'series') {
      let eps = d && d.episodes;
      let seasons = {};
      if (Array.isArray(eps)) {
        eps.flat().forEach((e) => { const s = String(e.season || 1); (seasons[s] = seasons[s] || []).push(e); });
      } else if (eps && typeof eps === 'object') seasons = eps;
      const keys = Object.keys(seasons).sort((a, b) => Number(a) - Number(b));
      out.seasons = keys.map((k) => ({
        num: k,
        name: ((d.seasons || []).find((s) => String(s.season_number) === k) || {}).name || 'Season ' + k,
        episodes: (seasons[k] || []).map((e) => ({
          id: String(e.id), num: Number(e.episode_num) || 0, season: Number(e.season || k),
          title: e.title || 'Episode ' + e.episode_num, ext: e.container_extension || 'mp4',
          image: (e.info && (e.info.movie_image || e.info.cover_big)) || '',
          plot: (e.info && e.info.plot) || '',
          duration: e.info ? fmtDuration(e.info) : ''
        })).sort((a, b) => a.num - b.num)
      }));
      out.flat = out.seasons.flatMap((s) => s.episodes);
    }
    return out;
  })();
  S.infoCache.set(key, p);
  p.catch(() => S.infoCache.delete(key));
  return p;
}

function closeModal() {
  $('#modal').classList.add('hidden');
  document.body.classList.remove('modal-open');
}

async function openDetail(kind, id) {
  const item = S[kind] && S[kind].byId.get(String(id));
  if (!item) return;
  const card = $('#modal-card');
  card.innerHTML = '';
  card.scrollTop = 0;
  $('#modal').classList.remove('hidden');
  document.body.classList.add('modal-open');

  const heroBg = el('div', { class: 'm-hero-bg poster-mode', style: { backgroundImage: item.icon ? `url("${pic(item.icon, 300)}")` : '' } });
  const actions = el('div', { class: 'm-actions' }, el('div', { class: 'skeleton btn-skel' }), el('div', { class: 'skeleton btn-skel sm' }));
  const metaEl = el('div', { class: 'm-meta', html: metaLine(item) });
  const plotEl = el('p', { class: 'm-plot' }, el('span', { class: 'skeleton line' }), el('span', { class: 'skeleton line' }), el('span', { class: 'skeleton line short' }));
  const sideEl = el('div', { class: 'm-side' });
  const extra = el('div', { class: 'm-extra' });

  card.append(
    el('button', { class: 'm-close', html: icon('close'), onclick: closeModal, title: 'Close (Esc)' }),
    el('div', { class: 'm-hero', style: { '--h': hueOf(item.id) } }, heroBg, el('div', { class: 'm-hero-grad' }),
      el('div', { class: 'm-hero-content' },
        el('div', { class: 'm-kind', text: kind === 'vod' ? 'MOVIE' : 'SERIES' }),
        el('h1', { text: item.name }),
        actions)),
    el('div', { class: 'm-body' }, el('div', { class: 'm-main' }, metaEl, plotEl), sideEl),
    extra);

  let info;
  try { info = await getInfo(kind, id); } catch (e) { info = { plot: '', seasons: [], flat: [] }; toast('Could not load details: ' + e.message, 'error'); }
  if ($('#modal').classList.contains('hidden')) return;

  if (info.backdrop) {
    const pre = new Image();
    pre.onload = () => { heroBg.style.backgroundImage = `url("${pic(info.backdrop, 1280)}")`; heroBg.classList.remove('poster-mode'); };
    pre.src = pic(info.backdrop, 1280);
  }

  const metaParts = [];
  const rating = info.rating || item.rating;
  if (rating) metaParts.push(`<span class="rate">${icon('star')}${Number(rating).toFixed(1)}</span>`);
  const year = (String(info.release).match(/(19|20)\d{2}/) || [item.year])[0];
  if (year) metaParts.push(`<span>${esc(year)}</span>`);
  if (info.duration && kind === 'vod') metaParts.push(`<span>${esc(info.duration)}</span>`);
  if (kind === 'series' && info.seasons) metaParts.push(`<span>${info.seasons.length} season${info.seasons.length === 1 ? '' : 's'}</span>`);
  metaParts.push('<span class="hd-badge">HD</span>');
  metaEl.innerHTML = metaParts.join('<i class="sep"></i>');
  plotEl.textContent = info.plot || item.plot || 'No description available.';

  sideEl.innerHTML = '';
  const sideRow = (label, val) => val ? el('div', { class: 'm-side-row' }, el('span', { text: label + ': ' }), el('b', { text: String(val).replace(/\s*,\s*/g, ', ') })) : null;
  sideEl.append(sideRow('Cast', info.cast), sideRow('Director', info.director), sideRow('Genres', info.genre), sideRow('Released', info.release));

  // actions
  actions.innerHTML = '';
  const favBtn = el('button', { class: 'btn-circle', title: 'My List' });
  const updFav = () => { const f = Store.isFav(kind, item.id); favBtn.innerHTML = icon(f ? 'check' : 'plus'); favBtn.classList.toggle('on', f); favBtn.title = f ? 'Remove from My List' : 'Add to My List'; };
  favBtn.addEventListener('click', () => { const on = Store.toggleFav(kind, item.id); updFav(); toast(on ? 'Added to My List' : 'Removed from My List', 'success'); S.built.movies = S.built.series = false; });
  updFav();

  if (kind === 'vod') {
    const pr = Store.getProgress('vod:' + item.id);
    const canResume = pr && pr.dur && pr.pos / pr.dur < 0.95 && pr.pos > 30;
    actions.append(el('button', { class: 'btn btn-white btn-lg', html: icon('play') + `<span>${canResume ? 'Resume' : 'Play'}</span>`, onclick: () => { closeModal(); playMovie(item, { info, resume: true }); } }));
    if (canResume) actions.append(el('button', { class: 'btn btn-glass btn-lg', html: icon('replay') + '<span>From start</span>', onclick: () => { closeModal(); playMovie(item, { info, resume: false }); } }));
    if (canResume) {
      plotEl.before(el('div', { class: 'm-resume' }, el('div', { class: 'card-progress static' }, el('i', { style: { width: (pr.pos / pr.dur * 100) + '%' } })), el('span', { text: fmtMinutes(pr.dur - pr.pos) + ' left' })));
    }
  } else {
    const target = seriesResumeTarget(item, info);
    if (target) {
      actions.append(el('button', { class: 'btn btn-white btn-lg', html: icon('play') + `<span>${target.label}</span>`, onclick: () => { closeModal(); playEpisode(item, info, target.index, { resume: target.resume }); } }));
    }
  }
  actions.append(favBtn);
  if (info.trailer) actions.append(el('button', { class: 'btn-circle', title: 'Watch trailer', html: icon('trailer'), onclick: () => Bridge.openExternal('https://www.youtube.com/watch?v=' + encodeURIComponent(info.trailer)) }));
  if (IS_TV) setTimeout(() => { const b = $('.m-actions .btn-white', card) || $('.m-actions button', card) || $('.m-close', card); if (b) b.focus(); }, 60);

  // series episodes
  if (kind === 'series') renderEpisodes(extra, item, info);

  // more like this
  const similar = (S[kind].byCat.get(item.cat) || []).filter((x) => x.id !== item.id).slice(0, 18);
  if (similar.length) {
    extra.append(el('div', { class: 'm-section' }, el('h2', { text: 'More like this' }), el('div', { class: 'grid small' }, similar.map(posterCard))));
  }
}

function seriesResumeTarget(item, info) {
  const flat = info.flat || [];
  if (!flat.length) return null;
  let best = null;
  flat.forEach((e, i) => {
    const p = Store.getProgress('ep:' + e.id);
    if (p && (!best || p.ts > best.p.ts)) best = { p, i };
  });
  if (!best) return { index: 0, resume: false, label: `Play S${flat[0].season}:E${flat[0].num}` };
  const finished = best.p.pos / best.p.dur >= 0.95;
  if (finished && best.i < flat.length - 1) { const n = flat[best.i + 1]; return { index: best.i + 1, resume: false, label: `Play S${n.season}:E${n.num}` }; }
  const e = flat[best.i];
  return { index: best.i, resume: !finished, label: `${finished ? 'Replay' : 'Resume'} S${e.season}:E${e.num}` };
}

function renderEpisodes(container, item, info) {
  if (!info.seasons || !info.seasons.length) {
    container.append(el('div', { class: 'm-section' }, el('p', { class: 'muted', text: 'No episodes are available for this series yet.' })));
    return;
  }
  const list = el('div', { class: 'ep-list' });
  const select = el('select', { class: 'season-select' }, info.seasons.map((s, i) => el('option', { value: i, text: `${s.name} (${s.episodes.length})` })));
  const draw = (si) => {
    list.innerHTML = '';
    info.seasons[si].episodes.forEach((ep) => {
      const idx = info.flat.indexOf(ep);
      const p = Store.getProgress('ep:' + ep.id);
      const pct = p && p.dur ? Math.min(100, p.pos / p.dur * 100) : 0;
      const r = el('div', { class: 'ep-row', tabindex: 0 },
        el('div', { class: 'ep-num', text: String(ep.num) }),
        el('div', { class: 'ep-thumb', style: { '--h': hueOf(ep.id) } },
          imgEl(ep.image || info.poster || item.icon, '', 400),
          el('div', { class: 'ep-play', html: icon('play') }),
          pct > 1 ? el('div', { class: 'card-progress' }, el('i', { style: { width: pct + '%' } })) : null),
        el('div', { class: 'ep-text' },
          el('div', { class: 'ep-top' }, el('b', { text: ep.title }), el('span', { text: ep.duration })),
          el('p', { text: ep.plot || '' })));
      r.addEventListener('click', () => { closeModal(); playEpisode(item, info, idx, { resume: pct < 95 }); });
      r.addEventListener('keydown', (e) => { if (e.key === 'Enter') r.click(); });
      list.append(r);
    });
  };
  // open the season of the episode to resume
  const t = seriesResumeTarget(item, info);
  let startSeason = 0;
  if (t) { const ep = info.flat[t.index]; startSeason = Math.max(0, info.seasons.findIndex((s) => s.episodes.includes(ep))); }
  select.value = startSeason;
  select.addEventListener('change', () => draw(Number(select.value)));
  container.append(el('div', { class: 'm-section' }, el('div', { class: 'ep-head' }, el('h2', { text: 'Episodes' }), select), list));
  draw(startSeason);
}

/* ======================================================================
   Playback
   ====================================================================== */
function playMovie(item, { info, resume = true } = {}) {
  const key = 'vod:' + item.id;
  const pr = Store.getProgress(key);
  const start = resume && Settings.get('resume') && pr && pr.dur && pr.pos / pr.dur < 0.95 ? Math.max(0, pr.pos - 3) : 0;
  const run = (inf) => {
    const ext = (inf && inf.ext) || item.ext;
    if (NATIVE) {
      nativePlay({
        mode: 'vod',
        index: 0,
        items: [{ title: item.name, subtitle: [item.year, inf && inf.genre && inf.genre.split(/[,/]/)[0]].filter(Boolean).join(' · '), urls: [S.api.vodUrl(item.id, ext)], key: key, start: Math.round(start * 1000) }]
      }, (r) => {
        if (r.dur > 0) Store.setProgress(key, { pos: r.ended ? r.dur / 1000 : r.pos / 1000, dur: r.dur / 1000, kind: 'vod', id: item.id, title: item.name, poster: item.icon, backdrop: inf && inf.backdrop });
      });
      return;
    }
    player.openFull();
    player.load({
      sources: vodSources(S.api.vodUrl(item.id, ext)),
      live: false,
      title: item.name,
      subtitle: [item.year, inf && inf.duration, inf && inf.genre && inf.genre.split(/[,/]/)[0]].filter(Boolean).join(' · '),
      poster: (inf && inf.backdrop) || '',
      startAt: start,
      onProgress: (pos, dur) => Store.setProgress(key, { pos, dur, kind: 'vod', id: item.id, title: item.name, poster: item.icon, backdrop: inf && inf.backdrop }),
      onEnded: () => { player.close(); },
      onClose: () => { if (S.view === 'home') refreshContinueRow(); }
    });
  };
  if (info) run(info);
  else getInfo('vod', item.id).then(run).catch(() => run(null));
}

function playEpisode(series, info, idx, { resume = true } = {}) {
  const ep = info.flat[idx];
  if (!ep) return;
  const key = 'ep:' + ep.id;
  const pr = Store.getProgress(key);
  const start = resume && Settings.get('resume') && pr && pr.dur && pr.pos / pr.dur < 0.95 ? Math.max(0, pr.pos - 3) : 0;
  const next = info.flat[idx + 1];
  if (NATIVE) {
    const eps = info.flat.slice(idx, idx + 60);
    const save = (e, pos, dur) => Store.setProgress('ep:' + e.id, {
      pos, dur, kind: 'episode', seriesId: series.id, epId: e.id, season: e.season, episode: e.num,
      title: series.name, epTitle: e.title, poster: e.image || series.icon, backdrop: info.backdrop
    });
    nativePlay({
      mode: 'series',
      index: 0,
      items: eps.map((e, i) => ({
        title: series.name, subtitle: `S${e.season}:E${e.num} · ${e.title}`,
        urls: [S.api.episodeUrl(e.id, e.ext)], key: 'ep:' + e.id, start: i === 0 ? Math.round(start * 1000) : 0
      }))
    }, (r) => {
      (r.finished || []).forEach((f) => { const e = eps[f.i]; if (e && f.dur > 0) save(e, f.dur / 1000, f.dur / 1000); });
      const e = eps[r.index];
      if (e && r.dur > 0) save(e, r.ended ? r.dur / 1000 : r.pos / 1000, r.dur / 1000);
    });
    return;
  }
  player.openFull();
  player.load({
    sources: vodSources(S.api.episodeUrl(ep.id, ep.ext)),
    live: false,
    title: series.name,
    subtitle: `S${ep.season}:E${ep.num} · ${ep.title}`,
    poster: info.backdrop || '',
    startAt: start,
    onNext: next ? () => playEpisode(series, info, idx + 1, { resume: false }) : null,
    onProgress: (pos, dur) => Store.setProgress(key, {
      pos, dur, kind: 'episode', seriesId: series.id, epId: ep.id, season: ep.season, episode: ep.num,
      title: series.name, epTitle: ep.title, poster: ep.image || series.icon, backdrop: info.backdrop
    }),
    onEnded: () => {
      if (next && Settings.get('autoNext')) player.showNext(`S${next.season}:E${next.num} · ${next.title}`, () => playEpisode(series, info, idx + 1, { resume: false }));
      else player.close();
    },
    onClose: () => { if (S.view === 'home') refreshContinueRow(); }
  });
}

async function resumeEntry(v) {
  if (v.kind === 'vod') {
    const item = S.vod.byId.get(String(v.id));
    if (item) playMovie(item, { resume: true });
    else toast('This movie is no longer available', 'error');
  } else {
    const series = S.series.byId.get(String(v.seriesId));
    if (!series) { toast('This series is no longer available', 'error'); return; }
    try {
      const info = await getInfo('series', series.id);
      const idx = info.flat.findIndex((e) => e.id === String(v.epId));
      playEpisode(series, info, Math.max(0, idx), { resume: true });
    } catch (e) { toast('Could not open episode: ' + e.message, 'error'); }
  }
}

/** Movies and episodes: on Android play straight from the server (seeking works natively); the built-in proxy is the fallback. */
function vodSources(url) { return Bridge.android ? ['direct:' + url, url] : [url]; }

function liveSources(id) {
  const allowed = (S.user.allowed_output_formats || []).map(String);
  const pref = Settings.get('liveFormat');
  const tsOk = window.mpegts && mpegts.isSupported();
  // Android: HLS first (small pieces with retries cope better with mobile/VPN connections)
  // Android native player: TS first (starts instantly on Xtream servers, HLS can take seconds to be prepared)
  let order = pref === 'm3u8' ? ['m3u8', 'ts'] : pref === 'ts' ? ['ts', 'm3u8'] : (NATIVE || (tsOk && !Bridge.android) ? ['ts', 'm3u8'] : ['m3u8', 'ts']);
  if (allowed.length) {
    const f = order.filter((x) => allowed.includes(x));
    if (f.length) order = f.concat(order.filter((x) => !f.includes(x)));
  }
  return order.map((ext) => S.api.liveUrl(id, ext));
}

/** Starts a channel in the player wherever it currently is (inline or full). */
function nativeLive(item, list) {
  list = (list && list.length) ? list : [item];
  let at = Math.max(0, list.findIndex((c) => c.id === item.id));
  const from = Math.max(0, at - 300);
  const chans = list.slice(from, from + 600);
  at -= from;
  const catName = (c) => { const k = S.live && S.live.catMap.get(c.cat); return k ? k.name : ''; };
  Store.pushRecentLive(item.id);
  S.liveCurrent = item;
  nativePlay({
    mode: 'live',
    index: at,
    items: chans.map((c) => ({ title: c.name, subtitle: catName(c), urls: liveSources(c.id), key: 'live:' + c.id, num: c.num || 0,
      epg: `${S.api.server}/player_api.php?${S.api.creds}&action=get_short_epg&stream_id=${encodeURIComponent(c.id)}&limit=4` }))
  }, (r) => {
    const ch = chans[r.index];
    if (!ch) return;
    S.liveCurrent = ch;
    Store.pushRecentLive(ch.id);
    if (S.view === 'live' && S.built.live) {
      ensureLiveRow(ch.id);
      highlightLive(ch.id);
      renderLiveInfo(ch);
      if (IS_TV) { focusLiveRow(ch.id); setTimeout(() => focusLiveRow(ch.id), 250); }
    }
    S.built.home = false;
  });
}

function startLive(item, list) {
  if (NATIVE) { nativeLive(item, list); return; }
  Store.pushRecentLive(item.id);
  S.liveCurrent = item;
  player.load({
    sources: liveSources(item.id),
    live: true,
    title: item.name,
    subtitle: '',
    poster: '',
    channels: list,
    channelId: item.id,
    onChannel: (ch) => {
      startLive(ch, list);
      if (S.view === 'live') { highlightLive(ch.id); renderLiveInfo(ch); }
    },
    onClose: () => { $$('.ch-row.active').forEach((n) => n.classList.remove('active')); }
  });
  getEpg(item.id, 3).then((l) => {
    if (S.liveCurrent !== item) return;
    const now = l[0];
    if (now) player.setSubtitle(`Now: ${now.title}  ·  ${fmtClock(now.start)} – ${fmtClock(now.end)}` + (l[1] ? `   |   Next: ${l[1].title}` : ''));
  }).catch(() => {});
}

function playLiveFull(item, list) {
  if (NATIVE) { nativeLive(item, list); return; }
  player.openFull();
  startLive(item, list);
}

async function getEpg(id, limit = 4) {
  const key = id + ':' + limit;
  const c = S.epgCache.get(key);
  if (c && Date.now() - c.ts < 10 * 60 * 1000) return c.list;
  const d = await S.api.call('get_short_epg', { stream_id: id, limit }, 15000);
  const now = Date.now() / 1000;
  const list = ((d && d.epg_listings) || []).map((x) => ({
    title: b64(x.title), desc: b64(x.description),
    start: Number(x.start_timestamp) || Date.parse(x.start) / 1000,
    end: Number(x.stop_timestamp) || Date.parse(x.end || x.stop) / 1000
  })).filter((x) => x.end > now).sort((a, b) => a.start - b.start);
  S.epgCache.set(key, { ts: Date.now(), list });
  return list;
}

/* ======================================================================
   Live TV view
   ====================================================================== */
function renderLive() {
  const catList = $('#live-cat-list');
  const filter = $('#live-cat-filter');
  let lastQ = null;
  const draw = () => {
    const q = filter.value.trim().toLowerCase();
    // keep the list exactly where the user left it (and the cursor on the same category) when it is redrawn
    const sameQuery = q === lastQ;
    const keepTop = sameQuery ? catList.scrollTop : (lastQ === null ? (S.liveCatTop || 0) : 0);
    const ae = document.activeElement;
    const focusedId = ae && catList.contains(ae) ? ae.dataset.id : null;
    lastQ = q;
    catList.innerHTML = '';
    const entry = (id, name, count, ic) => {
      const b = el('button', { class: 'cat-item' + (S.liveCat === id ? ' active' : ''), 'data-id': id },
        ic ? el('span', { class: 'cat-ic', html: icon(ic) }) : null,
        el('span', { class: 'cat-name', text: name }),
        el('span', { class: 'cat-count', text: count.toLocaleString() }));
      b.addEventListener('click', () => selectLiveCat(id));
      catList.append(b);
    };
    if (!q) {
      entry('all', 'All channels', S.live.visible.length, 'grid');
      entry('fav', 'Favorites', Store.fav.live.filter((id) => S.live.byId.has(id)).length, 'star');
      entry('recent', 'Recently watched', Store.recentLive.filter((id) => S.live.byId.has(id)).length, 'history');
      catList.append(el('div', { class: 'cat-sep' }));
    }
    S.live.visibleCats.filter((c) => !q || c.name.toLowerCase().includes(q))
      .forEach((c) => entry(c.id, c.name, (S.live.byCat.get(c.id) || []).length));
    catList.scrollTop = keepTop;
    if (focusedId) {
      const b = catList.querySelector(`.cat-item[data-id="${CSS.escape(focusedId)}"]`);
      if (b) b.focus({ preventScroll: true });
    }
  };
  catList.onscroll = () => { S.liveCatTop = catList.scrollTop; };
  filter.oninput = debounce(draw, 120);
  S.drawLiveCats = draw;
  draw();
  requestAnimationFrame(() => {
    const act = catList.querySelector('.cat-item.active');
    if (!act) return;
    const a = act.getBoundingClientRect(), b = catList.getBoundingClientRect();
    if (a.top < b.top || a.bottom > b.bottom) catList.scrollTop += a.top - b.top - b.height / 3;
  });
  $('#live-ch-filter').oninput = debounce(() => drawLiveChannels(), 150);
  selectLiveCat(S.liveCat);
  if (!S.live.items.length) {
    $('#live-ch-list').innerHTML = '';
    $('#live-ch-list').append(isPending('live') ? kindState('live') : emptyState('tv', 'No live channels', 'Your subscription has no live TV channels.'));
  }
}

function liveListFor(id) {
  if (id === 'all') return S.live.visible;
  if (id === 'fav') return Store.fav.live.map((x) => S.live.byId.get(x)).filter(Boolean);
  if (id === 'recent') return Store.recentLive.map((x) => S.live.byId.get(x)).filter(Boolean);
  return S.live.byCat.get(id) || [];
}

function selectLiveCat(id) {
  S.liveCat = id;
  $$('#live-cat-list .cat-item').forEach((b) => b.classList.toggle('active', b.dataset.id === id));
  const names = { all: 'All channels', fav: 'Favorite channels', recent: 'Recently watched' };
  $('#live-cat-title').textContent = names[id] || (S.live.catMap.get(id) || {}).name || 'Channels';
  $('#live-ch-filter').value = '';
  drawLiveChannels();
}

let liveObserver = null;
let epgQueue = [];
let epgBusy = 0;

function drawLiveChannels() {
  const q = $('#live-ch-filter').value.trim().toLowerCase();
  const base = liveListFor(S.liveCat);
  const list = q ? base.filter((c) => c.lname.includes(q)) : base;
  S.liveList = list;
  $('#live-count').textContent = list.length.toLocaleString();
  const box = $('#live-ch-list');
  box.innerHTML = '';
  box.scrollTop = 0;
  if (liveObserver) liveObserver.disconnect();
  epgQueue = [];
  liveObserver = new IntersectionObserver((entries) => {
    entries.forEach((en) => {
      if (!en.isIntersecting) return;
      liveObserver.unobserve(en.target);
      if (en.target.classList.contains('sentinel')) { en.target.remove(); more(); return; }
      loadLogo(en.target);
      epgQueue.push(en.target);
      pumpEpg();
    });
  }, { root: box, rootMargin: '200px' });

  if (!list.length) {
    box.append(emptyState(S.liveCat === 'fav' ? 'star' : 'search', S.liveCat === 'fav' ? 'No favorite channels yet' : 'No channels found',
      S.liveCat === 'fav' ? 'Click the star next to any channel to add it here.' : 'Try another category or search.'));
    return;
  }
  let shown = 0;
  const more = () => {
    const frag = document.createDocumentFragment();
    list.slice(shown, shown + 120).forEach((c, i) => frag.append(liveRow(c, shown + i)));
    shown += 120;
    box.append(frag);
    if (shown < list.length) { const s = el('div', { class: 'sentinel' }); box.append(s); liveObserver.observe(s); }
    $$('.ch-row:not([data-obs])', box).forEach((r) => { r.dataset.obs = 1; liveObserver.observe(r); });
  };
  S.liveMore = () => { $$('.sentinel', box).forEach((n) => n.remove()); if (shown < list.length) more(); };
  S.liveShown = () => shown;
  more();
  if (S.liveCurrent) highlightLive(S.liveCurrent.id, false);
}

/** TV: makes sure a channel's row exists (long lists are drawn 120 rows at a time). */
function ensureLiveRow(id) {
  let r = $(`#live-ch-list .ch-row[data-id="${CSS.escape(id)}"]`);
  if (r) return r;
  const idx = S.liveList.findIndex((c) => c.id === id);
  if (idx < 0 || !S.liveMore) return null;
  let guard = 0;
  while (!r && S.liveShown() <= idx && guard++ < 200) {
    S.liveMore();
    r = $(`#live-ch-list .ch-row[data-id="${CSS.escape(id)}"]`);
  }
  return r;
}

/** TV: puts the remote's cursor on the channel that is playing (or was last played), centred in the list. */
function focusLiveRow(id) {
  if (!id || S.view !== 'live') return false;
  const r = ensureLiveRow(id);
  if (!r) return false;
  r.focus({ preventScroll: true });
  r.scrollIntoView({ block: 'center' });
  return true;
}
window.focusLiveRow = focusLiveRow;

function liveRow(c, i) {
  const fav = Store.isFav('live', c.id);
  const r = el('div', { class: 'ch-row', 'data-id': c.id, tabindex: 0 },
    el('span', { class: 'ch-num', text: String(c.num || i + 1) }),
    el('div', { class: 'ch-logo-sm', style: { '--h': hueOf(c.id) } }, el('span', { text: initials(c.name) }), lazyLogo(c.icon)),
    el('div', { class: 'ch-text' }, el('div', { class: 'ch-title', text: c.name }), el('div', { class: 'ch-epg' })),
    el('button', { class: 'ch-fav' + (fav ? ' on' : ''), title: fav ? 'Remove from favorites' : 'Add to favorites', html: icon(fav ? 'star' : 'starOutline') }));
  r.addEventListener('click', (e) => {
    if (e.target.closest('.ch-fav')) {
      const on = Store.toggleFav('live', c.id);
      const b = $('.ch-fav', r);
      b.classList.toggle('on', on);
      b.innerHTML = icon(on ? 'star' : 'starOutline');
      if (S.drawLiveCats) S.drawLiveCats();
      if (S.liveCurrent && S.liveCurrent.id === c.id) renderLiveInfo(c);
      S.built.home = false;
      return;
    }
    previewChannel(c);
  });
  r.addEventListener('dblclick', (e) => { if (!e.target.closest('.ch-fav')) { previewChannel(c); if (!NATIVE) player.openFull(); } });
  r.addEventListener('keydown', (e) => {
    if (e.key !== 'Enter' || e.target !== r) return;
    e.preventDefault();
    if (IS_TV || (S.liveCurrent && S.liveCurrent.id === c.id)) { previewChannel(c); if (!NATIVE) player.openFull(); } else previewChannel(c);
  });
  return r;
}

let epgWait = 0;
/** Channel logos: the picture is fetched only when its row scrolls into view (TV boxes stay fast). */
function lazyLogo(src) {
  if (!src) return null;
  const i = el('img', { alt: '', decoding: 'async', draggable: 'false' });
  i.dataset.src = pic(src, 120);
  i.addEventListener('error', () => i.remove());
  i.addEventListener('load', () => i.classList.add('loaded'));
  return i;
}
let logoWait = [];
function loadLogo(row) {
  const i = row.querySelector('img[data-src]');
  if (!i) return;
  if (window.tvFast) { logoWait.push(row); return; }
  i.src = i.dataset.src;
  delete i.dataset.src;
}

function pumpEpg() {
  // TV: while the remote button is held down, rows fly past: only fetch guides for rows that stay on screen
  if (window.tvFast) { if (!epgWait) epgWait = setTimeout(() => { epgWait = 0; pumpEpg(); }, 300); return; }
  while (epgBusy < (loadRunning ? 1 : 4) && epgQueue.length) {
    const rowEl = epgQueue.shift();
    if (!rowEl.isConnected) continue;
    epgBusy++;
    getEpg(rowEl.dataset.id, 2).then((l) => {
      const now = l[0];
      const box = $('.ch-epg', rowEl);
      if (now && box) {
        const pct = Math.min(100, Math.max(0, (Date.now() / 1000 - now.start) / (now.end - now.start) * 100));
        box.innerHTML = `<span class="epg-now">${esc(now.title)}</span><span class="epg-bar"><i style="width:${pct}%"></i></span>`;
      }
    }).catch(() => {}).finally(() => { epgBusy--; pumpEpg(); });
  }
}

function isOnScreen(r) {
  const box = r.closest('.ch-list');
  if (!box) return true;
  const a = r.getBoundingClientRect(), b = box.getBoundingClientRect();
  return a.bottom > b.top - 200 && a.top < b.bottom + 200;
}
window.astraFastDone = () => {
  const waiting = logoWait; logoWait = [];
  waiting.filter((r) => r.isConnected && isOnScreen(r)).forEach(loadLogo);
  epgQueue = []; $$('#live-ch-list .ch-row').filter(isOnScreen).forEach((r) => { if (!$('.epg-now', r)) epgQueue.push(r); }); pumpEpg(); };

function highlightLive(id, scroll = true) {
  $$('#live-ch-list .ch-row').forEach((r) => r.classList.toggle('active', r.dataset.id === id));
  const a = $(`#live-ch-list .ch-row[data-id="${CSS.escape(id)}"]`);
  if (a && scroll) a.scrollIntoView({ block: 'nearest' });
}

function previewChannel(c) {
  if (NATIVE) { highlightLive(c.id); renderLiveInfo(c); nativeLive(c, S.liveList.length ? S.liveList : [c]); return; }
  if (player.mode !== 'full') player.mount($('#live-player-slot'));
  startLive(c, S.liveList.length ? S.liveList : [c]);
  highlightLive(c.id);
  renderLiveInfo(c);
}

function stepLive(dir) {
  const list = S.liveList;
  if (!list.length) return;
  let i = S.liveCurrent ? list.findIndex((c) => c.id === S.liveCurrent.id) : -1;
  i = Math.min(list.length - 1, Math.max(0, i + dir));
  if (NATIVE) { S.liveCurrent = list[i]; highlightLive(list[i].id); renderLiveInfo(list[i]); return; }
  previewChannel(list[i]);
}

async function renderLiveInfo(c) {
  const box = $('#live-info');
  const fav = Store.isFav('live', c.id);
  const cat = S.live.catMap.get(c.cat);
  const hadFocus = box.contains(document.activeElement);
  box.innerHTML = '';
  box.append(
    el('div', { class: 'li-head' },
      el('div', { class: 'li-logo', style: { '--h': hueOf(c.id) } }, imgEl(c.icon, '', 160) || el('span', { text: initials(c.name) })),
      el('div', { class: 'li-text' }, el('h2', { text: c.name }), el('span', { text: (cat ? cat.name : 'Live TV') + (c.num ? ' · Channel ' + c.num : '') })),
      el('div', { class: 'li-actions' },
        el('button', { class: 'btn-circle' + (fav ? ' on' : ''), title: 'Favorite', html: icon(fav ? 'star' : 'starOutline'), onclick: () => { Store.toggleFav('live', c.id); renderLiveInfo(c); drawLiveRowFav(c.id); if (S.drawLiveCats) S.drawLiveCats(); S.built.home = false; } }),
        el('button', { class: 'btn btn-primary', html: NATIVE ? icon('play') + '<span>Watch</span>' : icon('fullscreen') + '<span>Full screen</span>', onclick: () => (NATIVE ? nativeLive(c, S.liveList) : player.openFull()) }))),
    el('div', { class: 'li-epg' }, el('div', { class: 'li-epg-title', text: 'TV Guide' }), el('div', { class: 'li-epg-list' }, el('div', { class: 'skeleton line' }), el('div', { class: 'skeleton line' }))));
  if (hadFocus) { const w = $('.li-actions .btn-primary', box); if (w) w.focus({ preventScroll: true }); }
  let list = [];
  try { list = await getEpg(c.id, 8); } catch { /* no epg */ }
  if (S.liveCurrent !== c) return;
  const l = $('.li-epg-list', box);
  l.innerHTML = '';
  if (!list.length) { l.append(el('p', { class: 'muted', text: 'No programme guide is available for this channel.' })); return; }
  const now = Date.now() / 1000;
  list.forEach((p, i) => {
    const on = p.start <= now && p.end > now;
    const pct = on ? Math.min(100, (now - p.start) / (p.end - p.start) * 100) : 0;
    l.append(el('div', { class: 'epg-item' + (on ? ' now' : '') },
      el('div', { class: 'epg-time', text: `${fmtClock(p.start)} – ${fmtClock(p.end)}` }),
      el('div', { class: 'epg-body' },
        el('div', { class: 'epg-t' }, on ? el('span', { class: 'now-tag', text: 'NOW' }) : null, p.title),
        on && p.desc ? el('p', { text: p.desc }) : (i < 2 && p.desc ? el('p', { text: p.desc }) : null),
        on ? el('div', { class: 'epg-bar big' }, el('i', { style: { width: pct + '%' } })) : null)));
  });
}

function drawLiveRowFav(id) {
  const r = $(`#live-ch-list .ch-row[data-id="${CSS.escape(id)}"] .ch-fav`);
  if (!r) return;
  const on = Store.isFav('live', id);
  r.classList.toggle('on', on);
  r.innerHTML = icon(on ? 'star' : 'starOutline');
}

/* ======================================================================
   Movies / Series browse
   ====================================================================== */
function renderBrowse(view) {
  const kind = view === 'movies' ? 'vod' : 'series';
  const st = S.browse[view];
  const K = S[kind];
  const root = $('#view-' + view);
  root.innerHTML = '';
  if (isPending(kind)) {
    root.append(el('div', { class: 'browse-head' }, el('div', { class: 'browse-title' }, el('h1', { text: view === 'movies' ? 'Movies' : 'Series' }))), kindState(kind));
    return;
  }
  if (st.cat !== 'all' && st.cat !== 'fav' && !K.byCat.has(st.cat)) st.cat = 'all';

  const chips = el('div', { class: 'chips' });
  const chip = (id, name, count) => {
    const b = el('button', { class: 'chip' + (st.cat === id ? ' active' : ''), 'data-id': id }, name, count != null ? el('span', { text: count.toLocaleString() }) : null);
    b.addEventListener('click', () => { st.cat = id; $$('.chip', chips).forEach((x) => x.classList.toggle('active', x === b)); drawGrid(); });
    return b;
  };
  chips.append(chip('all', 'All', K.visible.length), chip('fav', 'My List', null));
  K.visibleCats.forEach((c) => chips.append(chip(c.id, c.name, (K.byCat.get(c.id) || []).length)));

  const sortSel = el('select', { class: 'select' },
    [['added', 'Recently added'], ['rating', 'Top rated'], ['az', 'A – Z'], ['za', 'Z – A'], ['year', 'Newest year']].map(([v, t]) => el('option', { value: v, text: t })));
  sortSel.value = st.sort;
  sortSel.addEventListener('change', () => { st.sort = sortSel.value; drawGrid(); });
  const filter = el('input', { class: 'filter-input', placeholder: `Filter ${view}…`, value: st.q });
  filter.addEventListener('input', debounce(() => { st.q = filter.value.trim().toLowerCase(); drawGrid(); }, 180));

  const countEl = el('span', { class: 'count-pill' });
  const grid = el('div', { class: 'grid' });
  root.append(
    el('div', { class: 'browse-head' },
      el('div', { class: 'browse-title' }, el('h1', { text: view === 'movies' ? 'Movies' : 'Series' }), countEl),
      el('div', { class: 'browse-tools' }, el('div', { class: 'filter-wrap', html: icon('search') }, filter), sortSel)),
    el('div', { class: 'chips-wrap' }, el('button', { class: 'chip-arrow', html: icon('left'), onclick: () => chips.scrollBy({ left: -400, behavior: 'smooth' }) }), chips, el('button', { class: 'chip-arrow', html: icon('right'), onclick: () => chips.scrollBy({ left: 400, behavior: 'smooth' }) })),
    grid);

  const active = $('.chip.active', chips);
  if (active) requestAnimationFrame(() => active.scrollIntoView({ inline: 'center', block: 'nearest' }));

  let obs = null;
  function drawGrid() {
    let list;
    if (st.cat === 'fav') {
      list = Store.fav[kind].map((id) => K.byId.get(id)).filter(Boolean);
      if (st.sort !== 'added') list = list.slice().sort(SORTS[st.sort]);
    } else {
      list = sortedList(K, st.cat, st.sort);
    }
    if (st.q) list = list.filter((i) => i.lname.includes(st.q));
    countEl.textContent = list.length.toLocaleString() + ' titles';
    grid.innerHTML = '';
    if (obs) obs.disconnect();
    if (!list.length) {
      grid.append(emptyState(st.cat === 'fav' ? 'bookmark' : 'search', st.cat === 'fav' ? 'Your list is empty' : 'Nothing found', st.cat === 'fav' ? 'Use the + button on any title to add it here.' : 'Try a different category or filter.'));
      return;
    }
    let shown = 0;
    obs = new IntersectionObserver((en) => { if (en.some((e) => e.isIntersecting)) { obs.disconnect(); more(); } }, { root: $('#content'), rootMargin: '900px' });
    const more = () => {
      const frag = document.createDocumentFragment();
      list.slice(shown, shown + PAGE).forEach((i) => frag.append(posterCard(i)));
      shown += PAGE;
      $('.sentinel', grid) && $('.sentinel', grid).remove();
      grid.append(frag);
      if (shown < list.length) { const s = el('div', { class: 'sentinel' }); grid.append(s); obs.observe(s); }
    };
    more();
  }
  drawGrid();
}

const COLLATOR = new Intl.Collator(undefined, { sensitivity: 'base', numeric: true });
const SORTS = {
  added: (a, b) => b.added - a.added,
  rating: (a, b) => b.rating - a.rating,
  az: (a, b) => COLLATOR.compare(a.name, b.name),
  za: (a, b) => COLLATOR.compare(b.name, a.name),
  year: (a, b) => (Number(b.year) || 0) - (Number(a.year) || 0) || b.added - a.added
};
/** Sorted lists are computed once per category and sort order, then reused. */
function sortedList(K, cat, sort) {
  if (!K.sortCache) K.sortCache = new Map();
  const key = cat + '|' + sort;
  let l = K.sortCache.get(key);
  if (!l) {
    l = (cat === 'all' ? K.visible : (K.byCat.get(cat) || [])).slice().sort(SORTS[sort]);
    K.sortCache.set(key, l);
  }
  return l;
}

/* ======================================================================
   My List
   ====================================================================== */
function renderMyList() {
  const root = $('#view-mylist');
  root.innerHTML = '';
  root.append(el('div', { class: 'browse-head' }, el('div', { class: 'browse-title' }, el('h1', { text: 'My List' }))));
  const rows = el('div', { class: 'rows' });
  root.append(rows);
  const add = (r) => { if (r) rows.append(r); };
  add(row('Continue Watching', Store.continueList().slice(0, 30).map(continueCard), { wide: true }));
  const movies = Store.fav.vod.map((id) => S.vod.byId.get(id)).filter(Boolean);
  const series = Store.fav.series.map((id) => S.series.byId.get(id)).filter(Boolean);
  const chans = Store.fav.live.map((id) => S.live.byId.get(id)).filter(Boolean);
  add(row('My Movies', movies.map(posterCard)));
  add(row('My Series', series.map(posterCard)));
  add(row('Favorite Channels', chans.map((c) => channelCard(c, chans)), { channels: true }));
  if (!rows.children.length) {
    rows.append(emptyState('bookmark', 'Nothing here yet', 'Add movies and series with the + button, star your favorite channels, and anything you start watching appears here.'));
  }
}

/* ======================================================================
   Search
   ====================================================================== */
function clearSearch() {
  const si = $('#search-input');
  if (!si.value) return;
  si.value = '';
  $('#search-clear').classList.add('hidden');
  $('#search-box').classList.remove('has-text');
  if (S.view === 'search') go(S.prevView || 'home');
}

function onSearch(raw) {
  const q = raw.trim().toLowerCase();
  $('#search-clear').classList.toggle('hidden', !raw);
  $('#search-box').classList.toggle('has-text', !!raw);
  if (q.length < 2) { if (S.view === 'search' && !q) go(S.prevView || 'home'); return; }
  if (S.view !== 'search') go('search');
  const root = $('#view-search');
  root.innerHTML = '';
  const words = q.split(/\s+/);
  const match = (i) => words.every((w) => i.lname.includes(w) || (i.genre && i.genre.toLowerCase().includes(w)));
  const score = (i) => (i.lname.startsWith(q) ? 0 : 1);
  const find = (kind, n) => S[kind].visible.filter(match).sort((a, b) => score(a) - score(b) || b.added - a.added).slice(0, n);
  const movies = find('vod', 60), series = find('series', 60), chans = find('live', 40);
  root.append(el('div', { class: 'browse-head' }, el('div', { class: 'browse-title' }, el('h1', { html: `Results for <span class="q">“${esc(raw.trim())}”</span>` }))));
  if (chans.length) root.append(el('section', { class: 'search-sec' }, el('h2', { text: `Channels (${chans.length})` }), el('div', { class: 'grid channels' }, chans.map((c) => channelCard(c, chans)))));
  if (movies.length) root.append(el('section', { class: 'search-sec' }, el('h2', { text: `Movies (${movies.length})` }), el('div', { class: 'grid' }, movies.map(posterCard))));
  if (series.length) root.append(el('section', { class: 'search-sec' }, el('h2', { text: `Series (${series.length})` }), el('div', { class: 'grid' }, series.map(posterCard))));
  if (!chans.length && !movies.length && !series.length) root.append(emptyState('search', 'No matches', `Nothing matches “${raw.trim()}”. Try a different spelling or fewer words.`));
}

/* ======================================================================
   Settings
   ====================================================================== */
function askPin(title) {
  return new Promise((resolve) => {
    const m = $('#pin-modal');
    const inp = $('#pin-input');
    $('#pin-title').textContent = title;
    inp.value = '';
    m.classList.remove('hidden');
    setTimeout(() => inp.focus(), 50);
    const done = (v) => { m.classList.add('hidden'); cleanup(); resolve(v); };
    const ok = () => done(inp.value);
    const cancel = () => done(null);
    const key = (e) => { if (e.key === 'Enter') ok(); if (e.key === 'Escape') cancel(); };
    const back = (e) => { if (e.target.closest('[data-close]')) cancel(); };
    $('#pin-ok').addEventListener('click', ok);
    $('#pin-cancel').addEventListener('click', cancel);
    inp.addEventListener('keydown', key);
    m.addEventListener('click', back);
    function cleanup() {
      $('#pin-ok').removeEventListener('click', ok);
      $('#pin-cancel').removeEventListener('click', cancel);
      inp.removeEventListener('keydown', key);
      m.removeEventListener('click', back);
    }
  });
}

function applyAdultChange() {
  ['live', 'vod', 'series'].forEach(refreshVisible);
  S.built = { settings: true };
}

async function renderSettings() {
  const root = $('#view-settings');
  root.innerHTML = '';
  const u = S.user, si = S.serverInfo;
  const fmtDate = (ts) => Number(ts) ? new Date(Number(ts) * 1000).toLocaleDateString(undefined, { year: 'numeric', month: 'long', day: 'numeric' }) : 'Unlimited';
  const daysLeft = Number(u.exp_date) ? Math.ceil((Number(u.exp_date) * 1000 - Date.now()) / 86400000) : null;

  const card = (title, ic, ...kids) => el('section', { class: 'set-card' }, el('div', { class: 'set-card-head', html: icon(ic) + `<h2>${esc(title)}</h2>` }), ...kids);
  const rowEl = (label, desc, control) => el('div', { class: 'set-row' }, el('div', { class: 'set-text' }, el('b', { text: label }), desc ? el('span', { text: desc }) : null), control);
  const toggle = (key, onChange) => {
    const t = el('button', { class: 'toggle' + (Settings.get(key) ? ' on' : ''), role: 'switch' });
    t.addEventListener('click', async () => {
      const nv = !Settings.get(key);
      if (onChange && (await onChange(nv)) === false) return;
      Settings.set(key, nv);
      t.classList.toggle('on', nv);
    });
    return t;
  };
  const select = (key, options, onChange) => {
    const s = el('select', { class: 'select' }, options.map(([v, t]) => el('option', { value: v, text: t })));
    s.value = Settings.get(key);
    s.addEventListener('change', () => { Settings.set(key, s.value); if (onChange) onChange(s.value); });
    return s;
  };
  const stat = (label, value, cls = '') => el('div', { class: 'stat ' + cls }, el('span', { text: label }), el('b', { text: value }));

  const info = await Bridge.appInfo();

  root.append(el('div', { class: 'browse-head' }, el('div', { class: 'browse-title' }, el('h1', { text: 'Settings' }))));
  const grid = el('div', { class: 'settings-grid' });
  root.append(grid);

  grid.append(card('Account', 'user',
    el('div', { class: 'acct-top' },
      el('div', { class: 'avatar lg', style: { '--h': hueOf(S.profile.id) }, text: initials(S.profile.name) }),
      el('div', {}, el('h3', { text: S.profile.name }), el('span', { class: 'muted', text: S.profile.server }))),
    el('div', { class: 'stats' },
      stat('Status', u.status || 'Active', /active/i.test(u.status || 'active') ? 'good' : 'bad'),
      stat('Username', u.username || S.profile.username),
      stat('Expires', fmtDate(u.exp_date), daysLeft != null && daysLeft < 7 ? 'bad' : ''),
      stat('Days left', daysLeft == null ? '∞' : String(Math.max(0, daysLeft))),
      stat('Connections', `${u.active_cons || 0} / ${u.max_connections || '–'}`),
      stat('Trial', String(u.is_trial) === '1' ? 'Yes' : 'No'),
      stat('Created', fmtDate(u.created_at)),
      stat('Server time', si.time_now || '–')),
    el('div', { class: 'stats lib' },
      stat('Channels', S.live.items.length.toLocaleString()),
      stat('Movies', S.vod.items.length.toLocaleString()),
      stat('Series', S.series.items.length.toLocaleString())),
    el('div', { class: 'set-actions' },
      el('button', { class: 'btn btn-glass', html: icon('refresh') + '<span>Refresh library</span>', onclick: refreshLibrary }),
      el('button', { class: 'btn btn-glass', html: icon('user') + '<span>Switch playlist</span>', onclick: switchProfile }),
      el('button', { class: 'btn btn-danger', html: icon('logout') + '<span>Sign out</span>', onclick: signOut }))));

  grid.append(card('Playback', 'play',
    rowEl('Live stream format', 'Auto picks the best format. Switch if channels buffer or fail to start.', select('liveFormat', [['auto', 'Auto (recommended)'], ['ts', 'MPEG-TS (.ts)'], ['m3u8', 'HLS (.m3u8)']])),
    rowEl('Live TV buffer', 'Live TV plays a little behind live and downloads ahead, so slow moments are covered (like YouTube). Bigger = smoother on weak connections.', select('liveBuffer', [['xlarge', 'Extra large (about 60 s behind live)'], ['large', 'Large (about 40 s, recommended)'], ['normal', 'Normal (about 25 s)'], ['small', 'Small (about 10 s, fastest start)']])),
    ...(NATIVE ? [rowEl('Live TV player', 'The Android engine opens channels fastest. Try VLC if a channel will not play.', select('liveEngine', [['exo', 'Android engine (recommended)'], ['vlc', 'VLC engine']]))] : []),
    ...(NATIVE ? [rowEl('Movie & series player', 'VLC handles every file type and jumping anywhere in a movie. Switch only if a movie will not play.', select('movieEngine', [['vlc', 'VLC engine (recommended)'], ['exo', 'Android engine']]))] : []),
    rowEl('Picture size', 'How video fills the screen.', select('aspect', [['contain', 'Fit to screen'], ['cover', 'Zoom / Fill'], ['fill', 'Stretch']])),
    rowEl('Resume where I left off', 'Movies and episodes continue from your last position.', toggle('resume')),
    rowEl('Auto-play next episode', 'Starts the next episode after a 10 second countdown.', toggle('autoNext')),
    rowEl('Rotating banner on Home', 'Cycle through featured titles automatically.', toggle('heroAutoplay')),
    rowEl('Sign in automatically', 'Open your last playlist when the app starts.', toggle('autoLogin'))));

  const accentRow = el('div', { class: 'swatches' }, Object.entries(ACCENTS).map(([k, c]) => {
    const b = el('button', { class: 'swatch' + (Settings.get('accent') === k ? ' active' : ''), title: k, style: { background: `linear-gradient(135deg, ${c[0]}, ${c[1]})` } });
    b.addEventListener('click', () => { Settings.set('accent', k); applyAccent(k); $$('.swatch', accentRow).forEach((x) => x.classList.toggle('active', x === b)); });
    return b;
  }));
  if (Bridge.shortcutStatus) {
    const st = await Bridge.shortcutStatus();
    if (st.supported) {
      const scBtn = (where, exists) => {
        const b = el('button', { class: 'btn ' + (exists ? 'btn-glass' : 'btn-primary'), html: icon(exists ? 'check' : 'plus') + `<span>${exists ? 'Created · Recreate' : 'Create'}</span>` });
        b.addEventListener('click', async () => { if (await makeShortcut(where)) { b.className = 'btn btn-glass'; b.innerHTML = icon('check') + '<span>Created · Recreate</span>'; } });
        return b;
      };
      grid.append(card('Shortcuts', 'external',
        rowEl('Desktop shortcut', 'An Astra Play icon on your desktop. If you move the app file, create it again.', scBtn('desktop', st.desktop)),
        rowEl('Start menu', 'Find Astra Play by pressing the Windows key and typing "Astra".', scBtn('startmenu', st.startmenu))));
    }
  }

  grid.append(card('Appearance', 'sparkle', rowEl('Accent colour', 'Changes buttons, highlights and the logo.', accentRow)));

  const pinBtn = el('button', { class: 'btn btn-glass', html: icon('lock') + `<span>${Settings.get('pin') ? 'Change PIN' : 'Set PIN'}</span>` });
  pinBtn.addEventListener('click', async () => {
    if (Settings.get('pin')) {
      const old = await askPin('Enter current PIN');
      if (old == null) return;
      if (old !== Settings.get('pin')) { toast('Wrong PIN', 'error'); return; }
    }
    const p = await askPin('Choose a new PIN (leave empty to remove)');
    if (p == null) return;
    Settings.set('pin', p.trim());
    toast(p.trim() ? 'PIN saved' : 'PIN removed', 'success');
    renderSettings();
  });
  grid.append(card('Parental control', 'lock',
    rowEl('Hide adult categories', 'Hides categories named Adult, XXX, 18+ everywhere in the app.', toggle('hideAdult', async (nv) => {
      if (!nv && Settings.get('pin')) {
        const p = await askPin('Enter PIN to show adult content');
        if (p !== Settings.get('pin')) { if (p != null) toast('Wrong PIN', 'error'); return false; }
      }
      setTimeout(applyAdultChange, 0);
      return true;
    })),
    rowEl('Parental PIN', 'Required to turn adult content back on.', pinBtn)));

  const uaInput = el('input', { class: 'text-input', placeholder: 'Default (leave empty)', value: Settings.get('userAgent') });
  uaInput.addEventListener('change', () => { Settings.set('userAgent', uaInput.value.trim()); Bridge.setUserAgent(uaInput.value.trim()); toast('User-Agent saved', 'success'); });
  const extInput = el('input', { class: 'text-input', placeholder: 'C:\\Program Files\\VideoLAN\\VLC\\vlc.exe', value: Settings.get('externalPlayer') });
  extInput.addEventListener('change', () => { Settings.set('externalPlayer', extInput.value.trim().replace(/^"|"$/g, '')); toast('Saved', 'success'); });
  grid.append(card('Advanced', 'tune',
    rowEl('Custom User-Agent', 'Only change this if your provider asks you to.', uaInput),
    Bridge.android ? rowEl('Other players', 'If a video does not play, choose “Open in another player” in the player menu to use VLC, MX Player or similar.', el('span')) : rowEl('External player (optional)', 'Used only as a backup for rare video formats the built-in player cannot decode.', extInput)));

  grid.append(card('Data & storage', 'trash',
    rowEl('Clear watch history', 'Removes Continue Watching and recently watched channels.', el('button', { class: 'btn btn-glass', text: 'Clear', onclick: () => { Store.clearHistory(); S.built.home = false; toast('Watch history cleared', 'success'); } })),
    rowEl('Clear My List & favorites', 'Removes saved movies, series and favorite channels.', el('button', { class: 'btn btn-glass', text: 'Clear', onclick: () => { Store.clearFavs(); S.built = { settings: true }; toast('My List cleared', 'success'); } })),
    rowEl('Clear library cache', 'Downloads channels, movies and series again from the server.', el('button', { class: 'btn btn-glass', text: 'Clear & reload', onclick: async () => { await Bridge.cacheClear(); refreshLibrary(); } }))));

  grid.append(card('About', 'info',
    el('div', { class: 'about' },
      el('div', { class: 'logo-mark mid', html: logoSvg() }),
      el('div', {}, el('h3', { html: 'Astra <span class="grad">Play</span>' }), el('span', { class: 'muted', text: `Version ${info.version}${info.electron ? ' · Electron ' + info.electron : ''}` }),
        el('div', { class: 'dev-credit', html: `${icon('user')}<span>Developer</span><b>Basharat Ahmad Hassan</b>` }),
        ...(Bridge.android ? [el('p', { class: 'muted', text: 'Video player: ' + (NATIVE ? 'VLC + ExoPlayer (native) ✓' : 'web player (this phone has an incomplete build: reinstall the full package)') })] : []),
        el('p', { class: 'muted', text: '© 2026 Basharat Ahmad Hassan. All rights reserved. Keyboard: Space play/pause · F full screen · M mute · A audio · S subtitles · ← → seek · ↑ ↓ change channel · C channel list · N next episode · Ctrl+F search.' })))));
}

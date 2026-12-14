'use strict';
/* Remote-control (D-pad) navigation for Android TV boxes (tuned for Xiaomi Mi TV Box S Gen 3).
   Arrow keys move focus to the nearest item in that direction; OK (Enter) presses it.
   The cursor is remembered, so after watching a channel (or switching channels in the player)
   it comes back to the channel that was playing instead of jumping to "All channels". */
(() => {
  if (!document.documentElement.classList.contains('tv')) return;

  const SEL = 'button:not([disabled]), [tabindex="0"], input:not([type="hidden"]):not([hidden]), select, a[href]';
  let lastFocus = null; // last element the remote was on, inside the app screens
  let quick = false;     // remote key held down: jump instantly instead of gliding
  let frameBusy = false, fastOn = false, fastOff = 0;
  function endFast() {
    fastOn = false;
    window.tvFast = false;
    document.documentElement.classList.remove('tv-fast');
    if (window.astraFastDone) window.astraFastDone();
  }
  document.addEventListener('keyup', () => { if (fastOn) { clearTimeout(fastOff); fastOff = setTimeout(endFast, 120); } }, true);

  /* ---------- Text boxes: the keyboard opens only when OK is pressed, not when the cursor passes ---------- */
  const TEXT = 'input[type="text"], input[type="password"], input[type="search"], input:not([type]), textarea';
  function lock(el) { if (el && el.matches && el.matches(TEXT) && !el.dataset.editing) el.readOnly = true; }
  document.addEventListener('focusin', (e) => lock(e.target), true);
  document.addEventListener('focusout', (e) => {
    const t = e.target;
    if (t && t.matches && t.matches(TEXT)) { delete t.dataset.editing; t.readOnly = true; }
  }, true);
  function startTyping(el) {
    el.blur();
    el.dataset.editing = '1';
    el.readOnly = false;
    el.focus({ preventScroll: true });
    try { const n = el.value.length; el.setSelectionRange(n, n); } catch { /* password fields */ }
    try { if (window.AstraNative && AstraNative.showKeyboard) AstraNative.showKeyboard(); } catch { /* older app */ }
  }
  document.addEventListener('keydown', (e) => {
    const t = e.target;
    if ((e.key === 'Enter' || e.key === ' ') && t && t.matches && t.matches(TEXT) && !t.dataset.editing) {
      e.preventDefault();
      e.stopImmediatePropagation();
      startTyping(t);
    }
  }, true);
  // lock any box that already exists or appears later
  const lockAll = () => $$(TEXT).forEach((el) => { if (!el.dataset.editing) el.readOnly = true; });
  document.addEventListener('DOMContentLoaded', lockAll);
  document.addEventListener('DOMContentLoaded', () => {
    $$('label.check').forEach((l) => {
      const box = $('input[type="checkbox"]', l);
      if (!box) return;
      l.tabIndex = 0;
      if (box.id === 'f-remember') l.id = 'f-remember-label';
      l.addEventListener('keydown', (e) => {
        if (e.key !== 'Enter' && e.key !== ' ') return;
        e.preventDefault();
        box.checked = !box.checked;
        box.dispatchEvent(new Event('change', { bubbles: true }));
      });
    });
  });

  function layer() {
    if (!$('#pin-modal').classList.contains('hidden')) return $('#pin-modal');
    if (typeof player !== 'undefined' && player.mode === 'full') return player.root;
    if (!$('#modal').classList.contains('hidden')) return $('#modal');
    if (!$('#profile-drop').classList.contains('hidden')) return $('.profile-menu');
    const active = $$('.screen').find((s) => s.classList.contains('active'));
    return active || document.body;
  }

  function visible(el) {
    if (!el || !el.isConnected) return false;
    if (el.offsetParent === null && getComputedStyle(el).position !== 'fixed') return false;
    const r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const st = getComputedStyle(el);
    return st.visibility !== 'hidden' && st.opacity !== '0';
  }

  function candidates(root) {
    return $$(SEL, root).filter((e) => visible(e) && !e.closest('.hidden') && !e.closest('[inert]'));
  }

  function centre(r) { return { x: r.left + r.width / 2, y: r.top + r.height / 2 }; }

  function inLive() { return typeof S !== 'undefined' && S.view === 'live' && $('#shell').classList.contains('active') && layer() === $('#shell'); }

  /** Puts focus on an element and keeps it comfortably on screen. */
  function put(el, centred) {
    if (!el) return false;
    el.focus({ preventScroll: true });
    const behavior = quick ? 'auto' : 'smooth';
    // lists keep the cursor inside the middle band (scroll-padding) and only scroll when it reaches the edge
    if (el.closest('.ch-list, .cat-list')) { if (centred) el.scrollIntoView({ block: 'center' }); else keepInBand(el, quick); return true; }
    if (centred) el.scrollIntoView({ block: 'center', behavior });
    else el.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior });
    if (!el.closest('#topbar') && !el.closest('.live-layout') && $('#content').contains(el)) {
      const top = el.getBoundingClientRect().top;
      if (top < 80) $('#content').scrollBy({ top: top - 110, behavior: quick ? 'auto' : 'smooth' });
    }
    return true;
  }

  /** The best place for the cursor when nothing useful is focused. */
  function restore() {
    const root = layer();
    if (root === $('#login')) { const s = loginStart(); if (s && visible(s)) return put(s, false); }
    if (inLive()) {
      if (S.liveCurrent && window.focusLiveRow && window.focusLiveRow(S.liveCurrent.id)) return true;
      const rowEl = $('#live-ch-list .ch-row.active') || $('#live-ch-list .ch-row');
      if (rowEl) return put(rowEl, true);
    }
    if (lastFocus && visible(lastFocus) && root.contains(lastFocus)) return put(lastFocus, false);
    const list = candidates(root);
    if (!list.length) return false;
    return put(list.find((e) => e.matches('.btn-primary, .card, .ch-row, .nav-btn.active')) || list[0], false);
  }

  /* ---------- Channel list: light, frame-paced movement (smooth even when a button is held down) ---------- */
  let pend = 0, raf = 0;
  function stepRows(n) {
    pend += n;
    if (!raf) raf = requestAnimationFrame(applyRows);
    return true;
  }
  function applyRows() {
    raf = 0;
    const n = Math.max(-8, Math.min(8, pend));
    pend = 0;
    const cur = document.activeElement;
    if (!n || !cur || !cur.classList || !cur.classList.contains('ch-row')) return;
    let el = cur;
    for (let k = Math.abs(n); k > 0; k--) {
      let nx = n > 0 ? el.nextElementSibling : el.previousElementSibling;
      while (nx && !nx.classList.contains('ch-row')) {
        if (n > 0 && nx.classList.contains('sentinel') && S.liveMore) { S.liveMore(); nx = el.nextElementSibling; continue; }
        nx = n > 0 ? nx.nextElementSibling : nx.previousElementSibling;
      }
      if (!nx) break;
      el = nx;
    }
    if (el === cur) {
      if (n < 0 && !quick) put($('#live-ch-filter'), false); // top of the list: search box
      return;
    }
    el.focus({ preventScroll: true });
    keepInBand(el, quick);
  }
  /** Scrolls the list only when the cursor leaves the middle part, by just the amount needed. */
  function keepInBand(el, instant) {
    const box = el.closest('.ch-list, .cat-list');
    if (!box) return;
    const a = el.getBoundingClientRect(), b = box.getBoundingClientRect();
    const band = Math.min(b.height * 0.28, 140);
    let d = 0;
    if (a.top < b.top + band) d = a.top - (b.top + band);
    else if (a.bottom > b.bottom - band) d = a.bottom - (b.bottom - band);
    if (!d) return;
    if (instant) box.scrollTop += d;
    else box.scrollBy({ top: d, behavior: 'smooth' });
  }

  /* ---------- Live TV: fixed, predictable paths for the remote ---------- */
  const rows = () => $$('#live-ch-list .ch-row');
  function liveKey(dir, t, page) {
    if (!inLive()) return false;
    if (t.matches('.ch-row')) {
      if (dir === 'left') { const c = $('#live-cat-list .cat-item.active') || $('#live-cat-list .cat-item'); return put(c, false); }
      if (dir === 'right') { const w = $('#live-info .li-actions .btn-primary'); return w ? put(w, false) : true; }
      return stepRows((dir === 'down' ? 1 : -1) * (page ? 8 : 1));
    }
    if (t.matches('#live-cat-list .cat-item')) {
      if (dir === 'right') {
        const cur = S.liveCurrent && $(`#live-ch-list .ch-row[data-id="${CSS.escape(S.liveCurrent.id)}"]`);
        return put(cur || $('#live-ch-list .ch-row'), true) || true;
      }
      if (dir === 'left') return true;
      let el = t;
      for (let k = page ? 8 : 1; k > 0; k--) {
        let nx = dir === 'down' ? el.nextElementSibling : el.previousElementSibling;
        while (nx && !nx.classList.contains('cat-item')) nx = dir === 'down' ? nx.nextElementSibling : nx.previousElementSibling;
        if (!nx) break;
        el = nx;
      }
      if (el === t) return dir === 'up' && !quick ? put($('#live-cat-filter'), false) : true;
      el.focus({ preventScroll: true });
      keepInBand(el, quick);
      return true;
    }
    if (t.closest('#live-info') && dir === 'left') {
      const cur = S.liveCurrent && $(`#live-ch-list .ch-row[data-id="${CSS.escape(S.liveCurrent.id)}"]`);
      if (cur) return put(cur, true);
    }
    if (t.matches('#live-ch-filter') && dir === 'down') { const r = $('#live-ch-list .ch-row'); if (r) return put(r, true); }
    if (t.matches('#live-cat-filter') && dir === 'down') { const c = $('#live-cat-list .cat-item'); if (c) return put(c, false); }
    return false;
  }

  /* ---------- Sign-in page: a simple top-to-bottom order ---------- */
  function loginOrder() {
    const f = ['#f-name', '#f-server', '#f-user', '#f-pass', '#f-remember-label', '#login-btn'].map((q) => $(q)).filter((e) => e && visible(e));
    const profiles = $$('#profile-list .profile-card, #profile-list [tabindex="0"], #profile-list button').filter(visible);
    return profiles.concat(f);
  }
  function loginKey(dir, t) {
    if (!$('#login').classList.contains('active') || layer() !== $('#login')) return false;
    if (t.matches('#pw-toggle')) { if (dir === 'left') return put($('#f-pass'), false); return true; }
    if (t.matches('#f-user') && dir === 'right') return put($('#f-pass'), false);
    if (t.matches('#f-pass') && dir === 'left') return put($('#f-user'), false);
    if (t.matches('#f-pass') && dir === 'right') return put($('#pw-toggle'), false);
    if (dir !== 'up' && dir !== 'down') return !!t.closest('#login-form'); // single boxes: Left/Right stay put
    const order = loginOrder();
    let i = order.indexOf(t.matches('#pw-toggle') ? $('#f-pass') : t);
    if (i < 0) return false;
    if (t.matches('#f-pass') || t.matches('#f-user')) {
      // both boxes sit on one row: Up/Down leave the row
      const iu = order.indexOf($('#f-user')), ip = order.indexOf($('#f-pass'));
      i = dir === 'down' ? Math.max(iu, ip) : Math.min(iu, ip);
    }
    const j = Math.max(0, Math.min(order.length - 1, i + (dir === 'down' ? 1 : -1)));
    return put(order[j], false) || true;
  }
  function loginStart() {
    const p = $$('#profile-list .profile-card').find(visible);
    if (p) return p;
    const server = $('#f-server');
    if (server && !server.value) return server;
    return $('#login-btn');
  }

  /** Shortcuts for grids, poster rows and simple lists: the next item is found directly, no page measuring. */
  function quickNext(cur, dir) {
    const g = cur.parentElement;
    if (!g) return null;
    const vertical = dir === 'up' || dir === 'down';
    if (g.classList.contains('grid') && cur.classList.contains('card')) {
      const kids = g.children;
      const idx = Array.prototype.indexOf.call(kids, cur);
      if (!vertical) {
        const sib = dir === 'right' ? cur.nextElementSibling : cur.previousElementSibling;
        return sib && sib.offsetTop === cur.offsetTop ? sib : null;
      }
      const top0 = kids[0].offsetTop;
      let cols = 1;
      while (cols < kids.length && kids[cols].offsetTop === top0) cols++;
      let j = idx + (dir === 'down' ? cols : -cols);
      if (dir === 'down' && j >= kids.length && Math.floor(idx / cols) < Math.floor((kids.length - 1) / cols)) j = kids.length - 1;
      return j >= 0 && j < kids.length ? kids[j] : null; // leaving the grid: normal search
    }
    if (g.classList.contains('row-track') && !vertical) {
      return dir === 'right' ? cur.nextElementSibling : cur.previousElementSibling;
    }
    if (vertical && cur.matches('.ep-row, .cat-item')) {
      let sib = dir === 'down' ? cur.nextElementSibling : cur.previousElementSibling;
      while (sib && !sib.matches('.ep-row, .cat-item')) sib = dir === 'down' ? sib.nextElementSibling : sib.previousElementSibling;
      return sib;
    }
    return null;
  }

  /** Nearest item in a direction. Reads only box positions (fast); checks visibility only for the winner. */
  function move(dir) {
    const root = layer();
    const cur = document.activeElement;
    if (!cur || cur === document.body || !root.contains(cur) || !visible(cur)) return restore();
    const q = quickNext(cur, dir);
    if (q && q.matches(SEL) && !q.closest('.hidden')) return put(q, false);
    const a = cur.getBoundingClientRect();
    const ca = centre(a);
    const found = [];
    const all = root.querySelectorAll(SEL);
    for (let n = 0; n < all.length; n++) {
      const el = all[n];
      if (el === cur) continue;
      const b = el.getBoundingClientRect();
      if (b.width < 2 || b.height < 2) continue; // hidden (display: none) costs nothing to skip
      const cb = centre(b);
      let main, side;
      if (dir === 'down') { if (b.top < a.bottom - 6 && cb.y <= ca.y + 4) continue; main = cb.y - ca.y; side = Math.max(0, Math.abs(cb.x - ca.x) - (a.width + b.width) / 4); }
      else if (dir === 'up') { if (b.bottom > a.top + 6 && cb.y >= ca.y - 4) continue; main = ca.y - cb.y; side = Math.max(0, Math.abs(cb.x - ca.x) - (a.width + b.width) / 4); }
      else if (dir === 'right') { if (b.left < a.right - 6 && cb.x <= ca.x + 4) continue; main = cb.x - ca.x; side = Math.abs(cb.y - ca.y); }
      else { if (b.right > a.left + 6 && cb.x >= ca.x - 4) continue; main = ca.x - cb.x; side = Math.abs(cb.y - ca.y); }
      if (main <= 0) continue;
      found.push([main + side * 3, el]);
    }
    if (!found.length) return false;
    found.sort((x, y) => x[0] - y[0]);
    for (let n = 0; n < found.length && n < 12; n++) {
      const el = found[n][1];
      if (el.closest('.hidden, [inert]') || !visible(el)) continue;
      return put(el, false);
    }
    return false;
  }

  document.addEventListener('keydown', (e) => {
    const dirs = { ArrowDown: 'down', ArrowUp: 'up', ArrowLeft: 'left', ArrowRight: 'right', PageDown: 'down', PageUp: 'up', ChannelDown: 'down', ChannelUp: 'up' };
    const dir = dirs[e.key];
    if (!dir) return;
    const page = e.key.startsWith('Page') || e.key.startsWith('Channel');
    quick = e.repeat;
    if (quick && !(document.activeElement && document.activeElement.classList && document.activeElement.classList.contains('ch-row'))) {
      if (frameBusy) { e.preventDefault(); e.stopPropagation(); return; }
      frameBusy = true;
      requestAnimationFrame(() => requestAnimationFrame(() => { frameBusy = false; }));
    }
    if (quick) {
      // held down: at most one step per frame, everything else waits until the button is released
      if (!fastOn) { fastOn = true; document.documentElement.classList.add('tv-fast'); window.tvFast = true; }
      clearTimeout(fastOff);
      fastOff = setTimeout(endFast, 260);
    }
    const t = e.target;
    // while typing, Up/Down leave the box (and close the keyboard)
    let from = null;
    if (t && t.matches && t.matches(TEXT) && t.dataset.editing && (dir === 'up' || dir === 'down')) { from = t; t.blur(); }
    // inside the full-screen player only the control buttons use this (the player handles its own keys)
    if (typeof player !== 'undefined' && player.mode === 'full' && (t === player.root || !player.root.contains(t))) return;
    if (t && t.matches && t.matches(TEXT) && t.dataset.editing && (dir === 'left' || dir === 'right')) return;
    if (t && t.matches && t.matches('select') && (dir === 'up' || dir === 'down')) return;
    const ae = from || document.activeElement;
    if (ae && ae !== document.body && ae.matches && (liveKey(dir, ae, page) || loginKey(dir, ae))) { e.preventDefault(); e.stopPropagation(); return; }
    if (move(dir)) e.preventDefault();
  }, true);

  // remember where the cursor is
  document.addEventListener('focusin', (e) => {
    const t = e.target;
    if (t && t !== document.body && $('#shell').contains(t)) lastFocus = t;
  });

  // focus something sensible whenever a screen opens or the focused item disappears
  const firstFocus = debounce(() => {
    if (fastOn) return;
    const ae = document.activeElement;
    if (ae && ae !== document.body && layer().contains(ae) && visible(ae)) return;
    restore();
  }, 300);
  new MutationObserver(firstFocus).observe(document.body, { attributes: true, subtree: true, attributeFilter: ['class'] });
  document.addEventListener('focusout', (e) => { if (!e.relatedTarget) firstFocus(); });
  document.addEventListener('DOMContentLoaded', firstFocus);

  // called by the Android app when it comes back from the video player or from the home screen
  window.astraResume = () => {
    const again = () => {
      const ae = document.activeElement;
      if (inLive() && S.liveCurrent) { window.focusLiveRow(S.liveCurrent.id); return; }
      if (!ae || ae === document.body || !layer().contains(ae) || !visible(ae)) restore();
    };
    again();
    setTimeout(again, 120);
    setTimeout(again, 400);
  };
  document.addEventListener('visibilitychange', () => { if (!document.hidden) window.astraResume(); });
})();

'use strict';
/* Remote-control (D-pad) navigation for Android TV boxes and Fire TV.
   Arrow keys move focus to the nearest item in that direction; OK (Enter) presses it. */
(() => {
  if (!document.documentElement.classList.contains('tv')) return;

  const SEL = 'button:not([disabled]), [tabindex="0"], input:not([type="hidden"]):not([hidden]), select, a[href]';

  function layer() {
    if (!$('#pin-modal').classList.contains('hidden')) return $('#pin-modal');
    if (typeof player !== 'undefined' && player.mode === 'full') return player.root;
    if (!$('#modal').classList.contains('hidden')) return $('#modal');
    if (!$('#profile-drop').classList.contains('hidden')) return $('.profile-menu');
    const active = $$('.screen').find((s) => s.classList.contains('active'));
    return active || document.body;
  }

  function visible(el) {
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

  function move(dir) {
    const root = layer();
    const list = candidates(root);
    if (!list.length) return false;
    const cur = document.activeElement;
    if (!cur || cur === document.body || !root.contains(cur) || !visible(cur)) {
      (list.find((e) => e.matches('.nav-btn.active, .btn-primary, .card, .ch-row')) || list[0]).focus();
      return true;
    }
    const a = cur.getBoundingClientRect();
    const ca = centre(a);
    let best = null;
    let bestScore = Infinity;
    for (const el of list) {
      if (el === cur) continue;
      const b = el.getBoundingClientRect();
      const cb = centre(b);
      let main, side;
      if (dir === 'down') { if (b.top < a.bottom - 6 && cb.y <= ca.y + 4) continue; main = cb.y - ca.y; side = Math.max(0, Math.abs(cb.x - ca.x) - (a.width + b.width) / 4); }
      else if (dir === 'up') { if (b.bottom > a.top + 6 && cb.y >= ca.y - 4) continue; main = ca.y - cb.y; side = Math.max(0, Math.abs(cb.x - ca.x) - (a.width + b.width) / 4); }
      else if (dir === 'right') { if (b.left < a.right - 6 && cb.x <= ca.x + 4) continue; main = cb.x - ca.x; side = Math.abs(cb.y - ca.y); }
      else { if (b.right > a.left + 6 && cb.x >= ca.x - 4) continue; main = ca.x - cb.x; side = Math.abs(cb.y - ca.y); }
      if (main <= 0) continue;
      const score = main + side * 3;
      if (score < bestScore) { bestScore = score; best = el; }
    }
    if (!best) return false;
    best.focus({ preventScroll: true });
    best.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'smooth' });
    // keep focused rows of cards clear of the fixed top bar
    const top = best.getBoundingClientRect().top;
    if (top < 80 && !best.closest('#topbar') && $('#content').contains(best)) $('#content').scrollBy({ top: top - 110, behavior: 'smooth' });
    return true;
  }

  document.addEventListener('keydown', (e) => {
    const dirs = { ArrowDown: 'down', ArrowUp: 'up', ArrowLeft: 'left', ArrowRight: 'right' };
    const dir = dirs[e.key];
    if (!dir) return;
    const t = e.target;
    // inside the full-screen player only the control buttons use this (the player handles its own keys)
    if (typeof player !== 'undefined' && player.mode === 'full' && (t === player.root || !player.root.contains(t))) return;
    if (t && t.matches && t.matches('input[type="text"], input[type="password"], input:not([type]), textarea') && (dir === 'left' || dir === 'right')) return;
    if (t && t.matches && t.matches('select') && (dir === 'up' || dir === 'down')) return;
    if (move(dir)) e.preventDefault();
  }, true);

  // focus something sensible whenever a screen opens
  const firstFocus = debounce(() => {
    const ae = document.activeElement;
    if (ae && ae !== document.body && layer().contains(ae) && visible(ae)) return;
    move('down');
  }, 350);
  new MutationObserver(firstFocus).observe(document.body, { attributes: true, subtree: true, attributeFilter: ['class'] });
  document.addEventListener('DOMContentLoaded', firstFocus);
})();

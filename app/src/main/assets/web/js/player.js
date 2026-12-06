'use strict';
/* Astra Player: built-in video engine for HLS (.m3u8), MPEG-TS (.ts) and files (.mp4 / .mkv / .webm).
   Works full-window or embedded (Live TV preview). */

class AstraPlayer {
  constructor() {
    this.opts = {};
    this.mode = 'hidden';      // hidden | inline | full
    this.hls = null;
    this.ts = null;
    this.sources = [];
    this.srcIdx = 0;
    this.hideTimer = null;
    this.waitTimer = null;
    this.lastSave = 0;
    this.reconnects = 0;
    this.onBack = null;        // set by app
    this.onRequestFull = null; // set by app
    this.build();
  }

  build() {
    const r = this.root = el('div', { class: 'player hidden', tabindex: '-1' });
    r.innerHTML = `
      <video playsinline preload="auto"></video>
      <div class="pl-shade"></div>
      <div class="pl-spinner"><div class="ring"></div><div class="pl-spin-text">Connecting…</div></div>
      <div class="pl-flash"></div>
      <div class="pl-error hidden">
        <div class="pl-error-box">
          <div class="pl-error-icon">${icon('info')}</div>
          <h3>This stream can't be played</h3>
          <p class="pl-error-msg"></p>
          <div class="pl-error-actions">
            <button class="btn btn-primary" data-act="retry">${icon('refresh')}<span>Try again</span></button>
            <button class="btn btn-ghost hidden" data-act="external">${icon('external')}<span>External player</span></button>
            <button class="btn btn-ghost" data-act="close">Close</button>
          </div>
        </div>
      </div>
      <div class="pl-top">
        <button class="pl-btn pl-back" data-act="back" title="Back (Esc)">${icon('back')}</button>
        <div class="pl-titles"><div class="pl-title"></div><div class="pl-sub"></div></div>
        <div class="pl-live hidden"><span class="dot"></span>LIVE</div>
      </div>
      <div class="pl-bottom">
        <div class="pl-progress">
          <div class="pl-track"><div class="pl-buf"></div><div class="pl-played"></div><div class="pl-thumb"></div></div>
          <div class="pl-hover-time"></div>
        </div>
        <div class="pl-controls">
          <div class="pl-left">
            <button class="pl-btn" data-act="play" title="Play / Pause (Space)">${icon('play')}</button>
            <button class="pl-btn vod-only" data-act="rew" title="Back 10 seconds (←)">${icon('replay')}</button>
            <button class="pl-btn vod-only" data-act="fwd" title="Forward 10 seconds (→)">${icon('forward')}</button>
            <button class="pl-btn live-only" data-act="chup" title="Previous channel (↑)">${icon('up')}</button>
            <button class="pl-btn live-only" data-act="chdown" title="Next channel (↓)">${icon('down')}</button>
            <div class="pl-vol">
              <button class="pl-btn" data-act="mute" title="Mute (M)">${icon('volume')}</button>
              <input type="range" min="0" max="1" step="0.02" class="pl-vol-range" aria-label="Volume">
            </div>
            <div class="pl-time vod-only"><span class="cur">0:00</span> / <span class="dur">0:00</span></div>
          </div>
          <div class="pl-right">
            <button class="pl-btn hidden" data-act="nextep" title="Next episode (N)">${icon('next')}<span class="pl-btn-label">Next episode</span></button>
            <button class="pl-btn live-only full-only" data-act="channels" title="Channel list (C)">${icon('list')}</button>
            <button class="pl-btn pl-trk" data-act="audio" title="Audio language (A)">${icon('audio')}<span class="pl-trk-label">Audio</span><span class="pl-badge hidden"></span></button>
            <button class="pl-btn pl-trk" data-act="subs" title="Subtitles (S)">${icon('cc')}<span class="pl-trk-label">Subtitles</span><span class="pl-badge hidden"></span></button>
            <button class="pl-btn full-only" data-act="menu" title="Quality, speed, picture size">${icon('tune')}</button>
            <button class="pl-btn" data-act="pip" title="Picture in picture (P)">${icon('pip')}</button>
            <button class="pl-btn" data-act="fs" title="Full screen (F)">${icon('fullscreen')}</button>
          </div>
        </div>
      </div>
      <div class="pl-menu hidden"></div>
      <input type="file" class="pl-subfile" accept=".srt,.vtt,.ass,.ssa,.sub,.txt" hidden>
      <div class="pl-side hidden">
        <div class="pl-side-head"><span>Channels</span><input class="pl-side-search" placeholder="Search channels"></div>
        <div class="pl-side-list"></div>
      </div>
      <div class="pl-next hidden">
        <div class="pl-next-label">Next episode in <b class="pl-next-count">10</b></div>
        <div class="pl-next-title"></div>
        <div class="pl-next-actions">
          <button class="btn btn-primary" data-act="next-now">${icon('play')}<span>Play now</span></button>
          <button class="btn btn-ghost" data-act="next-cancel">Cancel</button>
        </div>
      </div>`;

    this.v = $('video', r);
    this.ui = {
      spinner: $('.pl-spinner', r), spinText: $('.pl-spin-text', r), flash: $('.pl-flash', r),
      err: $('.pl-error', r), errMsg: $('.pl-error-msg', r), errExt: $('[data-act="external"]', r),
      title: $('.pl-title', r), sub: $('.pl-sub', r), live: $('.pl-live', r),
      progress: $('.pl-progress', r), buf: $('.pl-buf', r), played: $('.pl-played', r), thumb: $('.pl-thumb', r), hover: $('.pl-hover-time', r),
      cur: $('.cur', r), dur: $('.dur', r), play: $('[data-act="play"]', r), mute: $('[data-act="mute"]', r),
      vol: $('.pl-vol-range', r), fs: $('[data-act="fs"]', r), nextep: $('[data-act="nextep"]', r),
      menu: $('.pl-menu', r), side: $('.pl-side', r), sideList: $('.pl-side-list', r), sideSearch: $('.pl-side-search', r),
      next: $('.pl-next', r), nextCount: $('.pl-next-count', r), nextTitle: $('.pl-next-title', r),
      audioBtn: $('[data-act="audio"]', r), subsBtn: $('[data-act="subs"]', r), subFile: $('.pl-subfile', r)
    };
    this.fileTracks = [];
    this.applySubSize();
    this.ui.subFile.addEventListener('change', () => {
      const f = this.ui.subFile.files[0];
      if (f) this.loadSubtitleFile(f);
      this.ui.subFile.value = '';
    });
    // drop a subtitle file on the player
    r.addEventListener('dragover', (e) => { if (this.mode === 'full') e.preventDefault(); });
    r.addEventListener('drop', (e) => {
      const f = e.dataTransfer && e.dataTransfer.files[0];
      if (f && /\.(srt|vtt|ass|ssa|sub|txt)$/i.test(f.name)) { e.preventDefault(); this.loadSubtitleFile(f); }
    });
    const at = this.v.audioTracks;
    if (at) { at.addEventListener('addtrack', () => this.onTracks()); at.addEventListener('change', () => this.updateTrackBadges()); }
    this.v.textTracks.addEventListener('addtrack', (e) => {
      const t = e.track;
      // keep subtitles above the control bar
      if (t) t.addEventListener('cuechange', () => {
        Array.from(t.activeCues || []).forEach((c) => { if (c.line === 'auto' && 'snapToLines' in c) { c.snapToLines = false; c.line = 84; } });
      });
      this.onTracks();
    });
    this.v.addEventListener('loadedmetadata', () => this.onTracks());

    // volume
    this.v.volume = Settings.get('volume');
    this.v.muted = Settings.get('muted');
    this.ui.vol.value = this.v.muted ? 0 : this.v.volume;

    r.addEventListener('click', (e) => this.onClick(e));
    r.addEventListener('dblclick', (e) => {
      if (e.target === this.v || e.target.classList.contains('pl-shade')) this.toggleFullscreen();
    });
    r.addEventListener('mousemove', () => this.poke());
    r.addEventListener('mouseleave', () => { if (!this.v.paused) r.classList.add('idle'); });

    this.ui.vol.addEventListener('input', () => {
      this.v.volume = Number(this.ui.vol.value);
      this.v.muted = this.v.volume === 0;
      this.saveVolume();
    });
    r.addEventListener('wheel', (e) => {
      if (this.mode !== 'full' || e.target.closest('.pl-side, .pl-menu')) return;
      e.preventDefault();
      this.setVolume(this.v.volume + (e.deltaY < 0 ? 0.05 : -0.05));
    }, { passive: false });

    // seeking
    const seekFromEvent = (e) => {
      const rect = this.ui.progress.getBoundingClientRect();
      return Math.min(1, Math.max(0, (e.clientX - rect.left) / rect.width));
    };
    this.ui.progress.addEventListener('mousemove', (e) => {
      if (!isFinite(this.v.duration)) return;
      const f = seekFromEvent(e);
      this.ui.hover.textContent = fmtTime(f * this.v.duration);
      this.ui.hover.style.left = (f * 100) + '%';
    });
    this.ui.progress.addEventListener('mousedown', (e) => {
      if (!isFinite(this.v.duration)) return;
      const move = (ev) => this.showProgress(seekFromEvent(ev) * this.v.duration);
      const up = (ev) => {
        document.removeEventListener('mousemove', move);
        document.removeEventListener('mouseup', up);
        this.v.currentTime = seekFromEvent(ev) * this.v.duration;
      };
      document.addEventListener('mousemove', move);
      document.addEventListener('mouseup', up);
      move(e);
    });

    this.ui.sideSearch.addEventListener('input', debounce(() => this.renderSide(), 150));

    // video events
    const v = this.v;
    v.addEventListener('playing', () => { this.spinner(false); this.clearWait(); this.reconnects = 0; this.updatePlay(); this.awake(true); });
    v.addEventListener('emptied', () => this.awake(false));
    v.addEventListener('play', () => this.updatePlay());
    v.addEventListener('pause', () => { this.updatePlay(); this.root.classList.remove('idle'); this.awake(false); });
    v.addEventListener('waiting', () => { this.spinner(true, 'Buffering…'); this.armWait(); });
    v.addEventListener('canplay', () => this.spinner(false));
    v.addEventListener('timeupdate', () => this.onTime());
    v.addEventListener('progress', () => this.onBuffer());
    this.meterTimer = setInterval(() => this.updateMeter(), 1000);
    v.addEventListener('durationchange', () => this.onTime());
    v.addEventListener('volumechange', () => this.updateVolume());
    v.addEventListener('ended', () => this.onEnded());
    v.addEventListener('error', () => {
      if (this.hls || this.ts) return; // engines report their own errors
      const code = v.error && v.error.code;
      const msg = code === 4
        ? 'The video format or codec is not supported by the built-in player (for example AVI, or AC3/DTS audio).'
        : code === 2 ? 'Network error while loading the stream.' : 'The stream could not be decoded.';
      this.fail(msg);
    });

    document.addEventListener('keydown', (e) => this.onKey(e));
    document.addEventListener('fullscreenchange', () => {
      const on = !!document.fullscreenElement;
      this.ui.fs.innerHTML = icon(on ? 'fullscreenExit' : 'fullscreen');
    });

    document.body.append(r);
  }

  orient(full) {
    try { if (window.AstraNative && !document.documentElement.classList.contains('tv')) AstraNative.setLandscape(!!full); } catch { /* ignore */ }
  }

  awake(on) { try { if (window.AstraNative) AstraNative.keepScreenOn(!!on); } catch { /* ignore */ } }

  /* ---------- mounting ---------- */
  mount(container) {
    const wasPlaying = !this.v.paused;
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    container.append(this.root);
    this.mode = 'inline';
    this.root.classList.remove('hidden', 'full');
    this.root.classList.add('inline');
    document.body.classList.remove('player-open');
    this.orient(false);
    this.hidePanels();
    if (wasPlaying) this.v.play().catch(() => {});
  }

  openFull() {
    const wasPlaying = !this.v.paused;
    document.body.append(this.root);
    this.mode = 'full';
    this.root.classList.remove('hidden', 'inline');
    this.root.classList.add('full');
    document.body.classList.add('player-open');
    this.orient(true);
    this.root.focus({ preventScroll: true });
    this.poke();
    if (wasPlaying) this.v.play().catch(() => {});
  }

  get isOpen() { return this.mode !== 'hidden'; }
  get isLive() { return !!this.opts.live; }

  /* ---------- loading ---------- */
  load(opts) {
    this.opts = opts;
    this.sources = opts.sources.slice();
    this.srcIdx = 0;
    this.reconnects = 0;
    this.lastSave = 0;
    this.hideNext();
    this.hidePanels();
    this.ui.err.classList.add('hidden');
    this.ui.title.textContent = opts.title || '';
    this.ui.sub.textContent = opts.subtitle || '';
    this.ui.live.classList.toggle('hidden', !opts.live);
    this.root.classList.toggle('is-live', !!opts.live);
    this.ui.nextep.classList.toggle('hidden', !opts.onNext);
    this.clearFileTracks();
    this.autoTrackDone = { audio: false, subs: false };
    this.v.poster = opts.poster || '';
    this.v.style.objectFit = Settings.get('aspect');
    this.v.playbackRate = 1;
    this.showProgress(0);
    this.start(opts.startAt || 0);
    if (opts.channels) this.renderSide();
  }

  setSubtitle(text) { this.ui.sub.textContent = text || ''; }

  destroyEngines() {
    this.prebufToken = null;
    clearTimeout(this.prebufTimer);
    if (this.hls) { try { this.hls.destroy(); } catch { /* ignore */ } this.hls = null; }
    if (this.ts) {
      try { this.ts.pause(); this.ts.unload(); this.ts.detachMediaElement(); this.ts.destroy(); } catch { /* ignore */ }
      this.ts = null;
    }
    this.v.removeAttribute('src');
    try { this.v.load(); } catch { /* ignore */ }
    this.updateTrackBadges();
  }

  start(startAt = 0) {
    this.destroyEngines();
    this.clearWait();
    this.ui.err.classList.add('hidden');
    this.spinner(true, this.reconnects ? `Reconnecting… (${this.reconnects})` : 'Connecting…');
    let url = this.sources[this.srcIdx];
    // "direct:" = play straight from the server (fallback when the built-in proxy cannot be used)
    const direct = url.startsWith('direct:');
    if (direct) url = url.slice(7);
    const via = (u) => (direct || !Bridge.streamUrl ? u : Bridge.streamUrl(u));
    const clean = url.split('?')[0].toLowerCase();
    const v = this.v;
    this.netRetry = 0;
    this.mediaRetry = 0;

    if (startAt > 0) {
      const seek = () => { try { v.currentTime = startAt; } catch { /* ignore */ } };
      v.addEventListener('loadedmetadata', seek, { once: true });
    }

    const playNow = () => { const p = v.play(); if (p) p.catch(() => {}); };

    if (clean.endsWith('.m3u8') && window.Hls && Hls.isSupported()) {
      const lb = AstraPlayer.liveBuffer();
      const live = !!this.opts.live;
      const hls = this.hls = new Hls({
        enableWorker: true,
        lowLatencyMode: false,
        startFragPrefetch: true,
        backBufferLength: live ? 30 : 60,
        maxBufferLength: live ? lb.ahead : 60,
        maxMaxBufferLength: live ? lb.ahead * 2 : 300,
        maxBufferSize: 200 * 1000 * 1000,
        maxBufferHole: 1,
        nudgeMaxRetry: 10,
        // play well behind the live point so there is always video ready to download ahead (like YouTube)
        liveSyncDuration: live ? lb.delay : undefined,
        liveMaxLatencyDuration: live ? lb.delay + 240 : undefined,
        maxLiveSyncPlaybackRate: 1,
        liveDurationInfinity: false,
        manifestLoadingTimeOut: 20000,
        manifestLoadingMaxRetry: 4,
        levelLoadingTimeOut: 20000,
        levelLoadingMaxRetry: 8,
        fragLoadingTimeOut: 30000,
        fragLoadingMaxRetry: 10,
        fragLoadingRetryDelay: 1000,
        startPosition: startAt > 0 ? startAt : -1
      });
      hls.on(Hls.Events.MANIFEST_PARSED, () => { if (live) this.prebuffer(lb.start).then(playNow); else playNow(); this.onTracks(); });
      hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, () => this.onTracks());
      hls.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, () => this.onTracks());
      hls.on(Hls.Events.AUDIO_TRACK_SWITCHED, () => this.updateTrackBadges());
      hls.on(Hls.Events.ERROR, (_e, data) => {
        if (!data.fatal) return;
        if (data.type === Hls.ErrorTypes.NETWORK_ERROR && this.netRetry < 2 && data.details !== 'manifestLoadError') {
          this.netRetry++; setTimeout(() => hls.startLoad(), 1000);
        } else if (data.type === Hls.ErrorTypes.MEDIA_ERROR && this.mediaRetry < 2) {
          this.mediaRetry++; hls.recoverMediaError();
        } else {
          this.fail(data.details === 'manifestLoadError' ? 'The server refused this stream (HLS).' : 'Playback error: ' + data.details);
        }
      });
      hls.loadSource(via(url));
      hls.attachMedia(v);
    } else if (clean.endsWith('.m3u8') && v.canPlayType('application/vnd.apple.mpegurl')) {
      v.src = url; playNow();
    } else if (clean.endsWith('.ts') && window.mpegts && mpegts.isSupported()) {
      const player = this.ts = mpegts.createPlayer(
        { type: 'mpegts', isLive: !!this.opts.live, url: via(url) },
        {
          enableWorker: !Bridge.android,
          enableStashBuffer: true,
          stashInitialSize: AstraPlayer.liveBuffer().stash,
          lazyLoad: false,
          liveBufferLatencyChasing: false,
          liveSync: false,
          autoCleanupSourceBuffer: true,
          autoCleanupMaxBackwardDuration: 60,
          autoCleanupMinBackwardDuration: 30,
          fixAudioTimestampGap: true,
          reuseRedirectedURL: true
        }
      );
      player.on(mpegts.Events.ERROR, (type, detail) => this.fail(`Stream error (${detail || type}).`));
      player.attachMediaElement(v);
      player.load();
      if (this.opts.live) this.prebuffer(AstraPlayer.liveBuffer().start).then(playNow); else playNow();
    } else if (clean.endsWith('.m3u8') || clean.endsWith('.ts')) {
      this.fail('The video engine could not be loaded. Check your internet connection and try again.');
    } else {
      v.src = via(url); playNow();
    }
  }

  fail(reason) {
    if (this.srcIdx < this.sources.length - 1) {
      this.srcIdx++;
      this.start(0);
      return;
    }
    this.destroyEngines();
    this.spinner(false);
    this.clearWait();
    this.updatePlay();
    this.ui.errMsg.textContent = reason || 'Unknown error.';
    this.ui.errExt.classList.toggle('hidden', !Settings.get('externalPlayer') && !Bridge.android);
    if (document.documentElement.classList.contains('tv')) setTimeout(() => { const b = $('[data-act="retry"]', this.root); if (b) b.focus(); }, 50);
    this.ui.err.classList.remove('hidden');
  }

  retry() {
    this.srcIdx = 0;
    this.reconnects = 0;
    const p = this.opts.live ? 0 : (this.v.currentTime || this.opts.startAt || 0);
    this.start(p);
  }

  /* Live streams sometimes stall: reconnect automatically */
  /** Live buffer sizes: Large (default) is the smoothest, Small starts fastest. */
  static liveBuffer() {
    const lv = Settings.get('liveBuffer') || 'large';
    // delay = how far behind live we play (seconds); start = reserve needed before playing; ahead = max reserve kept
    if (lv === 'small') return { delay: 10, start: 3, ahead: 40, stash: 512 * 1024 };
    if (lv === 'normal') return { delay: 25, start: 8, ahead: 90, stash: 1024 * 1024 };
    if (lv === 'xlarge') return { delay: 60, start: 20, ahead: 180, stash: 3 * 1024 * 1024 };
    return { delay: 40, start: 12, ahead: 150, stash: 2 * 1024 * 1024 };
  }

  bufferedAhead() {
    const v = this.v;
    if (!v.buffered.length) return 0;
    const end = v.buffered.end(v.buffered.length - 1);
    return Math.max(0, end - Math.max(v.currentTime, v.buffered.start(0)));
  }

  /** Waits until a few seconds of a live channel are downloaded before playing (max 12 s). */
  prebuffer(seconds) {
    clearTimeout(this.prebufTimer);
    const token = this.prebufToken = {};
    const t0 = Date.now();
    return new Promise((resolve) => {
      const check = () => {
        if (this.prebufToken !== token) return;
        const ahead = this.bufferedAhead();
        if (ahead >= seconds || Date.now() - t0 > 12000) { this.spinner(false); resolve(); return; }
        this.spinner(true, `Buffering… ${Math.min(99, Math.round(ahead / seconds * 100))}%`);
        this.prebufTimer = setTimeout(check, 200);
      };
      check();
    });
  }

  armWait() {
    if (!this.opts.live) return;
    this.clearWait();
    // 1) after 2.5 s: if there is video further ahead (a small gap), jump over it
    this.gapTimer = setTimeout(() => {
      const v = this.v;
      for (let i = 0; i < v.buffered.length; i++) {
        const s = v.buffered.start(i);
        if (s > v.currentTime + 0.05 && v.buffered.end(i) - s > 0.5) { try { v.currentTime = s + 0.1; } catch { /* ignore */ } break; }
      }
      if (v.paused) v.play().catch(() => {});
    }, 2500);
    // 2) after 20 s without video: reconnect the channel
    this.waitTimer = setTimeout(() => {
      if (this.reconnects >= 6) { this.fail('The channel stopped sending video.'); return; }
      this.reconnects++;
      this.start(0);
    }, 20000);
  }
  clearWait() { clearTimeout(this.waitTimer); clearTimeout(this.gapTimer); this.waitTimer = this.gapTimer = null; }

  close() {
    this.saveProgress(true);
    this.destroyEngines();
    this.clearWait();
    this.hideNext();
    this.hidePanels();
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    this.mode = 'hidden';
    this.root.classList.add('hidden');
    this.root.classList.remove('full', 'inline');
    document.body.classList.remove('player-open');
    this.orient(false);
    this.awake(false);
    document.body.append(this.root);
    const cb = this.opts.onClose;
    this.opts = {};
    if (cb) cb();
  }

  /* ---------- UI updates ---------- */
  spinner(on, text) {
    this.ui.spinner.classList.toggle('on', on);
    if (text) this.ui.spinText.textContent = text;
  }

  updatePlay() { this.ui.play.innerHTML = icon(this.v.paused ? 'play' : 'pause'); }

  updateVolume() {
    const muted = this.v.muted || this.v.volume === 0;
    this.ui.mute.innerHTML = icon(muted ? 'mute' : 'volume');
    this.ui.vol.value = muted ? 0 : this.v.volume;
    this.ui.vol.style.setProperty('--val', (muted ? 0 : this.v.volume * 100) + '%');
  }

  setVolume(x) {
    this.v.volume = Math.min(1, Math.max(0, x));
    this.v.muted = this.v.volume === 0;
    this.saveVolume();
    this.flash(icon(this.v.muted ? 'mute' : 'volume'), Math.round(this.v.volume * 100) + '%');
  }

  saveVolume() { Settings.set('volume', this.v.volume || Settings.get('volume')); Settings.set('muted', this.v.muted); }

  showProgress(t) {
    const d = this.v.duration;
    const f = isFinite(d) && d > 0 ? t / d : 0;
    this.ui.played.style.width = (f * 100) + '%';
    this.ui.thumb.style.left = (f * 100) + '%';
    this.ui.cur.textContent = fmtTime(t);
    this.ui.dur.textContent = isFinite(d) ? fmtTime(d) : '0:00';
  }

  onTime() {
    if (this.opts.live) return;
    this.showProgress(this.v.currentTime);
    this.saveProgress(false);
  }

  updateMeter() {
    if (!this.opts.live || this.mode === 'hidden') return;
    const s = Math.round(this.bufferedAhead());
    this.ui.live.innerHTML = `<span class="dot"></span>LIVE${s > 0 ? ` <span class="pl-buf-meter">· ${s}s buffered</span>` : ''}`;
    this.ui.live.classList.toggle('low', s < 4);
  }

  onBuffer() {
    const v = this.v, d = v.duration;
    if (!isFinite(d) || !v.buffered.length) return;
    let end = 0;
    for (let i = 0; i < v.buffered.length; i++) if (v.buffered.start(i) <= v.currentTime + 1) end = Math.max(end, v.buffered.end(i));
    this.ui.buf.style.width = (end / d * 100) + '%';
  }

  saveProgress(force) {
    if (this.opts.live || !this.opts.onProgress) return;
    const now = Date.now();
    if (!force && now - this.lastSave < 5000) return;
    const d = this.v.duration;
    if (!isFinite(d) || d <= 0 || this.v.currentTime < 3) return;
    this.lastSave = now;
    this.opts.onProgress(this.v.currentTime, d);
  }

  onEnded() {
    if (this.opts.live) { this.armWait(); this.reconnects++; this.start(0); return; }
    if (this.opts.onProgress && isFinite(this.v.duration)) this.opts.onProgress(this.v.duration, this.v.duration);
    if (this.opts.onEnded) this.opts.onEnded();
  }

  flash(svg, text = '') {
    const f = this.ui.flash;
    f.innerHTML = svg + (text ? `<span>${esc(text)}</span>` : '');
    f.classList.remove('show');
    void f.offsetWidth;
    f.classList.add('show');
  }

  poke() {
    this.root.classList.remove('idle');
    clearTimeout(this.hideTimer);
    this.hideTimer = setTimeout(() => {
      if (!this.v.paused && !this.ui.menu.matches(':not(.hidden)') && !this.ui.side.matches(':not(.hidden)')) this.root.classList.add('idle');
    }, 3000);
  }

  togglePlay() {
    if (this.v.paused) { this.v.play().catch(() => {}); this.flash(icon('play')); }
    else { this.v.pause(); this.flash(icon('pause')); }
  }

  seekBy(s) {
    if (this.opts.live || !isFinite(this.v.duration)) return;
    this.v.currentTime = Math.min(this.v.duration - 1, Math.max(0, this.v.currentTime + s));
    this.flash(icon(s < 0 ? 'replay' : 'forward'));
  }

  toggleFullscreen() {
    if (this.mode === 'inline') { if (this.onRequestFull) this.onRequestFull(); return; }
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    else this.root.requestFullscreen().catch(() => {});
  }

  async togglePip() {
    try {
      if (document.pictureInPictureElement) await document.exitPictureInPicture();
      else await this.v.requestPictureInPicture();
    } catch { toast('Picture-in-picture is not available for this stream'); }
  }

  back() {
    if (this.mode === 'full' && this.onBack) this.onBack();
    else this.close();
  }

  /* ---------- side channel list (live) ---------- */
  renderSide() {
    const list = this.opts.channels || [];
    const q = this.ui.sideSearch.value.trim().toLowerCase();
    const items = q ? list.filter((c) => c.name.toLowerCase().includes(q)) : list;
    const box = this.ui.sideList;
    box.innerHTML = '';
    const cur = this.opts.channelId;
    const frag = document.createDocumentFragment();
    items.slice(0, 600).forEach((c, i) => {
      const row = el('div', { class: 'pl-ch' + (c.id === cur ? ' active' : ''), 'data-id': c.id },
        el('span', { class: 'pl-ch-num', text: String(c.num || i + 1) }),
        el('div', { class: 'pl-ch-logo' }, imgEl(c.icon) || el('span', { text: initials(c.name) })),
        el('span', { class: 'pl-ch-name', text: c.name }));
      row.addEventListener('click', () => { if (this.opts.onChannel) this.opts.onChannel(c); });
      frag.append(row);
    });
    box.append(frag);
    const act = $('.pl-ch.active', box);
    if (act) act.scrollIntoView({ block: 'center' });
  }

  stepChannel(dir) {
    const list = this.opts.channels || [];
    if (!list.length || !this.opts.onChannel) return;
    let i = list.findIndex((c) => c.id === this.opts.channelId);
    i = (i + dir + list.length) % list.length;
    this.opts.onChannel(list[i]);
  }

  /* ---------- settings menu ---------- */
  openMenu() {
    const m = this.ui.menu;
    if (!m.classList.contains('hidden')) { m.classList.add('hidden'); return; }
    this.ui.side.classList.add('hidden');
    m.innerHTML = '';
    const section = (title, options, current, pick) => {
      if (!options.length) return;
      const s = el('div', { class: 'pl-menu-sec' }, el('div', { class: 'pl-menu-title', text: title }));
      options.forEach((o) => {
        const b = el('button', { class: 'pl-menu-opt' + (o.value === current ? ' active' : ''), html: `<span class="tick">${icon('check')}</span><span>${esc(o.label)}</span>` });
        b.addEventListener('click', () => { pick(o.value); this.ui.menu.classList.add('hidden'); });
        s.append(b);
      });
      m.append(s);
    };

    // Quality
    if (this.hls && this.hls.levels && this.hls.levels.length > 1) {
      const lv = this.hls.levels.map((l, i) => ({ value: i, label: l.height ? l.height + 'p' + (l.bitrate ? ` · ${(l.bitrate / 1e6).toFixed(1)} Mbps` : '') : 'Level ' + (i + 1) }));
      section('Quality', [{ value: -1, label: 'Auto' }, ...lv], this.hls.manualLevel ?? -1, (x) => { this.hls.currentLevel = x; });
    }
    // Speed (not for live)
    if (!this.opts.live) {
      section('Speed', [0.5, 0.75, 1, 1.25, 1.5, 2].map((x) => ({ value: x, label: x === 1 ? 'Normal' : x + '×' })), this.v.playbackRate, (x) => { this.v.playbackRate = x; });
    }
    if (Bridge.android) {
      const s = el('div', { class: 'pl-menu-sec' }, el('div', { class: 'pl-menu-title', text: 'Other apps' }));
      const b = el('button', { class: 'pl-menu-opt pl-menu-action', html: `<span class="tick">${icon('check')}</span><span>Open in another player (VLC, MX Player…)</span>` });
      b.addEventListener('click', () => { this.ui.menu.classList.add('hidden'); this.v.pause(); this.openExternal(); });
      s.append(b); m.append(s);
    }
    section('Picture', [{ value: 'contain', label: 'Fit to screen' }, { value: 'cover', label: 'Zoom / Fill' }, { value: 'fill', label: 'Stretch' }], this.v.style.objectFit || 'contain', (x) => { this.v.style.objectFit = x; Settings.set('aspect', x); });
    m.classList.remove('hidden');
  }

  hidePanels() { this.ui.menu.classList.add('hidden'); this.ui.side.classList.add('hidden'); }

  /* ---------- audio & subtitle tracks ---------- */
  static langName(code) {
    if (!code || /^(und|unk|none|mis|zxx)$/i.test(code)) return '';
    try {
      const n = new Intl.DisplayNames(['en'], { type: 'language' }).of(code.replace('_', '-'));
      return n && n.toLowerCase() !== code.toLowerCase() ? n : code.toUpperCase();
    } catch { return code.toUpperCase(); }
  }

  static trackLabel(name, lang, i, fallback) {
    const ln = AstraPlayer.langName(lang);
    name = (name || '').trim();
    if (name && ln && !name.toLowerCase().includes(ln.toLowerCase())) return `${name} · ${ln}`;
    return name || ln || `${fallback} ${i + 1}`;
  }

  audioTracks() {
    if (this.hls && this.hls.audioTracks && this.hls.audioTracks.length) {
      return {
        list: this.hls.audioTracks.map((t, i) => ({ id: i, lang: t.lang || '', label: AstraPlayer.trackLabel(t.name, t.lang, i, 'Audio') })),
        current: this.hls.audioTrack,
        set: (id) => { this.hls.audioTrack = id; }
      };
    }
    const at = this.v.audioTracks;
    if (at && at.length) {
      const arr = Array.from(at);
      return {
        list: arr.map((t, i) => ({ id: i, lang: t.language || '', label: AstraPlayer.trackLabel(t.label, t.language, i, 'Audio') })),
        current: Math.max(0, arr.findIndex((t) => t.enabled)),
        set: (id) => { const keep = this.v.currentTime; arr.forEach((t, i) => { t.enabled = i === id; }); if (!this.opts.live) { try { this.v.currentTime = keep; } catch { /* ignore */ } } }
      };
    }
    return { list: [], current: -1, set() {} };
  }

  subTracks() {
    const list = [];
    if (this.hls && this.hls.subtitleTracks && this.hls.subtitleTracks.length) {
      this.hls.subtitleTracks.forEach((t, i) => list.push({ id: 'h' + i, lang: t.lang || '', label: AstraPlayer.trackLabel(t.name, t.lang, i, 'Subtitle') }));
    } else {
      Array.from(this.v.textTracks).forEach((t, i) => {
        if (t.kind !== 'subtitles' && t.kind !== 'captions') return;
        if (this.fileTracks.some((f) => f.track === t)) return;
        list.push({ id: 'n' + i, lang: t.language || '', label: AstraPlayer.trackLabel(t.label, t.language, i, 'Subtitle') });
      });
    }
    this.fileTracks.forEach((f, i) => list.push({ id: 'f' + i, lang: '', label: '📄 ' + f.name }));
    let current = 'off';
    if (this.hls && this.hls.subtitleDisplay && this.hls.subtitleTrack >= 0) current = 'h' + this.hls.subtitleTrack;
    Array.from(this.v.textTracks).forEach((t, i) => {
      if (t.mode !== 'showing') return;
      const fi = this.fileTracks.findIndex((f) => f.track === t);
      if (fi >= 0) current = 'f' + fi;
      else if (!this.hls) current = 'n' + i;
    });
    return { list, current };
  }

  setSub(id) {
    if (this.hls) { this.hls.subtitleDisplay = false; this.hls.subtitleTrack = -1; }
    Array.from(this.v.textTracks).forEach((t) => { if (t.mode === 'showing') t.mode = 'disabled'; });
    if (id === 'off') return;
    const n = Number(id.slice(1));
    if (id[0] === 'h' && this.hls) { this.hls.subtitleTrack = n; this.hls.subtitleDisplay = true; }
    else if (id[0] === 'n') { const t = this.v.textTracks[n]; if (t) t.mode = 'showing'; }
    else if (id[0] === 'f') { const f = this.fileTracks[n]; if (f) f.track.mode = 'showing'; }
  }

  onTracks() {
    this.autoTrackDone = this.autoTrackDone || { audio: false, subs: false };
    // re-apply the language the viewer picked last time
    const a = this.audioTracks();
    if (!this.autoTrackDone.audio && a.list.length > 1) {
      const want = Settings.get('audioLang');
      const m = want && a.list.find((t) => t.lang && t.lang.toLowerCase().startsWith(want));
      if (m && m.id !== a.current) a.set(m.id);
      this.autoTrackDone.audio = true;
    }
    const s = this.subTracks();
    if (!this.autoTrackDone.subs && s.list.length) {
      const want = Settings.get('subLang');
      const m = want && want !== 'off' && s.list.find((t) => t.lang && t.lang.toLowerCase().startsWith(want));
      if (m) this.setSub(m.id);
      this.autoTrackDone.subs = true;
    }
    this.updateTrackBadges();
  }

  updateTrackBadges() {
    if (!this.ui || !this.ui.audioBtn) return;
    const a = this.audioTracks(), s = this.subTracks();
    const ab = $('.pl-badge', this.ui.audioBtn), sb = $('.pl-badge', this.ui.subsBtn);
    ab.textContent = a.list.length;
    ab.classList.toggle('hidden', a.list.length < 2);
    sb.textContent = s.list.length;
    sb.classList.toggle('hidden', !s.list.length);
    this.ui.audioBtn.classList.toggle('has', a.list.length > 1);
    this.ui.subsBtn.classList.toggle('on', s.current !== 'off');
  }

  openTrackMenu(type) {
    const m = this.ui.menu;
    if (!m.classList.contains('hidden') && m.dataset.type === type) { m.classList.add('hidden'); return; }
    this.ui.side.classList.add('hidden');
    m.dataset.type = type;
    m.innerHTML = '';
    const sec = (title) => { const s = el('div', { class: 'pl-menu-sec' }, el('div', { class: 'pl-menu-title', text: title })); m.append(s); return s; };
    const opt = (box, label, active, fn, extraCls = '') => {
      const b = el('button', { class: 'pl-menu-opt' + (active ? ' active' : '') + extraCls, html: `<span class="tick">${icon('check')}</span><span>${esc(label)}</span>` });
      b.addEventListener('click', (e) => { e.stopPropagation(); fn(); });
      box.append(b);
      return b;
    };
    const note = (box, text) => box.append(el('div', { class: 'pl-menu-note', text }));

    if (type === 'audio') {
      const a = this.audioTracks();
      const s = sec('Audio language');
      if (a.list.length) {
        a.list.forEach((t) => opt(s, t.label, t.id === a.current, () => {
          a.set(t.id);
          if (t.lang) Settings.set('audioLang', t.lang.toLowerCase().slice(0, 2));
          this.flash(icon('audio'), t.label);
          m.classList.add('hidden');
          this.updateTrackBadges();
        }));
      }
      if (a.list.length < 2) note(s, a.list.length ? 'This stream has only one audio track.' : 'This stream has only one audio track (or the server does not list them).');
      const hasHls = this.sources.some((u) => /\.m3u8($|\?)/i.test(u));
      if (this.opts.live && this.ts && hasHls) {
        opt(s, 'Switch to HLS stream (may offer more languages)', false, () => {
          m.classList.add('hidden');
          this.sources.sort((x, y) => (/\.m3u8/i.test(y) ? 1 : 0) - (/\.m3u8/i.test(x) ? 1 : 0));
          this.srcIdx = 0;
          this.start(0);
        }, ' pl-menu-action');
      }
    } else {
      const st = this.subTracks();
      const s = sec('Subtitles');
      opt(s, 'Off', st.current === 'off', () => { this.setSub('off'); Settings.set('subLang', 'off'); m.classList.add('hidden'); this.flash(icon('cc'), 'Subtitles off'); this.updateTrackBadges(); });
      st.list.forEach((t) => opt(s, t.label, t.id === st.current, () => {
        this.setSub(t.id);
        if (t.lang) Settings.set('subLang', t.lang.toLowerCase().slice(0, 2));
        m.classList.add('hidden');
        this.flash(icon('cc'), t.label);
        this.updateTrackBadges();
      }));
      if (!st.list.length) note(s, 'No subtitles came with this stream. You can load a subtitle file from your PC.');
      opt(s, 'Load subtitle file from PC… (.srt / .vtt)', false, () => { m.classList.add('hidden'); this.ui.subFile.click(); }, ' pl-menu-action');
      const z = sec('Subtitle size');
      [['small', 'Small'], ['medium', 'Medium'], ['large', 'Large'], ['xlarge', 'Extra large']].forEach(([v, l]) => opt(z, l, Settings.get('subSize') === v, () => {
        Settings.set('subSize', v);
        this.applySubSize();
        $$('.pl-menu-opt', z).forEach((x) => x.classList.toggle('active', x.textContent === l));
      }));
    }
    m.classList.remove('hidden');
  }

  cycleTrack(type) {
    if (type === 'audio') {
      const a = this.audioTracks();
      if (a.list.length < 2) { this.flash(icon('audio'), 'Only one audio track'); return; }
      const i = (a.list.findIndex((t) => t.id === a.current) + 1) % a.list.length;
      a.set(a.list[i].id);
      if (a.list[i].lang) Settings.set('audioLang', a.list[i].lang.toLowerCase().slice(0, 2));
      this.flash(icon('audio'), a.list[i].label);
    } else {
      const st = this.subTracks();
      if (!st.list.length) { this.flash(icon('cc'), 'No subtitles'); return; }
      const ids = ['off', ...st.list.map((t) => t.id)];
      const next = ids[(ids.indexOf(st.current) + 1) % ids.length];
      this.setSub(next);
      const t = st.list.find((x) => x.id === next);
      this.flash(icon('cc'), t ? t.label : 'Subtitles off');
    }
    this.updateTrackBadges();
  }

  applySubSize() {
    const sizes = { small: '1.5vw', medium: '2.1vw', large: '2.8vw', xlarge: '3.6vw' };
    this.root.style.setProperty('--sub-size', sizes[Settings.get('subSize')] || sizes.medium);
  }

  clearFileTracks() {
    (this.fileTracks || []).forEach((f) => { f.el.remove(); URL.revokeObjectURL(f.url); });
    this.fileTracks = [];
  }

  async loadSubtitleFile(file) {
    try {
      const buf = await file.arrayBuffer();
      let text = new TextDecoder('utf-8', { fatal: false }).decode(buf);
      if (text.includes('\uFFFD')) { try { text = new TextDecoder('windows-1256').decode(buf); } catch { /* keep utf-8 */ } }
      const vtt = AstraPlayer.toVtt(text, file.name);
      if (!/-->/.test(vtt)) throw new Error('no subtitle lines found');
      const url = URL.createObjectURL(new Blob([vtt], { type: 'text/vtt' }));
      const tr = el('track', { kind: 'subtitles', label: file.name, srclang: 'en', src: url });
      this.v.append(tr);
      const entry = { el: tr, url, name: file.name.replace(/\.[^.]+$/, ''), track: tr.track };
      this.fileTracks.push(entry);
      this.setSub('f' + (this.fileTracks.length - 1));
      tr.track.mode = 'showing';
      this.flash(icon('cc'), 'Subtitles loaded');
      this.updateTrackBadges();
    } catch (e) {
      toast('Could not read this subtitle file (' + e.message + ')', 'error');
    }
  }

  static toVtt(text, name) {
    text = text.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n');
    if (/^WEBVTT/.test(text)) return text;
    if (/\.(ass|ssa)$/i.test(name) || /^\[Script Info\]/m.test(text)) {
      const out = ['WEBVTT', ''];
      const t = (s) => { const [h, m, rest] = s.trim().split(':'); const [sec, cs] = rest.split('.'); return `${h.padStart(2, '0')}:${m}:${sec}.${(cs || '0').padEnd(3, '0').slice(0, 3)}`; };
      text.split('\n').forEach((line) => {
        const mm = line.match(/^Dialogue:\s*[^,]*,([^,]+),([^,]+),(?:[^,]*,){6}(.*)$/);
        if (mm) out.push(`${t(mm[1])} --> ${t(mm[2])}`, mm[3].replace(/\{[^}]*\}/g, '').replace(/\\N/gi, '\n'), '');
      });
      return out.join('\n');
    }
    // SRT
    return 'WEBVTT\n\n' + text.replace(/(\d{1,2}:\d{2}:\d{2}),(\d{1,3})/g, (_, a, b) => `${a.padStart(8, '0')}.${b.padEnd(3, '0')}`);
  }

  /* ---------- next episode ---------- */
  showNext(title, onPlay) {
    this.hideNext();
    let n = 10;
    this.ui.nextTitle.textContent = title;
    this.ui.nextCount.textContent = n;
    this.ui.next.classList.remove('hidden');
    this.nextPlay = onPlay;
    this.nextTimer = setInterval(() => {
      n--;
      this.ui.nextCount.textContent = n;
      if (n <= 0) { this.hideNext(); onPlay(); }
    }, 1000);
  }
  hideNext() { clearInterval(this.nextTimer); this.ui.next.classList.add('hidden'); }

  /* ---------- input ---------- */
  onClick(e) {
    const b = e.target.closest('[data-act]');
    if (!b) {
      if ((e.target === this.v || e.target.classList.contains('pl-shade')) && this.mode === 'full') {
        if (!this.ui.menu.classList.contains('hidden') || !this.ui.side.classList.contains('hidden')) this.hidePanels();
        else this.togglePlay();
      }
      return;
    }
    const act = b.dataset.act;
    switch (act) {
      case 'play': this.togglePlay(); break;
      case 'rew': this.seekBy(-10); break;
      case 'fwd': this.seekBy(10); break;
      case 'mute': this.v.muted = !this.v.muted; if (!this.v.muted && this.v.volume === 0) this.v.volume = 0.5; this.saveVolume(); break;
      case 'fs': this.toggleFullscreen(); break;
      case 'pip': this.togglePip(); break;
      case 'menu': this.openMenu(); break;
      case 'audio': this.openTrackMenu('audio'); break;
      case 'subs': this.openTrackMenu('subs'); break;
      case 'channels': this.ui.menu.classList.add('hidden'); this.ui.side.classList.toggle('hidden'); if (!this.ui.side.classList.contains('hidden')) this.renderSide(); break;
      case 'chup': this.stepChannel(-1); break;
      case 'chdown': this.stepChannel(1); break;
      case 'nextep': if (this.opts.onNext) this.opts.onNext(); break;
      case 'back': this.back(); break;
      case 'retry': this.retry(); break;
      case 'close': this.back(); break;
      case 'external': this.openExternal(); break;
      case 'next-now': this.hideNext(); if (this.nextPlay) this.nextPlay(); break;
      case 'next-cancel': this.hideNext(); break;
    }
    this.poke();
  }

  async openExternal() {
    const ok = await Bridge.externalPlayer(Settings.get('externalPlayer'), this.sources[0].replace(/^direct:/, ''));
    if (!ok) toast('Could not start the external player. Check its path in Settings.', 'error');
  }

  onKey(e) {
    if (this.mode !== 'full') return;
    if (e.target.matches('input, textarea, select')) { if (e.key === 'Escape') e.target.blur(); return; }
    const k = e.key;
    const tv = document.documentElement.classList.contains('tv');
    // a control button has focus (remote control): let arrows move between buttons and OK press them
    if (tv && e.target !== this.root && this.root.contains(e.target) && /^(Arrow|Enter$| $)/.test(k)) { this.poke(); return; }
    if (tv) {
      if (k === 'Enter') { e.preventDefault(); this.togglePlay(); this.poke(); return; }
      const toControls = this.opts.live ? (k === 'ArrowLeft' || k === 'ArrowRight') : (k === 'ArrowUp' || k === 'ArrowDown');
      if (toControls) { e.preventDefault(); this.poke(); const b = $('[data-act="play"]', this.root); if (b) b.focus(); return; }
    }
    if (k === 'MediaPlayPause' || k === 'MediaPlay' || k === 'MediaPause') { e.preventDefault(); this.togglePlay(); return; }
    if (k === 'MediaTrackNext' || k === 'ChannelUp') { e.preventDefault(); if (this.opts.live) this.stepChannel(k === 'ChannelUp' ? -1 : 1); else if (this.opts.onNext) this.opts.onNext(); return; }
    if (k === 'MediaTrackPrevious' || k === 'ChannelDown') { e.preventDefault(); if (this.opts.live) this.stepChannel(1); return; }
    if (k === 'MediaFastForward') { e.preventDefault(); this.seekBy(30); return; }
    if (k === 'MediaRewind') { e.preventDefault(); this.seekBy(-30); return; }
    let handled = true;
    if (k === ' ' || k === 'k' || k === 'K') this.togglePlay();
    else if (k === 'f' || k === 'F') this.toggleFullscreen();
    else if (k === 'm' || k === 'M') { this.v.muted = !this.v.muted; this.saveVolume(); this.flash(icon(this.v.muted ? 'mute' : 'volume')); }
    else if (k === 'p' || k === 'P') this.togglePip();
    else if (k === 'Escape') {
      if (!this.ui.menu.classList.contains('hidden') || !this.ui.side.classList.contains('hidden')) this.hidePanels();
      else if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
      else this.back();
    }
    else if (k === 'ArrowLeft') this.seekBy(-10);
    else if (k === 'ArrowRight') this.seekBy(10);
    else if (k === 'ArrowUp') { if (this.opts.live) this.stepChannel(-1); else this.setVolume(this.v.volume + 0.05); }
    else if (k === 'ArrowDown') { if (this.opts.live) this.stepChannel(1); else this.setVolume(this.v.volume - 0.05); }
    else if ((k === 'c' || k === 'C') && this.opts.live) { this.ui.side.classList.toggle('hidden'); this.renderSide(); }
    else if ((k === 'n' || k === 'N') && this.opts.onNext) this.opts.onNext();
    else if (k === 'a' || k === 'A') this.cycleTrack('audio');
    else if (k === 's' || k === 'S') this.cycleTrack('subs');
    else handled = false;
    if (handled) { e.preventDefault(); this.poke(); }
  }
}

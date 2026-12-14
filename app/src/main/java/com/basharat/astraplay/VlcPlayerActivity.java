package com.basharat.astraplay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Movies and series with the VLC engine (the same engine as the VLC app):
 * strong with IPTV servers, every file type, and jumping anywhere in a movie.
 * Takes the same payload and returns the same result as PlayerActivity.
 */
public class VlcPlayerActivity extends Activity {

    private LibVLC vlc;
    private MediaPlayer mp;
    private VLCVideoLayout videoLayout;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private JSONArray items;
    private JSONObject payload;
    private int index;
    private boolean live;
    private int liveCachingMs = 3000;
    private int urlIndex;
    private int retries;
    private boolean ended, finishing, userSeeking, started;
    private long lastPos, lastDur;
    private final JSONArray finished = new JSONArray();
    private String ua;

    // UI
    private FrameLayout root;
    private LinearLayout top, bottom;
    private TextView titleView, subView, timeView, loadText;
    private ProgressBar spinner;
    private SeekBar seek;
    private Button playBtn, nextBtn, prevBtn, audioBtn, subsBtn, aspectBtn;
    private String aspectNow = "contain";
    private boolean controlsShown = true;

    private final Runnable hideControls = () -> showControls(false);
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (mp != null) {
                long len = mp.getLength();
                long t = mp.getTime();
                if (len > 0) lastDur = len;
                if (t >= 0 && started) lastPos = t;
                if (!userSeeking && lastDur > 0) {
                    seek.setMax((int) (lastDur / 1000));
                    seek.setProgress((int) (lastPos / 1000));
                }
                timeView.setText(fmt(lastPos) + " / " + (lastDur > 0 ? fmt(lastDur) : "--:--"));
                playBtn.setText(mp.isPlaying() ? "❚❚" : "▶");
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        immersive();
        try {
            payload = new JSONObject(getIntent().getStringExtra(PlayerActivity.EXTRA_PAYLOAD));
        } catch (Exception e) { finish(); return; }
        items = payload.optJSONArray("items");
        if (items == null || items.length() == 0) { finish(); return; }
        index = Math.max(0, Math.min(items.length() - 1, payload.optInt("index", 0)));
        live = "live".equals(payload.optString("mode"));
        // live: a short reserve so channels open fast; the "Live TV buffer" setting makes it bigger
        liveCachingMs = Math.max(1500, Math.min(6000, payload.optInt("liveBuffer", 40) * 75));
        ua = payload.optString("ua", "");
        if (ua.isEmpty()) ua = IptvDataSource.WINDOWS_UA;

        try {
            ArrayList<String> args = new ArrayList<>();
            args.add("--network-caching=4000");   // 4 s reserve: smooth on slow or VPN connections
            args.add("--http-reconnect");          // reconnect by itself if the server drops the connection
            args.add("--no-stats");
            args.add("--audio-time-stretch");
            String al = payload.optString("audioLang", "");
            String sl = payload.optString("subLang", "");
            if (!al.isEmpty()) args.add("--audio-language=" + al);
            if (!sl.isEmpty() && !"off".equals(sl)) args.add("--sub-language=" + sl);
            vlc = new LibVLC(this, args);
            mp = new MediaPlayer(vlc);
        } catch (Throwable t) {
            // VLC engine not available on this device: use the Android engine instead
            Intent i = new Intent(this, PlayerActivity.class);
            i.putExtra(PlayerActivity.EXTRA_PAYLOAD, payload.toString());
            i.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
            startActivity(i);
            finish();
            return;
        }

        buildUi();
        mp.attachViews(videoLayout, null, true, false);
        aspectNow = payload.optString("aspect", "contain");
        applyAspect(aspectNow);
        aspectBtn.setText("contain".equals(aspectNow) ? "▢  Fit" : "cover".equals(aspectNow) ? "▣  Zoom" : "⬚  Stretch");
        mp.setEventListener(this::onVlcEvent);
        play(index, items.optJSONObject(index).optLong("start", 0));
        handler.postDelayed(tick, 500);
        scheduleHide();
    }

    /* ---------------- playback ---------------- */

    private void play(int idx, long startMs) {
        index = idx;
        started = false;
        ended = false;
        lastPos = startMs;
        lastDur = 0;
        JSONObject it = items.optJSONObject(idx);
        JSONArray urls = it.optJSONArray("urls");
        String url = urls != null && urls.length() > urlIndex ? urls.optString(urlIndex) : it.optString("url");
        Media m = new Media(vlc, Uri.parse(url));
        m.setHWDecoderEnabled(true, false);
        m.addOption(":http-user-agent=" + ua);
        m.addOption(":network-caching=" + (live ? liveCachingMs : 4000));
        if (live) m.addOption(":live-caching=" + liveCachingMs);
        if (!live && startMs > 1000) m.addOption(":start-time=" + String.format(Locale.US, "%.1f", startMs / 1000.0));
        mp.setMedia(m);
        m.release();
        mp.play();
        showLoading(true, "Loading…");
        showTitle();
        nextBtn.setVisibility(idx + 1 < items.length() ? View.VISIBLE : View.GONE);
        prevBtn.setVisibility(live && idx > 0 ? View.VISIBLE : View.GONE);
    }

    /** Live: switch channel (wraps around the list). */
    private void zap(int dir) {
        int n = items.length();
        if (n < 2) return;
        urlIndex = 0;
        retries = 0;
        play((index + dir + n) % n, 0);
        showControls(true);
    }

    private void onVlcEvent(MediaPlayer.Event e) {
        switch (e.type) {
            case MediaPlayer.Event.Buffering: {
                float pct = e.getBuffering();
                if (pct >= 100f) showLoading(false, null);
                else showLoading(true, "Loading… " + (int) pct + "%");
                break;
            }
            case MediaPlayer.Event.Playing:
                started = true;
                retries = 0;
                showLoading(false, null);
                break;
            case MediaPlayer.Event.EndReached:
                onEnded();
                break;
            case MediaPlayer.Event.EncounteredError:
                onError();
                break;
            default:
                break;
        }
    }

    private void onEnded() {
        if (live) { // the channel's stream stopped: connect again
            retries++;
            showLoading(true, "Reconnecting…");
            handler.postDelayed(() -> { if (mp != null) play(index, 0); }, Math.min(5000, 700L * retries));
            return;
        }
        // the server sometimes closes early: if we are far from the end, continue from where we were
        if (lastDur > 0 && lastPos < lastDur - 60000 && retries < 4) {
            retries++;
            final long at = lastPos;
            handler.postDelayed(() -> { if (mp != null) play(index, at); }, 1000);
            return;
        }
        try { finished.put(new JSONObject().put("i", index).put("dur", lastDur)); } catch (Exception ignored) { }
        if (index + 1 < items.length()) {
            urlIndex = 0;
            play(index + 1, 0);
        } else {
            ended = true;
            lastPos = lastDur;
            done();
        }
    }

    private void onError() {
        JSONObject it = items.optJSONObject(index);
        JSONArray urls = it == null ? null : it.optJSONArray("urls");
        final long at = lastPos;
        if (urls != null && urlIndex + 1 < urls.length()) {
            urlIndex++;
            play(index, at);
            return;
        }
        if (retries < (live ? 8 : 3)) {
            retries++;
            if (live) urlIndex = 0;
            showLoading(true, "Reconnecting…");
            handler.postDelayed(() -> { if (mp != null) play(index, at); }, 1500L * retries);
            return;
        }
        showLoading(false, null);
        Toast.makeText(this, live ? "This channel is not responding. Try another channel." : "This video can't be played right now.", Toast.LENGTH_LONG).show();
        showControls(true);
    }

    private void seekTo(long ms) {
        if (mp == null) return;
        if (lastDur > 0) ms = Math.max(0, Math.min(lastDur - 2000, ms));
        lastPos = ms;
        mp.setTime(ms);
        showLoading(true, "Loading…");
    }

    private void togglePlay() {
        if (mp == null) return;
        if (mp.isPlaying()) mp.pause(); else mp.play();
    }

    private void applyAspect(String aspect) {
        try {
            mp.setVideoScale("cover".equals(aspect) ? MediaPlayer.ScaleType.SURFACE_FILL
                    : "fill".equals(aspect) ? MediaPlayer.ScaleType.SURFACE_FIT_SCREEN : MediaPlayer.ScaleType.SURFACE_BEST_FIT);
        } catch (Throwable ignored) { }
    }

    /* ---------------- audio / subtitles ---------------- */

    private void chooseTrack(boolean audio) {
        if (mp == null) return;
        MediaPlayer.TrackDescription[] tracks = audio ? mp.getAudioTracks() : mp.getSpuTracks();
        if (tracks == null || tracks.length == 0) {
            Toast.makeText(this, audio ? "Only one audio language" : "No subtitles in this video", Toast.LENGTH_SHORT).show();
            return;
        }
        int current = audio ? mp.getAudioTrack() : mp.getSpuTrack();
        String[] names = new String[tracks.length];
        int sel = -1;
        for (int i = 0; i < tracks.length; i++) {
            names[i] = tracks[i].id == -1 ? "Off" : tracks[i].name;
            if (tracks[i].id == current) sel = i;
        }
        handler.removeCallbacks(hideControls); // the controls must not vanish while the menu is open
        final Button from = audio ? audioBtn : subsBtn;
        AlertDialog dlg = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(audio ? "Audio language" : "Subtitles")
                .setSingleChoiceItems(names, sel, (d, which) -> {
                    if (audio) mp.setAudioTrack(tracks[which].id); else mp.setSpuTrack(tracks[which].id);
                    Toast.makeText(this, (audio ? "Audio: " : "Subtitles: ") + names[which], Toast.LENGTH_SHORT).show();
                    d.dismiss();
                })
                .setNegativeButton("Close", null)
                .create();
        dlg.setOnDismissListener(d -> { immersive(); if (controlsShown) { from.requestFocus(); scheduleHide(); } });
        dlg.show();
        if (dlg.getListView() != null && sel >= 0) { dlg.getListView().setSelection(sel); dlg.getListView().requestFocus(); }
    }

    /* ---------------- UI ---------------- */

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private Button btn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setAllCaps(false);
        // TV remote: the button the cursor is on turns bright purple with a white frame and grows a little
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0x33FFFFFF);
        normal.setCornerRadius(dp(22));
        GradientDrawable focused = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFF8B5CF6, 0xFF6D8BF5});
        focused.setCornerRadius(dp(22));
        focused.setStroke(dp(2), Color.WHITE);
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(0xFF7C3AED);
        pressed.setCornerRadius(dp(22));
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_pressed}, pressed);
        bg.addState(new int[]{android.R.attr.state_focused}, focused);
        bg.addState(new int[]{}, normal);
        b.setBackground(bg);
        b.setStateListAnimator(null);
        b.setOnFocusChangeListener((v, has) -> v.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f).translationZ(has ? dp(6) : 0)
                .setDuration(200).setInterpolator(new android.view.animation.OvershootInterpolator(has ? 1.6f : 0f)).start());
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setMinWidth(dp(48));
        b.setMinimumWidth(dp(48));
        b.setFocusable(true);
        return b;
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        videoLayout = new VLCVideoLayout(this);
        root.addView(videoLayout, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // tap anywhere: show / hide the controls
        View tapper = new View(this);
        tapper.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_UP) showControls(!controlsShown);
            return true;
        });
        root.addView(tapper, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // loading
        LinearLayout load = new LinearLayout(this);
        load.setOrientation(LinearLayout.VERTICAL);
        load.setGravity(Gravity.CENTER);
        spinner = new ProgressBar(this);
        loadText = new TextView(this);
        loadText.setTextColor(0xFFE6E6F0);
        loadText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        loadText.setPadding(0, dp(10), 0, 0);
        load.addView(spinner);
        load.addView(loadText);
        root.addView(load, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // top: title
        top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(dp(28), dp(20), dp(28), dp(40));
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xDD05050A, 0x66000000, 0x00000000}));
        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        subView = new TextView(this);
        subView.setTextColor(0xFFD0D0DC);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        subView.setSingleLine(true);
        top.addView(titleView);
        top.addView(subView);
        root.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // bottom: seek bar + buttons
        bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(28), dp(48), dp(28), dp(18));
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x00000000, 0x99000000, 0xEE05050A}));

        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seek = new SeekBar(this);
        seek.setFocusable(true);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFF8B5CF6));
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55FFFFFF));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        seek.setOnFocusChangeListener((v, has) -> {
            seek.setThumbTintList(android.content.res.ColorStateList.valueOf(has ? 0xFFA78BFA : Color.WHITE));
            seek.setProgressTintList(android.content.res.ColorStateList.valueOf(has ? 0xFFA78BFA : 0xFF8B5CF6));
            v.animate().scaleY(has ? 1.6f : 1f).setDuration(200).setInterpolator(easeOut).start();
        });
        timeView = new TextView(this);
        timeView.setTextColor(Color.WHITE);
        timeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        timeView.setPadding(dp(10), 0, 0, 0);
        seekRow.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        seekRow.addView(timeView);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) { timeView.setText(fmt(p * 1000L) + " / " + fmt(lastDur)); scheduleHide(); }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { userSeeking = true; handler.removeCallbacks(hideControls); }
            @Override public void onStopTrackingTouch(SeekBar s) { userSeeking = false; seekTo(s.getProgress() * 1000L); scheduleHide(); }
        });

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, dp(12), 0, dp(4));
        row.setClipChildren(false);
        row.setClipToPadding(false);
        bottom.setClipChildren(false);
        Button back10 = btn("⟲ 10");
        playBtn = btn("❚❚");
        Button fwd10 = btn("10 ⟳");
        audioBtn = btn("♪  Audio");
        subsBtn = btn("CC  Subtitles");
        aspectBtn = btn("▢  Fit");
        nextBtn = btn(live ? "Next ch ▼" : "Next ⏭");
        prevBtn = btn("▲ Prev ch");
        prevBtn.setOnClickListener(v -> {
            if (live) { zap(-1); return; }
            if (index > 0) { urlIndex = 0; play(index - 1, 0); }
        });
        back10.setOnClickListener(v -> { seekTo(lastPos - 10000); scheduleHide(); });
        fwd10.setOnClickListener(v -> { seekTo(lastPos + 10000); scheduleHide(); });
        playBtn.setOnClickListener(v -> { togglePlay(); scheduleHide(); });
        audioBtn.setOnClickListener(v -> chooseTrack(true));
        subsBtn.setOnClickListener(v -> chooseTrack(false));
        aspectBtn.setOnClickListener(v -> {
            aspectNow = "contain".equals(aspectNow) ? "cover" : "cover".equals(aspectNow) ? "fill" : "contain";
            applyAspect(aspectNow);
            aspectBtn.setText("contain".equals(aspectNow) ? "▢  Fit" : "cover".equals(aspectNow) ? "▣  Zoom" : "⬚  Stretch");
            scheduleHide();
        });
        nextBtn.setOnClickListener(v -> {
            if (live) { zap(1); return; }
            try { finished.put(new JSONObject().put("i", index).put("dur", lastDur)); } catch (Exception ignored) { }
            urlIndex = 0;
            play(index + 1, 0);
        });
        if (!live) prevBtn.setText("⏮ Previous");
        for (Button b : new Button[]{prevBtn, back10, playBtn, fwd10, audioBtn, subsBtn, aspectBtn, nextBtn}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
            lp.setMargins(dp(5), 0, dp(5), 0);
            row.addView(b, lp);
        }
        bottom.addView(seekRow);
        bottom.addView(row);
        if (!live && items.length() < 2) { prevBtn.setVisibility(View.GONE); nextBtn.setVisibility(View.GONE); }
        if (live) { // no seek bar or jump buttons for live channels
            seekRow.setVisibility(View.GONE);
            back10.setVisibility(View.GONE);
            fwd10.setVisibility(View.GONE);
        }
        root.addView(bottom, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);
        playBtn.requestFocus();
    }

    private void showTitle() {
        JSONObject it = items.optJSONObject(index);
        String num = live && it.optInt("num", 0) > 0 ? it.optInt("num") + "  " : "";
        titleView.setText(num + it.optString("title"));
        String sub = it.optString("subtitle");
        if (live) sub = "● LIVE" + (sub.isEmpty() ? "" : "   " + sub);
        subView.setText(sub);
        subView.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void showLoading(boolean on, String text) {
        spinner.setVisibility(on ? View.VISIBLE : View.GONE);
        loadText.setVisibility(on && text != null ? View.VISIBLE : View.GONE);
        if (text != null) loadText.setText(text);
    }

    private final android.view.animation.Interpolator easeOut = new android.view.animation.DecelerateInterpolator(2f);
    private final android.view.animation.Interpolator easeIn = new android.view.animation.AccelerateInterpolator(1.5f);

    /** Controls glide in from the edges and fade, instead of popping on and off. */
    private void showControls(boolean on) {
        boolean was = controlsShown;
        controlsShown = on;
        top.animate().cancel();
        bottom.animate().cancel();
        if (on) {
            if (!was || top.getVisibility() != View.VISIBLE) {
                top.setVisibility(View.VISIBLE);
                bottom.setVisibility(View.VISIBLE);
                top.setAlpha(0f); top.setTranslationY(-dp(24));
                bottom.setAlpha(0f); bottom.setTranslationY(dp(36));
            }
            top.animate().alpha(1f).translationY(0).setDuration(260).setInterpolator(easeOut).start();
            bottom.animate().alpha(1f).translationY(0).setDuration(300).setInterpolator(easeOut).start();
            scheduleHide();
            if (!bottom.hasFocus()) playBtn.requestFocus();
        } else {
            handler.removeCallbacks(hideControls);
            top.animate().alpha(0f).translationY(-dp(24)).setDuration(220).setInterpolator(easeIn).withEndAction(() -> { if (!controlsShown) top.setVisibility(View.GONE); }).start();
            bottom.animate().alpha(0f).translationY(dp(36)).setDuration(240).setInterpolator(easeIn).withEndAction(() -> { if (!controlsShown) bottom.setVisibility(View.GONE); }).start();
        }
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideControls);
        handler.postDelayed(hideControls, 4500);
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    /* ---------------- TV remote ---------------- */

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (mp != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int k = event.getKeyCode();
            if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { togglePlay(); showControls(true); return true; }
            if (live && (k == KeyEvent.KEYCODE_CHANNEL_UP)) { zap(-1); return true; }
            if (live && (k == KeyEvent.KEYCODE_CHANNEL_DOWN)) { zap(1); return true; }
            if (live && !controlsShown && k == KeyEvent.KEYCODE_DPAD_UP) { zap(-1); return true; }
            if (live && !controlsShown && k == KeyEvent.KEYCODE_DPAD_DOWN) { zap(1); return true; }
            if (live && !controlsShown && (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)) { showControls(true); return true; }
            if (!controlsShown) {
                if (k == KeyEvent.KEYCODE_DPAD_LEFT) { seekTo(lastPos - 10000); showControls(true); return true; }
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) { seekTo(lastPos + 10000); showControls(true); return true; }
                if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                    showControls(true);
                    return true;
                }
            } else {
                scheduleHide();
                if (seek.hasFocus() && (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                    seekTo(lastPos + (k == KeyEvent.KEYCODE_DPAD_RIGHT ? 30000 : -30000));
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (controlsShown && started) { showControls(false); return; }
        done();
    }

    /* ---------------- result ---------------- */

    private void done() {
        if (finishing) return;
        finishing = true;
        JSONObject r = new JSONObject();
        try {
            r.put("index", index);
            r.put("key", items.optJSONObject(index).optString("key"));
            r.put("pos", live ? 0 : Math.max(0, ended ? lastDur : lastPos));
            r.put("dur", Math.max(0, lastDur));
            r.put("ended", ended);
            r.put("finished", finished);
        } catch (Exception ignored) { }
        setResult(RESULT_OK, new Intent().putExtra(PlayerActivity.EXTRA_RESULT, r.toString()));
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mp != null && !isFinishing() && mp.isPlaying()) mp.pause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        immersive();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (mp != null) {
            try { mp.setEventListener(null); mp.stop(); mp.detachViews(); mp.release(); } catch (Throwable ignored) { }
            mp = null;
        }
        if (vlc != null) {
            try { vlc.release(); } catch (Throwable ignored) { }
            vlc = null;
        }
        super.onDestroy();
    }
}

package com.basharat.astraplay;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Native full-screen player (Google ExoPlayer / Media3) for live TV, movies and series.
 * Fast seeking, large refilling buffer, audio/subtitle tracks (also inside MKV), remote-control friendly.
 * Developed by Basharat Ahmad Hassan.
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends Activity {
    public static final String EXTRA_PAYLOAD = "payload";
    public static final String EXTRA_RESULT = "result";

    private ExoPlayer player;
    private PlayerView view;
    private LinearLayout topBar;
    private TextView titleView, subView, loadView;
    /** bytes received from the network (counted on the loading thread) */
    private final AtomicLong netBytes = new AtomicLong();
    private long lastBytes;
    private final long[] speedHist = new long[6];
    private int speedAt;
    private int waitSecs, unstickTries;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private JSONArray items;
    private boolean live;
    private int liveSec = 40;
    private int startIndex;
    private final boolean[] altUsed = new boolean[1];
    private int retries;
    private long lastPos, lastDur;
    private int lastIndex = -1;
    private boolean ended;
    private final JSONArray finished = new JSONArray();

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player != null) {
                int idx = player.getCurrentMediaItemIndex();
                long d = player.getDuration();
                if (idx != lastIndex) { lastIndex = idx; }
                lastPos = player.getCurrentPosition();
                lastDur = d == C.TIME_UNSET ? 0 : d;
                watch();
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        immersive();

        JSONObject payload;
        try {
            payload = new JSONObject(getIntent().getStringExtra(EXTRA_PAYLOAD));
        } catch (Exception e) {
            finish();
            return;
        }
        items = payload.optJSONArray("items");
        if (items == null || items.length() == 0) { finish(); return; }
        live = "live".equals(payload.optString("mode"));
        liveSec = Math.max(8, payload.optInt("liveBuffer", 40));
        startIndex = Math.max(0, Math.min(items.length() - 1, payload.optInt("index", 0)));

        buildUi(payload);
        buildPlayer(payload);

        List<MediaItem> list = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) list.add(mediaItem(items.optJSONObject(i), 0));
        long startMs = items.optJSONObject(startIndex).optLong("start", 0);
        player.setMediaItems(list, startIndex, startMs > 0 ? startMs : C.TIME_UNSET);
        player.setRepeatMode(live ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        player.prepare();
        player.setPlayWhenReady(true);
        showTitle(startIndex);
        handler.postDelayed(tick, 1000);
    }

    /* ---------------- UI ---------------- */

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void buildUi(JSONObject payload) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        view = new PlayerView(this);
        view.setShowSubtitleButton(true);
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING);
        view.setControllerShowTimeoutMs(3500);
        view.setKeepScreenOn(true);
        boolean many = items.length() > 1;
        view.setShowNextButton(many);
        view.setShowPreviousButton(many);
        if (live) {
            view.setShowFastForwardButton(false);
            view.setShowRewindButton(false);
        }
        String aspect = payload.optString("aspect", "contain");
        view.setResizeMode("cover".equals(aspect) ? AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                : "fill".equals(aspect) ? AspectRatioFrameLayout.RESIZE_MODE_FILL : AspectRatioFrameLayout.RESIZE_MODE_FIT);
        root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setPadding(dp(24), dp(16), dp(24), dp(28));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xCC000000, 0x00000000});
        topBar.setBackground(g);
        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        subView = new TextView(this);
        subView.setTextColor(0xFFD0D0DC);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        subView.setSingleLine(true);
        topBar.addView(titleView);
        topBar.addView(subView);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        root.addView(topBar, lp);

        loadView = new TextView(this);
        loadView.setTextColor(0xFFE6E6F0);
        loadView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        loadView.setPadding(dp(14), dp(6), dp(14), dp(6));
        loadView.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x99000000, 0x99000000}));
        loadView.setVisibility(View.GONE);
        FrameLayout.LayoutParams ll = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        ll.topMargin = dp(90);
        root.addView(loadView, ll);

        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> topBar.setVisibility(visibility));
        setContentView(root);
    }

    private void showTitle(int idx) {
        JSONObject it = items.optJSONObject(idx);
        if (it == null) return;
        String num = live && it.optInt("num", 0) > 0 ? it.optInt("num") + "  " : "";
        titleView.setText(num + it.optString("title"));
        String sub = it.optString("subtitle");
        subView.setText(live ? ("● LIVE" + (sub.isEmpty() ? "" : "   " + sub)) : sub);
        subView.setVisibility(subView.getText().length() == 0 ? View.GONE : View.VISIBLE);
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    /* ---------------- player ---------------- */

    private void buildPlayer(JSONObject payload) {
        String chosenUa = payload.optString("ua", "");
        String ua = chosenUa.isEmpty() ? Net.userAgent : chosenUa;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(ua)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(30000);
        TransferListener meter = new TransferListener() {
            @Override public void onTransferInitializing(DataSource source, DataSpec dataSpec, boolean isNetwork) { }
            @Override public void onTransferStart(DataSource source, DataSpec dataSpec, boolean isNetwork) { }
            @Override public void onBytesTransferred(DataSource source, DataSpec dataSpec, boolean isNetwork, int bytes) { if (isNetwork) netBytes.addAndGet(bytes); }
            @Override public void onTransferEnd(DataSource source, DataSpec dataSpec, boolean isNetwork) { }
        };
        // live: the standard reader; movies/series: a reader that talks to the server exactly like the Windows app
        DataSource.Factory net = live ? http : new IptvDataSource.Factory(chosenUa);
        IptvDataSource.rangeIgnored = false;
        DataSource.Factory data = new DefaultDataSource.Factory(this, net).setTransferListener(meter);
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
                .setConstantBitrateSeekingEnabled(true);
        DefaultMediaSourceFactory sources = new DefaultMediaSourceFactory(data, extractors);

        DefaultLoadControl load = live
                // live: start after 2.5 s, then keep filling a large reserve
                // live: start as soon as about 1 second of picture has arrived, keep collecting a reserve while it plays
                ? new DefaultLoadControl.Builder().setBufferDurationsMs(Math.max(30000, liveSec * 1000), Math.max(120000, liveSec * 3000), 800, 4000).setPrioritizeTimeOverSizeThresholds(true).build()
                // movies/series: start fast, read up to 2 minutes ahead, seeking loads only what is needed
                : new DefaultLoadControl.Builder().setBufferDurationsMs(25000, 120000, 1500, 3000).setPrioritizeTimeOverSizeThresholds(true).build();

        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setEnableDecoderFallback(true);

        player = new ExoPlayer.Builder(this, renderers)
                .setMediaSourceFactory(sources)
                .setLoadControl(load)
                // HLS live: start close to live (fast), and only move a little further back each time the connection stutters
                .setLivePlaybackSpeedControl(new DefaultLivePlaybackSpeedControl.Builder()
                        .setFallbackMinPlaybackSpeed(0.97f)
                        .setFallbackMaxPlaybackSpeed(1.0f)
                        .setTargetLiveOffsetIncrementOnRebufferMs(8000)
                        .build())
                .setHandleAudioBecomingNoisy(true)
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(10000)
                .build();

        TrackSelectionParameters.Builder tp = player.getTrackSelectionParameters().buildUpon();
        String audio = payload.optString("audioLang", "");
        String subs = payload.optString("subLang", "");
        if (!audio.isEmpty()) tp.setPreferredAudioLanguage(audio);
        if (!subs.isEmpty() && !"off".equals(subs)) tp.setPreferredTextLanguage(subs);
        player.setTrackSelectionParameters(tp.build());

        player.addListener(new Player.Listener() {
            @Override public void onMediaItemTransition(MediaItem mediaItem, int reason) {
                int prev = lastIndex;
                retries = 0;
                altUsed[0] = false;
                int idx = player.getCurrentMediaItemIndex();
                if (!live && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && prev >= 0 && prev != idx) {
                    try { finished.put(new JSONObject().put("i", prev).put("dur", lastDur)); } catch (Exception ignored) { }
                }
                lastIndex = idx;
                lastPos = 0;
                if (live) player.setPlaybackSpeed(1f);
                showTitle(idx);
                if (live || reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) view.showController();
            }

            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) { retries = 0; waitSecs = 0; unstickTries = 0; }
                loadView.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                if (state == Player.STATE_BUFFERING) loadView.setText("Loading…");
                if (state == Player.STATE_ENDED && !live) {
                    ended = true;
                    lastPos = lastDur;
                    done();
                }
            }

            @Override public void onPlayerError(PlaybackException error) { recover(error); }
        });
        view.setPlayer(player);
    }

    private MediaItem mediaItem(JSONObject it, int urlIndex) {
        JSONArray urls = it.optJSONArray("urls");
        String url = urls != null && urls.length() > urlIndex ? urls.optString(urlIndex) : it.optString("url");
        MediaItem.Builder b = new MediaItem.Builder()
                .setUri(url)
                .setMediaId(it.optString("key", url))
                .setMediaMetadata(new MediaMetadata.Builder().setTitle(it.optString("title")).setSubtitle(it.optString("subtitle")).build());
        String path = url.toLowerCase(Locale.ROOT);
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        if (path.endsWith(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8);
        else if (path.endsWith(".ts")) b.setMimeType(MimeTypes.VIDEO_MP2T);
        if (live) {
            b.setLiveConfiguration(new MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(10000)
                    .setMaxOffsetMs(Math.max(30000, liveSec * 1000L + 20000))
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.0f)
                    .build());
        }
        return b.build();
    }

    /** Errors: fall behind live window -> rejoin; otherwise try the other stream format, then retry with a pause. */
    private void recover(PlaybackException error) {
        if (player == null) return;
        int idx = player.getCurrentMediaItemIndex();
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.seekToDefaultPosition();
            player.prepare();
            return;
        }
        JSONObject it = items.optJSONObject(idx);
        JSONArray urls = it == null ? null : it.optJSONArray("urls");
        if (!altUsed[0] && urls != null && urls.length() > 1) {
            altUsed[0] = true;
            long pos = live ? C.TIME_UNSET : player.getCurrentPosition();
            player.replaceMediaItem(idx, mediaItem(it, 1));
            if (!live && pos > 0) player.seekTo(idx, pos);
            player.prepare();
            return;
        }
        retries++;
        if (retries <= (live ? 6 : 3)) {
            final long pos = live ? C.TIME_UNSET : player.getCurrentPosition();
            handler.postDelayed(() -> {
                if (player == null) return;
                if (pos != C.TIME_UNSET && pos > 0) player.seekTo(pos);
                player.prepare();
                player.setPlayWhenReady(true);
            }, Math.min(8000, 1500L * retries));
            return;
        }
        Toast.makeText(this, live ? "This channel is not responding. Try another channel." : "This video can't be played right now.", Toast.LENGTH_LONG).show();
        view.showController();
    }

    private String currentUrl() {
        if (player == null) return null;
        JSONObject it = items.optJSONObject(player.getCurrentMediaItemIndex());
        JSONArray urls = it == null ? null : it.optJSONArray("urls");
        return urls == null ? null : urls.optString(altUsed[0] && urls.length() > 1 ? 1 : 0);
    }

    /**
     * Runs every second: shows the loading speed while buffering, and if a movie is stuck
     * (waiting for 10 s with almost nothing arriving) it reconnects at the same spot.
     */
    private void watch() {
        long now = netBytes.get();
        long delta = Math.max(0, now - lastBytes);
        lastBytes = now;
        speedHist[speedAt++ % speedHist.length] = delta;
        if (live) buildReserve();
        if (player.getPlaybackState() != Player.STATE_BUFFERING || !player.getPlayWhenReady()) { waitSecs = 0; return; }
        waitSecs++;
        String sp = delta > 0 ? "  " + speed(delta) : "";
        if (!live && IptvDataSource.rangeIgnored) loadView.setText("Server doesn't support jumping, reading ahead…" + sp);
        else loadView.setText(delta > 0 ? "Loading…" + sp : (waitSecs > 4 ? "Waiting for the server…" : "Loading…"));
        if (live) return;
        long recent = 0;
        for (long v : speedHist) recent += v;
        int limit = unstickTries == 0 ? 10 : 15;
        if (waitSecs >= limit && recent < 150_000 && unstickTries < 5) {
            unstickTries++;
            waitSecs = 0;

            int idx = player.getCurrentMediaItemIndex();
            long pos = player.getCurrentPosition();
            loadView.setText("Reconnecting…");
            player.stop();
            player.seekTo(idx, pos);
            player.prepare();
            player.setPlayWhenReady(true);
        }
    }

    /**
     * Live TS channels arrive at normal speed, so a reserve can only grow if we play a touch slower.
     * Below the reserve target the channel plays at 97% speed (not noticeable, sound pitch is kept),
     * which quietly collects a few seconds of buffer per minute; at the target it plays at normal speed.
     * HLS channels are handled by the live speed control instead.
     */
    private void buildReserve() {
        if (player.getPlaybackState() != Player.STATE_READY) return;
        String u = currentUrl();
        if (u == null || u.toLowerCase(Locale.ROOT).contains(".m3u8")) return;
        long ahead = player.getTotalBufferedDuration();
        long target = Math.min(60000, liveSec * 1000L);
        float want = ahead < target - 2000 ? 0.97f : (ahead >= target ? 1f : player.getPlaybackParameters().speed);
        if (Math.abs(player.getPlaybackParameters().speed - want) > 0.001f) player.setPlaybackSpeed(want);
    }

    private static String speed(long bytesPerSec) {
        if (bytesPerSec >= 1_000_000) return String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_000_000f);
        return Math.max(1, bytesPerSec / 1000) + " KB/s";
    }

    /* ---------------- keys ---------------- */

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (player != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int k = event.getKeyCode();
            boolean controls = view.isControllerFullyVisible();
            if (live && !controls && (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_CHANNEL_UP)) { player.seekToPreviousMediaItem(); return true; }
            if (live && !controls && (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_CHANNEL_DOWN)) { player.seekToNextMediaItem(); return true; }
            if (k == KeyEvent.KEYCODE_CHANNEL_UP) { player.seekToPreviousMediaItem(); return true; }
            if (k == KeyEvent.KEYCODE_CHANNEL_DOWN) { player.seekToNextMediaItem(); return true; }
            if (!controls && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) { view.showController(); return true; }
        }
        return super.dispatchKeyEvent(event);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (view != null && view.isControllerFullyVisible() && !live) { view.hideController(); return; }
        done();
    }

    /* ---------------- result back to the app ---------------- */

    private String selectedLanguage(int type) {
        if (player == null) return null;
        Tracks tracks = player.getCurrentTracks();
        boolean any = false;
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != type) continue;
            any = true;
            for (int i = 0; i < g.length; i++) {
                if (g.isTrackSelected(i)) {
                    Format f = g.getTrackFormat(i);
                    return f.language == null ? "" : f.language;
                }
            }
        }
        return any && type == C.TRACK_TYPE_TEXT ? "off" : null;
    }

    private boolean finishing;

    private void done() {
        if (finishing) return;
        finishing = true;
        JSONObject r = new JSONObject();
        try {
            int idx = player != null ? player.getCurrentMediaItemIndex() : startIndex;
            long pos = player != null && !ended ? player.getCurrentPosition() : lastPos;
            long dur = player != null && player.getDuration() != C.TIME_UNSET ? player.getDuration() : lastDur;
            r.put("index", idx);
            r.put("key", items.optJSONObject(idx).optString("key"));
            r.put("pos", Math.max(0, pos));
            r.put("dur", Math.max(0, dur));
            r.put("ended", ended);
            r.put("finished", finished);
            String a = selectedLanguage(C.TRACK_TYPE_AUDIO);
            String s = selectedLanguage(C.TRACK_TYPE_TEXT);
            if (a != null) r.put("audioLang", a);
            if (s != null) r.put("subLang", s);
        } catch (Exception ignored) { }
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, r.toString()));
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null && !isFinishing()) player.setPlayWhenReady(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        immersive();
        if (player != null && live) player.setPlayWhenReady(true);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}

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

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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

    /* ---- satellite-receiver style channel info bar (live TV) ---- */
    private LinearLayout osd, osdBadges, osdProgFill, osdProgRest;
    private TextView osdNum, osdName, osdCat, osdClock, osdNowTag, osdNow, osdNowTime, osdNext, osdNextTime;
    private int osdIndex = -1;
    private int pendingZap = -1;
    private String ua = "";
    private final Map<Integer, JSONObject[]> epg = new HashMap<>();
    private final Map<Integer, Long> epgAt = new HashMap<>();
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private final Runnable hideOsd = () -> showOsd(false);
    private final Runnable doZap = () -> {
        if (player == null || pendingZap < 0) return;
        int t = pendingZap;
        pendingZap = -1;
        if (t != player.getCurrentMediaItemIndex()) player.seekTo(t, C.TIME_UNSET);
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player != null) {
                int idx = player.getCurrentMediaItemIndex();
                long d = player.getDuration();
                if (idx != lastIndex) { lastIndex = idx; }
                lastPos = player.getCurrentPosition();
                lastDur = d == C.TIME_UNSET ? 0 : d;
                watch();
                if (live && osd != null && osd.getVisibility() == View.VISIBLE) refreshOsd();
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
        if (live) { fillOsd(startIndex); showOsd(true); }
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

        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> topBar.setVisibility(live ? View.GONE : visibility));
        if (live) {
            topBar.setVisibility(View.GONE);
            view.setControllerAutoShow(false);
            view.setUseController(false);
            view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER); // loading shows in the channel bar
            view.setKeepContentOnPlayerReset(true);
            view.setShowNextButton(false);
            view.setShowPreviousButton(false);
            buildOsd(root);
        }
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
        this.ua = ua;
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
                        .setFallbackMinPlaybackSpeed(1.0f)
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
                showTitle(idx);
                if (live) {
                    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && pendingZap < 0) { fillOsd(idx); showOsd(true); }
                } else if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) view.showController();
            }

            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) { retries = 0; waitSecs = 0; unstickTries = 0; }
                if (live) {
                    loadView.setVisibility(View.GONE);
                    if (state == Player.STATE_BUFFERING) setLoading(true, "Tuning…");
                    else if (state == Player.STATE_READY) { setLoading(false, null); refreshBadges(); }
                } else {
                    loadView.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                    if (state == Player.STATE_BUFFERING) loadView.setText("Loading…");
                }
                if (state == Player.STATE_ENDED && !live) {
                    ended = true;
                    lastPos = lastDur;
                    done();
                }
            }

            @Override public void onPlayerError(PlaybackException error) { recover(error); }

            @Override public void onTracksChanged(Tracks tracks) { if (live) refreshBadges(); }

            @Override public void onTrackSelectionParametersChanged(TrackSelectionParameters p) { if (live) updateButtons(); }

            @Override public void onVideoSizeChanged(androidx.media3.common.VideoSize size) { if (live) refreshBadges(); }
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
                    .setMinPlaybackSpeed(1.0f)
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
        if (player.getPlaybackState() != Player.STATE_BUFFERING || !player.getPlayWhenReady()) { waitSecs = 0; return; }
        waitSecs++;
        String sp = delta > 0 ? "  " + speed(delta) : "";
        if (live) { setLoading(true, delta > 0 ? "Loading…" + sp : (waitSecs > 4 ? "Waiting for the server…" : "Tuning…")); return; }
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

    private static String speed(long bytesPerSec) {
        if (bytesPerSec >= 1_000_000) return String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_000_000f);
        return Math.max(1, bytesPerSec / 1000) + " KB/s";
    }

    /* ---------------- channel info bar ---------------- */

    private static final int ACCENT = 0xFF8B5CF6, ACCENT_2 = 0xFF22D3EE;

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout hrow() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView osdAudio, osdSubs, osdHint, osdLoadText;
    private LinearLayout osdLoad;
    private boolean buffering;

    /** Live TV: loading is shown inside the channel bar (no separate box in the middle of the picture). */
    private void setLoading(boolean on, String msg) {
        if (osdLoad == null) return;
        buffering = on;
        osdLoad.setVisibility(on ? View.VISIBLE : View.GONE);
        osdHint.setVisibility(on ? View.GONE : View.VISIBLE);
        if (msg != null) osdLoadText.setText(msg);
        if (on) { showOsd(true); handler.removeCallbacks(hideOsd); }
        else if (osdShown()) { handler.removeCallbacks(hideOsd); handler.postDelayed(hideOsd, osdSel >= 0 ? 10000 : 3500); }
    }
    /** which bar button the remote is on: -1 none, 0 audio, 1 subtitles */
    private int osdSel = -1;

    private void buildOsd(FrameLayout root) {
        osd = new LinearLayout(this);
        osd.setOrientation(LinearLayout.VERTICAL);
        osd.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xEE161622, 0xEE0B0B12});
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), 0x33FFFFFF);
        osd.setBackground(bg);
        osd.setElevation(dp(10));

        // row 1: number, name + category, remote hint, clock, LIVE
        LinearLayout r1 = hrow();
        osdNum = text(15, Color.WHITE, true);
        osdNum.setGravity(Gravity.CENTER);
        GradientDrawable nb = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{ACCENT, ACCENT_2});
        nb.setCornerRadius(dp(8));
        osdNum.setBackground(nb);
        osdNum.setMinWidth(dp(44));
        osdNum.setPadding(dp(7), 0, dp(7), 0);
        r1.addView(osdNum, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)));
        osdName = text(15.5f, Color.WHITE, true);
        LinearLayout.LayoutParams nm = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nm.leftMargin = dp(10);
        r1.addView(osdName, nm);
        osdCat = text(11.5f, 0xFFA8A8BC, false);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cp.leftMargin = dp(10);
        r1.addView(osdCat, cp);
        osdLoad = hrow();
        android.widget.ProgressBar sp0 = new android.widget.ProgressBar(this);
        sp0.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xFFA78BFA));
        osdLoad.addView(sp0, new LinearLayout.LayoutParams(dp(14), dp(14)));
        osdLoadText = text(11, 0xFFE9E3FF, true);
        LinearLayout.LayoutParams lt = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lt.leftMargin = dp(6);
        osdLoad.addView(osdLoadText, lt);
        osdLoad.setPadding(dp(8), dp(3), dp(10), dp(3));
        osdLoad.setBackground(round(0x337C3AED, 8));
        osdLoad.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp0 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp0.rightMargin = dp(12);
        r1.addView(osdLoad, lp0);
        osdHint = text(10.5f, 0xFF8C8CA2, false);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.rightMargin = dp(14);
        r1.addView(osdHint, hp);
        osdClock = text(15.5f, Color.WHITE, true);
        r1.addView(osdClock);
        TextView liveTag = text(9.5f, Color.WHITE, true);
        liveTag.setText("● LIVE");
        liveTag.setBackground(round(0xE6EF4444, 5));
        liveTag.setPadding(dp(6), dp(3), dp(6), dp(3));
        LinearLayout.LayoutParams ltp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ltp.leftMargin = dp(8);
        r1.addView(liveTag, ltp);
        osd.addView(r1);

        // row 2: NOW and NEXT side by side
        LinearLayout r2 = hrow();
        LinearLayout now = hrow();
        osdNowTag = tag("NOW", ACCENT);
        osdNow = text(13, Color.WHITE, true);
        osdNowTime = text(11, 0xFFC8C8D6, false);
        now.addView(osdNowTag);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        np.leftMargin = dp(7);
        np.rightMargin = dp(8);
        now.addView(osdNow, np);
        now.addView(osdNowTime);
        r2.addView(now, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));
        View sep = new View(this);
        sep.setBackgroundColor(0x26FFFFFF);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(1), dp(14));
        sp.leftMargin = dp(12);
        sp.rightMargin = dp(12);
        r2.addView(sep, sp);
        LinearLayout next = hrow();
        next.addView(tag("NEXT", 0xFF3F3F55));
        osdNext = text(12, 0xFFC8C8D6, false);
        osdNextTime = text(11, 0xFF9090A8, false);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        xp.leftMargin = dp(7);
        xp.rightMargin = dp(8);
        next.addView(osdNext, xp);
        next.addView(osdNextTime);
        r2.addView(next, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams r2p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2p.topMargin = dp(7);
        osd.addView(r2, r2p);

        LinearLayout track = hrow();
        track.setBackground(round(0x26FFFFFF, 2));
        osdProgFill = new LinearLayout(this);
        GradientDrawable pf = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{ACCENT, ACCENT_2});
        pf.setCornerRadius(dp(2));
        osdProgFill.setBackground(pf);
        osdProgRest = new LinearLayout(this);
        track.addView(osdProgFill, new LinearLayout.LayoutParams(0, dp(3), 0f));
        track.addView(osdProgRest, new LinearLayout.LayoutParams(0, dp(3), 1f));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        tp.topMargin = dp(6);
        tp.bottomMargin = dp(6);
        osd.addView(track, tp);

        // row 3: picture details, then the Audio / Subtitles buttons
        LinearLayout r4 = hrow();
        osdBadges = hrow();
        r4.addView(osdBadges, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        osdAudio = text(11.5f, Color.WHITE, true);
        osdSubs = text(11.5f, Color.WHITE, true);
        for (TextView b : new TextView[]{osdAudio, osdSubs}) {
            b.setPadding(dp(9), dp(4), dp(9), dp(4));
            b.setMaxWidth(dp(230));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.leftMargin = dp(8);
            r4.addView(b, p);
        }
        osd.addView(r4);

        // nearly the full width of the screen, slim in height
        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        op.leftMargin = dp(64);
        op.rightMargin = dp(64);
        op.bottomMargin = dp(18);
        osd.setVisibility(View.GONE);
        osd.setAlpha(0f);
        root.addView(osd, op);
        paintButtons();
    }

    private TextView tag(String s, int color) {
        TextView t = text(9.5f, Color.WHITE, true);
        t.setText(s);
        t.setLetterSpacing(0.08f);
        t.setBackground(round(color, 5));
        t.setPadding(dp(6), dp(3), dp(6), dp(3));
        return t;
    }

    private TextView chip(String s, int color) {
        TextView t = text(11, Color.WHITE, true);
        t.setText(s);
        t.setBackground(round(color, 6));
        t.setPadding(dp(7), dp(4), dp(7), dp(4));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(6);
        t.setLayoutParams(p);
        return t;
    }

    /** Draws the Audio / Subtitles buttons, with a bright frame on the one the remote is on. */
    private void paintButtons() {
        if (osdAudio == null) return;
        TextView[] bs = {osdAudio, osdSubs};
        for (int i = 0; i < 2; i++) {
            boolean on = osdSel == i;
            GradientDrawable d = round(on ? ACCENT : 0x33FFFFFF, 8);
            if (on) d.setStroke(dp(2), 0xFFE9E3FF);
            bs[i].setBackground(d);
            bs[i].setScaleX(on ? 1.06f : 1f);
            bs[i].setScaleY(on ? 1.06f : 1f);
        }
        osdHint.setText(osdSel >= 0 ? "◀ ▶ Choose   OK Change   BACK Close" : "▲▼ Channels   ◀▶ Audio & subtitles");
    }

    /* ---- audio and subtitle tracks ---- */

    private static final class Trk {
        Tracks.Group g; int i; String lang; String label; boolean sel;
    }

    private List<Trk> trackList(int type) {
        List<Trk> out = new ArrayList<>();
        if (player == null) return out;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != type) continue;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                Format f = g.getTrackFormat(i);
                Trk t = new Trk();
                t.g = g; t.i = i; t.lang = f.language; t.sel = g.isTrackSelected(i);
                String base = langName(f.language, (type == C.TRACK_TYPE_AUDIO ? "Audio " : "Subtitles ") + (out.size() + 1));
                if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 2) base += f.channelCount >= 6 ? " 5.1" : " " + f.channelCount + "ch";
                if (f.label != null && !f.label.isEmpty() && !f.label.equalsIgnoreCase(base)) base += " (" + f.label + ")";
                t.label = base;
                out.add(t);
            }
        }
        return out;
    }

    private void updateButtons() {
        if (osdAudio == null) return;
        boolean tuned = pendingZap < 0 && player != null && osdIndex == player.getCurrentMediaItemIndex();
        List<Trk> a = tuned ? trackList(C.TRACK_TYPE_AUDIO) : new ArrayList<>();
        List<Trk> s = tuned ? trackList(C.TRACK_TYPE_TEXT) : new ArrayList<>();
        int ai = 0;
        for (int i = 0; i < a.size(); i++) if (a.get(i).sel) ai = i;
        osdAudio.setText(a.isEmpty() ? "♪  Audio" : "♪  " + a.get(ai).label + (a.size() > 1 ? "  " + (ai + 1) + "/" + a.size() + "  ▸" : ""));
        int si = -1;
        boolean textOff = player != null && player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
        if (!textOff) for (int i = 0; i < s.size(); i++) if (s.get(i).sel) si = i;
        osdSubs.setText(s.isEmpty() ? "CC  None" : "CC  " + (si < 0 ? "Off" : s.get(si).label) + "  ▸");
        osdSubs.setAlpha(s.isEmpty() ? 0.55f : 1f);
        osdAudio.setAlpha(a.size() > 1 ? 1f : 0.8f);
    }

    /** OK on the Audio button: switches to the next audio language. */
    private void nextAudio() {
        List<Trk> a = trackList(C.TRACK_TYPE_AUDIO);
        if (a.size() < 2) { flash(osdAudio, a.isEmpty() ? "♪  No audio choice" : "♪  Only one audio track"); return; }
        int cur = 0;
        for (int i = 0; i < a.size(); i++) if (a.get(i).sel) cur = i;
        Trk t = a.get((cur + 1) % a.size());
        TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon()
                .setOverrideForType(new androidx.media3.common.TrackSelectionOverride(t.g.getMediaTrackGroup(), t.i));
        if (t.lang != null && !t.lang.isEmpty() && !"und".equals(t.lang)) b.setPreferredAudioLanguage(t.lang); // next channels too
        player.setTrackSelectionParameters(b.build());
        osdAudio.setText("♪  " + t.label);
    }

    /** OK on the Subtitles button: Off → first language → second … → Off. */
    private void nextSubs() {
        List<Trk> s = trackList(C.TRACK_TYPE_TEXT);
        if (s.isEmpty()) { flash(osdSubs, "CC  No subtitles on this channel"); return; }
        boolean off = player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
        int cur = -1;
        if (!off) for (int i = 0; i < s.size(); i++) if (s.get(i).sel) cur = i;
        int nxt = cur + 1; // cur -1 (off) -> 0
        TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon();
        if (nxt >= s.size()) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).clearOverridesOfType(C.TRACK_TYPE_TEXT).setPreferredTextLanguage(null);
            osdSubs.setText("CC  Off");
        } else {
            Trk t = s.get(nxt);
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(new androidx.media3.common.TrackSelectionOverride(t.g.getMediaTrackGroup(), t.i));
            if (t.lang != null && !t.lang.isEmpty() && !"und".equals(t.lang)) b.setPreferredTextLanguage(t.lang);
            osdSubs.setText("CC  " + t.label);
        }
        player.setTrackSelectionParameters(b.build());
    }

    private void flash(TextView v, String msg) {
        v.setText(msg);
        handler.postDelayed(this::updateButtons, 1500);
    }

    /** Changes channel like a receiver: the info bar follows every press at once, the picture tunes when you stop pressing. */
    private void zap(int dir) {
        int n = items.length();
        if (n < 2) return;
        int from = pendingZap >= 0 ? pendingZap : player.getCurrentMediaItemIndex();
        pendingZap = ((from + dir) % n + n) % n;
        osdSel = -1;
        if (osdLoad != null) { osdLoad.setVisibility(View.VISIBLE); osdHint.setVisibility(View.GONE); osdLoadText.setText("Tuning…"); }
        paintButtons();
        fillOsd(pendingZap);
        showOsd(true);
        handler.removeCallbacks(doZap);
        handler.postDelayed(doZap, 350);
    }

    private boolean osdShown() { return osd != null && osd.getVisibility() == View.VISIBLE && osd.getAlpha() > 0.3f; }

    private void showOsd(boolean on) {
        if (osd == null) return;
        handler.removeCallbacks(hideOsd);
        osd.animate().cancel();
        if (on) {
            if (osd.getVisibility() != View.VISIBLE) {
                osd.setVisibility(View.VISIBLE);
                osd.setAlpha(0f);
                osd.setTranslationY(dp(16));
            }
            osd.animate().alpha(1f).translationY(0).setDuration(200).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            if (!buffering) handler.postDelayed(hideOsd, osdSel >= 0 ? 10000 : 5000);
        } else {
            if (osdSel >= 0) { osdSel = -1; paintButtons(); }
            if (osd.getVisibility() == View.VISIBLE)
                osd.animate().alpha(0f).translationY(dp(16)).setDuration(240).withEndAction(() -> osd.setVisibility(View.GONE)).start();
        }
    }

    private void fillOsd(int idx) {
        if (osd == null) return;
        JSONObject it = items.optJSONObject(idx);
        if (it == null) return;
        osdIndex = idx;
        int num = it.optInt("num", 0);
        osdNum.setText(num > 0 ? String.valueOf(num) : String.valueOf(idx + 1));
        osdName.setText(it.optString("title"));
        String cat = it.optString("subtitle");
        osdCat.setText((cat.isEmpty() ? "Live TV" : cat) + "  ·  " + (idx + 1) + " of " + items.length());
        refreshOsd();
        refreshBadges();
        loadEpg(idx);
    }

    /** Clock, programme guide and its progress bar. */
    private void refreshOsd() {
        if (osd == null || osdIndex < 0) return;
        osdClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
        JSONObject[] e = epg.get(osdIndex);
        long now = System.currentTimeMillis() / 1000;
        JSONObject cur = null, nxt = null;
        if (e != null) for (JSONObject p : e) {
            if (p == null) continue;
            long st = p.optLong("start"), en = p.optLong("end");
            if (en <= now) continue;
            if (cur == null && st <= now) cur = p;
            else if (nxt == null && st > now) nxt = p;
        }
        float f = 0f;
        if (cur != null) {
            osdNow.setText(cur.optString("title"));
            osdNowTime.setText(clock(cur.optLong("start")) + " – " + clock(cur.optLong("end")) + "  ·  " + Math.max(0, (cur.optLong("end") - now) / 60) + " min left");
            f = Math.max(0f, Math.min(1f, (now - cur.optLong("start")) / (float) Math.max(1, cur.optLong("end") - cur.optLong("start"))));
        } else {
            osdNow.setText(e == null ? "Loading programme guide…" : "No programme information");
            osdNowTime.setText("");
        }
        ((LinearLayout.LayoutParams) osdProgFill.getLayoutParams()).weight = f;
        ((LinearLayout.LayoutParams) osdProgRest.getLayoutParams()).weight = 1f - f;
        osdProgFill.requestLayout();
        osdNext.setText(nxt != null ? nxt.optString("title") : "—");
        osdNextTime.setText(nxt != null ? clock(nxt.optLong("start")) + " – " + clock(nxt.optLong("end")) : "");
    }

    private static String clock(long sec) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(sec * 1000));
    }

    /** Picture quality of the channel that is playing, plus the Audio / Subtitles buttons. */
    private void refreshBadges() {
        if (osdBadges == null || player == null) return;
        osdBadges.removeAllViews();
        updateButtons();
        if (pendingZap >= 0 || osdIndex != player.getCurrentMediaItemIndex() || player.getPlaybackState() == Player.STATE_BUFFERING && player.getVideoFormat() == null) {
            osdBadges.addView(chip("Tuning…", 0x553F3F55));
            return;
        }
        Format v = player.getVideoFormat();
        if (v != null && v.height > 0) {
            int h = v.height;
            String q = h >= 2000 ? "4K" : h >= 1000 ? "FHD" : h >= 700 ? "HD" : "SD";
            osdBadges.addView(chip(q, h >= 700 ? 0xFF2563EB : 0xFF52525B));
            String d = v.width + "×" + v.height;
            if (v.frameRate > 0) d += " · " + Math.round(v.frameRate) + "fps";
            osdBadges.addView(chip(d, 0x443F3F55));
            String codec = codecName(v.sampleMimeType);
            if (codec != null) osdBadges.addView(chip(codec, 0x443F3F55));
        }
    }

    private static String langName(String code, String fallback) {
        if (code == null || code.isEmpty() || "und".equals(code)) return fallback;
        try { String n = new Locale(code).getDisplayLanguage(Locale.ENGLISH); return n.isEmpty() ? code : n; } catch (Exception e) { return code; }
    }

    private static String codecName(String mime) {
        if (mime == null) return null;
        if (mime.contains("hevc") || mime.contains("h265")) return "HEVC";
        if (mime.contains("avc") || mime.contains("h264")) return "H.264";
        if (mime.contains("mpeg2")) return "MPEG-2";
        if (mime.contains("av01")) return "AV1";
        if (mime.contains("vp9")) return "VP9";
        return null;
    }

    /** Fetches now / next from the server's TV guide (kept for 10 minutes). */
    private void loadEpg(int idx) {
        JSONObject it = items.optJSONObject(idx);
        String url = it == null ? "" : it.optString("epg", "");
        if (url.isEmpty()) { if (!epg.containsKey(idx)) { epg.put(idx, new JSONObject[0]); refreshOsd(); } return; }
        Long at = epgAt.get(idx);
        if (at != null && System.currentTimeMillis() - at < 10 * 60 * 1000) return;
        epgAt.put(idx, System.currentTimeMillis());
        final String agent = ua;
        io.execute(() -> {
            JSONObject[] out = new JSONObject[0];
            try {
                java.net.HttpURLConnection c = Net.open(url, 10000, agent, null);
                String body = new String(Net.readAll(c.getInputStream(), 2_000_000), "UTF-8");
                c.disconnect();
                JSONArray l = new JSONObject(body).optJSONArray("epg_listings");
                if (l != null) {
                    List<JSONObject> list = new ArrayList<>();
                    for (int i = 0; i < l.length(); i++) {
                        JSONObject x = l.optJSONObject(i);
                        if (x == null) continue;
                        long st = x.optLong("start_timestamp", 0), en = x.optLong("stop_timestamp", 0);
                        if (st == 0 || en == 0) continue;
                        list.add(new JSONObject().put("title", b64(x.optString("title"))).put("start", st).put("end", en));
                    }
                    out = list.toArray(new JSONObject[0]);
                }
            } catch (Exception ignored) { out = null; }
            final JSONObject[] res = out;
            runOnUiThread(() -> {
                if (res == null) { epgAt.remove(idx); if (!epg.containsKey(idx)) epg.put(idx, new JSONObject[0]); }
                else epg.put(idx, res);
                if (osdIndex == idx) refreshOsd();
            });
        });
    }

    private static String b64(String s) {
        try { return new String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), "UTF-8").trim(); } catch (Exception e) { return s; }
    }

    /* ---------------- keys ---------------- */

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (player != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int k = event.getKeyCode();
            boolean controls = view.isControllerFullyVisible();
            if (live) {
                // like a satellite receiver: Up = next channel, Down = previous channel, always
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP) { zap(1); return true; }
                if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN) { zap(-1); return true; }
                if (k == KeyEvent.KEYCODE_INFO || k == KeyEvent.KEYCODE_GUIDE || k == KeyEvent.KEYCODE_MENU) { fillOsd(player.getCurrentMediaItemIndex()); showOsd(true); return true; }
                boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER;
                boolean lr = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
                if (!osdShown()) {
                    if (ok || lr) {
                        osdSel = lr ? 0 : -1;
                        paintButtons();
                        fillOsd(player.getCurrentMediaItemIndex());
                        showOsd(true);
                        return true;
                    }
                } else {
                    if (lr) {
                        osdSel = osdSel < 0 ? 0 : (k == KeyEvent.KEYCODE_DPAD_RIGHT ? Math.min(1, osdSel + 1) : Math.max(0, osdSel - 1));
                        paintButtons();
                        showOsd(true);
                        return true;
                    }
                    if (ok) {
                        if (osdSel < 0) osdSel = 0;
                        else if (osdSel == 0) nextAudio();
                        else nextSubs();
                        paintButtons();
                        showOsd(true);
                        return true;
                    }
                }
            }
            if (k == KeyEvent.KEYCODE_CHANNEL_UP) { player.seekToPreviousMediaItem(); return true; }
            if (k == KeyEvent.KEYCODE_CHANNEL_DOWN) { player.seekToNextMediaItem(); return true; }
            if (!controls && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) { view.showController(); return true; }
        }
        return super.dispatchKeyEvent(event);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (view != null && view.isControllerFullyVisible()) { view.hideController(); return; }
        if (live && osdSel >= 0) { osdSel = -1; paintButtons(); showOsd(true); return; }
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
        io.shutdownNow();
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}

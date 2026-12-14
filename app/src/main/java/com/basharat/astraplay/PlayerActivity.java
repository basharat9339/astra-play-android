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
                loadView.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                if (state == Player.STATE_BUFFERING) loadView.setText("Loading…");
                if (state == Player.STATE_ENDED && !live) {
                    ended = true;
                    lastPos = lastDur;
                    done();
                }
            }

            @Override public void onPlayerError(PlaybackException error) { recover(error); }

            @Override public void onTracksChanged(Tracks tracks) { if (live) refreshBadges(); }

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

    private void buildOsd(FrameLayout root) {
        osd = new LinearLayout(this);
        osd.setOrientation(LinearLayout.VERTICAL);
        osd.setPadding(dp(22), dp(18), dp(22), dp(16));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xF0181826, 0xF00B0B12});
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), 0x40FFFFFF);
        osd.setBackground(bg);
        osd.setElevation(dp(12));

        // row 1: number, name, category, clock
        LinearLayout r1 = hrow();
        osdNum = text(26, Color.WHITE, true);
        osdNum.setGravity(Gravity.CENTER);
        GradientDrawable nb = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{ACCENT, ACCENT_2});
        nb.setCornerRadius(dp(14));
        osdNum.setBackground(nb);
        osdNum.setMinWidth(dp(76));
        osdNum.setPadding(dp(12), 0, dp(12), 0);
        r1.addView(osdNum, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(60)));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setPadding(dp(16), 0, dp(12), 0);
        osdName = text(25, Color.WHITE, true);
        osdCat = text(14, 0xFFB4B4C8, false);
        osdCat.setPadding(0, dp(6), 0, 0);
        names.addView(osdName);
        names.addView(osdCat);
        r1.addView(names, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        osdClock = text(24, Color.WHITE, true);
        TextView liveTag = text(12, Color.WHITE, true);
        liveTag.setText("●  LIVE");
        liveTag.setBackground(round(0xE6EF4444, 6));
        liveTag.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout.LayoutParams ltp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ltp.topMargin = dp(6);
        ltp.gravity = Gravity.END;
        right.addView(osdClock);
        right.addView(liveTag, ltp);
        r1.addView(right);
        osd.addView(r1);

        View line = new View(this);
        line.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams lnp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lnp.topMargin = dp(14);
        lnp.bottomMargin = dp(12);
        osd.addView(line, lnp);

        // row 2: now playing with progress
        LinearLayout r2 = hrow();
        osdNowTag = tag("NOW", ACCENT);
        osdNow = text(18, Color.WHITE, true);
        osdNowTime = text(14, 0xFFD0D0DC, false);
        r2.addView(osdNowTag);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        np.leftMargin = dp(12);
        r2.addView(osdNow, np);
        r2.addView(osdNowTime);
        osd.addView(r2);

        LinearLayout track = hrow();
        track.setBackground(round(0x26FFFFFF, 3));
        osdProgFill = new LinearLayout(this);
        GradientDrawable pf = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{ACCENT, ACCENT_2});
        pf.setCornerRadius(dp(3));
        osdProgFill.setBackground(pf);
        osdProgRest = new LinearLayout(this);
        track.addView(osdProgFill, new LinearLayout.LayoutParams(0, dp(5), 0f));
        track.addView(osdProgRest, new LinearLayout.LayoutParams(0, dp(5), 1f));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        tp.topMargin = dp(10);
        tp.bottomMargin = dp(12);
        osd.addView(track, tp);

        // row 3: next
        LinearLayout r3 = hrow();
        r3.addView(tag("NEXT", 0xFF3F3F55));
        osdNext = text(16, 0xFFD0D0DC, false);
        osdNextTime = text(14, 0xFF9A9AB0, false);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        xp.leftMargin = dp(12);
        r3.addView(osdNext, xp);
        r3.addView(osdNextTime);
        osd.addView(r3);

        // row 4: picture / audio / subtitle details + remote hint
        LinearLayout r4 = hrow();
        osdBadges = hrow();
        r4.addView(osdBadges, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hint = text(13, 0xFF9A9AB0, false);
        hint.setText("▲ ▼  Channels     OK  Audio & subtitles");
        r4.addView(hint);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(14);
        osd.addView(r4, bp);

        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        op.leftMargin = dp(40);
        op.rightMargin = dp(40);
        op.bottomMargin = dp(28);
        osd.setVisibility(View.GONE);
        osd.setAlpha(0f);
        root.addView(osd, op);
    }

    private TextView tag(String s, int color) {
        TextView t = text(11, Color.WHITE, true);
        t.setText(s);
        t.setLetterSpacing(0.08f);
        t.setBackground(round(color, 6));
        t.setPadding(dp(8), dp(4), dp(8), dp(4));
        return t;
    }

    private TextView chip(String s, int color) {
        TextView t = text(13, Color.WHITE, true);
        t.setText(s);
        t.setBackground(round(color, 7));
        t.setPadding(dp(9), dp(5), dp(9), dp(5));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(8);
        t.setLayoutParams(p);
        return t;
    }

    /** Changes channel like a receiver: the info bar follows every press at once, the picture tunes when you stop pressing. */
    private void zap(int dir) {
        int n = items.length();
        if (n < 2) return;
        int from = pendingZap >= 0 ? pendingZap : player.getCurrentMediaItemIndex();
        pendingZap = ((from + dir) % n + n) % n;
        fillOsd(pendingZap);
        showOsd(true);
        handler.removeCallbacks(doZap);
        handler.postDelayed(doZap, 350);
    }

    private void showOsd(boolean on) {
        if (osd == null) return;
        handler.removeCallbacks(hideOsd);
        osd.animate().cancel();
        if (on) {
            if (osd.getVisibility() != View.VISIBLE) {
                osd.setVisibility(View.VISIBLE);
                osd.setAlpha(0f);
                osd.setTranslationY(dp(24));
            }
            osd.animate().alpha(1f).translationY(0).setDuration(220).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            handler.postDelayed(hideOsd, 6000);
        } else if (osd.getVisibility() == View.VISIBLE) {
            osd.animate().alpha(0f).translationY(dp(24)).setDuration(260).withEndAction(() -> osd.setVisibility(View.GONE)).start();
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
        osdCat.setText((cat.isEmpty() ? "Live TV" : cat) + "   ·   " + (idx + 1) + " of " + items.length());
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
        if (cur != null) {
            osdNow.setText(cur.optString("title"));
            osdNowTime.setText(clock(cur.optLong("start")) + " – " + clock(cur.optLong("end")) + "   " + Math.max(0, (cur.optLong("end") - now) / 60) + " min left");
            float f = Math.max(0f, Math.min(1f, (now - cur.optLong("start")) / (float) Math.max(1, cur.optLong("end") - cur.optLong("start"))));
            ((LinearLayout.LayoutParams) osdProgFill.getLayoutParams()).weight = f;
            ((LinearLayout.LayoutParams) osdProgRest.getLayoutParams()).weight = 1f - f;
            osdProgFill.requestLayout();
        } else {
            osdNow.setText(e == null ? "Loading programme guide…" : "No programme information");
            osdNowTime.setText("");
            ((LinearLayout.LayoutParams) osdProgFill.getLayoutParams()).weight = 0f;
            ((LinearLayout.LayoutParams) osdProgRest.getLayoutParams()).weight = 1f;
            osdProgFill.requestLayout();
        }
        osdNext.setText(nxt != null ? nxt.optString("title") : "—");
        osdNextTime.setText(nxt != null ? clock(nxt.optLong("start")) + " – " + clock(nxt.optLong("end")) : "");
    }

    private static String clock(long sec) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(sec * 1000));
    }

    /** Picture quality, audio languages and subtitles of the channel that is playing. */
    private void refreshBadges() {
        if (osdBadges == null || player == null) return;
        osdBadges.removeAllViews();
        if (pendingZap >= 0 || osdIndex != player.getCurrentMediaItemIndex() || player.getPlaybackState() == Player.STATE_BUFFERING && player.getVideoFormat() == null) {
            osdBadges.addView(chip("Tuning…", 0x553F3F55));
            return;
        }
        Format v = player.getVideoFormat();
        if (v != null && v.height > 0) {
            int h = v.height;
            String q = h >= 2000 ? "4K UHD" : h >= 1000 ? "FHD" : h >= 700 ? "HD" : "SD";
            osdBadges.addView(chip(q, h >= 700 ? 0xFF2563EB : 0xFF52525B));
            String d = v.width + "×" + v.height;
            if (v.frameRate > 0) d += "  " + Math.round(v.frameRate) + " fps";
            osdBadges.addView(chip(d, 0x553F3F55));
            String codec = codecName(v.sampleMimeType);
            if (codec != null) osdBadges.addView(chip(codec, 0x553F3F55));
        }
        Set<String> audio = new LinkedHashSet<>(), subs = new LinkedHashSet<>();
        int audioCount = 0;
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                if (g.getType() == C.TRACK_TYPE_AUDIO) { audioCount++; audio.add(langName(f.language, "Audio " + audioCount)); }
                else if (g.getType() == C.TRACK_TYPE_TEXT) subs.add(langName(f.language, "Subtitles"));
            }
        }
        if (!audio.isEmpty()) osdBadges.addView(chip("♪  " + join(audio), 0xFF0E7490));
        osdBadges.addView(chip(subs.isEmpty() ? "CC  No subtitles" : "CC  " + join(subs), subs.isEmpty() ? 0x553F3F55 : 0xFF7C3AED));
    }

    private static String join(Set<String> s) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (String x : s) { if (n == 3) { b.append(" +").append(s.size() - 3); break; } if (n++ > 0) b.append(", "); b.append(x); }
        return b.toString();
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
                if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP) { if (controls) view.hideController(); zap(1); return true; }
                if (k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN) { if (controls) view.hideController(); zap(-1); return true; }
                if (k == KeyEvent.KEYCODE_INFO || k == KeyEvent.KEYCODE_GUIDE || k == KeyEvent.KEYCODE_MENU) { fillOsd(player.getCurrentMediaItemIndex()); showOsd(true); return true; }
                if (!controls && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) {
                    // first OK: channel info; OK again: options (audio language, subtitles)
                    if (osd.getVisibility() == View.VISIBLE && osd.getAlpha() > 0.5f) { showOsd(false); view.showController(); }
                    else { fillOsd(player.getCurrentMediaItemIndex()); showOsd(true); }
                    return true;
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

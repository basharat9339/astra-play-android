package com.basharat.astraplay;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.UiModeManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

/**
 * Astra Play for Android phones and Android TV.
 * Developed by Basharat Ahmad Hassan.
 */
public class MainActivity extends Activity {
    private WebView web;
    private FrameLayout root;
    private View customView;
    private WebChromeClient.CustomViewCallback customCallback;
    private Server server;
    private boolean tv;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setBackgroundDrawableResource(android.R.color.black);
        if (Build.VERSION.SDK_INT >= 21) {
            w.setStatusBarColor(Color.rgb(7, 7, 11));
            w.setNavigationBarColor(Color.rgb(10, 10, 16));
        }
        tv = true; // Astra Play TV: built for Android TV boxes (Mi TV Box S Gen 3)
        server = new Server(this);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(7, 7, 11));
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(7, 7, 11));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        // MAIN TV FIX: by default the WebView jumps to the first item on the page ("All channels")
        // every time it gets focus back (after the player closes). Keep the cursor where it was.
        s.setNeedInitialFocus(false);
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " AstraPlay/" + versionName());

        web.addJavascriptInterface(new Native(), "AstraNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (Server.HOST.equals(u.getHost())) return server.handle(request);
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (Server.HOST.equals(u.getHost())) return false;
                openExternal(u.toString());
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) { callback.onCustomViewHidden(); return; }
                customView = view;
                customCallback = callback;
                root.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                web.setVisibility(View.GONE);
                immersive(true);
                if (!tv) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            }

            @Override
            public void onHideCustomView() { leaveFullscreen(); }

            @Override
            public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888); // no grey play icon over videos
            }
        });

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(Server.ORIGIN);
    }

    private boolean detectTv() {
        try {
            UiModeManager ui = (UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
            if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) return true;
        } catch (Exception ignored) { }
        PackageManager pm = getPackageManager();
        return pm.hasSystemFeature("android.software.leanback") || !pm.hasSystemFeature("android.hardware.touchscreen");
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "1.0"; }
    }

    private void leaveFullscreen() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        web.setVisibility(View.VISIBLE);
        immersive(false);
        if (customCallback != null) customCallback.onCustomViewHidden();
        customCallback = null;
        if (!tv) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        web.requestFocus();
    }

    @SuppressWarnings("deprecation")
    private void immersive(boolean on) {
        View d = getWindow().getDecorView();
        if (on) {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        } else {
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    private void openExternal(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException ignored) { }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (customView != null) { leaveFullscreen(); return; }
        web.evaluateJavascript("(window.astraBack && window.astraBack()) ? 1 : 0", value -> {
            if (!"1".equals(value)) MainActivity.super.onBackPressed();
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // TV remotes: make sure the page gets the D-pad even when nothing is focused yet
        if (event.getAction() == KeyEvent.ACTION_DOWN && customView == null && !web.hasFocus()) { web.requestFocus(); restoreCursor(); }
        return super.dispatchKeyEvent(event);
    }

    private static final int PLAY_REQUEST = 77;

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PLAY_REQUEST) return;
        String r = data != null ? data.getStringExtra(PlayerActivity.EXTRA_RESULT) : null;
        if (r == null) r = "{}";
        web.evaluateJavascript("window.astraNativeDone && window.astraNativeDone(" + Net.q(r) + ")", null);
        if (!web.hasFocus()) web.requestFocus();
        restoreCursor();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
        web.pauseTimers(); // menus fully asleep while a video plays: all processing power goes to the video
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.resumeTimers();
        web.onResume();
        if (!web.hasFocus()) web.requestFocus();
        restoreCursor();
    }

    /** Puts the remote's cursor back on the channel / item the user was on. */
    private void restoreCursor() {
        web.postDelayed(() -> web.evaluateJavascript("window.astraResume && window.astraResume()", null), 60);
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            root.removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }

    /** Methods the app's JavaScript can call (window.AstraNative). */
    private final class Native {
        @JavascriptInterface public boolean isTv() { return tv; }

        @JavascriptInterface public void cacheSet(String key, String json) { server.cacheSet(key, json); }

        @JavascriptInterface public void cacheClear() { server.cacheClear(); }

        @JavascriptInterface public void profilesSave(String json) { server.profilesSave(json); }

        @JavascriptInterface public void openUrl(String url) { runOnUiThread(() -> openExternal(url)); }

        @JavascriptInterface public boolean openInPlayer(String url) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(Uri.parse(url), "video/*");
                try {
                    startActivity(Intent.createChooser(i, "Open with"));
                } catch (ActivityNotFoundException ignored) { }
            });
            return true;
        }

        /** Opens the native ExoPlayer for live TV, movies and series. */
        @SuppressWarnings("deprecation")
        @JavascriptInterface public void nativePlay(String json) {
            runOnUiThread(() -> {
                // live TV: Android engine (ExoPlayer); movies and series: VLC engine. Either can be switched in Settings.
                boolean vlc = true;
                try {
                    org.json.JSONObject p = new org.json.JSONObject(json);
                    if ("live".equals(p.optString("mode"))) vlc = "vlc".equals(p.optString("liveEngine", "exo"));
                    else vlc = !"exo".equals(p.optString("engine"));
                } catch (Exception ignored) { }
                Intent i = new Intent(MainActivity.this, vlc ? VlcPlayerActivity.class : PlayerActivity.class);
                i.putExtra(PlayerActivity.EXTRA_PAYLOAD, json);
                startActivityForResult(i, PLAY_REQUEST);
            });
        }

        /** TV: opens the on-screen keyboard for the text box the remote is on (only after OK is pressed). */
        @JavascriptInterface public void showKeyboard() {
            runOnUiThread(() -> web.postDelayed(() -> {
                if (!web.hasFocus()) web.requestFocus();
                android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(web, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }, 80));
        }

        @JavascriptInterface public void keepScreenOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface public void setLandscape(boolean on) {
            if (tv) return;
            runOnUiThread(() -> {
                setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                immersive(on);
            });
        }
    }
}

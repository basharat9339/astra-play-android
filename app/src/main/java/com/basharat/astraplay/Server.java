package com.basharat.astraplay;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Answers the app's requests to https://appassets.androidplatform.net/ inside the app:
 * the interface files, the IPTV API, video streams (HLS playlists rewritten), and resized pictures.
 */
public final class Server {
    public static final String HOST = "appassets.androidplatform.net";
    public static final String ORIGIN = "https://" + HOST + "/";

    private final Context ctx;
    private final AssetManager assets;
    private final File cacheDir, imgDir, filesDir, vendorDir;
    private final SharedPreferences prefs;
    private final Semaphore imgSlots = new Semaphore(6);
    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]+)\"");
    private static final Pattern TMDB = Pattern.compile("(image\\.tmdb\\.org/t/p/)(original|w\\d+)(/)");

    public Server(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.assets = ctx.getAssets();
        this.cacheDir = new File(ctx.getCacheDir(), "library");
        this.imgDir = new File(ctx.getCacheDir(), "images");
        this.filesDir = ctx.getFilesDir();
        this.vendorDir = new File(ctx.getFilesDir(), "vendor");
        cacheDir.mkdirs();
        imgDir.mkdirs();
        vendorDir.mkdirs();
        prefs = ctx.getSharedPreferences("astra", Context.MODE_PRIVATE);
        System.setProperty("http.keepAlive", "true");
        System.setProperty("http.maxConnections", "16");
        String ua = prefs.getString("ua", "");
        Net.userAgent = ua.isEmpty() ? Net.DEFAULT_UA : ua;
    }

    /* ------------------------------------------------------------------ */

    public WebResourceResponse handle(WebResourceRequest req) {
        Uri u = req.getUrl();
        String path = u.getPath() == null ? "/" : u.getPath();
        try {
            switch (path) {
                case "/api/json": return apiJson(u);
                case "/proxy": return proxy(u, req.getRequestHeaders());
                case "/img": return image(u);
                case "/api/cache": return fileOrNull(new File(cacheDir, safe(u.getQueryParameter("key")) + ".json"), "null");
                case "/api/cache/clear": cacheClear(); return json("{\"ok\":true}");
                case "/api/profiles": return fileOrNull(new File(filesDir, "profiles.json"), "[]");
                case "/api/ua": setUserAgent(u.getQueryParameter("ua")); return json("{\"ok\":true}");
                case "/api/info": return json("{\"version\":" + Net.q(version()) + ",\"platform\":\"android\",\"mode\":\"android\"}");
                case "/api/shortcut": return json("{\"supported\":false}");
                case "/api/ping":
                case "/api/bye":
                    return json("{}");
                default:
                    if (path.startsWith("/vendor/")) return vendor(path.substring(8));
                    return asset(path);
            }
        } catch (Exception e) {
            return text(500, "Internal error: " + e.getMessage());
        }
    }

    /* ------------------------------------------------------------------ */

    private WebResourceResponse asset(String path) {
        if (path.equals("/") || path.isEmpty()) path = "/index.html";
        if (path.contains("..")) return text(404, "Not found");
        try {
            InputStream in = assets.open("web" + path);
            Map<String, String> h = new HashMap<>();
            h.put("Cache-Control", "no-cache");
            return new WebResourceResponse(mime(path), mime(path).startsWith("text/") || path.endsWith(".js") ? "utf-8" : null, 200, "OK", h, in);
        } catch (IOException e) {
            return text(404, "Not found");
        }
    }

    private static String mime(String p) {
        String l = p.toLowerCase(Locale.ROOT);
        if (l.endsWith(".html")) return "text/html";
        if (l.endsWith(".css")) return "text/css";
        if (l.endsWith(".js")) return "application/javascript";
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".svg")) return "image/svg+xml";
        if (l.endsWith(".json")) return "application/json";
        if (l.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    private static String safe(String key) {
        if (key == null) return "_";
        String s = key.replaceAll("[^a-zA-Z0-9_\\-]", "_");
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    /* ---------------- API: JSON ---------------- */

    private WebResourceResponse apiJson(Uri u) {
        String target = u.getQueryParameter("url");
        if (target == null || !(target.startsWith("http://") || target.startsWith("https://"))) return json("{\"ok\":false,\"error\":\"Invalid server URL\"}");
        int timeout = 45000;
        try { String t = u.getQueryParameter("t"); if (t != null) timeout = Math.max(5000, Integer.parseInt(t)); } catch (NumberFormatException ignored) { }
        String ua = u.getQueryParameter("ua");
        String slim = u.getQueryParameter("slim");
        HttpURLConnection c = null;
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Accept", "application/json,*/*");
            c = Net.open(target, timeout, ua, h);
            int code = c.getResponseCode();
            if (code >= 400) return json("{\"ok\":false,\"error\":" + Net.q("Server answered HTTP " + code) + "}");
            InputStream in = new BufferedInputStream(c.getInputStream(), 65536);
            Set<String> keep = slim == null ? null : Slim.FIELDS.get(slim);
            if (keep != null) {
                ByteArrayOutputStream bout = new ByteArrayOutputStream(1 << 20);
                Writer w = new OutputStreamWriter(bout, StandardCharsets.UTF_8);
                w.write("{\"ok\":true,\"data\":");
                boolean ok = Slim.run(new InputStreamReader(in, StandardCharsets.UTF_8), w, keep);
                if (!ok) w.write("[]");
                w.write("}");
                w.flush();
                return jsonBytes(bout.toByteArray());
            }
            byte[] body = Net.readAll(in, 200 << 20);
            int s = 0;
            while (s < body.length && (body[s] == ' ' || body[s] == '\n' || body[s] == '\r' || body[s] == '\t' || (body[s] & 0xFF) == 0xEF || (body[s] & 0xFF) == 0xBB || (body[s] & 0xFF) == 0xBF)) s++;
            if (s >= body.length || (body[s] != '{' && body[s] != '[')) {
                return json("{\"ok\":false,\"error\":\"The server did not return valid data. Check the server URL.\"}");
            }
            ByteArrayOutputStream bout = new ByteArrayOutputStream(body.length + 32);
            bout.write("{\"ok\":true,\"data\":".getBytes(StandardCharsets.UTF_8));
            bout.write(body, s, body.length - s);
            bout.write('}');
            return jsonBytes(bout.toByteArray());
        } catch (Exception e) {
            return json("{\"ok\":false,\"error\":" + Net.q(Net.friendly(e)) + "}");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /* ---------------- Stream proxy ---------------- */

    private WebResourceResponse proxy(Uri u, Map<String, String> reqHeaders) throws IOException {
        String target = u.getQueryParameter("url");
        if (target == null || !(target.startsWith("http://") || target.startsWith("https://"))) return text(400, "bad url");
        Map<String, String> h = new HashMap<>();
        String range = header(reqHeaders, "Range");
        if (range != null) h.put("Range", range);
        final HttpURLConnection c;
        try {
            c = Net.open(target, 30000, null, h);
        } catch (Exception e) {
            return text(502, Net.friendly(e));
        }
        int code = c.getResponseCode();
        String ct = c.getContentType() == null ? "" : c.getContentType().toLowerCase(Locale.ROOT);
        URL finalUrl = c.getURL();
        InputStream raw;
        try {
            raw = code >= 400 ? c.getErrorStream() : c.getInputStream();
        } catch (IOException e) {
            raw = null;
        }
        if (raw == null) raw = new ByteArrayInputStream(new byte[0]);
        BufferedInputStream in = new BufferedInputStream(raw, 65536);

        boolean playlist = ct.contains("mpegurl") || finalUrl.getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8");
        if (!playlist && code < 300) {
            in.mark(16);
            byte[] head = new byte[7];
            int n = in.read(head);
            in.reset();
            if (n == 7 && new String(head, StandardCharsets.US_ASCII).equals("#EXTM3U")) playlist = true;
        }
        Map<String, String> out = new HashMap<>();
        out.put("Access-Control-Allow-Origin", "*");
        out.put("Cache-Control", "no-cache");
        if (playlist && code < 300) {
            String body = new String(Net.readAll(in, 20 << 20), StandardCharsets.UTF_8);
            in.close(); // keeps the connection alive for the next request
            byte[] rewritten = rewrite(body, finalUrl).getBytes(StandardCharsets.UTF_8);
            return new WebResourceResponse("application/vnd.apple.mpegurl", "utf-8", 200, "OK", out, new ByteArrayInputStream(rewritten));
        }
        for (String k : new String[]{"Content-Length", "Content-Range", "Accept-Ranges", "Last-Modified"}) {
            String v = c.getHeaderField(k);
            if (v != null) out.put(k, v);
        }
        String m = ct.isEmpty() ? guessMime(finalUrl.getPath()) : ct.split(";")[0].trim();
        if (code >= 300 && code < 400) code = 502;
        // closing the stream (not disconnecting) lets the next video piece reuse the same connection
        long start = rangeStart(range);
        InputStream stream = code == 206 && start > 0
                ? new JumpStream(in, start, parseLen(c.getHeaderField("Content-Length")))
                : new FilterInputStream(in) { };
        return new WebResourceResponse(m, null, code, reason(code), out, stream);
    }

    private static long rangeStart(String range) {
        if (range == null) return 0;
        try {
            String r = range.trim().toLowerCase(Locale.ROOT);
            if (!r.startsWith("bytes=")) return 0;
            String a = r.substring(6).split("-")[0].trim();
            return a.isEmpty() ? 0 : Long.parseLong(a);
        } catch (Exception e) { return 0; }
    }

    private static long parseLen(String v) {
        try { return v == null ? -1 : Long.parseLong(v.trim()); } catch (Exception e) { return -1; }
    }

    /**
     * Jumping in a movie: the server already sends the movie from the jump point, but Android's WebView
     * also skips forward by the same amount on the stream it gets from the app (it expects the whole file).
     * That double skip lands in the wrong place and ends in "network error". This stream recognises
     * the WebView's skip of exactly the jump point and ignores it; any other skip is done for real.
     */
    static final class JumpStream extends FilterInputStream {
        private final long start;
        private long remaining;
        private boolean touched;

        JumpStream(InputStream in, long start, long length) {
            super(in);
            this.start = start;
            this.remaining = length;
        }

        @Override public long skip(long n) throws IOException {
            if (!touched && n == start) { touched = true; return n; } // the WebView's extra skip: already there
            touched = true;
            long done = 0;
            byte[] buf = new byte[65536];
            while (done < n) {
                int r = super.read(buf, 0, (int) Math.min(buf.length, n - done));
                if (r < 0) break;
                done += r;
            }
            if (remaining > 0) remaining = Math.max(0, remaining - done);
            return done;
        }

        @Override public int available() throws IOException {
            if (remaining < 0) return super.available();
            long a = touched ? remaining : start + remaining; // before the skip, the WebView counts from the file start
            return (int) Math.min(Integer.MAX_VALUE, a);
        }

        @Override public int read() throws IOException {
            touched = true;
            int b = super.read();
            if (b >= 0 && remaining > 0) remaining--;
            return b;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            touched = true;
            int r = super.read(b, off, len);
            if (r > 0 && remaining > 0) remaining = Math.max(0, remaining - r);
            return r;
        }
    }

    private static String guessMime(String p) {
        String l = p.toLowerCase(Locale.ROOT);
        if (l.endsWith(".ts")) return "video/mp2t";
        if (l.endsWith(".mp4") || l.endsWith(".m4v")) return "video/mp4";
        if (l.endsWith(".mkv")) return "video/x-matroska";
        if (l.endsWith(".webm")) return "video/webm";
        if (l.endsWith(".aac")) return "audio/aac";
        return "application/octet-stream";
    }

    public static String rewrite(String body, URL base) {
        StringBuilder b = new StringBuilder(body.length() + 1024);
        for (String line : body.replace("\r\n", "\n").split("\n", -1)) {
            String t = line.trim();
            if (t.isEmpty()) { b.append('\n'); continue; }
            if (t.startsWith("#")) {
                if (t.contains("URI=\"")) {
                    Matcher mm = URI_ATTR.matcher(t);
                    StringBuffer sb = new StringBuffer();
                    while (mm.find()) mm.appendReplacement(sb, Matcher.quoteReplacement("URI=\"" + proxify(base, mm.group(1)) + "\""));
                    mm.appendTail(sb);
                    t = sb.toString();
                }
                b.append(t).append('\n');
            } else {
                b.append(proxify(base, t)).append('\n');
            }
        }
        return b.toString();
    }

    private static String proxify(URL base, String ref) {
        try {
            return "/proxy?url=" + Uri.encode(new URL(base, ref.trim()).toString());
        } catch (Exception e) {
            return ref;
        }
    }

    /* ---------------- Pictures ---------------- */

    private WebResourceResponse image(Uri u) throws Exception {
        String src = u.getQueryParameter("u");
        if (src == null || !(src.startsWith("http://") || src.startsWith("https://"))) return text(404, "no image");
        int w = 400;
        try { w = Math.max(40, Math.min(2000, Integer.parseInt(u.getQueryParameter("w")))); } catch (Exception ignored) { }
        String key = sha1(src + "|" + w);
        File f = new File(imgDir, key);
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "public, max-age=2592000, immutable");
        h.put("Access-Control-Allow-Origin", "*");
        if (f.exists() && f.length() > 0) return new WebResourceResponse(sniff(f), null, 200, "OK", h, new FileInputStream(f));

        imgSlots.acquire();
        try {
            if (f.exists() && f.length() > 0) return new WebResourceResponse(sniff(f), null, 200, "OK", h, new FileInputStream(f));
            String fetchUrl = src;
            Matcher m = TMDB.matcher(src);
            if (m.find()) {
                String size = w > 1000 ? "w1280" : w > 500 ? "w780" : w > 200 ? "w342" : "w185";
                fetchUrl = m.replaceFirst("$1" + size + "$3");
            }
            HttpURLConnection c = Net.open(fetchUrl, 25000, null, null);
            if (c.getResponseCode() >= 400) { c.disconnect(); return text(404, "no image"); }
            byte[] raw = Net.readAll(c.getInputStream(), 20 << 20);
            c.disconnect();
            byte[] outBytes = raw;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (o.outWidth > 0 && o.outWidth > w) {
                int sample = 1;
                while (o.outWidth / (sample * 2) >= w) sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, o2);
                if (bmp != null) {
                    int hgt = Math.max(1, bmp.getHeight() * w / bmp.getWidth());
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, w, hgt, true);
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    boolean alpha = scaled.hasAlpha() && !"image/jpeg".equals(o.outMimeType);
                    scaled.compress(alpha ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 82, bo);
                    if (bo.size() > 0 && bo.size() < raw.length) outBytes = bo.toByteArray();
                    if (scaled != bmp) scaled.recycle();
                    bmp.recycle();
                }
            }
            try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(outBytes); } catch (IOException ignored) { }
            return new WebResourceResponse(sniff(outBytes), null, 200, "OK", h, new ByteArrayInputStream(outBytes));
        } finally {
            imgSlots.release();
        }
    }

    private static String sniff(File f) {
        byte[] b = new byte[16];
        try (FileInputStream in = new FileInputStream(f)) { int n = in.read(b); if (n < 4) return "image/jpeg"; } catch (IOException e) { return "image/jpeg"; }
        return sniff(b);
    }

    private static String sniff(byte[] b) {
        if (b.length > 3 && (b[0] & 0xFF) == 0x89 && b[1] == 'P') return "image/png";
        if (b.length > 3 && b[0] == 'G' && b[1] == 'I') return "image/gif";
        if (b.length > 11 && b[8] == 'W' && b[9] == 'E') return "image/webp";
        if (b.length > 4 && (b[0] == '<' || (b.length > 5 && new String(b, 0, Math.min(b.length, 200), StandardCharsets.UTF_8).contains("<svg")))) return "image/svg+xml";
        return "image/jpeg";
    }

    /* ---------------- Video engines ---------------- */

    private static final Map<String, String[]> VENDOR = new HashMap<>();
    static {
        VENDOR.put("hls.min.js", new String[]{"https://cdn.jsdelivr.net/npm/hls.js@1.5.17/dist/hls.min.js", "https://unpkg.com/hls.js@1.5.17/dist/hls.min.js", "https://cdnjs.cloudflare.com/ajax/libs/hls.js/1.5.17/hls.min.js"});
        VENDOR.put("mpegts.js", new String[]{"https://cdn.jsdelivr.net/npm/mpegts.js@1.7.3/dist/mpegts.js", "https://unpkg.com/mpegts.js@1.7.3/dist/mpegts.js"});
    }

    private synchronized WebResourceResponse vendor(String name) {
        String[] srcs = VENDOR.get(name);
        if (srcs == null) return text(404, "Not found");
        try {
            InputStream in = assets.open("web/vendor/" + name); // bundled at build time
            return new WebResourceResponse("application/javascript", "utf-8", in);
        } catch (IOException ignored) { }
        File f = new File(vendorDir, name);
        if (f.exists() && f.length() > 1000) {
            try { return new WebResourceResponse("application/javascript", "utf-8", new FileInputStream(f)); } catch (IOException ignored) { }
        }
        for (String s : srcs) {
            try {
                HttpURLConnection c = Net.open(s, 20000, null, null);
                if (c.getResponseCode() != 200) { c.disconnect(); continue; }
                byte[] b = Net.readAll(c.getInputStream(), 5 << 20);
                c.disconnect();
                if (b.length > 1000) {
                    try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(b); }
                    return new WebResourceResponse("application/javascript", "utf-8", new ByteArrayInputStream(b));
                }
            } catch (Exception ignored) { }
        }
        return text(503, "video engine unavailable");
    }

    /* ---------------- storage (writes come through MainActivity's JavaScript bridge) ---------------- */

    public void cacheSet(String key, String json) { write(new File(cacheDir, safe(key) + ".json"), json); }

    public void cacheClear() {
        File[] files = cacheDir.listFiles();
        if (files != null) for (File f : files) f.delete();
    }

    public void profilesSave(String json) { write(new File(filesDir, "profiles.json"), json); }

    public void setUserAgent(String ua) {
        ua = ua == null ? "" : ua.trim();
        Net.userAgent = ua.isEmpty() ? Net.DEFAULT_UA : ua;
        prefs.edit().putString("ua", ua).apply();
    }

    private static void write(File f, String s) {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) { return; }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
    }

    private String version() {
        try { return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName; } catch (Exception e) { return "1.0"; }
    }

    /* ---------------- responses ---------------- */

    private static String header(Map<String, String> h, String name) {
        if (h == null) return null;
        for (Map.Entry<String, String> e : h.entrySet()) if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        return null;
    }

    private WebResourceResponse fileOrNull(File f, String fallback) {
        if (!f.exists()) return json(fallback);
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Cache-Control", "no-store");
            return new WebResourceResponse("application/json", "utf-8", 200, "OK", h, new FileInputStream(f));
        } catch (IOException e) {
            return json(fallback);
        }
    }

    private static WebResourceResponse json(String s) { return jsonBytes(s.getBytes(StandardCharsets.UTF_8)); }

    private static WebResourceResponse jsonBytes(byte[] b) {
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store");
        return new WebResourceResponse("application/json", "utf-8", 200, "OK", h, new ByteArrayInputStream(b));
    }

    private static WebResourceResponse text(int code, String msg) {
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        return new WebResourceResponse("text/plain", "utf-8", code, reason(code), h, new ByteArrayInputStream(msg.getBytes(StandardCharsets.UTF_8)));
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 416: return "Range Not Satisfiable";
            case 500: return "Internal Server Error";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            default: return "Status " + code;
        }
    }

    private static String sha1(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format("%02x", x));
        return b.toString();
    }
}

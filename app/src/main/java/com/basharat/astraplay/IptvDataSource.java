package com.basharat.astraplay;

import android.net.Uri;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads movies and episodes exactly the way the Windows app does:
 * every request (also the first) asks for a byte range, uses the same headers, follows redirects
 * (http/https, self-signed certificates), and when you jump the old connection is cut at once,
 * so the server never sees two connections at the same time.
 */
@OptIn(markerClass = UnstableApi.class)
public final class IptvDataSource extends BaseDataSource {

    /** Same identity as the Windows app (servers that work there will work here). */
    public static final String WINDOWS_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) AstraPlay/1.0 Chrome/130 Safari/537.36";

    /** Set when the server answered a jump by sending the file from the start (it ignores ranges). */
    public static volatile boolean rangeIgnored;

    public static final class Factory implements DataSource.Factory {
        private final String ua;
        public Factory(String ua) { this.ua = ua == null || ua.isEmpty() ? WINDOWS_UA : ua; }
        @Override public DataSource createDataSource() { return new IptvDataSource(ua); }
    }

    private final String ua;
    private HttpURLConnection conn;
    private InputStream in;
    private Uri uri;
    private long bytesRemaining;
    private boolean opened;

    private IptvDataSource(String ua) {
        super(/* isNetwork= */ true);
        this.ua = ua;
    }

    @Override
    public long open(DataSpec spec) throws IOException {
        uri = spec.uri;
        transferInitializing(spec);
        long pos = spec.position;
        Map<String, String> h = new HashMap<>();
        h.put("Connection", "keep-alive");
        h.put("Range", "bytes=" + pos + "-" + (spec.length != C.LENGTH_UNSET ? String.valueOf(pos + spec.length - 1) : ""));
        try {
            conn = Net.open(spec.uri.toString(), 30000, ua, h);
            int code = conn.getResponseCode();
            if (code == 416) { // asked past the end
                closeQuietly();
                bytesRemaining = 0;
                opened = true;
                transferStarted(spec);
                return 0;
            }
            if (code < 200 || code > 299) {
                closeQuietly();
                throw new IOException("HTTP " + code);
            }
            uri = Uri.parse(conn.getURL().toString());
            in = conn.getInputStream();
            long len = parseLong(conn.getHeaderField("Content-Length"));
            if (code == 206) {
                rangeIgnored = false;
                long total = len;
                String cr = conn.getHeaderField("Content-Range"); // bytes a-b/total
                if (cr != null) {
                    int dash = cr.indexOf('-'), slash = cr.indexOf('/');
                    int sp = cr.indexOf(' ');
                    if (dash > 0 && slash > dash) {
                        long a = parseLong(cr.substring(sp + 1, dash).trim());
                        long b = parseLong(cr.substring(dash + 1, slash).trim());
                        if (a >= 0 && b >= a) total = b - a + 1;
                    }
                }
                bytesRemaining = total >= 0 ? total : C.LENGTH_UNSET;
            } else {
                // 200: the whole file from the beginning
                if (pos > 0) {
                    rangeIgnored = true;
                    skipFully(pos);
                }
                bytesRemaining = len >= 0 ? Math.max(0, len - pos) : C.LENGTH_UNSET;
            }
            if (spec.length != C.LENGTH_UNSET) {
                bytesRemaining = bytesRemaining == C.LENGTH_UNSET ? spec.length : Math.min(bytesRemaining, spec.length);
            }
        } catch (IOException e) {
            closeQuietly();
            throw e;
        }
        opened = true;
        transferStarted(spec);
        return bytesRemaining;
    }

    private void skipFully(long n) throws IOException {
        byte[] buf = new byte[64 * 1024];
        while (n > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, n));
            if (r < 0) throw new EOFException();
            n -= r;
            bytesTransferred(r);
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (bytesRemaining == 0 || in == null) return C.RESULT_END_OF_INPUT;
        int want = bytesRemaining == C.LENGTH_UNSET ? length : (int) Math.min(length, bytesRemaining);
        int r = in.read(buffer, offset, want);
        if (r < 0) {
            if (bytesRemaining != C.LENGTH_UNSET && bytesRemaining > 0) throw new EOFException("Connection closed early");
            return C.RESULT_END_OF_INPUT;
        }
        if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= r;
        bytesTransferred(r);
        return r;
    }

    @Override
    public Uri getUri() { return uri; }

    @Override
    public void close() {
        closeQuietly();
        if (opened) {
            opened = false;
            transferEnded();
        }
    }

    /** Cuts the connection straight away (no waiting to reuse it), like the Windows app does. */
    private void closeQuietly() {
        HttpURLConnection c = conn;
        conn = null;
        InputStream s = in;
        in = null;
        if (c != null) try { c.disconnect(); } catch (Exception ignored) { }
        if (s != null) try { s.close(); } catch (Exception ignored) { }
    }

    private static long parseLong(String s) {
        if (s == null) return -1;
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return -1; }
    }
}

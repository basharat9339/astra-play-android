package com.basharat.astraplay;

import android.net.Uri;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Wraps the HTTP reader so that seeking in a movie works like a desktop browser:
 * IPTV servers usually send a movie on to a second address (a redirect, often with a one-time token).
 * The first request remembers that final address, and every later jump in the same movie asks it directly
 * instead of knocking on the main server again (which many servers treat as a second connection and hold back).
 * If the remembered address stops working, it quietly falls back to the original one.
 */
@OptIn(markerClass = UnstableApi.class)
public final class SmartHttp implements DataSource {

    /** original address -> final address, shared by all readers of this playback session */
    static final Map<String, String> REDIRECTS = new ConcurrentHashMap<>();

    public static void forget(String original) { if (original != null) REDIRECTS.remove(original); }

    public static void clear() { REDIRECTS.clear(); }

    public static final class Factory implements DataSource.Factory {
        private final DataSource.Factory inner;
        private final boolean reuse;

        public Factory(DataSource.Factory inner, boolean reuse) {
            this.inner = inner;
            this.reuse = reuse;
        }

        @Override
        public DataSource createDataSource() { return new SmartHttp(inner.createDataSource(), reuse); }
    }

    private final DataSource inner;
    private final boolean reuse;

    private SmartHttp(DataSource inner, boolean reuse) {
        this.inner = inner;
        this.reuse = reuse;
    }

    @Override
    public void addTransferListener(TransferListener listener) { inner.addTransferListener(listener); }

    @Override
    public long open(DataSpec spec) throws IOException {
        String original = spec.uri.toString();
        if (reuse) {
            String fin = REDIRECTS.get(original);
            if (fin != null && !fin.equals(original)) {
                try {
                    return inner.open(spec.withUri(Uri.parse(fin)));
                } catch (IOException e) {
                    // token expired or the second server refused: start again from the main address
                    REDIRECTS.remove(original);
                    try { inner.close(); } catch (IOException ignored) { }
                }
            }
        }
        long length = inner.open(spec);
        if (reuse) {
            Uri u = inner.getUri();
            if (u != null && !u.toString().equals(original)) REDIRECTS.put(original, u.toString());
        }
        return length;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException { return inner.read(buffer, offset, length); }

    @Override
    public Uri getUri() { return inner.getUri(); }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        Map<String, List<String>> h = inner.getResponseHeaders();
        return h == null ? Collections.emptyMap() : h;
    }

    @Override
    public void close() throws IOException { inner.close(); }
}

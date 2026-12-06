package com.basharat.astraplay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Map;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** HTTP helper: follows redirects between http and https, accepts self-signed IPTV certificates. */
public final class Net {
    public static final String DEFAULT_UA = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) AstraPlay/1.0 Chrome/130 Mobile Safari/537.36";
    public static volatile String userAgent = DEFAULT_UA;

    private static SSLSocketFactory trustAll;
    private static final HostnameVerifier ANY_HOST = (h, s) -> true;

    static {
        try {
            TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) { }
                public void checkServerTrusted(X509Certificate[] c, String a) { }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tm, new SecureRandom());
            trustAll = ctx.getSocketFactory();
        } catch (Exception ignored) { }
    }

    private Net() { }

    /** Opens a connection, following up to 6 redirects (also http to https and back). */
    public static HttpURLConnection open(String url, int timeoutMs, String ua, Map<String, String> extra) throws IOException {
        String current = url;
        for (int i = 0; i < 7; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            if (c instanceof HttpsURLConnection && trustAll != null) {
                ((HttpsURLConnection) c).setSSLSocketFactory(trustAll);
                ((HttpsURLConnection) c).setHostnameVerifier(ANY_HOST);
            }
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(Math.min(timeoutMs, 20000));
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", ua != null && !ua.isEmpty() ? ua : userAgent);
            c.setRequestProperty("Accept", "*/*");
            if (extra != null) for (Map.Entry<String, String> e : extra.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Redirect without location");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOException("Too many redirects");
    }

    public static byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        byte[] b = new byte[64 * 1024];
        int n;
        while ((n = in.read(b)) > 0) {
            out.write(b, 0, n);
            if (out.size() > limit) throw new IOException("Response too large");
        }
        return out.toByteArray();
    }

    public static String friendly(Exception e) {
        if (e instanceof UnknownHostException) return "Server not found. Check the server URL.";
        if (e instanceof SocketTimeoutException) return "Connection timed out. Check the server URL and your internet.";
        if (e instanceof ConnectException) return "Connection refused by the server. Check the port in the URL.";
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }

    /** JSON string literal. */
    public static String q(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}

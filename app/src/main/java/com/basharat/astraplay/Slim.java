package com.basharat.astraplay;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Streams a big Xtream list (array or map of objects) and keeps only the fields the app uses.
 * Movie lists shrink to a fraction of their size and never have to be held in memory as objects.
 */
public final class Slim {
    public static final Map<String, Set<String>> FIELDS = new HashMap<>();

    static {
        FIELDS.put("live", set("num", "name", "stream_id", "stream_icon", "category_id", "epg_channel_id", "added", "tv_archive"));
        FIELDS.put("vod", set("num", "name", "title", "stream_id", "stream_icon", "rating", "rating_5based", "added", "category_id", "container_extension", "year", "release_date", "releaseDate", "genre"));
        FIELDS.put("series", set("num", "name", "title", "series_id", "cover", "rating", "rating_5based", "last_modified", "category_id", "genre", "releaseDate", "release_date", "year"));
    }

    private static Set<String> set(String... a) { return new HashSet<>(Arrays.asList(a)); }

    private final Reader in;
    private final char[] buf = new char[65536];
    private int pos, len;

    private Slim(Reader in) { this.in = in; }

    /** Writes a JSON array of trimmed objects. Returns false if the input was not a list. */
    public static boolean run(Reader in, Writer out, Set<String> keep) throws IOException {
        return new Slim(in).go(out, keep);
    }

    private int peek() throws IOException {
        if (pos >= len) {
            len = in.read(buf, 0, buf.length);
            pos = 0;
            if (len <= 0) { len = 0; return -1; }
        }
        return buf[pos];
    }

    private int next() throws IOException {
        int c = peek();
        if (c >= 0) pos++;
        return c;
    }

    private void ws() throws IOException {
        int c;
        while ((c = peek()) == ' ' || c == '\n' || c == '\r' || c == '\t' || c == 0xFEFF) pos++;
    }

    private boolean go(Writer out, Set<String> keep) throws IOException {
        ws();
        int c = peek();
        boolean first = true;
        if (c == '[') {
            next();
            out.write('[');
            while (true) {
                ws();
                c = peek();
                if (c == ']' || c < 0) { next(); break; }
                if (c == ',') { next(); continue; }
                if (c == '{') { first = object(out, keep, first); } else { skip(); }
            }
            out.write(']');
            return true;
        }
        if (c == '{') {
            next();
            out.write('[');
            while (true) {
                ws();
                c = peek();
                if (c == '}' || c < 0) { next(); break; }
                if (c == ',') { next(); continue; }
                string(null);
                ws();
                if (peek() == ':') next();
                ws();
                if (peek() == '{') { first = object(out, keep, first); } else { skip(); }
            }
            out.write(']');
            return true;
        }
        return false;
    }

    /** Reads one object, writes the kept fields. Returns the new "first item" flag. */
    private boolean object(Writer out, Set<String> keep, boolean first) throws IOException {
        next(); // {
        StringBuilder obj = new StringBuilder(256);
        boolean any = false;
        StringBuilder key = new StringBuilder(32);
        StringBuilder val = new StringBuilder(128);
        while (true) {
            ws();
            int c = peek();
            if (c == '}' || c < 0) { next(); break; }
            if (c == ',') { next(); continue; }
            key.setLength(0);
            string(key);
            ws();
            if (peek() == ':') next();
            ws();
            if (keep.contains(key.toString())) {
                val.setLength(0);
                copy(val);
                String v = val.toString();
                if (v.equals("null") || v.equals("\"\"")) continue;
                if (any) obj.append(',');
                obj.append('"').append(key).append("\":").append(v);
                any = true;
            } else {
                skip();
            }
        }
        if (!first) out.write(',');
        out.write('{');
        out.write(obj.toString());
        out.write('}');
        return false;
    }

    /** Reads a JSON string (cursor on the opening quote). Appends its raw inner text to sb if given. */
    private void string(StringBuilder sb) throws IOException {
        int c = next();
        if (c != '"') return;
        while ((c = next()) >= 0) {
            if (c == '\\') {
                int d = next();
                if (sb != null) { sb.append('\\').append((char) d); }
                continue;
            }
            if (c == '"') return;
            if (sb != null) sb.append((char) c);
        }
    }

    private void copy(StringBuilder sb) throws IOException { value(sb); }

    private void skip() throws IOException { value(null); }

    /** Reads any JSON value, appending its exact text to sb when given. */
    private void value(StringBuilder sb) throws IOException {
        int c = peek();
        if (c == '"') {
            if (sb != null) sb.append('"');
            string(sb);
            if (sb != null) sb.append('"');
            return;
        }
        if (c == '{' || c == '[') {
            int depth = 0;
            boolean inStr = false;
            while ((c = next()) >= 0) {
                if (sb != null) sb.append((char) c);
                if (inStr) {
                    if (c == '\\') { int d = next(); if (sb != null) sb.append((char) d); }
                    else if (c == '"') inStr = false;
                    continue;
                }
                if (c == '"') inStr = true;
                else if (c == '{' || c == '[') depth++;
                else if (c == '}' || c == ']') { if (--depth == 0) return; }
            }
            return;
        }
        while ((c = peek()) >= 0 && c != ',' && c != '}' && c != ']' && c != ' ' && c != '\n' && c != '\r' && c != '\t') {
            if (sb != null) sb.append((char) c);
            pos++;
        }
    }
}

package com.nasposter.tv;

import android.content.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Entry point of the optional AList module. Nothing here runs unless the AList toggle is on:
 * {@link #configure} is called only from places that checked {@link Features#ALIST} first.
 * Read-only: list, read and stream. URLs look like {@code alist:/Movies/Film (2010)/film.mkv}.
 */
public final class AListSource implements Vfs {

    private static volatile AListSource instance;

    private final AListClient client;
    /** Signs seen in listings, so posters and NFO files can be read without an extra /api/fs/get. */
    private final Map<String, String> signs = new ConcurrentHashMap<>();

    private AListSource(AListClient client) {
        this.client = client;
    }

    /** (Re)builds the client from the saved settings and registers it with {@link Sources}. Never throws. */
    public static synchronized void configure(Context c) {
        try {
            AListConfig cfg = AListConfig.load(c);
            if (!cfg.isComplete()) {
                disable();
                return;
            }
            instance = new AListSource(new AListClient(HttpClients.get(c), cfg));
            Sources.registerAList(instance);
        } catch (Throwable t) {
            disable();
        }
    }

    /** Builds a client for a connection test without registering it. */
    public static AListClient testClient(Context c, AListConfig cfg) {
        return new AListClient(HttpClients.get(c), cfg);
    }

    public static synchronized void disable() {
        instance = null;
        Sources.registerAList(null);
    }

    public static AListSource get() throws IOException {
        AListSource s = instance;
        if (s == null) throw new IOException("AList is turned off");
        return s;
    }

    /** AList path of an {@code alist:} URL. */
    static String pathOf(String url) {
        String p = url.substring(Sources.ALIST_PREFIX.length());
        if (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? "/" : p;
    }

    /** Fresh playable {@code /d/} link for an {@code alist:} URL (asks the server for the current sign). */
    public String playUrl(String url) throws IOException {
        String path = pathOf(url);
        AListClient.Item it = client.get(path);
        if (it.sign != null && !it.sign.isEmpty()) signs.put(path, it.sign);
        return client.downloadUrl(path, it.sign);
    }

    // ------------------------------------------------------------------ Vfs

    @Override public List<Entry> list(String dirUrl) throws IOException {
        String dir = pathOf(dirUrl);
        List<AListClient.Item> items = client.list(dir);
        List<Entry> out = new ArrayList<>(items.size());
        String prefix = Sources.ALIST_PREFIX + (dir.equals("/") ? "/" : dir + "/");
        for (AListClient.Item it : items) {
            String childPath = (dir.equals("/") ? "/" : dir + "/") + it.name;
            if (!it.dir && it.sign != null && !it.sign.isEmpty()) signs.put(childPath, it.sign);
            out.add(new Entry(it.name, prefix + it.name + (it.dir ? "/" : ""), it.dir, it.dir ? 0 : it.size, it.modified));
        }
        return out;
    }

    @Override public byte[] readAll(String url, int maxBytes) throws IOException {
        String path = pathOf(url);
        String sign = signs.get(path);
        try {
            return client.download(path, sign, maxBytes);
        } catch (AListException e) {
            if (e.kind != AListException.Kind.AUTH && e.kind != AListException.Kind.FORBIDDEN) throw e;
            // The cached sign may be outdated: ask for a fresh one once.
            AListClient.Item it = client.get(path);
            if (it.sign != null && !it.sign.isEmpty()) signs.put(path, it.sign);
            return client.download(path, it.sign, maxBytes);
        }
    }

    @Override public boolean exists(String url) throws IOException {
        try {
            client.get(pathOf(url));
            return true;
        } catch (AListException e) {
            if (e.kind == AListException.Kind.NOT_FOUND) return false;
            throw e;
        }
    }
}

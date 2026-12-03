package com.nasposter.tv;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/** Caches the scanned library as JSON so the poster wall appears instantly on the next start. */
public final class LibraryStore {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String FILE = "library.json";

    private LibraryStore() {}

    private static List<MediaItem> memory;

    /** The library, from memory if already loaded. The returned list is a copy. */
    public static synchronized List<MediaItem> load(Context c) {
        if (memory == null) memory = readFile(c);
        return new ArrayList<>(memory);
    }

    private static List<MediaItem> readFile(Context c) {
        List<MediaItem> items = new ArrayList<>();
        File f = new File(c.getFilesDir(), FILE);
        if (!f.exists()) return items;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[64 * 1024];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            JSONArray a = new JSONArray(new String(buf.toByteArray(), UTF8));
            for (int i = 0; i < a.length(); i++) {
                if (a.optJSONObject(i) != null) items.add(MediaItem.fromJson(a.getJSONObject(i)));
            }
        } catch (IOException | JSONException e) {
            // Corrupt cache: start empty, the next scan rewrites it.
            items.clear();
        }
        return items;
    }

    public static synchronized void save(Context c, List<MediaItem> items) throws IOException {
        JSONArray a = new JSONArray();
        try {
            for (MediaItem m : items) a.put(m.toJson());
        } catch (JSONException e) {
            throw new IOException(e);
        }
        File tmp = new File(c.getFilesDir(), FILE + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(a.toString().getBytes(UTF8));
        }
        File dst = new File(c.getFilesDir(), FILE);
        if (!tmp.renameTo(dst)) {
            if (!dst.delete() || !tmp.renameTo(dst)) throw new IOException("Could not save library cache");
        }
        memory = new ArrayList<>(items);
    }

    public static synchronized void clear(Context c) {
        memory = null;
        //noinspection ResultOfMethodCallIgnored
        new File(c.getFilesDir(), FILE).delete();
    }
}

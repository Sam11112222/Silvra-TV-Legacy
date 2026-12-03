package com.nasposter.tv;

import android.content.Context;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Iterator;

/**
 * Movie info for the poster wall. <b>Read-only towards the library source.</b>
 * <ul>
 *   <li>Reads (never writes) {@code <library>/.nasposter/index.json} and the posters a v1 NAS Poster TV saved there,
 *       so existing artwork keeps showing.</li>
 *   <li>Text info the TV looks up itself (poster-API toggle) is kept only in the app's private storage.</li>
 * </ul>
 * Since Silvra TV Legacy 2.0 nothing is downloaded into, uploaded to, created on or deleted from the SMB share
 * or AList server; that write-back was the v1 crash source.
 */
public final class MetadataStore {

    public static final String FOLDER = ".nasposter";
    private static final String INDEX = "index.json";
    private static final String KEY_FILE = "tmdb_key.txt";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String TAG = "MetadataStore";
    private static final int MAX_INDEX_BYTES = 32 * 1024 * 1024;

    private static MetadataStore shared;

    private final String rootUrl;     // library root, ends with '/'
    private final String nasDir;      // <root>/.nasposter/  (read only)
    private final File localDir;
    private final String localName;   // per-library file in app storage
    private JSONObject index = new JSONObject();      // v1 NAS index overlaid with this TV's own entries
    private JSONObject local = new JSONObject();      // this TV's own entries (text only)

    /** One store per library folder, shared by the wall and the detail screen. */
    public static synchronized MetadataStore forRoot(Context c, String rootUrl) {
        if (shared == null || !shared.rootUrl.equals(rootUrl)) {
            shared = new MetadataStore(c.getApplicationContext(), rootUrl);
            shared.load();
        }
        return shared;
    }

    private MetadataStore(Context c, String rootUrl) {
        this.rootUrl = rootUrl;
        this.nasDir = rootUrl + FOLDER + "/";
        this.localDir = new File(c.getFilesDir(), "metadata");
        this.localName = "info-" + Integer.toHexString(rootUrl.hashCode()) + ".json";
        //noinspection ResultOfMethodCallIgnored
        localDir.mkdirs();
    }

    /** Re-reads the v1 index from the library (read only) and this TV's own entries. Never throws. */
    public synchronized void load() {
        JSONObject fresh = null;
        try {
            if (Sources.exists(nasDir + INDEX)) fresh = parse(Sources.readAll(nasDir + INDEX, MAX_INDEX_BYTES));
        } catch (Throwable t) {
            Log.w(TAG, "v1 index not readable: " + t.getMessage());
        }
        if (fresh == null) fresh = new JSONObject();
        JSONObject own = parse(readLocal(localName));
        local = own != null ? own : new JSONObject();
        try {
            Iterator<String> it = local.keys();
            while (it.hasNext()) {
                String k = it.next();
                fresh.put(k, local.get(k));
            }
        } catch (JSONException e) {
            Log.w(TAG, "local info unreadable: " + e.getMessage());
        }
        index = fresh;
    }

    /** Saves this TV's own text entries to app-private storage. Never touches the library source. */
    public synchronized void save() {
        writeLocal(localName, local.toString().getBytes(UTF8));
    }

    /** TMDB key from {@code .nasposter/tmdb_key.txt} in the library (read only), or null. Handles UTF-8 and UTF-16. */
    public String readKeyFile() {
        try {
            if (!Sources.exists(nasDir + KEY_FILE)) return null;
            byte[] b = Sources.readAll(nasDir + KEY_FILE, 4096);
            String k;
            if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
                k = new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
            } else if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
                k = new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
            } else if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
                k = new String(b, 3, b.length - 3, UTF8);
            } else {
                k = new String(b, UTF8);
            }
            k = k.trim();
            return k.isEmpty() ? null : k;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ entries

    /** Index key for an item: its path relative to the library folder. */
    public String keyFor(MediaItem m) {
        return m.id.startsWith(rootUrl) ? m.id.substring(rootUrl.length()) : m.id;
    }

    public synchronized JSONObject get(MediaItem m) {
        return index.optJSONObject(keyFor(m));
    }

    /** Stores a text-only entry for this TV (call {@link #save()} afterwards). */
    public synchronized void put(MediaItem m, JSONObject entry) {
        String k = keyFor(m);
        try {
            index.put(k, entry);
            local.put(k, entry);
        } catch (JSONException e) {
            Log.w(TAG, "cannot store entry: " + e.getMessage());
        }
    }

    /**
     * URL of a poster a v1 app saved earlier: in the library's {@code .nasposter} folder (read only), or in this
     * app's storage if v1 kept it on the TV. Entries made by this version never have posters.
     */
    public String posterUrl(String fileName, boolean local) {
        return local ? "file://" + new File(localDir, fileName).getAbsolutePath() : nasDir + fileName;
    }

    // ------------------------------------------------------------------ local I/O (app storage only)

    private static JSONObject parse(byte[] data) {
        if (data == null) return null;
        try {
            return new JSONObject(new String(data, UTF8));
        } catch (Throwable t) {
            return null;
        }
    }

    private void writeLocal(String name, byte[] data) {
        try {
            File tmp = new File(localDir, name + ".part");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            File dst = new File(localDir, name);
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(dst);
        } catch (Throwable t) {
            Log.w(TAG, "cannot write " + name + " locally: " + t.getMessage());
        }
    }

    private byte[] readLocal(String name) {
        File f = new File(localDir, name);
        if (!f.exists()) return null;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[64 * 1024];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }
}

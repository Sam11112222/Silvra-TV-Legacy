package com.nasposter.tv;

import android.content.Context;
import android.content.SharedPreferences;

/** NAS connection settings, stored in the app's private preferences on the TV. */
public final class NasConfig {

    private static final String PREFS = "nas";

    public String host = "";
    public String share = "";
    public String folder = "";
    public String domain = "";
    public String user = "";
    public String password = "";
    /**
     * TMDB API key (v3) or read access token (v4) for the poster-API toggle (text info only). Empty = use
     * tmdb_key.txt in the library's .nasposter folder or, with "Read directory config" on, silvra-library.json.
     */
    public String tmdbKey = "";

    public static NasConfig load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        NasConfig n = new NasConfig();
        n.host = p.getString("host", "");
        n.share = p.getString("share", "");
        n.folder = p.getString("folder", "");
        n.domain = p.getString("domain", "");
        n.user = p.getString("user", "");
        n.password = p.getString("password", "");
        n.tmdbKey = p.getString("tmdbKey", "");
        return n;
    }

    public void save(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("host", host.trim())
                .putString("share", share.trim())
                .putString("folder", folder.trim())
                .putString("domain", domain.trim())
                .putString("user", user.trim())
                .putString("password", password)
                .putString("tmdbKey", tmdbKey.trim())
                .apply();
    }

    public boolean isComplete() {
        return !host.trim().isEmpty() && !share.trim().isEmpty();
    }

    /** smb://host/share/folder/ (always ends with '/'). Accepts "\\\\NAS\\Movies" style input too. */
    public String rootUrl() {
        String h = host.trim().replace('\\', '/');
        while (h.startsWith("/")) h = h.substring(1);
        if (h.toLowerCase(java.util.Locale.ROOT).startsWith("smb:")) h = h.substring(4).replaceFirst("^/+", "");
        int slash = h.indexOf('/');
        if (slash >= 0) h = h.substring(0, slash);
        StringBuilder b = new StringBuilder("smb://").append(h).append('/');
        b.append(trimSlashes(share)).append('/');
        String f = trimSlashes(folder);
        if (!f.isEmpty()) b.append(f).append('/');
        return b.toString();
    }

    private static String trimSlashes(String s) {
        String v = s.trim().replace('\\', '/');
        while (v.startsWith("/")) v = v.substring(1);
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }
}

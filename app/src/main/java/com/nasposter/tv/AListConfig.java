package com.nasposter.tv;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Connection to the user's own AList server (AList v3 or an API-compatible fork such as OpenList).
 * The username/password are the AList server's own credentials, kept in app-private preferences.
 * Cloud drives (123Pan and others) are reached only through this server; there is no cloud-drive login here.
 */
public final class AListConfig {

    private static final String PREFS = "alist";

    public String url = "";        // e.g. http://192.168.1.10:5244
    public String user = "";       // empty = guest
    public String password = "";
    public String root = "";       // folder inside AList, e.g. /Movies

    public static AListConfig load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        AListConfig a = new AListConfig();
        a.url = p.getString("url", "");
        a.user = p.getString("user", "");
        a.password = p.getString("password", "");
        a.root = p.getString("root", "");
        return a;
    }

    public void save(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("url", url.trim())
                .putString("user", user.trim())
                .putString("password", password)
                .putString("root", root.trim())
                .apply();
    }

    public boolean isComplete() {
        return !baseUrl().isEmpty();
    }

    /** Server base URL without a trailing '/', with http:// added when no scheme was typed. */
    public String baseUrl() {
        String u = url == null ? "" : url.trim();
        if (u.isEmpty()) return "";
        if (!u.toLowerCase(Locale.ROOT).startsWith("http://") && !u.toLowerCase(Locale.ROOT).startsWith("https://")) {
            u = "http://" + u;
        }
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /** AList path of the library folder: starts with '/', no trailing '/' (except the root itself). */
    public String rootPath() {
        return normalizePath(root);
    }

    /** Library URL as used by the scanner: {@code alist:/Movies/} (always ends with '/'). */
    public String rootUrl() {
        String p = rootPath();
        return Sources.ALIST_PREFIX + (p.equals("/") ? "/" : p + "/");
    }

    static String normalizePath(String path) {
        String p = path == null ? "" : path.trim().replace('\\', '/');
        while (p.contains("//")) p = p.replace("//", "/");
        if (!p.startsWith("/")) p = "/" + p;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }
}

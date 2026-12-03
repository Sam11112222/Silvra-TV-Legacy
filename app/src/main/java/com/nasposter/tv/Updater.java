package com.nasposter.tv;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * In-app updater over GitHub Releases for Android 4.4+. All HTTPS goes through {@link HttpClients} (OkHttp 3.12 with
 * TLS 1.2 forced on and current root certificates), because GitHub refuses the TLS 1.0 that Android 4.4 offers by
 * default. The APK goes to the app's external cache; Android 4.4–6 install it from a {@code file://} URI, Android 7+
 * through a FileProvider {@code content://} URI, Android 8+ after "install unknown apps" was allowed.
 */
public final class Updater {

    public enum Kind { NETWORK, TIMEOUT, NOT_FOUND, RATE_LIMITED, NO_APK, HTTP, STORAGE, INCOMPLETE, WRONG_PACKAGE, NOT_NEWER, INSTALL_FAILED }

    public enum InstallResult { STARTED, NEEDS_PERMISSION, SETTINGS_MISSING, FAILED }

    public static final class UpdateException extends IOException {
        public final Kind kind;
        public final int code;

        UpdateException(Kind kind, int code, Throwable cause) {
            super(kind.name() + (code != 0 ? " " + code : ""));
            this.kind = kind;
            this.code = code;
            if (cause != null) initCause(cause);
        }

        UpdateException(Kind kind) { this(kind, 0, null); }
    }

    public static final class Release {
        public final String tag, version, name, notes, apkName, apkUrl;
        public final long apkSize;

        Release(String tag, String name, String notes, String apkName, String apkUrl, long apkSize) {
            this.tag = tag;
            this.version = clean(tag);
            this.name = name;
            this.notes = notes;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.apkSize = apkSize;
        }
    }

    public interface Progress {
        void onProgress(long done, long total, long bytesPerSecond);
    }

    private static final AtomicBoolean CHECKED = new AtomicBoolean(false);
    /** Version the user answered "稍后再说" to in this session. */
    static volatile String dismissedVersion;

    private Updater() {}

    // ------------------------------------------------------------------ versions

    public static String currentVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v != null ? v : BuildConfig.VERSION_NAME;
        } catch (Throwable t) {
            return BuildConfig.VERSION_NAME;
        }
    }

    static long versionCode(PackageInfo p) {
        if (Build.VERSION.SDK_INT >= 28) return p.getLongVersionCode();
        //noinspection deprecation
        return p.versionCode;
    }

    static String clean(String tag) {
        String s = tag.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        return s;
    }

    /** Semantic-version comparison ("v2.1.0" vs "2.0.0", "1.2.0-beta.1" < "1.2.0"); 0 when either does not parse. */
    public static int compare(String a, String b) {
        int[] x = numbers(a);
        int[] y = numbers(b);
        if (x == null || y == null) return 0;
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int l = i < x.length ? x[i] : 0;
            int r = i < y.length ? y[i] : 0;
            if (l != r) return l < r ? -1 : 1;
        }
        String pa = pre(a), pb = pre(b);
        if (pa == null && pb == null) return 0;
        if (pa == null) return 1;
        if (pb == null) return -1;
        return Integer.signum(pa.compareTo(pb));
    }

    public static boolean isNewer(String remote, String local) {
        return compare(remote, local) > 0;
    }

    private static String core(String v) {
        String s = clean(v);
        int plus = s.indexOf('+');
        if (plus >= 0) s = s.substring(0, plus);
        return s;
    }

    private static int[] numbers(String v) {
        String s = core(v);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        String[] p = s.split("\\.");
        if (p.length == 0) return null;
        int[] out = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            if (p[i].isEmpty()) return null;
            for (int k = 0; k < p[i].length(); k++) if (!Character.isDigit(p[i].charAt(k))) return null;
            try {
                out[i] = Integer.parseInt(p[i]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }

    private static String pre(String v) {
        String s = core(v);
        int dash = s.indexOf('-');
        return dash >= 0 && dash + 1 < s.length() ? s.substring(dash + 1) : null;
    }

    // ------------------------------------------------------------------ GitHub Releases API

    /** Latest published release of this app's repository (blocking; call off the main thread). */
    public static Release latest(Context c) throws UpdateException {
        Request req = new Request.Builder().url(UpdateConfig.latestUrl())
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", Net.userAgent())
                .build();
        String body;
        try {
            Response r = HttpClients.get(c).newCall(req).execute();
            try {
                int code = r.code();
                if (code == 404) throw new UpdateException(Kind.NOT_FOUND, 404, null);
                if (code == 429 || (code == 403 && "0".equals(r.header("x-ratelimit-remaining")))) throw new UpdateException(Kind.RATE_LIMITED, code, null);
                if (!r.isSuccessful() || r.body() == null) throw new UpdateException(Kind.HTTP, code, null);
                body = r.body().string();
            } finally {
                r.close();
            }
        } catch (UpdateException e) {
            throw e;
        } catch (IOException e) {
            throw network(e);
        }
        return parse(body);
    }

    static UpdateException network(IOException e) {
        if (e instanceof UpdateException) return (UpdateException) e;
        if (e instanceof InterruptedIOException) return new UpdateException(Kind.TIMEOUT, 0, e);
        if (e instanceof UnknownHostException) return new UpdateException(Kind.NETWORK, 0, e);
        return new UpdateException(Kind.NETWORK, 0, e);
    }

    /** Reads the release JSON and picks its APK (the only one, else one named "release"/"universal", else the first). */
    static Release parse(String json) throws UpdateException {
        try {
            JSONObject o = new JSONObject(json);
            String tag = o.optString("tag_name", "");
            if (tag.isEmpty()) throw new UpdateException(Kind.NOT_FOUND);
            JSONArray assets = o.optJSONArray("assets");
            List<JSONObject> apks = new ArrayList<>();
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String n = a.optString("name", "").toLowerCase(Locale.ROOT);
                    if (n.endsWith(".apk") && a.optString("browser_download_url", "").startsWith("http")) apks.add(a);
                }
            }
            if (apks.isEmpty()) throw new UpdateException(Kind.NO_APK);
            JSONObject apk = apks.get(0);
            if (apks.size() > 1) {
                for (JSONObject a : apks) {
                    String n = a.optString("name", "").toLowerCase(Locale.ROOT);
                    if (n.contains("release") || n.contains("universal")) { apk = a; break; }
                }
            }
            String name = o.optString("name", "");
            return new Release(tag, name.isEmpty() ? tag : name, o.optString("body", "").replace("\r\n", "\n").trim(),
                    apk.optString("name", "update.apk"), apk.optString("browser_download_url"), apk.optLong("size", -1));
        } catch (UpdateException e) {
            throw e;
        } catch (Throwable t) {
            throw new UpdateException(Kind.HTTP, 200, t);
        }
    }

    // ------------------------------------------------------------------ download and checks

    /** Folder for downloaded APKs: external cache (readable by the 4.4 installer), else internal cache. */
    static File updateDir(Context c) {
        File base = c.getExternalCacheDir();
        if (base == null) base = c.getCacheDir();
        return new File(base, "updates");
    }

    /**
     * Downloads the release APK (blocking), reporting progress; [callHolder][0] receives the call so another thread
     * can cancel it. Returns the verified file.
     */
    public static File download(Context c, Release r, Progress progress, Call[] callHolder) throws UpdateException {
        File dir = updateDir(c);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new UpdateException(Kind.STORAGE);
        String safe = r.apkName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safe.isEmpty()) safe = "update.apk";
        File target = new File(dir, safe);
        File part = new File(dir, safe + ".part");
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) if (!f.equals(target)) //noinspection ResultOfMethodCallIgnored
            f.delete();
        Call call = HttpClients.get(c).newCall(new Request.Builder().url(UpdateConfig.downloadUrl(r.apkUrl))
                .header("User-Agent", Net.userAgent()).header("Accept", "application/octet-stream").build());
        if (callHolder != null) callHolder[0] = call;
        long total;
        try {
            Response resp = call.execute();
            try {
                if (resp.code() == 404) throw new UpdateException(Kind.NO_APK, 404, null);
                if (!resp.isSuccessful() || resp.body() == null) throw new UpdateException(Kind.HTTP, resp.code(), null);
                ResponseBody body = resp.body();
                total = body.contentLength() > 0 ? body.contentLength() : r.apkSize;
                InputStream in = body.byteStream();
                FileOutputStream out = new FileOutputStream(part);
                try {
                    byte[] buf = new byte[64 * 1024];
                    long done = 0, windowBytes = 0, speed = 0, lastEmit = 0;
                    long windowStart = System.nanoTime();
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                        done += n;
                        windowBytes += n;
                        long now = System.nanoTime();
                        long elapsed = now - windowStart;
                        if (elapsed >= 500_000_000L) {
                            long instant = windowBytes * 1_000_000_000L / elapsed;
                            speed = speed == 0 ? instant : (speed * 6 + instant * 4) / 10;
                            windowBytes = 0;
                            windowStart = now;
                        }
                        if (progress != null && now - lastEmit >= 200_000_000L) {
                            lastEmit = now;
                            progress.onProgress(done, total, speed);
                        }
                    }
                    out.getFD().sync();
                    if (progress != null) progress.onProgress(done, total, speed);
                } finally {
                    out.close();
                    in.close();
                }
            } finally {
                resp.close();
            }
        } catch (UpdateException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            String m = String.valueOf(e.getMessage());
            if (m.contains("ENOSPC") || m.toLowerCase(Locale.ROOT).contains("no space")) throw new UpdateException(Kind.STORAGE, 0, e);
            throw network(e);
        }
        if (!part.isFile() || part.length() <= 0 || (total > 0 && part.length() != total)) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new UpdateException(Kind.INCOMPLETE);
        }
        //noinspection ResultOfMethodCallIgnored
        target.delete();
        if (!part.renameTo(target)) throw new UpdateException(Kind.STORAGE);
        verify(c, target);
        if (Build.VERSION.SDK_INT < 24) {
            // file:// install on Android 4.4–6: the system installer must be able to read the file.
            //noinspection ResultOfMethodCallIgnored
            target.setReadable(true, false);
            //noinspection ResultOfMethodCallIgnored
            dir.setExecutable(true, false);
            //noinspection ResultOfMethodCallIgnored
            dir.setReadable(true, false);
        }
        return target;
    }

    /** The file must be a complete APK of this very app with a higher versionCode, or the installer would refuse it. */
    static void verify(Context c, File apk) throws UpdateException {
        PackageManager pm = c.getPackageManager();
        PackageInfo info;
        try {
            info = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        } catch (Throwable t) {
            info = null;
        }
        if (info == null) throw new UpdateException(Kind.INCOMPLETE);
        if (!c.getPackageName().equals(info.packageName)) throw new UpdateException(Kind.WRONG_PACKAGE);
        long installed;
        try {
            installed = versionCode(pm.getPackageInfo(c.getPackageName(), 0));
        } catch (Throwable t) {
            installed = BuildConfig.VERSION_CODE;
        }
        if (versionCode(info) <= installed) throw new UpdateException(Kind.NOT_NEWER);
    }

    // ------------------------------------------------------------------ install

    /**
     * Opens the system installer for [apk]: {@code Uri.fromFile} on Android 4.4–6 (the stock 4.4 installers do not
     * accept content URIs reliably), a FileProvider URI on Android 7+, after the "install unknown apps" screen on 8+.
     */
    public static InstallResult install(Activity a, File apk) {
        if (apk == null || !apk.isFile() || apk.length() <= 0) return InstallResult.FAILED;
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName())));
                return InstallResult.NEEDS_PERMISSION;
            } catch (ActivityNotFoundException e) {
                try {
                    a.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
                    return InstallResult.NEEDS_PERMISSION;
                } catch (Throwable t) {
                    return InstallResult.SETTINGS_MISSING;
                }
            } catch (Throwable t) {
                return InstallResult.SETTINGS_MISSING;
            }
        }
        try {
            Uri uri = Build.VERSION.SDK_INT >= 24
                    ? FileProvider.getUriForFile(a, a.getPackageName() + ".updates", apk)
                    : Uri.fromFile(apk);
            Intent i = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
            return InstallResult.STARTED;
        } catch (Throwable t) {
            return InstallResult.FAILED;
        }
    }

    public static boolean canInstall(Context c) {
        return Build.VERSION.SDK_INT < 26 || c.getPackageManager().canRequestPackageInstalls();
    }

    // ------------------------------------------------------------------ start-up check

    /** One silent check per app session, a few seconds after start; shows the dialog only when a newer version exists. */
    public static void checkOnStartup(final Activity a) {
        if (!CHECKED.compareAndSet(false, true)) return;
        final Context app = a.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Thread.sleep(6000);
                    final Release r = latest(app);
                    if (!isNewer(r.version, currentVersion(app)) || r.version.equals(dismissedVersion)) return;
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (!a.isFinishing()) UpdateDialog.showAvailable(a, r);
                        }
                    });
                } catch (Throwable ignored) {
                    // silent: offline, rate-limited or no release yet
                }
            }
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    static void markChecked() {
        CHECKED.set(true);
    }

    public static String size(long bytes) {
        if (bytes >= 1L << 30) return String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0);
        if (bytes >= 1L << 20) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        if (bytes >= 1L << 10) return String.format(Locale.ROOT, "%d KB", bytes / 1024);
        return bytes + " B";
    }
}

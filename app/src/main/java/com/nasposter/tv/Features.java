package com.nasposter.tv;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Feature toggles (PROJECT_SPEC §7). Every toggle defaults to OFF, so a fresh install runs only the v1 baseline:
 * SMB browsing, read-only posters from the folder and the TV's own player.
 * <p>
 * This class only reads and writes preferences. It references no optional module, so checking a toggle never
 * loads, starts or initialises anything.
 */
public final class Features {

    private static final String PREFS = "features";

    /** Online movie info (title, plot, rating) for display only. Never downloads or writes posters. */
    public static final String POSTER_API = "poster_api";
    /** Read silvra-library.json from the movie folder (API settings + episode metadata). Read-only. */
    public static final String READ_DIR_CONFIG = "read_dir_config";
    /** AList server as a second library source. */
    public static final String ALIST = "alist";
    /** Kore-style remote-control receiver (mDNS + HTTP JSON-RPC + WebSocket). */
    public static final String REMOTE = "remote";
    /** Software (FFmpeg) audio decoding through the LibVLC engine. */
    public static final String FFMPEG_AUDIO = "ffmpeg_audio";
    /** Force software video decoding through the LibVLC engine. */
    public static final String SOFTWARE_VIDEO = "software_video";
    /** 多线程下载加速: online http(s) / AList videos fetched over several connections ({@link MultiRangeFetcher}). */
    public static final String ACCEL = "accel";
    private static final String ACCEL_THREADS = "accel_threads";

    private Features() {}

    public static boolean isOn(Context c, String key) {
        try {
            return prefs(c).getBoolean(key, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void set(Context c, String key, boolean on) {
        prefs(c).edit().putBoolean(key, on).apply();
    }

    /** 并发线程数 (1-32) used while {@link #ACCEL} is on. */
    public static int accelThreads(Context c) {
        int n;
        try {
            n = prefs(c).getInt(ACCEL_THREADS, MultiRangeFetcher.DEFAULT_THREADS);
        } catch (Throwable t) {
            n = MultiRangeFetcher.DEFAULT_THREADS;
        }
        return Math.max(MultiRangeFetcher.MIN_THREADS, Math.min(MultiRangeFetcher.MAX_THREADS, n));
    }

    public static void setAccelThreads(Context c, int n) {
        prefs(c).edit().putInt(ACCEL_THREADS, Math.max(MultiRangeFetcher.MIN_THREADS, Math.min(MultiRangeFetcher.MAX_THREADS, n))).apply();
    }

    /** Connections for online playback: 0 while acceleration is off (one plain stream, as before). */
    public static int accelThreadCount(Context c) {
        return isOn(c, ACCEL) ? accelThreads(c) : 0;
    }

    /** True when playback should use the LibVLC software engine instead of the TV's own player. */
    public static boolean softwareEngine(Context c) {
        return isOn(c, FFMPEG_AUDIO) || isOn(c, SOFTWARE_VIDEO);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}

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

    /** True when playback should use the LibVLC software engine instead of the TV's own player. */
    public static boolean softwareEngine(Context c) {
        return isOn(c, FFMPEG_AUDIO) || isOn(c, SOFTWARE_VIDEO);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}

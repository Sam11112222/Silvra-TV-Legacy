package com.nasposter.tv;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/** Remembers where playback stopped for each file, so the next play resumes there. */
public final class Positions {

    private static final String PREFS = "positions";

    private Positions() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Saved position in ms, or 0. */
    public static long get(Context c, String fileUrl) {
        return prefs(c).getLong(fileUrl, 0);
    }

    public static void save(Context c, String fileUrl, long positionMs, long durationMs) {
        SharedPreferences.Editor e = prefs(c).edit();
        // Near the start or the credits: treat as unwatched / finished and start over next time.
        long creditsAt = durationMs <= 0 ? Long.MAX_VALUE
                : durationMs > 600_000 ? durationMs - 120_000 : (long) (durationMs * 0.95);
        long minimum = durationMs > 0 && durationMs < 300_000 ? 5_000 : 30_000;
        if (positionMs < minimum || positionMs > creditsAt) {
            e.remove(fileUrl);
        } else {
            e.putLong(fileUrl, positionMs);
        }
        e.apply();
    }

    public static void clear(Context c, String fileUrl) {
        prefs(c).edit().remove(fileUrl).apply();
    }

    public static String format(long ms) {
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }
}

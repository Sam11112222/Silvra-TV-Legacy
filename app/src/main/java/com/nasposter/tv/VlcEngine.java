package com.nasposter.tv;

import android.content.Context;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.MediaPlayer;

import java.util.ArrayList;

/**
 * The optional software decoding engine: prebuilt LibVLC 3.x (FFmpeg inside, no NDK build). Its native libraries are
 * loaded on the first call to {@link #get}, which only happens when "FFmpeg software audio decoding" or
 * "Forced software video decoding" is on and a video is played.
 */
public final class VlcEngine {

    private static LibVLC libVLC;

    private VlcEngine() {}

    public static synchronized LibVLC get(Context c) {
        if (libVLC == null) {
            ArrayList<String> options = new ArrayList<>();
            options.add("--audio-time-stretch");
            // Loudness balancing for surround tracks downmixed to the TV's stereo output.
            options.add("--audio-filter=normvol");
            options.add("--norm-buff-size=20");
            options.add("--norm-max-level=2.0");
            options.add("--subsdec-encoding=GB18030");
            options.add("--no-stats");
            libVLC = new LibVLC(c.getApplicationContext(), options);
        }
        return libVLC;
    }

    /** Dialogue boost: lifts the speech band (≈1–4 kHz), trims deep bass, lowers the pre-amp to avoid clipping. */
    public static MediaPlayer.Equalizer dialogueEqualizer() {
        MediaPlayer.Equalizer eq = MediaPlayer.Equalizer.create();
        int bands = MediaPlayer.Equalizer.getBandCount();
        for (int i = 0; i < bands; i++) {
            float f = MediaPlayer.Equalizer.getBandFrequency(i);
            if (f >= 1000f && f <= 4000f) eq.setAmp(i, 4f);
            else if (f >= 500f && f < 1000f) eq.setAmp(i, 2f);
            else if (f < 100f) eq.setAmp(i, -2f);
        }
        eq.setPreAmp(-3f);
        return eq;
    }
}

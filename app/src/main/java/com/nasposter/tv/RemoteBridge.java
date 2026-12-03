package com.nasposter.tv;

import java.util.List;

/**
 * Link between the players and the remote-control receiver. When the remote toggle is off, {@link #listener} stays
 * null and every call here is a no-op, so the players pay nothing for it.
 */
public final class RemoteBridge {

    /** A track as reported to the phone. */
    public static final class Track {
        public final int index;
        public final String name;
        public final String language;
        public final boolean external;

        public Track(int index, String name, String language, boolean external) {
            this.index = index;
            this.name = name;
            this.language = language;
            this.external = external;
        }
    }

    /** Implemented by both players. All calls happen on the main thread. */
    public interface Player {
        boolean isPrepared();
        boolean isPlaying();
        long position();
        long duration();
        void setPlaying(boolean play);
        void seekTo(long ms);
        /** Saves the position and closes the player. */
        void stopPlayback();
        /** Index in the queue (remote queue, or the series' episode list); -1 if unknown. */
        int queuePosition();
        int queueLength();
        /** Plays another queue entry; false if the index is out of range. */
        boolean goTo(int index);
        String title();
        String episodeLabel();
        String posterUrl();
        boolean isEpisode();
        List<Track> audioTracks();
        int currentAudio();
        boolean selectAudio(int index);
        List<Track> subtitleTracks();
        int currentSubtitle();
        boolean subtitlesEnabled();
        boolean selectSubtitle(int index);
        void setSubtitlesEnabled(boolean on);
        /** Adds an external subtitle (loaded in the background); returns its index. */
        int addSubtitle(RemoteSession.Subtitle s, boolean select);
        long subtitleDelay();
        void setSubtitleDelay(long ms);
    }

    /** Implemented by the remote server to push notifications. */
    public interface Listener {
        void onPlay();
        void onPause();
        void onResume();
        void onStop(boolean end);
        void onSeek(long positionMs);
        void onAVChange();
    }

    private static volatile Player current;
    private static volatile Listener listener;

    private RemoteBridge() {}

    public static Player current() {
        return current;
    }

    public static void attach(Player p) {
        current = p;
    }

    public static void detach(Player p) {
        if (current == p) current = null;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    public static void play() {
        Listener l = listener;
        if (l != null) l.onPlay();
    }

    public static void pause() {
        Listener l = listener;
        if (l != null) l.onPause();
    }

    public static void resume() {
        Listener l = listener;
        if (l != null) l.onResume();
    }

    public static void stop(boolean end) {
        Listener l = listener;
        if (l != null) l.onStop(end);
    }

    public static void seek(long pos) {
        Listener l = listener;
        if (l != null) l.onSeek(pos);
    }

    public static void avChange() {
        Listener l = listener;
        if (l != null) l.onAVChange();
    }
}

package com.nasposter.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A playback queue pushed from the phone with {@code Player.Open} (PROTOCOL.md §2.6). Kept in memory only;
 * credentials pushed for an SMB share are never stored on disk.
 */
public final class RemoteSession {

    /** External subtitle: either a URL (http/https/smb) or inline text. */
    public static final class Subtitle {
        public String url;
        public String data;
        public String format;     // srt | ass | ssa | vtt
        public String lang;
        public String label;
        public boolean isDefault;
    }

    public static final class Item {
        public String url;                         // http, https or smb
        public Map<String, String> headers;        // http(s) only
        public String smbDomain, smbUser, smbPassword;   // optional, memory only
        public String title;
        public String episodeLabel;
        public String posterUrl;
        public long durationMs;
        public final List<Subtitle> subtitles = new ArrayList<>();

        /** Key for saved resume positions: the URL without its query (sign tokens change). */
        public String positionKey() {
            int q = url.indexOf('?');
            return "remote:" + (q >= 0 ? url.substring(0, q) : url);
        }

        public String displayTitle() {
            String t = title == null || title.isEmpty() ? fileName() : title;
            return episodeLabel == null || episodeLabel.isEmpty() ? t : t + " · " + episodeLabel;
        }

        public String fileName() {
            String p = url;
            int q = p.indexOf('?');
            if (q >= 0) p = p.substring(0, q);
            return p.substring(p.lastIndexOf('/') + 1);
        }
    }

    /** {@code options.resume}: false → start, true → saved position, number → that position. */
    public static final long RESUME_SAVED = -1;
    public static final long RESUME_START = -2;

    public final List<Item> queue;
    public volatile int position;
    /** Resume for the first item only; later items use their saved position. */
    public volatile long firstResume;
    public final String preferredAudioLanguage;
    /** "default", "off" or a subtitle index as text. */
    public final String subtitleOption;

    private static volatile RemoteSession current;

    public RemoteSession(List<Item> queue, int position, long firstResume, String preferredAudioLanguage, String subtitleOption) {
        this.queue = Collections.unmodifiableList(new ArrayList<>(queue));
        this.position = position;
        this.firstResume = firstResume;
        this.preferredAudioLanguage = preferredAudioLanguage;
        this.subtitleOption = subtitleOption == null ? "default" : subtitleOption;
    }

    public static RemoteSession current() {
        return current;
    }

    public static void setCurrent(RemoteSession s) {
        current = s;
    }

    public Item item() {
        int p = position;
        return p >= 0 && p < queue.size() ? queue.get(p) : null;
    }
}

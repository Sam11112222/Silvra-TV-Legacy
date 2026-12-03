package com.nasposter.tv;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One poster on the wall: a movie or a series, with the video files that belong to it. */
public final class MediaItem {

    public static final int TYPE_MOVIE = 0;
    public static final int TYPE_SERIES = 1;

    public static final class VideoFile {
        public String url;     // smb://host/share/path/file.mkv
        public String name;    // file name
        public long size;
        public int season;     // 0 if unknown
        public int episode;    // -1 if not an episode
        // Filled only from silvra-library.json (read-only directory config), never guessed across folders:
        public int episodeEnd = -1;   // last episode of a multi-episode file, -1 if none
        public boolean special;       // SP / OVA / 特别篇 …
        public String specialLabel;   // original label, e.g. "SP1"
        public String airDate;        // YYYY-MM-DD for dated variety episodes
        public String episodeTitle;   // the episode's own title, if known

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("u", url);
            o.put("n", name);
            o.put("s", size);
            o.put("se", season);
            o.put("ep", episode);
            if (episodeEnd >= 0) o.put("ee", episodeEnd);
            if (special) o.put("sp", true);
            if (specialLabel != null) o.put("sl", specialLabel);
            if (airDate != null) o.put("ad", airDate);
            if (episodeTitle != null) o.put("et", episodeTitle);
            return o;
        }

        static VideoFile fromJson(JSONObject o) {
            VideoFile f = new VideoFile();
            f.url = o.optString("u");
            f.name = o.optString("n");
            f.size = o.optLong("s");
            f.season = o.optInt("se");
            f.episode = o.optInt("ep", -1);
            f.episodeEnd = o.optInt("ee", -1);
            f.special = o.optBoolean("sp");
            f.specialLabel = o.has("sl") ? o.optString("sl") : null;
            f.airDate = o.has("ad") ? o.optString("ad") : null;
            f.episodeTitle = o.has("et") ? o.optString("et") : null;
            return f;
        }

        /** True when the file has an episode label (number, special or air date) to show instead of its name. */
        public boolean hasEpisodeLabel() {
            return episode >= 0 || special || airDate != null;
        }

        /** "S01E05", "E05", "E01-E02", "SP1", "2024-11-02" or the file name. */
        public String label() {
            if (special) {
                if (specialLabel != null && !specialLabel.isEmpty()) return specialLabel;
                return episode >= 0 ? String.format(Locale.ROOT, "SP%02d", episode) : "SP";
            }
            if (episode >= 0) {
                String l = season > 0 ? String.format(Locale.ROOT, "S%02dE%02d", season, episode)
                        : String.format(Locale.ROOT, "E%02d", episode);
                if (episodeEnd > episode) l += String.format(Locale.ROOT, "-E%02d", episodeEnd);
                return l;
            }
            if (airDate != null) return airDate;
            return name;
        }

        /** Text for the file list: the episode title when known, else the raw file name. */
        public String listName() {
            return episodeTitle != null && !episodeTitle.isEmpty() ? episodeTitle : name;
        }
    }

    public String id;          // folder or file URL, unique
    public int type;
    public String title;
    public String originalTitle;
    public int year;
    public String plot;
    public double rating;
    public String genres;      // comma separated
    public String posterUrl;   // smb:// or file:// URL of the poster, or null
    public long addedAt;       // newest file modification time, for "recently added"
    public boolean hasNfo;     // metadata came from a local .nfo file (it wins over downloaded info)
    public boolean localPoster; // poster image sits next to the video (it wins over downloaded posters)
    public int tmdbId;         // 0 if not matched online
    public final List<VideoFile> files = new ArrayList<>();

    /** Lower-case haystack for search. */
    public String searchText() {
        StringBuilder b = new StringBuilder();
        if (title != null) b.append(title).append(' ');
        if (originalTitle != null) b.append(originalTitle).append(' ');
        if (year > 0) b.append(year).append(' ');
        if (genres != null) b.append(genres).append(' ');
        for (VideoFile f : files) b.append(f.name).append(' ');
        return b.toString().toLowerCase(Locale.ROOT);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("t", type);
        o.put("ti", title);
        if (originalTitle != null) o.put("ot", originalTitle);
        o.put("y", year);
        if (plot != null) o.put("p", plot);
        o.put("r", rating);
        if (genres != null) o.put("g", genres);
        if (posterUrl != null) o.put("po", posterUrl);
        o.put("a", addedAt);
        if (hasNfo) o.put("nf", true);
        if (localPoster) o.put("lp", true);
        if (tmdbId > 0) o.put("tm", tmdbId);
        JSONArray a = new JSONArray();
        for (VideoFile f : files) a.put(f.toJson());
        o.put("f", a);
        return o;
    }

    public static MediaItem fromJson(JSONObject o) {
        MediaItem m = new MediaItem();
        m.id = o.optString("id");
        m.type = o.optInt("t");
        m.title = o.optString("ti");
        m.originalTitle = o.has("ot") ? o.optString("ot") : null;
        m.year = o.optInt("y");
        m.plot = o.has("p") ? o.optString("p") : null;
        m.rating = o.optDouble("r", 0);
        m.genres = o.has("g") ? o.optString("g") : null;
        m.posterUrl = o.has("po") ? o.optString("po") : null;
        m.addedAt = o.optLong("a");
        m.hasNfo = o.optBoolean("nf");
        m.localPoster = o.optBoolean("lp");
        m.tmdbId = o.optInt("tm");
        JSONArray a = o.optJSONArray("f");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject f = a.optJSONObject(i);
                if (f != null) m.files.add(VideoFile.fromJson(f));
            }
        }
        return m;
    }
}

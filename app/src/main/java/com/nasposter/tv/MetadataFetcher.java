package com.nasposter.tv;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;

/**
 * Looks up movie / series <b>text</b> info (title, year, plot, rating, genres) on TMDB for items that have none,
 * keeps it in the TV's own storage, and applies stored info to freshly scanned items. Runs only when the
 * poster-API toggle is on. Poster images are never downloaded, and nothing is written to the library source:
 * the TV shows posters that already exist in the folder, or a placeholder.
 * Local .nfo files and poster images next to the videos always win.
 */
public final class MetadataFetcher {

    /** Titles TMDB did not know are retried after this long (new releases get added). */
    private static final long RETRY_NOT_FOUND_MS = 7L * 24 * 3600 * 1000;
    private static final int GIVE_UP_AFTER_NETWORK_ERRORS = 4;

    public interface Listener {
        void onProgress(int done, int total, String title);
        /** Called on the worker thread with the item and its new entry; apply on the UI thread. */
        void onEntry(MediaItem item, JSONObject entry);
        boolean isCancelled();
    }

    public static final class Result {
        public int matched;
        public int notFound;
        public int failed;
        public boolean authFailed;
        public boolean offline;
        public String error;
    }

    private MetadataFetcher() {}

    // ------------------------------------------------------------------ apply (no network)

    /** Copies a stored entry onto an item. Returns true if anything visible changed. */
    public static boolean apply(MediaItem m, JSONObject e, MetadataStore store) {
        if (e == null || e.optInt("tmdb") <= 0) return false;
        boolean changed = false;
        m.tmdbId = e.optInt("tmdb");
        if (!m.hasNfo) {
            String title = e.optString("title", null);
            if (title != null && !title.equals(m.title)) {
                m.title = title;
                changed = true;
            }
            String orig = e.optString("orig", null);
            m.originalTitle = orig != null && !orig.equals(m.title) ? orig : null;
            if (e.optInt("year") > 0) m.year = e.optInt("year");
            m.plot = e.optString("plot", null);
            m.rating = e.optDouble("rating", 0);
            m.genres = e.optString("genres", null);
            changed = true;
        } else {
            // A local .nfo exists: only fill the gaps it left.
            if (m.plot == null && e.has("plot")) { m.plot = e.optString("plot"); changed = true; }
            if (m.genres == null && e.has("genres")) { m.genres = e.optString("genres"); changed = true; }
            if (m.rating <= 0 && e.optDouble("rating", 0) > 0) { m.rating = e.optDouble("rating"); changed = true; }
            if (m.year == 0 && e.optInt("year") > 0) { m.year = e.optInt("year"); changed = true; }
        }
        if (!m.localPoster && e.has("poster")) {
            String url = store.posterUrl(e.optString("poster"), e.optBoolean("local"));
            if (!url.equals(m.posterUrl)) {
                m.posterUrl = url;
                changed = true;
            }
        }
        return changed;
    }

    public static void applyStored(MetadataStore store, List<MediaItem> items) {
        for (MediaItem m : items) apply(m, store.get(m), store);
    }

    /** True if the item still needs an online lookup. */
    static boolean needsLookup(MediaItem m, JSONObject e, long now) {
        if (m.hasNfo) return false;                              // text info already in a local .nfo (posters are never fetched)
        if (e == null) return true;
        if (e.optInt("tmdb") > 0) return false;                  // matched before (or chosen by hand)
        return now - e.optLong("at") > RETRY_NOT_FOUND_MS;       // "not found" earlier: retry weekly
    }

    // ------------------------------------------------------------------ fetch (network)

    /** Blocking; run on a worker thread. */
    public static Result fetchMissing(MetadataStore store, Tmdb tmdb, List<MediaItem> items, Listener l) {
        Result r = new Result();
        long now = System.currentTimeMillis();
        int total = 0;
        for (MediaItem m : items) if (needsLookup(m, store.get(m), now)) total++;
        int done = 0;
        int networkErrors = 0;
        for (MediaItem m : items) {
            if (l.isCancelled()) break;
            if (!needsLookup(m, store.get(m), now)) continue;
            l.onProgress(done, total, m.title);
            try {
                Tmdb.Match match;
                try {
                    match = lookup(tmdb, m);
                } catch (Net.HttpException e) {
                    if (e.code != 429) throw e;
                    pause(3000);                                  // rate limited: back off once, then retry
                    match = lookup(tmdb, m);
                }
                JSONObject entry;
                if (match == null) {
                    entry = new JSONObject().put("none", true).put("at", now).put("q", m.title);
                    r.notFound++;
                } else {
                    entry = describeMatch(tmdb, match, false);
                    r.matched++;
                }
                store.put(m, entry);
                l.onEntry(m, entry);
                networkErrors = 0;
            } catch (Tmdb.AuthException e) {
                r.authFailed = true;
                r.error = e.getMessage();
                break;
            } catch (Net.HttpException e) {
                r.failed++;
                r.error = e.getMessage();
                if (e.code == 429) break;                       // rate limited: continue next start
            } catch (IOException | JSONException | RuntimeException e) {
                r.failed++;
                r.error = e.getMessage();
                if (++networkErrors >= GIVE_UP_AFTER_NETWORK_ERRORS) {
                    r.offline = true;
                    break;
                }
            }
            done++;
            if (done % 10 == 0) store.save();                   // keep progress (app storage only)
        }
        store.save();
        return r;
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Tmdb.Match lookup(Tmdb tmdb, MediaItem m) throws IOException {
        boolean tv = m.type == MediaItem.TYPE_SERIES;
        java.util.List<String> queries = TitleParser.lookupQueries(m.title);
        if (m.originalTitle != null) {
            for (String q : TitleParser.lookupQueries(m.originalTitle)) if (!queries.contains(q)) queries.add(q);
        }
        for (String q : queries) {
            Tmdb.Match match = tmdb.find(q, m.year, tv);
            if (match != null) return match;
        }
        return null;
    }

    /** Fetches the text details for a match and returns the index entry. No poster is downloaded. */
    public static JSONObject describeMatch(Tmdb tmdb, Tmdb.Match match, boolean manual)
            throws IOException, JSONException {
        tmdb.details(match);
        JSONObject e = new JSONObject();
        e.put("tmdb", match.id);
        e.put("type", match.tv ? "tv" : "movie");
        if (match.title != null) e.put("title", match.title);
        if (match.originalTitle != null) e.put("orig", match.originalTitle);
        if (match.year > 0) e.put("year", match.year);
        if (match.overview != null) e.put("plot", match.overview);
        if (match.rating > 0) e.put("rating", Math.round(match.rating * 10) / 10.0);
        if (match.genres != null) e.put("genres", match.genres);
        e.put("at", System.currentTimeMillis());
        if (manual) e.put("manual", true);
        return e;
    }
}

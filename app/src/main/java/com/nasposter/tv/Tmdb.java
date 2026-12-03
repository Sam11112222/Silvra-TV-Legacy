package com.nasposter.tv;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Client for The Movie Database (themoviedb.org) API v3, using the user's own free API key.
 * Parsing and match selection are static and pure so they are unit tested on the PC.
 */
public final class Tmdb {

    public static final String ATTRIBUTION = "This product uses the TMDB API but is not endorsed or certified by TMDB.";
    private static final String[] API_BASES = {"https://api.themoviedb.org/3", "https://api.tmdb.org/3"};

    /** The API key was rejected (HTTP 401). */
    public static final class AuthException extends IOException {
        AuthException() { super("TMDB rejected the API key"); }
    }

    public static final class Match {
        public int id;
        public boolean tv;
        public String title;
        public String originalTitle;
        public int year;
        public String overview;
        public double rating;
        public String genres;
        public String posterPath;
        public double popularity;

        /** "Title (2026)" plus the original title when it differs, for the re-match list. */
        public String label() {
            StringBuilder b = new StringBuilder(title == null ? "?" : title);
            if (year > 0) b.append(" (").append(year).append(')');
            if (originalTitle != null && !originalTitle.equals(title)) b.append(" · ").append(originalTitle);
            return b.toString();
        }
    }

    private final String key;
    private final String language;
    private volatile int base;

    public Tmdb(String apiKeyOrToken, String language) {
        this.key = apiKeyOrToken.trim();
        this.language = language;
    }

    /** TMDB language tag for the TV's locale: zh-CN, zh-TW, en-US, ja-JP… */
    public static String languageFor(Locale l) {
        String lang = l.getLanguage();
        String country = l.getCountry();
        if ("zh".equals(lang)) {
            return ("TW".equals(country) || "HK".equals(country) || "MO".equals(country)) ? "zh-TW" : "zh-CN";
        }
        if (lang.isEmpty()) return "en-US";
        return country.isEmpty() ? lang : lang + "-" + country;
    }

    // ------------------------------------------------------------------ network

    public List<Match> search(String query, int year, boolean tv) throws IOException {
        StringBuilder p = new StringBuilder(tv ? "/search/tv?query=" : "/search/movie?query=");
        p.append(enc(query)).append("&include_adult=false&language=").append(enc(language));
        if (year > 0) p.append(tv ? "&first_air_date_year=" : "&year=").append(year);
        return parseSearch(call(p.toString()), tv);
    }

    /** Best match for a title, trying with the year first, then without. Null if nothing fits. */
    public Match find(String title, int year, boolean tv) throws IOException {
        if (title == null || title.trim().isEmpty()) return null;
        List<Match> r = search(title, year, tv);
        if (r.isEmpty() && year > 0) r = search(title, 0, tv);
        return pick(r, title, year);
    }

    /** Fills genres and overview (falls back to English when the local language has no overview). */
    public void details(Match m) throws IOException {
        String path = (m.tv ? "/tv/" : "/movie/") + m.id + "?language=" + enc(language);
        parseDetails(call(path), m);
        if ((m.overview == null || m.overview.isEmpty()) && !language.startsWith("en")) {
            Match en = new Match();
            en.tv = m.tv;
            parseDetails(call((m.tv ? "/tv/" : "/movie/") + m.id + "?language=en-US"), en);
            m.overview = en.overview;
        }
    }

    private String call(String pathAndQuery) throws IOException {
        Map<String, String> headers = new HashMap<>();
        headers.put("Accept", "application/json");
        String q = pathAndQuery;
        if (key.startsWith("eyJ")) {
            headers.put("Authorization", "Bearer " + key);          // v4 "API Read Access Token"
        } else {
            q += (q.contains("?") ? "&" : "?") + "api_key=" + enc(key);   // v3 "API Key"
        }
        IOException last = null;
        for (int attempt = 0; attempt < API_BASES.length; attempt++) {
            int b = (base + attempt) % API_BASES.length;
            try {
                String body = Net.getString(API_BASES[b] + q, headers);
                base = b;   // remember the domain that works on this network
                return body;
            } catch (Net.HttpException e) {
                if (e.code == 401) throw new AuthException();
                throw e;        // the server answered; another domain will not help
            } catch (IOException e) {
                last = e;       // DNS / connection problem: try the alternate official domain
            }
        }
        throw last;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ parsing (pure)

    public static List<Match> parseSearch(String json, boolean tv) throws IOException {
        List<Match> out = new ArrayList<>();
        try {
            JSONArray a = new JSONObject(json).optJSONArray("results");
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Match m = new Match();
                m.tv = tv;
                m.id = o.optInt("id");
                m.title = str(o, tv ? "name" : "title");
                m.originalTitle = str(o, tv ? "original_name" : "original_title");
                m.year = yearOf(str(o, tv ? "first_air_date" : "release_date"));
                m.overview = str(o, "overview");
                m.rating = o.optDouble("vote_average", 0);
                m.posterPath = str(o, "poster_path");
                m.popularity = o.optDouble("popularity", 0);
                if (m.id > 0) out.add(m);
            }
        } catch (JSONException e) {
            throw new IOException("Bad TMDB response", e);
        }
        return out;
    }

    public static void parseDetails(String json, Match m) throws IOException {
        try {
            JSONObject o = new JSONObject(json);
            String ov = str(o, "overview");
            if (ov != null) m.overview = ov;
            String poster = str(o, "poster_path");
            if (poster != null) m.posterPath = poster;
            if (o.has("vote_average")) m.rating = o.optDouble("vote_average", m.rating);
            JSONArray g = o.optJSONArray("genres");
            if (g != null && g.length() > 0) {
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < g.length(); i++) {
                    JSONObject x = g.optJSONObject(i);
                    String name = x == null ? null : str(x, "name");
                    if (name == null) continue;
                    if (b.length() > 0) b.append(" / ");
                    b.append(name);
                }
                if (b.length() > 0) m.genres = b.toString();
            }
            String t = str(o, m.tv ? "name" : "title");
            if (t != null) m.title = t;
        } catch (JSONException e) {
            throw new IOException("Bad TMDB response", e);
        }
    }

    /**
     * Chooses the result that fits: exact title match with a close year first, then a close year,
     * then TMDB's own ranking. Returns null when a year is known and no result is within a year of it.
     */
    public static Match pick(List<Match> results, String title, int year) {
        if (results == null || results.isEmpty()) return null;
        String t = norm(title);
        Match best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < results.size(); i++) {
            Match m = results.get(i);
            int score = -i;   // TMDB order is a good default
            boolean exact = t.equals(norm(m.title)) || t.equals(norm(m.originalTitle));
            if (exact) score += 50;
            if (year > 0 && m.year > 0) {
                int d = Math.abs(m.year - year);
                if (d == 0) score += 40;
                else if (d == 1) score += 25;
                else score -= 60;
            }
            if (m.posterPath != null) score += 5;
            if (score > bestScore) {
                bestScore = score;
                best = m;
            }
        }
        if (best == null) return null;
        boolean exact = t.equals(norm(best.title)) || t.equals(norm(best.originalTitle));
        if (exact) return best;
        boolean yearFits = year > 0 && best.year > 0 && Math.abs(best.year - year) <= 1;
        // Not an exact title: accept only if the year confirms it or the titles clearly overlap.
        // A wrong film is worse than no film.
        if (yearFits && (similar(t, norm(best.title)) || similar(t, norm(best.originalTitle)))) return best;
        if (year <= 0 && (contains(t, norm(best.title)) || contains(t, norm(best.originalTitle)))) return best;
        return null;
    }

    /** One title contains the other, and the shorter one is at least two thirds of the longer. */
    static boolean contains(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        String shorter = a.length() <= b.length() ? a : b;
        String longer = a.length() <= b.length() ? b : a;
        return longer.contains(shorter) && shorter.length() * 3 >= longer.length() * 2;
    }

    /** Loose similarity for year-confirmed matches: containment, or a shared prefix of half the title. */
    static boolean similar(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.contains(b) || b.contains(a)) return true;
        int n = 0;
        while (n < a.length() && n < b.length() && a.charAt(n) == b.charAt(n)) n++;
        return n * 2 >= Math.min(a.length(), b.length());
    }

    static String norm(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}·：:，,。！!？?'\"“”‘’]+", "");
    }

    private static int yearOf(String date) {
        if (date == null || date.length() < 4) return 0;
        try {
            return Integer.parseInt(date.substring(0, 4));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String str(JSONObject o, String k) {
        if (!o.has(k) || o.isNull(k)) return null;
        String v = o.optString(k, null);
        return v == null || v.trim().isEmpty() ? null : v.trim();
    }
}

package com.nasposter.tv;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class MetadataTest {

    private static final String SEARCH = "{\"page\":1,\"results\":["
            + "{\"id\":1,\"title\":\"The Odyssey\",\"original_title\":\"The Odyssey\",\"release_date\":\"1997-05-18\",\"poster_path\":\"/old.jpg\",\"vote_average\":6.9},"
            + "{\"id\":1061474,\"title\":\"奥德赛\",\"original_title\":\"The Odyssey\",\"release_date\":\"2026-07-17\",\"poster_path\":\"/new.jpg\",\"vote_average\":7.7,\"overview\":\"讲述奥德修斯的故事\"},"
            + "{\"id\":3,\"title\":\"No date\",\"release_date\":\"\",\"poster_path\":null}"
            + "]}";

    @Test public void parsesSearch() throws Exception {
        List<Tmdb.Match> r = Tmdb.parseSearch(SEARCH, false);
        assertEquals(3, r.size());
        Tmdb.Match m = r.get(1);
        assertEquals(1061474, m.id);
        assertEquals("奥德赛", m.title);
        assertEquals("The Odyssey", m.originalTitle);
        assertEquals(2026, m.year);
        assertEquals("/new.jpg", m.posterPath);
        assertEquals(0, r.get(2).year);
        assertNull(r.get(2).posterPath);
    }

    @Test public void parsesTvSearchFields() throws Exception {
        List<Tmdb.Match> r = Tmdb.parseSearch("{\"results\":[{\"id\":9,\"name\":\"谷雨\",\"original_name\":\"Gu Yu\",\"first_air_date\":\"2026-03-01\"}]}", true);
        assertEquals("谷雨", r.get(0).title);
        assertEquals(2026, r.get(0).year);
        assertTrue(r.get(0).tv);
    }

    @Test public void picksYearMatch() throws Exception {
        List<Tmdb.Match> r = Tmdb.parseSearch(SEARCH, false);
        assertEquals(1061474, Tmdb.pick(r, "The Odyssey", 2026).id);
        assertEquals(1, Tmdb.pick(r, "The Odyssey", 1997).id);
        assertEquals(1, Tmdb.pick(r, "The Odyssey", 0).id);   // no year: TMDB's first, exact title
    }

    @Test public void rejectsWrongYearWithoutExactTitle() throws Exception {
        List<Tmdb.Match> r = Tmdb.parseSearch("{\"results\":[{\"id\":5,\"title\":\"Odyssey Five\",\"release_date\":\"2002-01-01\"}]}", false);
        assertNull(Tmdb.pick(r, "The Odyssey", 2026));
        assertNull(Tmdb.pick(Arrays.<Tmdb.Match>asList(), "x", 0));
    }

    @Test public void noYearNeedsTitleOverlap() throws Exception {
        List<Tmdb.Match> r = Tmdb.parseSearch("{\"results\":[{\"id\":8,\"title\":\"Holiday\",\"release_date\":\"2006-12-08\"}]}", false);
        assertNull(Tmdb.pick(r, "My Holiday Video", 0));                 // home video must not become a film
        List<Tmdb.Match> o = Tmdb.parseSearch(SEARCH, false);
        assertEquals(1061474, Tmdb.pick(o.subList(1, 2), "奥德赛 The Odyssey", 0).id);   // matches the original title
        List<Tmdb.Match> s = Tmdb.parseSearch("{\"results\":[{\"id\":4,\"title\":\"Spider-Man: Brand New Day\",\"release_date\":\"2026-07-31\"}]}", false);
        assertEquals(4, Tmdb.pick(s, "Spider-Man Brand New Day", 2026).id);  // punctuation differences
        assertEquals(4, Tmdb.pick(s, "Spider-Man", 2026).id);                // year confirms a prefix match
    }

    @Test public void parsesDetails() throws Exception {
        Tmdb.Match m = new Tmdb.Match();
        Tmdb.parseDetails("{\"title\":\"奥德赛\",\"overview\":\"\",\"genres\":[{\"id\":18,\"name\":\"剧情\"},{\"id\":12,\"name\":\"冒险\"}],\"vote_average\":7.74}", m);
        assertEquals("剧情 / 冒险", m.genres);
        assertNull(m.overview);           // empty overview stays null so the English fallback kicks in
        assertEquals(7.74, m.rating, 1e-9);
    }

    @Test public void languages() {
        assertEquals("zh-CN", Tmdb.languageFor(Locale.SIMPLIFIED_CHINESE));
        assertEquals("zh-TW", Tmdb.languageFor(new Locale("zh", "HK")));
        assertEquals("en-US", Tmdb.languageFor(Locale.US));
        assertEquals("de", Tmdb.languageFor(new Locale("de")));
    }

    @Test public void lookupQueriesSplitMixedTitles() {
        assertEquals(Arrays.asList("奥德赛 The Odyssey", "奥德赛", "The Odyssey"), TitleParser.lookupQueries("奥德赛 The Odyssey"));
        assertEquals(Arrays.asList("Inception"), TitleParser.lookupQueries("Inception"));
        assertEquals(Arrays.asList("流浪地球2"), TitleParser.lookupQueries("流浪地球2"));
    }

    @Test public void needsLookupRules() throws Exception {
        long now = 1_000_000_000_000L;
        MediaItem m = new MediaItem();
        assertTrue(MetadataFetcher.needsLookup(m, null, now));
        assertFalse(MetadataFetcher.needsLookup(m, new JSONObject().put("tmdb", 5), now));
        assertFalse(MetadataFetcher.needsLookup(m, new JSONObject().put("none", true).put("at", now - 3600_000), now));
        assertTrue(MetadataFetcher.needsLookup(m, new JSONObject().put("none", true).put("at", now - 8L * 24 * 3600_000), now));
        m.hasNfo = true;                    // a local .nfo already has the text; posters are never fetched
        assertFalse(MetadataFetcher.needsLookup(m, null, now));
    }

    @Test public void applyRespectsLocalNfo() throws Exception {
        JSONObject e = new JSONObject().put("tmdb", 7).put("title", "奥德赛").put("year", 2026)
                .put("plot", "TMDB plot").put("genres", "剧情");
        MediaItem fromName = new MediaItem();
        fromName.title = "The Odyssey";
        assertTrue(MetadataFetcher.apply(fromName, e, null));
        assertEquals("奥德赛", fromName.title);
        assertEquals("TMDB plot", fromName.plot);

        MediaItem withNfo = new MediaItem();
        withNfo.title = "My own title";
        withNfo.hasNfo = true;
        withNfo.plot = "My plot";
        MetadataFetcher.apply(withNfo, e, null);
        assertEquals("My own title", withNfo.title);
        assertEquals("My plot", withNfo.plot);
        assertEquals("剧情", withNfo.genres);   // gaps are filled
        assertEquals(7, withNfo.tmdbId);
    }
}

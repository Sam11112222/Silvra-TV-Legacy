package com.nasposter.tv;

import org.junit.Test;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** silvra-library.json reader (PROTOCOL.md §1): validation, crash-free rejection and applying episode data. */
public class DirConfigTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String ROOT = "smb://nas/Media/";

    private static byte[] b(String s) {
        return s.getBytes(UTF8);
    }

    private static final String GOOD = "{"
            + "\"format\":\"silvra-library\",\"schemaVersion\":1,\"minReaderVersion\":1,\"updatedAt\":\"2026-11-24T09:30:00Z\","
            + "\"api\":{\"poster\":{\"provider\":\"tmdb\",\"apiKey\":\"KEY123\",\"language\":\"zh-CN\"},\"ai\":{\"apiKey\":\"secret\"}},"
            + "\"folders\":{"
            + " \"Shows/漫长的季节\":{\"kind\":\"series\",\"title\":\"漫长的季节\",\"year\":2023,\"poster\":\"poster.jpg\",\"files\":{"
            + "   \"漫长的季节.S01E01.mkv\":{\"season\":1,\"episode\":1,\"special\":false,\"displayTitle\":\"漫长的季节\",\"recognized\":true,\"size\":100},"
            + "   \"漫长的季节.S01E02.mkv\":{\"season\":1,\"episode\":2,\"episodeTitle\":\"第二集\",\"displayTitle\":\"漫长的季节\",\"recognized\":true,\"size\":200},"
            + "   \"漫长的季节.特别篇.mkv\":{\"season\":0,\"episode\":null,\"special\":true,\"specialLabel\":\"特别篇\",\"displayTitle\":\"漫长的季节 特别篇\",\"recognized\":true},"
            + "   \"random_upload.mkv\":{\"recognized\":false,\"displayTitle\":\"random_upload.mkv\"},"
            + "   \"stale.mkv\":{\"season\":1,\"episode\":9,\"displayTitle\":\"x\",\"recognized\":true,\"size\":1},"
            + "   \"bad.mkv\":{\"season\":\"one\",\"displayTitle\":\"x\",\"recognized\":true}"
            + " }},"
            + " \"Variety/综艺\":{\"kind\":\"variety\",\"title\":\"某综艺\",\"files\":{"
            + "   \"a.mp4\":{\"season\":2,\"episode\":1,\"airDate\":\"2024-11-02\",\"displayTitle\":\"某综艺\",\"recognized\":true},"
            + "   \"b.mp4\":{\"season\":2,\"episode\":2,\"airDate\":\"2024-11-09\",\"displayTitle\":\"某综艺\",\"recognized\":true}"
            + " }}"
            + "}}";

    @Test public void rejectsBrokenFilesWithoutThrowing() {
        assertNull(DirConfig.parse(null));
        assertNull(DirConfig.parse(new byte[0]));
        assertNull(DirConfig.parse(b("{\"format\":\"silvra-library\",\"schemaVersion\":1,")));         // truncated
        assertNull(DirConfig.parse(b("[1,2,3]")));                                                       // not an object
        assertNull(DirConfig.parse(b("{\"format\":\"other\",\"schemaVersion\":1,\"minReaderVersion\":1}")));
        assertNull(DirConfig.parse(b("{\"format\":\"silvra-library\",\"schemaVersion\":\"1\",\"minReaderVersion\":1}")));
        assertNull(DirConfig.parse(b("{\"format\":\"silvra-library\",\"schemaVersion\":2,\"minReaderVersion\":2}")));  // newer
        assertNull(DirConfig.parse(new byte[]{(byte) 0xC3, (byte) 0x28, 0x7B}));                       // garbage bytes
    }

    @Test public void acceptsBomAndNewerMinorVersions() {
        byte[] body = b("{\"format\":\"silvra-library\",\"schemaVersion\":3,\"minReaderVersion\":1}");
        byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 0, withBom, 3, body.length);
        DirConfig c = DirConfig.parse(withBom);
        assertNotNull(c);
        assertNull(c.posterApiKey);
    }

    @Test public void readsPosterKeyOnly() {
        DirConfig c = DirConfig.parse(b(GOOD));
        assertNotNull(c);
        assertEquals("KEY123", c.posterApiKey);
        assertEquals("zh-CN", c.posterLanguage);
    }

    private static MediaItem.VideoFile file(String url, long size) {
        MediaItem.VideoFile f = new MediaItem.VideoFile();
        f.url = url;
        f.name = url.substring(url.lastIndexOf('/') + 1);
        f.size = size;
        f.episode = -1;
        return f;
    }

    @Test public void appliesEpisodesAndKeepsRawNamesWhenUnknown() {
        DirConfig c = DirConfig.parse(b(GOOD));
        MediaItem series = new MediaItem();
        series.type = MediaItem.TYPE_SERIES;
        series.id = ROOT + "Shows/漫长的季节/";
        series.title = "漫长的季节 2023";
        String dir = ROOT + "Shows/漫长的季节/";
        series.files.add(file(dir + "random_upload.mkv", 5));
        series.files.add(file(dir + "漫长的季节.特别篇.mkv", 7));
        series.files.add(file(dir + "漫长的季节.S01E02.mkv", 200));
        series.files.add(file(dir + "漫长的季节.S01E01.mkv", 100));
        series.files.add(file(dir + "stale.mkv", 999));
        series.files.add(file(dir + "bad.mkv", 3));
        List<MediaItem> items = new ArrayList<>();
        items.add(series);

        List<MediaItem> out = c.apply(items, ROOT);
        assertEquals(1, out.size());
        MediaItem m = out.get(0);
        assertEquals("漫长的季节", m.title);
        assertEquals(2023, m.year);
        assertEquals(dir + "poster.jpg", m.posterUrl);       // existing image in the folder, read only

        assertEquals("S01E01", m.files.get(0).label());
        assertEquals("S01E02", m.files.get(1).label());
        assertEquals("第二集", m.files.get(1).listName());
        // Unrecognised / stale / invalid entries: no episode label, raw file name.
        for (MediaItem.VideoFile f : m.files) {
            if (f.name.equals("random_upload.mkv") || f.name.equals("stale.mkv") || f.name.equals("bad.mkv")) {
                assertFalse(f.name, f.hasEpisodeLabel());
                assertEquals(f.name, f.listName());
            }
        }
        MediaItem.VideoFile special = m.files.get(2);
        assertTrue(special.special);
        assertEquals("特别篇", special.label());               // specials after regular episodes
        assertFalse(m.files.get(3).hasEpisodeLabel());       // files without details come last
    }

    @Test public void mergesMoviesOfASeriesFolderWithoutCrossFolderGuessing() {
        DirConfig c = DirConfig.parse(b(GOOD));
        String dir = ROOT + "Variety/综艺/";
        List<MediaItem> items = new ArrayList<>();
        for (String n : new String[]{"b.mp4", "a.mp4"}) {
            MediaItem m = new MediaItem();
            m.type = MediaItem.TYPE_MOVIE;
            m.id = dir + n;
            m.title = n;
            m.files.add(file(dir + n, 10));
            items.add(m);
        }
        MediaItem other = new MediaItem();
        other.type = MediaItem.TYPE_MOVIE;
        other.id = ROOT + "Movies/x.mkv";
        other.title = "x";
        other.files.add(file(ROOT + "Movies/x.mkv", 1));
        items.add(other);

        List<MediaItem> out = c.apply(items, ROOT);
        assertEquals(2, out.size());
        MediaItem show = out.get(0);
        assertEquals(MediaItem.TYPE_SERIES, show.type);
        assertEquals(dir, show.id);
        assertEquals("某综艺", show.title);
        assertEquals("a.mp4", show.files.get(0).name);        // ordered by episode
        assertEquals("S02E01", show.files.get(0).label());
        assertEquals("x", out.get(1).title);                   // other folders untouched
    }

    @Test public void caseInsensitiveFolderAndFileMatch() {
        DirConfig c = DirConfig.parse(b("{\"format\":\"silvra-library\",\"schemaVersion\":1,\"minReaderVersion\":1,\"folders\":{"
                + "\"movies/Film\":{\"kind\":\"movie\",\"title\":\"Film\",\"year\":2010,\"files\":{"
                + "\"FILM.MKV\":{\"displayTitle\":\"Film\",\"recognized\":true}}}}}"));
        MediaItem m = new MediaItem();
        m.type = MediaItem.TYPE_MOVIE;
        m.id = ROOT + "Movies/Film/film.mkv";
        m.title = "film";
        m.files.add(file(ROOT + "Movies/Film/film.mkv", 1));
        List<MediaItem> items = new ArrayList<>();
        items.add(m);
        MediaItem out = c.apply(items, ROOT).get(0);
        assertEquals("Film", out.title);
        assertEquals(2010, out.year);
    }

    @Test public void localNfoWins() {
        DirConfig c = DirConfig.parse(b(GOOD));
        MediaItem m = new MediaItem();
        m.type = MediaItem.TYPE_SERIES;
        m.id = ROOT + "Shows/漫长的季节/";
        m.title = "From NFO";
        m.hasNfo = true;
        m.files.add(file(ROOT + "Shows/漫长的季节/漫长的季节.S01E01.mkv", 100));
        List<MediaItem> items = new ArrayList<>();
        items.add(m);
        assertEquals("From NFO", c.apply(items, ROOT).get(0).title);
    }

    @Test public void folderKeys() {
        assertEquals("", DirConfig.folderKeyOf(ROOT + "a.mkv", ROOT));
        assertEquals("Shows/X", DirConfig.folderKeyOf(ROOT + "Shows/X/a.mkv", ROOT));
        assertNull(DirConfig.folderKeyOf("smb://other/share/a.mkv", ROOT));
        assertEquals("Movies", DirConfig.folderKeyOf("alist:/Lib/Movies/a.mkv", "alist:/Lib/"));
    }
}

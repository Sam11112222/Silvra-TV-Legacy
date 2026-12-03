package com.nasposter.tv;

import org.json.JSONObject;

import java.nio.charset.Charset;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Read-only reader for the unified library config file {@code silvra-library.json} (PROTOCOL.md §1),
 * written by the Silvra phone app into the root of the movie folder. Used only when the
 * "Read directory config" toggle is on. The TV never writes, renames or deletes the file.
 * <p>
 * Missing, unreadable, oversized or malformed files are rejected as a whole ({@link #parse} returns null) and the
 * library simply keeps what the folder scan found. Invalid single entries are skipped on their own.
 */
public final class DirConfig {

    public static final String FILE_NAME = "silvra-library.json";
    public static final String FORMAT = "silvra-library";
    /** Highest schema this reader understands. */
    public static final int READER_VERSION = 1;
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** One video's cached episode data. */
    static final class FileMeta {
        boolean recognized;
        String displayTitle;
        int season = -1;          // -1 = null in the file
        int episode = -1;
        int episodeEnd = -1;
        boolean special;
        String specialLabel;
        String episodeTitle;
        String airDate;
        int year;
        long size = -1;           // -1 = not given
    }

    /** One folder entry. */
    static final class Folder {
        String kind = "unknown";
        String title;
        String originalTitle;
        int year;
        String poster;
        String parent;            // programme folder key, for season sub-folders
        final Map<String, FileMeta> files = new LinkedHashMap<>();
    }

    /** {@code api.poster.apiKey}, or null. Used by the TV only for text metadata, never for posters. */
    public final String posterApiKey;
    /** {@code api.poster.language}, or null. */
    public final String posterLanguage;
    final Map<String, Folder> folders;
    private final Map<String, String> foldersLower = new HashMap<>();

    private DirConfig(String posterApiKey, String posterLanguage, Map<String, Folder> folders) {
        this.posterApiKey = posterApiKey;
        this.posterLanguage = posterLanguage;
        this.folders = folders;
        for (String k : folders.keySet()) foldersLower.put(k.toLowerCase(Locale.ROOT), k);
    }

    // ------------------------------------------------------------------ loading

    /** Reads {@code <root>/silvra-library.json}. Returns null if it is missing or unusable. Never throws. */
    public static DirConfig load(String rootUrl) {
        try {
            String url = rootUrl + FILE_NAME;
            if (!Sources.exists(url)) return null;
            return parse(Sources.readAll(url, MAX_BYTES));
        } catch (Throwable t) {
            return null;
        }
    }

    /** Parses and validates the file. Returns null if the whole file must be ignored. Never throws. */
    public static DirConfig parse(byte[] data) {
        try {
            if (data == null || data.length == 0 || data.length > MAX_BYTES) return null;
            int off = data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF ? 3 : 0;
            String text = new String(data, off, data.length - off, UTF8);
            Object root = new org.json.JSONTokener(text).nextValue();
            if (!(root instanceof JSONObject)) return null;
            JSONObject o = (JSONObject) root;
            if (!FORMAT.equals(o.opt("format"))) return null;
            Object schema = o.opt("schemaVersion");
            Object minReader = o.opt("minReaderVersion");
            if (!isInt(schema) || !isInt(minReader)) return null;
            if (((Number) minReader).intValue() > READER_VERSION) return null;

            String key = null, lang = null;
            JSONObject api = o.optJSONObject("api");
            JSONObject poster = api == null ? null : api.optJSONObject("poster");
            if (poster != null) {
                key = nonEmpty(poster.opt("apiKey"));
                lang = nonEmpty(poster.opt("language"));
            }

            Map<String, Folder> folders = new LinkedHashMap<>();
            JSONObject fo = o.optJSONObject("folders");
            if (fo != null) {
                Iterator<String> it = fo.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    Folder f = parseFolder(fo.opt(k));
                    if (f != null) folders.put(nfc(trimSlashes(k)), f);
                }
            }
            return new DirConfig(key, lang, folders);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Folder parseFolder(Object raw) {
        if (!(raw instanceof JSONObject)) return null;
        JSONObject o = (JSONObject) raw;
        Object filesRaw = o.opt("files");
        if (!(filesRaw instanceof JSONObject)) return null;
        Folder f = new Folder();
        String kind = str(o.opt("kind"), 32);
        if (kind != null) f.kind = kind;
        f.title = str(o.opt("title"), 512);
        f.originalTitle = str(o.opt("originalTitle"), 512);
        f.year = intIn(o.opt("year"), 1800, 2999, 0);
        f.poster = safeFileName(str(o.opt("poster"), 255));
        String parent = str(o.opt("parent"), 4096);
        f.parent = parent == null ? null : nfc(trimSlashes(parent));
        JSONObject files = (JSONObject) filesRaw;
        Iterator<String> it = files.keys();
        while (it.hasNext()) {
            String name = it.next();
            FileMeta m = parseFile(files.opt(name));
            if (m != null && name.indexOf('/') < 0) f.files.put(nfc(name), m);
        }
        return f;
    }

    private static FileMeta parseFile(Object raw) {
        if (!(raw instanceof JSONObject)) return null;
        JSONObject o = (JSONObject) raw;
        Object rec = o.opt("recognized");
        String title = str(o.opt("displayTitle"), 512);
        if (!(rec instanceof Boolean) || title == null) return null;     // required fields
        FileMeta m = new FileMeta();
        m.recognized = (Boolean) rec;
        m.displayTitle = title;
        if (!validOptionalInt(o.opt("season"), 0, 999) || !validOptionalInt(o.opt("episode"), 0, 9999)
                || !validOptionalInt(o.opt("episodeEnd"), 0, 9999)) {
            return null;                                                  // out of range or wrong type
        }
        m.season = intIn(o.opt("season"), 0, 999, -1);
        m.episode = intIn(o.opt("episode"), 0, 9999, -1);
        m.episodeEnd = intIn(o.opt("episodeEnd"), 0, 9999, -1);
        m.special = Boolean.TRUE.equals(o.opt("special"));
        m.specialLabel = str(o.opt("specialLabel"), 64);
        m.episodeTitle = str(o.opt("episodeTitle"), 512);
        String date = str(o.opt("airDate"), 10);
        m.airDate = date != null && date.matches("\\d{4}-\\d{2}-\\d{2}") ? date : null;
        m.year = intIn(o.opt("year"), 1800, 2999, 0);
        Object size = o.opt("size");
        if (size instanceof Number && ((Number) size).longValue() >= 0) m.size = ((Number) size).longValue();
        return m;
    }

    // ------------------------------------------------------------------ applying

    /**
     * Applies the cached episode data to freshly scanned items of the library at {@code rootUrl} and returns the
     * resulting list. Files the config does not describe (or describes for a different file size) keep what the scan
     * found; unrecognised files show their raw file name. Never throws; on any problem the scanned list is returned.
     */
    public List<MediaItem> apply(List<MediaItem> items, String rootUrl) {
        try {
            return applyInternal(items, rootUrl);
        } catch (Throwable t) {
            return items;
        }
    }

    private List<MediaItem> applyInternal(List<MediaItem> items, String rootUrl) {
        // 1. File-level data.
        for (MediaItem m : items) {
            boolean touched = false;
            for (MediaItem.VideoFile f : m.files) {
                String folderKey = folderKeyOf(f.url, rootUrl);
                if (folderKey == null) continue;
                Folder folder = folder(folderKey);
                FileMeta meta = folder == null ? null : file(folder, f.name);
                if (meta == null) continue;
                if (meta.size >= 0 && f.size > 0 && meta.size != f.size) continue;   // stale entry: keep the scan
                applyFile(f, meta);
                touched = true;
            }
            if (touched && m.type == MediaItem.TYPE_SERIES) sortEpisodes(m.files);
        }

        // 2. Folders the phone marked as series / variety: every video in the folder is an episode of it.
        Map<String, List<MediaItem>> byProgramme = new LinkedHashMap<>();
        Map<Integer, String> placeholders = new LinkedHashMap<>();
        List<MediaItem> result = new ArrayList<>();
        for (MediaItem m : items) {
            String programme = programmeOf(m, rootUrl);
            if (programme != null && !programme.isEmpty()) {
                List<MediaItem> g = byProgramme.get(programme);
                if (g == null) {
                    g = new ArrayList<>();
                    byProgramme.put(programme, g);
                    result.add(null);                 // placeholder keeps the original order
                    placeholders.put(result.size() - 1, programme);
                }
                g.add(m);
            } else {
                result.add(m);
            }
        }
        for (Map.Entry<Integer, String> p : placeholders.entrySet()) {
            List<MediaItem> group = byProgramme.get(p.getValue());
            result.set(p.getKey(), mergeProgramme(p.getValue(), group, rootUrl));
        }
        List<MediaItem> out = new ArrayList<>();
        for (MediaItem m : result) if (m != null) out.add(m);

        // 3. Titles and posters named in the config (a local .nfo always wins).
        for (MediaItem m : out) applyItem(m, rootUrl);
        return out;
    }

    /** Programme folder key if all of the item's files sit in one series/variety folder (or its season folders). */
    private String programmeOf(MediaItem m, String rootUrl) {
        String programme = null;
        for (MediaItem.VideoFile f : m.files) {
            String key = folderKeyOf(f.url, rootUrl);
            if (key == null) return null;
            Folder folder = folder(key);
            if (folder == null) return null;
            String p = key;
            if (folder.parent != null) {
                p = folder.parent;
                folder = folder(p);
                if (folder == null) return null;
            }
            if (!"series".equals(folder.kind) && !"variety".equals(folder.kind)) return null;
            if (programme == null) programme = p;
            else if (!programme.equals(p)) return null;
        }
        return programme;
    }

    private MediaItem mergeProgramme(String programme, List<MediaItem> group, String rootUrl) {
        if (group.size() == 1 && group.get(0).type == MediaItem.TYPE_SERIES) return group.get(0);
        MediaItem first = group.get(0);
        MediaItem m = new MediaItem();
        m.type = MediaItem.TYPE_SERIES;
        m.id = rootUrl + canonicalFolder(programme) + "/";
        Folder folder = folder(programme);
        String dirName = programme.substring(programme.lastIndexOf('/') + 1);
        m.title = folder != null && folder.title != null ? folder.title : TitleParser.cleanTitle(dirName);
        if (m.title == null || m.title.isEmpty()) m.title = dirName;
        m.year = folder != null && folder.year > 0 ? folder.year : TitleParser.year(dirName);
        for (MediaItem g : group) {
            m.files.addAll(g.files);
            if (m.posterUrl == null && g.posterUrl != null) {
                m.posterUrl = g.posterUrl;
                m.localPoster = g.localPoster;
            }
            if (g.addedAt > m.addedAt) m.addedAt = g.addedAt;
            if (m.plot == null) m.plot = g.plot;
            if (m.genres == null) m.genres = g.genres;
        }
        if (first.hasNfo && group.size() == 1) {
            m.hasNfo = true;
            m.title = first.title;
        }
        sortEpisodes(m.files);
        return m;
    }

    private void applyItem(MediaItem m, String rootUrl) {
        if (m.files.isEmpty()) return;
        String folderKey;
        if (m.type == MediaItem.TYPE_SERIES && m.id.endsWith("/")) {
            folderKey = relative(m.id.substring(0, m.id.length() - 1), rootUrl);
        } else {
            folderKey = folderKeyOf(m.files.get(0).url, rootUrl);
        }
        if (folderKey == null) return;
        Folder folder = folder(folderKey);
        if (folder == null) return;
        boolean ownFolder = m.type == MediaItem.TYPE_SERIES || "movie".equals(folder.kind);
        if (!m.hasNfo) {
            if (ownFolder && folder.title != null) {
                m.title = folder.title;
                if (folder.originalTitle != null && !folder.originalTitle.equals(folder.title)) m.originalTitle = folder.originalTitle;
                if (folder.year > 0) m.year = folder.year;
            } else if (m.type == MediaItem.TYPE_MOVIE) {
                FileMeta meta = file(folder, m.files.get(0).name);
                if (meta != null && meta.recognized && (meta.size < 0 || m.files.get(0).size <= 0 || meta.size == m.files.get(0).size)) {
                    m.title = meta.displayTitle;
                    if (meta.year > 0) m.year = meta.year;
                }
            }
        }
        if (m.posterUrl == null && ownFolder && folder.poster != null) {
            String base = m.type == MediaItem.TYPE_SERIES && m.id.endsWith("/") ? m.id
                    : m.files.get(0).url.substring(0, m.files.get(0).url.lastIndexOf('/') + 1);
            m.posterUrl = base + folder.poster;       // an image in the folder itself, displayed read-only
            m.localPoster = true;
        }
    }

    static void applyFile(MediaItem.VideoFile f, FileMeta meta) {
        if (!meta.recognized) {
            // Unrecognised: show the raw file name, no numbers.
            f.episode = -1;
            f.episodeEnd = -1;
            f.special = false;
            f.specialLabel = null;
            f.airDate = null;
            f.episodeTitle = null;
            return;
        }
        if (meta.season >= 0) f.season = meta.season;      // null in the file: keep what the folder scan found
        f.episode = meta.episode;
        f.episodeEnd = meta.episodeEnd;
        f.special = meta.special;
        f.specialLabel = meta.specialLabel;
        f.airDate = meta.airDate;
        f.episodeTitle = meta.episodeTitle;
    }

    /** PROTOCOL.md §1.5 ordering: season (specials last), episode, air date, file name. */
    static void sortEpisodes(List<MediaItem.VideoFile> files) {
        final boolean regularSeasons = hasRegularSeason(files);
        Collections.sort(files, new Comparator<MediaItem.VideoFile>() {
            @Override public int compare(MediaItem.VideoFile a, MediaItem.VideoFile b) {
                int ra = rank(a, regularSeasons), rb = rank(b, regularSeasons);
                if (ra != rb) return ra < rb ? -1 : 1;
                if (a.season != b.season) return a.season < b.season ? -1 : 1;
                int ea = a.episode < 0 ? Integer.MAX_VALUE : a.episode;
                int eb = b.episode < 0 ? Integer.MAX_VALUE : b.episode;
                if (ea != eb) return ea < eb ? -1 : 1;
                String da = a.airDate == null ? "" : a.airDate;
                String db = b.airDate == null ? "" : b.airDate;
                if (!da.equals(db)) return da.compareTo(db);
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    /** 0 = regular episode, 1 = special (or season 0 next to regular seasons), 2 = no episode details (raw name). */
    private static int rank(MediaItem.VideoFile f, boolean regularSeasons) {
        if (!f.hasEpisodeLabel()) return 2;
        if (f.special || (f.season == 0 && regularSeasons)) return 1;
        return 0;
    }

    private static boolean hasRegularSeason(List<MediaItem.VideoFile> files) {
        for (MediaItem.VideoFile f : files) if (f.season > 0) return true;
        return false;
    }

    // ------------------------------------------------------------------ lookup helpers

    Folder folder(String key) {
        Folder f = folders.get(key);
        if (f != null) return f;
        String exact = foldersLower.get(key.toLowerCase(Locale.ROOT));
        return exact == null ? null : folders.get(exact);
    }

    static FileMeta file(Folder folder, String name) {
        String n = nfc(name);
        FileMeta m = folder.files.get(n);
        if (m != null) return m;
        for (Map.Entry<String, FileMeta> e : folder.files.entrySet()) {
            if (e.getKey().equalsIgnoreCase(n)) return e.getValue();
        }
        return null;
    }

    private String canonicalFolder(String key) {
        Folder f = folders.get(key);
        if (f != null) return key;
        String exact = foldersLower.get(key.toLowerCase(Locale.ROOT));
        return exact != null ? exact : key;
    }

    /** Folder key (relative path, NFC, no leading/trailing '/') of the folder holding {@code fileUrl}. */
    static String folderKeyOf(String fileUrl, String rootUrl) {
        int slash = fileUrl.lastIndexOf('/');
        if (slash < 0) return null;
        return relative(fileUrl.substring(0, slash), rootUrl);
    }

    static String relative(String folderUrlNoSlash, String rootUrl) {
        String root = rootUrl.endsWith("/") ? rootUrl.substring(0, rootUrl.length() - 1) : rootUrl;
        if (folderUrlNoSlash.equals(root)) return "";
        if (!folderUrlNoSlash.startsWith(root + "/")) return null;
        return nfc(trimSlashes(folderUrlNoSlash.substring(root.length() + 1)));
    }

    // ------------------------------------------------------------------ value helpers

    static String nfc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    private static String trimSlashes(String s) {
        String v = s.replace('\\', '/');
        while (v.startsWith("/")) v = v.substring(1);
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private static boolean isInt(Object o) {
        return (o instanceof Integer || o instanceof Long) && ((Number) o).longValue() == ((Number) o).intValue();
    }

    private static boolean validOptionalInt(Object o, int min, int max) {
        if (o == null || o == JSONObject.NULL) return true;
        if (!isInt(o)) return false;
        int v = ((Number) o).intValue();
        return v >= min && v <= max;
    }

    private static int intIn(Object o, int min, int max, int dflt) {
        if (!isInt(o)) return dflt;
        int v = ((Number) o).intValue();
        return v >= min && v <= max ? v : dflt;
    }

    private static String str(Object o, int maxLen) {
        if (!(o instanceof String)) return null;
        String s = ((String) o).trim();
        if (s.isEmpty() || s.length() > maxLen) return null;
        return s;
    }

    private static String nonEmpty(Object o) {
        return str(o, 4096);
    }

    /** A bare file name inside the folder; anything with a path separator or "..” is ignored. */
    private static String safeFileName(String s) {
        if (s == null || s.contains("/") || s.contains("\\") || s.equals("..") || s.equals(".")) return null;
        return s;
    }
}

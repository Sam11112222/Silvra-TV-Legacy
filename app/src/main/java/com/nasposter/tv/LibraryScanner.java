package com.nasposter.tv;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Walks a library folder and turns it into posters.
 * <ul>
 *   <li>A folder holding one video is a movie named after the folder.</li>
 *   <li>A folder with "Season N" sub-folders, a tvshow.nfo, or mostly S01E02-style files is a series.</li>
 *   <li>A folder holding several unrelated videos yields one movie per video (CD1/CD2 parts are merged).</li>
 * </ul>
 * Posters and .nfo metadata saved next to the videos (Kodi / Jellyfin / tinyMediaManager layout) are picked up.
 * Works the same for the SMB share and the AList server through {@link Vfs}; it only reads, never writes.
 * Episodes are never grouped across folders.
 */
public final class LibraryScanner {

    public interface Progress {
        void onProgress(int folders, int items, String current);
        boolean isCancelled();
    }

    private static final int MAX_DEPTH = 8;
    private static final int MAX_NFO_BYTES = 512 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String[] DIR_POSTERS = {
            "poster.jpg", "poster.jpeg", "poster.png", "folder.jpg", "folder.png", "cover.jpg", "cover.png",
            "movie.jpg", "show.jpg", "default.jpg"
    };
    private static final String[] NOT_POSTER = {"fanart", "backdrop", "banner", "logo", "clearart", "landscape", "thumb", "disc", "background"};

    private final Progress progress;
    private int folders;
    private final List<MediaItem> out = new ArrayList<>();
    private Vfs vfs;

    public LibraryScanner(Progress progress) {
        this.progress = progress;
    }

    public List<MediaItem> scan(String rootUrl) throws IOException {
        vfs = Sources.forUrl(rootUrl);
        if (!vfs.exists(rootUrl)) throw new IOException("Folder not found: " + rootUrl);
        scanDir(new Vfs.Entry(lastSegment(rootUrl), rootUrl, true, 0, 0), 0, true);
        markLocalPosters(out);
        return out;
    }

    private static String lastSegment(String dirUrl) {
        String u = stripSlash(dirUrl);
        return u.substring(u.lastIndexOf('/') + 1);
    }

    private static final class Listing {
        final List<Vfs.Entry> videos = new ArrayList<>();
        final List<Vfs.Entry> dirs = new ArrayList<>();
        final Map<String, String> images = new HashMap<>();  // lower-case name -> url
        final Map<String, String> nfos = new HashMap<>();
    }

    private Listing list(Vfs.Entry dir) throws IOException {
        Listing l = new Listing();
        List<Vfs.Entry> children;
        try {
            children = vfs.list(dir.url);
        } catch (IOException | RuntimeException e) {
            // Unreadable sub-folder (permissions, broken link): skip it rather than abort the scan.
            if (folders <= 1) throw e instanceof IOException ? (IOException) e : new IOException(String.valueOf(e.getMessage()), e);
            return l;
        }
        for (Vfs.Entry c : children) {
            String name = c.name;
            if (c.dir) {
                if (!(name.startsWith(".") || name.startsWith("@") || name.startsWith("#") || name.startsWith("$") || TitleParser.isExtrasDir(name))) {
                    l.dirs.add(c);
                }
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            String ext = TitleParser.extension(name);
            if (!name.startsWith(".") && TitleParser.isVideo(name) && !TitleParser.isSample(name)) {
                l.videos.add(c);
                continue;
            }
            if (!name.startsWith(".")) {
                if (ext.equals("jpg") || ext.equals("jpeg") || ext.equals("png") || ext.equals("webp")) {
                    l.images.put(lower, c.url);
                } else if (ext.equals("nfo")) {
                    l.nfos.put(lower, c.url);
                }
            }
        }
        Comparator<Vfs.Entry> byName = new Comparator<Vfs.Entry>() {
            @Override public int compare(Vfs.Entry a, Vfs.Entry b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        };
        Collections.sort(l.videos, byName);
        Collections.sort(l.dirs, byName);
        return l;
    }

    private void scanDir(Vfs.Entry dir, int depth, boolean isRoot) throws IOException {
        if (progress != null && progress.isCancelled()) return;
        folders++;
        String dirName = dir.name;
        if (progress != null) progress.onProgress(folders, out.size(), dirName);
        Listing l = list(dir);
        scanListing(dir, dirName, l, depth, isRoot);
    }

    private void scanListing(Vfs.Entry dir, String dirName, Listing l, int depth, boolean isRoot) throws IOException {
        List<Vfs.Entry> seasonDirs = new ArrayList<>();
        List<Vfs.Entry> otherDirs = new ArrayList<>();
        for (Vfs.Entry d : l.dirs) {
            if (TitleParser.isSeasonDir(d.name)) seasonDirs.add(d);
            else otherDirs.add(d);
        }
        int episodeLike = 0;
        for (Vfs.Entry v : l.videos) if (TitleParser.episode(v.name) >= 0) episodeLike++;
        boolean series = !seasonDirs.isEmpty()
                || l.nfos.containsKey("tvshow.nfo")
                || (l.videos.size() >= 2 && episodeLike >= Math.max(2, (int) Math.ceil(l.videos.size() * 0.6)));

        if (series) {
            out.add(buildSeries(dir, dirName, l, seasonDirs));
        } else if (l.videos.size() == 1 && !isRoot) {
            out.add(buildMovieFromFolder(dirName, l));
        } else if (!l.videos.isEmpty()) {
            buildMoviesFromFiles(l);
        }

        if (depth < MAX_DEPTH) {
            List<Vfs.Entry> recurse = series ? otherDirs : l.dirs;
            for (Vfs.Entry d : recurse) scanDir(d, depth + 1, false);
        }
    }

    // ------------------------------------------------------------------ builders

    private MediaItem buildSeries(Vfs.Entry dir, String dirName, Listing l, List<Vfs.Entry> seasonDirs) throws IOException {
        MediaItem m = new MediaItem();
        m.type = MediaItem.TYPE_SERIES;
        m.id = dir.url;
        applyNfo(m, l.nfos.get("tvshow.nfo"));
        if (m.title == null) m.title = TitleParser.cleanTitle(dirName);
        if (m.year == 0) m.year = TitleParser.year(dirName);
        m.posterUrl = findDirPoster(l, null);

        for (Vfs.Entry v : l.videos) m.files.add(videoFile(v, 0));
        for (Vfs.Entry sd : seasonDirs) {
            int seasonNo = TitleParser.seasonFromDir(sd.name);
            Listing sl = list(sd);
            for (Vfs.Entry v : sl.videos) m.files.add(videoFile(v, seasonNo));
            if (m.posterUrl == null) m.posterUrl = findDirPoster(sl, null);
        }
        Collections.sort(m.files, new Comparator<MediaItem.VideoFile>() {
            @Override public int compare(MediaItem.VideoFile a, MediaItem.VideoFile b) {
                if (a.season != b.season) return a.season < b.season ? -1 : 1;
                if (a.episode != b.episode) return a.episode < b.episode ? -1 : 1;
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        m.addedAt = newest(m);
        return m;
    }

    private MediaItem buildMovieFromFolder(String dirName, Listing l) {
        Vfs.Entry v = l.videos.get(0);
        String base = TitleParser.stripExtension(v.name).toLowerCase(Locale.ROOT);
        MediaItem m = new MediaItem();
        m.type = MediaItem.TYPE_MOVIE;
        m.id = v.url;
        String nfo = l.nfos.get(base + ".nfo");
        if (nfo == null) nfo = l.nfos.get("movie.nfo");
        if (nfo == null && l.nfos.size() == 1) nfo = l.nfos.values().iterator().next();
        applyNfo(m, nfo);
        if (m.title == null) {
            String fromDir = TitleParser.cleanTitle(dirName);
            m.title = fromDir.isEmpty() ? TitleParser.cleanTitle(v.name) : fromDir;
        }
        if (m.year == 0) m.year = TitleParser.year(dirName);
        if (m.year == 0) m.year = TitleParser.year(v.name);
        m.posterUrl = findDirPoster(l, base);
        m.files.add(videoFile(v, 0));
        m.addedAt = newest(m);
        return m;
    }

    private void buildMoviesFromFiles(Listing l) {
        Map<String, List<Vfs.Entry>> groups = new LinkedHashMap<>();
        for (Vfs.Entry v : l.videos) {
            String key = TitleParser.cleanTitle(stripPart(v.name)).toLowerCase(Locale.ROOT);
            List<Vfs.Entry> g = groups.get(key);
            if (g == null) {
                g = new ArrayList<>();
                groups.put(key, g);
            }
            g.add(v);
        }
        for (List<Vfs.Entry> g : groups.values()) {
            Vfs.Entry first = g.get(0);
            String base = TitleParser.stripExtension(first.name).toLowerCase(Locale.ROOT);
            String movieBase = stripPart(first.name).toLowerCase(Locale.ROOT);   // "movie" for "Movie CD1.mkv"
            MediaItem m = new MediaItem();
            m.type = MediaItem.TYPE_MOVIE;
            m.id = first.url;
            String nfo = l.nfos.get(base + ".nfo");
            if (nfo == null) nfo = l.nfos.get(movieBase + ".nfo");
            applyNfo(m, nfo);
            if (m.title == null) m.title = TitleParser.cleanTitle(stripPart(first.name));
            if (m.year == 0) m.year = TitleParser.year(first.name);
            m.posterUrl = findFilePoster(l, base);
            if (m.posterUrl == null) m.posterUrl = findFilePoster(l, movieBase);
            for (Vfs.Entry v : g) m.files.add(videoFile(v, 0));
            m.addedAt = newest(m);
            out.add(m);
        }
    }

    private static String stripPart(String name) {
        return TitleParser.stripExtension(name).replaceAll("(?i)[ ._\\-]*(cd|part|disc|disk|pt)[ ._\\-]?\\d{1,2}$", "");
    }

    private final Map<String, Long> modified = new HashMap<>();

    private MediaItem.VideoFile videoFile(Vfs.Entry v, int seasonFromDir) {
        MediaItem.VideoFile f = new MediaItem.VideoFile();
        f.url = v.url;
        f.name = v.name;
        f.size = v.size;
        int s = TitleParser.season(f.name);
        f.season = s > 0 ? s : seasonFromDir;
        f.episode = TitleParser.episode(f.name);
        modified.put(f.url, v.modified);
        return f;
    }

    private long newest(MediaItem m) {
        long t = 0;
        for (MediaItem.VideoFile f : m.files) {
            Long x = modified.get(f.url);
            if (x != null && x > t) t = x;
        }
        return t;
    }

    private static void markLocalPosters(List<MediaItem> items) {
        for (MediaItem m : items) m.localPoster = m.posterUrl != null;
    }

    private void applyNfo(MediaItem m, String nfoUrl) {
        if (nfoUrl == null) return;
        try {
            NfoParser n = NfoParser.parse(new String(vfs.readAll(nfoUrl, MAX_NFO_BYTES), UTF8));
            m.hasNfo = n.title != null || n.plot != null;
            if (n.title != null) m.title = n.title;
            if (n.originalTitle != null && !n.originalTitle.equals(n.title)) m.originalTitle = n.originalTitle;
            if (n.year > 0) m.year = n.year;
            m.plot = n.plot;
            m.rating = n.rating;
            if (!n.genres.isEmpty()) {
                StringBuilder b = new StringBuilder();
                for (String g : n.genres) {
                    if (b.length() > 0) b.append(" / ");
                    b.append(g);
                }
                m.genres = b.toString();
            }
        } catch (Throwable ignored) {
            // A broken NFO only costs metadata; the file name is still used.
        }
    }

    /** Poster for a folder-based item; {@code base} is the video's lower-case base name, may be null. */
    private static String findDirPoster(Listing l, String base) {
        if (base != null) {
            String p = findFilePoster(l, base);
            if (p != null) return p;
        }
        for (String n : DIR_POSTERS) {
            String u = l.images.get(n);
            if (u != null) return u;
        }
        String fallback = null;
        for (Map.Entry<String, String> e : l.images.entrySet()) {
            String n = e.getKey();
            if (n.contains("poster")) return e.getValue();
            if (fallback == null && !isNonPoster(n)) fallback = e.getValue();
        }
        return fallback;
    }

    private static String findFilePoster(Listing l, String base) {
        String[] names = {base + "-poster.jpg", base + "-poster.png", base + ".poster.jpg", base + ".jpg", base + ".png", base + ".jpeg"};
        for (String n : names) {
            String u = l.images.get(n);
            if (u != null) return u;
        }
        return null;
    }

    private static boolean isNonPoster(String name) {
        for (String n : NOT_POSTER) if (name.contains(n)) return true;
        return false;
    }

    private static String stripSlash(String name) {
        return name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
    }
}

package com.nasposter.tv;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns release-style file and folder names into display titles, years and episode numbers. Pure Java. */
public final class TitleParser {

    private TitleParser() {}

    private static final String[] VIDEO_EXT = {
            "mkv", "mp4", "m4v", "avi", "ts", "m2ts", "mts", "mov", "wmv", "flv", "webm",
            "rmvb", "rm", "mpg", "mpeg", "vob", "3gp", "iso"
    };

    private static final Pattern YEAR = Pattern.compile("(?<![0-9])(19[0-9][0-9]|20[0-9][0-9])(?![0-9])");
    private static final Pattern SXXEYY = Pattern.compile("(?i)S(\\d{1,2})[ ._-]?E(\\d{1,3})");
    private static final Pattern NXN = Pattern.compile("(?i)(?<![0-9])(\\d{1,2})x(\\d{2,3})(?![0-9])");
    private static final Pattern CN_EP = Pattern.compile("第\\s*(\\d{1,4})\\s*[集话話期]");
    private static final Pattern EP = Pattern.compile("(?i)(?:^|[ ._\\-\\[(])(?:EP?|Episode)[ ._-]?(\\d{1,4})(?![0-9])");
    private static final Pattern BRACKET_EP = Pattern.compile("[\\[【(（]\\s*(\\d{1,4})\\s*(?:v\\d)?\\s*[\\]】)）]");
    /** "01.mkv", "01 Pilot", "3 - Pilot": a zero-padded number, or one followed by " - " or nothing. Not "12 Monkeys". */
    private static final Pattern LEADING_NUM = Pattern.compile("^(?:(0\\d{1,3})(?![0-9])|(\\d{1,4})(?=\\s*$|\\s+-\\s))");
    private static final Pattern SEASON_DIR = Pattern.compile(
            "(?i)^(?:season|series|s)[ ._-]?(\\d{1,2})$|^第\\s*([0-9一二三四五六七八九十]+)\\s*季$|^specials?$");
    private static final Pattern EXTRAS_DIR = Pattern.compile(
            "(?i)^(extras?|featurettes?|trailers?|behind the scenes|deleted scenes|interviews?|samples?|subs?|subtitles?|字幕|花絮|预告|@eadir|\\.?recycle|#recycle|\\$recycle\\.bin)$");
    /** Tokens after which a release name stops being the title. */
    private static final Pattern JUNK = Pattern.compile(
            "(?i)(?:^|[ ._\\-\\[(])(2160p|1080[pi]|720p|576p|480p|4k|uhd|hdr10?|dv|dolby ?vision|bluray|blu-ray|bdrip|brrip|"
                    + "web-?dl|web-?rip|webrip|hdtv|dvdrip|hdrip|remux|x26[45]|h\\.?26[45]|hevc|avc|aac|ac3|e?ac-?3|dts|truehd|atmos|"
                    + "10bit|8bit|imax|proper|repack|extended|unrated|complete|中字|国语|粤语|双语|中英)(?=$|[ ._\\-\\])])");

    public static boolean isVideo(String fileName) {
        String ext = extension(fileName);
        for (String e : VIDEO_EXT) if (e.equals(ext)) return true;
        return false;
    }

    public static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 ? fileName : fileName.substring(0, dot);
    }

    public static boolean isSeasonDir(String dirName) {
        return SEASON_DIR.matcher(dirName.trim()).matches();
    }

    public static boolean isExtrasDir(String dirName) {
        return EXTRAS_DIR.matcher(dirName.trim()).matches();
    }

    public static boolean isSample(String fileName) {
        String n = stripExtension(fileName).toLowerCase(Locale.ROOT);
        return n.equals("sample") || n.endsWith("-sample") || n.endsWith(".sample") || n.startsWith("sample-");
    }

    /**
     * Release year, or 0. When several years appear the last one wins ("Blade.Runner.2049.2017" -> 2017);
     * a year that opens the name is only used when nothing else is found ("1917" -> 1917).
     */
    public static int year(String name) {
        int[] y = lastYear(name);
        return y == null ? 0 : y[0];
    }

    /** {year, startIndex} of the release year, or null. */
    private static int[] lastYear(String name) {
        Matcher m = YEAR.matcher(name);
        int[] first = null;
        int[] last = null;
        while (m.find()) {
            int[] hit = {Integer.parseInt(m.group(1)), m.start()};
            if (first == null) first = hit;
            if (m.start() > 0) last = hit;
        }
        return last != null ? last : first;
    }

    /** Season number from "S02E05" / "2x05" style names; 0 when absent. */
    public static int season(String name) {
        Matcher m = SXXEYY.matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = NXN.matcher(name);
        if (m.find()) return Integer.parseInt(m.group(1));
        return 0;
    }

    /** Season number from a folder name such as "Season 2", "S02" or "第二季"; 0 when absent. */
    public static int seasonFromDir(String dirName) {
        Matcher m = SEASON_DIR.matcher(dirName.trim());
        if (!m.matches()) return 0;
        if (m.group(1) != null) return Integer.parseInt(m.group(1));
        if (m.group(2) != null) return chineseNumber(m.group(2));
        return 0; // specials
    }

    /** Episode number, or -1 when the name does not look like an episode. */
    public static int episode(String name) {
        String base = stripExtension(name);
        Matcher m = SXXEYY.matcher(base);
        if (m.find()) return Integer.parseInt(m.group(2));
        m = NXN.matcher(base);
        if (m.find()) return Integer.parseInt(m.group(2));
        m = CN_EP.matcher(base);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = EP.matcher(base);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = BRACKET_EP.matcher(base);
        while (m.find()) {
            int n = Integer.parseInt(m.group(1));
            if (n < 1900 || n > 2100) return n;   // [1080] is not an episode either, but rare in brackets
        }
        m = LEADING_NUM.matcher(base.trim());
        if (m.find()) {
            int n = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
            if (n < 1900) return n;
        }
        return -1;
    }

    /** Human title from a release name: "The.Matrix.1999.1080p.BluRay.x264" -> "The Matrix". */
    public static String cleanTitle(String raw) {
        String s = stripExtension(raw);
        // Drop leading release-group tags like "[Group]" or "【字幕组】".
        s = s.replaceAll("^\\s*[\\[【][^\\]】]*[\\]】]\\s*", "");
        s = s.replace('_', ' ');
        if (!s.contains(" ")) s = s.replace('.', ' ');
        s = s.replaceAll("\\s+", " ").trim();

        int cut = s.length();
        Matcher m = SXXEYY.matcher(s);
        if (m.find()) cut = Math.min(cut, m.start());
        m = JUNK.matcher(s);
        if (m.find()) cut = Math.min(cut, m.start());
        int[] y = lastYear(s);
        if (y != null && y[1] > 0) cut = Math.min(cut, y[1]);
        String t = s.substring(0, cut);
        t = t.replaceAll("[\\[(（【]\\s*$", "");
        t = t.replaceAll("[\\s\\-–—._:：,(\\[]+$", "").trim();
        // Remove bracketed leftovers anywhere, e.g. "Title [中字]".
        t = t.replaceAll("\\s*[\\[【][^\\]】]*[\\]】]\\s*", " ").trim();
        if (t.isEmpty()) t = stripExtension(raw).trim();
        return t;
    }

    /**
     * Search queries for an online lookup, best first. Mixed names such as "奥德赛 The Odyssey" are also
     * tried as their Chinese part and their Latin part, since databases index them separately.
     */
    public static java.util.List<String> lookupQueries(String title) {
        java.util.List<String> q = new java.util.ArrayList<>();
        if (title == null) return q;
        String t = title.trim();
        addQuery(q, t);
        String cjk = t.replaceAll("[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}0-9：:·\\s]+", " ").replaceAll("\\s+", " ").trim();
        String latin = t.replaceAll("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}：·]+", " ").replaceAll("\\s+", " ").trim();
        if (cjk.matches(".*[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}].*")) addQuery(q, cjk);
        if (latin.matches(".*[A-Za-z]{2,}.*")) addQuery(q, latin);
        return q;
    }

    private static void addQuery(java.util.List<String> q, String s) {
        String v = s.replaceAll("^[\\s\\-–—:：.]+|[\\s\\-–—:：.]+$", "");
        if (v.length() >= 1 && !q.contains(v)) q.add(v);
    }

    static int chineseNumber(String s) {
        if (s.matches("\\d+")) return Integer.parseInt(s);
        String digits = "零一二三四五六七八九";
        int result = 0;
        int current = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '十') {
                result += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else {
                int d = digits.indexOf(c);
                if (d >= 0) current = d;
            }
        }
        return result + current;
    }
}

package com.nasposter.tv;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal reader for Kodi / Jellyfin / tinyMediaManager style .nfo files (movie.nfo, tvshow.nfo, name.nfo).
 * Only top-level text fields are read; pure Java so it can be unit tested on the PC.
 */
public final class NfoParser {

    public String title;
    public String originalTitle;
    public int year;
    public String plot;
    public double rating;
    public final List<String> genres = new ArrayList<>();

    private NfoParser() {}

    public static NfoParser parse(String xml) {
        NfoParser n = new NfoParser();
        if (xml == null) return n;
        // Ignore nested <actor>/<set>/<ratings> blocks so their <name>/<value> tags do not leak.
        String top = xml.replaceAll("(?is)<(actor|set|ratings|fileinfo|thumb|fanart|uniqueid)\\b.*?</\\1>", "");
        n.title = text(top, "title");
        n.originalTitle = text(top, "originaltitle");
        String y = text(top, "year");
        if (y == null) y = text(top, "premiered");
        if (y == null) y = text(top, "aired");
        if (y != null) {
            Matcher m = Pattern.compile("(19|20)\\d\\d").matcher(y);
            if (m.find()) n.year = Integer.parseInt(m.group());
        }
        n.plot = text(top, "plot");
        if (n.plot == null) n.plot = text(top, "outline");
        String r = text(top, "rating");
        if (r == null) {
            // Newer Kodi format: <ratings><rating><value>7.8</value></rating></ratings>
            Matcher m = Pattern.compile("(?is)<value>\\s*([0-9.]+)\\s*</value>").matcher(xml);
            if (m.find()) r = m.group(1);
        }
        if (r != null) {
            try { n.rating = Double.parseDouble(r.trim()); } catch (NumberFormatException ignored) { }
        }
        Matcher g = Pattern.compile("(?is)<genre>(.*?)</genre>").matcher(top);
        while (g.find()) {
            String v = clean(g.group(1));
            if (!v.isEmpty() && !n.genres.contains(v)) n.genres.add(v);
        }
        return n;
    }

    private static String text(String xml, String tag) {
        Matcher m = Pattern.compile("(?is)<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">").matcher(xml);
        if (!m.find()) return null;
        String v = clean(m.group(1));
        return v.isEmpty() ? null : v;
    }

    static String clean(String s) {
        String v = s.trim();
        if (v.startsWith("<![CDATA[") && v.endsWith("]]>")) {
            return v.substring(9, v.length() - 3).trim();
        }
        v = v.replaceAll("<[^>]+>", "");
        v = v.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&");
        return v.trim();
    }
}

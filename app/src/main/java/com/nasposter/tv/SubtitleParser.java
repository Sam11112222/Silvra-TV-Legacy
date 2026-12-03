package com.nasposter.tv;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses external text subtitles (SRT, WebVTT, ASS/SSA) into timed cues for the built-in overlay of the TV's own
 * player. ASS/SSA styling is dropped (plain text only); full styling needs the software engine. Pure Java.
 */
public final class SubtitleParser {

    public static final class Cue {
        public final long start;
        public final long end;
        public final String text;

        Cue(long start, long end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    private static final Pattern SRT_TIME = Pattern.compile(
            "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})");
    private static final Pattern VTT_TIME = Pattern.compile(
            "(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})\\.(\\d{1,3})\\s*-->\\s*(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})\\.(\\d{1,3})");
    private static final Pattern ASS_TIME = Pattern.compile("(\\d+):(\\d{2}):(\\d{2})[.:](\\d{1,2})");
    private static final Pattern TAGS = Pattern.compile("<[^>]{1,64}>");
    private static final Pattern ASS_OVERRIDE = Pattern.compile("\\{[^}]*\\}");
    private static final int MAX_CUES = 20000;

    private SubtitleParser() {}

    /** Decodes subtitle bytes: BOM first, then strict UTF-8, then GB18030 (covers GBK/GB2312), then Big5, then Latin-1. */
    public static String decode(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String(b, 3, b.length - 3, Charset.forName("UTF-8"));
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
        }
        for (String cs : new String[]{"UTF-8", "GB18030", "Big5"}) {
            try {
                return Charset.forName(cs).newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(b)).toString();
            } catch (CharacterCodingException | RuntimeException ignored) {
                // try the next charset
            }
        }
        return new String(b, Charset.forName("ISO-8859-1"));
    }

    /** Parses text in the given format ("srt", "vtt", "ass", "ssa"; null = detect). Never throws. */
    public static List<Cue> parse(String text, String format) {
        List<Cue> cues = new ArrayList<>();
        try {
            String t = text.replace("\r\n", "\n").replace('\r', '\n');
            String f = format == null ? "" : format.toLowerCase(Locale.ROOT);
            if (f.equals("ass") || f.equals("ssa") || t.contains("[Events]")) {
                parseAss(t, cues);
            } else if (f.equals("vtt") || t.startsWith("WEBVTT")) {
                parseTimed(t, VTT_TIME, cues);
            } else {
                parseTimed(t, SRT_TIME, cues);
            }
            Collections.sort(cues, new Comparator<Cue>() {
                @Override public int compare(Cue a, Cue b) {
                    return a.start < b.start ? -1 : a.start > b.start ? 1 : 0;
                }
            });
        } catch (Throwable ignored) {
            // A broken subtitle file only costs subtitles.
        }
        return cues;
    }

    private static void parseTimed(String t, Pattern time, List<Cue> out) {
        String[] lines = t.split("\n");
        int i = 0;
        while (i < lines.length && out.size() < MAX_CUES) {
            Matcher m = time.matcher(lines[i]);
            if (!m.find()) {
                i++;
                continue;
            }
            // Both patterns use the same groups: hours (optional in VTT), minutes, seconds, fraction.
            long start = ms(m.group(1), m.group(2), m.group(3), m.group(4));
            long end = ms(m.group(5), m.group(6), m.group(7), m.group(8));
            StringBuilder b = new StringBuilder();
            i++;
            while (i < lines.length && !lines[i].trim().isEmpty()) {
                if (time.matcher(lines[i]).find()) break;
                if (b.length() > 0) b.append('\n');
                b.append(lines[i].trim());
                i++;
            }
            String text = clean(b.toString());
            if (!text.isEmpty() && end > start) out.add(new Cue(start, end, text));
        }
    }

    private static void parseAss(String t, List<Cue> out) {
        int startCol = 1, endCol = 2, textCol = 9;
        boolean inEvents = false;
        for (String line : t.split("\n")) {
            String l = line.trim();
            if (l.startsWith("[")) {
                inEvents = l.equalsIgnoreCase("[Events]");
                continue;
            }
            if (!inEvents) continue;
            if (l.regionMatches(true, 0, "Format:", 0, 7)) {
                String[] cols = l.substring(7).split(",");
                for (int c = 0; c < cols.length; c++) {
                    String name = cols[c].trim().toLowerCase(Locale.ROOT);
                    if (name.equals("start")) startCol = c;
                    else if (name.equals("end")) endCol = c;
                    else if (name.equals("text")) textCol = c;
                }
                continue;
            }
            if (!l.regionMatches(true, 0, "Dialogue:", 0, 9)) continue;
            String[] parts = l.substring(9).split(",", textCol + 1);
            if (parts.length <= textCol) continue;
            long start = assTime(parts[startCol].trim());
            long end = assTime(parts[endCol].trim());
            String text = clean(ASS_OVERRIDE.matcher(parts[textCol]).replaceAll("")
                    .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " "));
            if (start >= 0 && end > start && !text.isEmpty()) out.add(new Cue(start, end, text));
            if (out.size() >= MAX_CUES) break;
        }
    }

    private static long assTime(String s) {
        Matcher m = ASS_TIME.matcher(s);
        if (!m.find()) return -1;
        String cs = m.group(4);
        long frac = Long.parseLong(cs) * (cs.length() == 1 ? 100 : 10);
        return ((Long.parseLong(m.group(1)) * 60 + Long.parseLong(m.group(2))) * 60 + Long.parseLong(m.group(3))) * 1000 + frac;
    }

    private static long ms(String h, String m, String s, String f) {
        long hh = h == null ? 0 : Long.parseLong(h);
        long frac = Long.parseLong(f);
        if (f.length() == 1) frac *= 100;
        else if (f.length() == 2) frac *= 10;
        return ((hh * 60 + Long.parseLong(m)) * 60 + Long.parseLong(s)) * 1000 + frac;
    }

    private static String clean(String s) {
        return TAGS.matcher(s).replaceAll("").trim();
    }

    /** Index of the cue showing at {@code pos}, or -1. Cues must be sorted by start. */
    public static int find(List<Cue> cues, long pos) {
        int lo = 0, hi = cues.size() - 1, best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (cues.get(mid).start <= pos) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        // Overlapping cues: walk back a little to find one that still covers pos.
        for (int i = best; i >= 0 && i > best - 8; i--) {
            if (cues.get(i).end > pos && cues.get(i).start <= pos) return i;
        }
        return -1;
    }
}

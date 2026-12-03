package com.nasposter.tv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Decides whether a file can play on this TV, from the file's tracks and the TV's decoder list.
 * Pure Java (no android.* imports) so every rule is unit tested on the PC.
 */
public final class CodecRules {

    private CodecRules() {}

    // ---------------------------------------------------------------- data

    /** One decoder the TV reports through MediaCodecList. */
    public static final class Decoder {
        public final String name;
        public final String mime;
        public final boolean hardware;
        /** OR of MediaCodecInfo.CodecProfileLevel profile constants, 0 if not reported. */
        public final int profileMask;
        /** Highest MediaCodecInfo.CodecProfileLevel level constant reported, 0 if not reported. */
        public final int maxLevel;

        public Decoder(String name, String mime, boolean hardware, int profileMask, int maxLevel) {
            this.name = name;
            this.mime = normalizeMime(mime);
            this.hardware = hardware;
            this.profileMask = profileMask;
            this.maxLevel = maxLevel;
        }
    }

    /** What the TV can decode, keyed by normalized MIME type. */
    public static final class DeviceProfile {
        public final Map<String, List<Decoder>> decoders = new LinkedHashMap<>();
        public int displayWidth;
        public int displayHeight;

        public void add(Decoder d) {
            List<Decoder> list = decoders.get(d.mime);
            if (list == null) {
                list = new ArrayList<>();
                decoders.put(d.mime, list);
            }
            list.add(d);
        }

        public boolean has(String mime) {
            List<Decoder> l = decoders.get(normalizeMime(mime));
            return l != null && !l.isEmpty();
        }

        public List<Decoder> get(String mime) {
            List<Decoder> l = decoders.get(normalizeMime(mime));
            return l == null ? new ArrayList<Decoder>() : l;
        }

        public boolean hasHardware(String mime) {
            for (Decoder d : get(mime)) if (d.hardware) return true;
            return false;
        }
    }

    /** One track as MediaExtractor reports it. */
    public static final class Track {
        public final String mime;
        public int width;
        public int height;
        public int channels;
        public int sampleRate;
        public String language;
        /** codec-specific data #0 (SPS for H.264, VPS/SPS/PPS for H.265), may be null. */
        public byte[] csd0;

        public Track(String mime) {
            this.mime = normalizeMime(mime);
        }

        public boolean isVideo() { return mime.startsWith("video/"); }
        public boolean isAudio() { return mime.startsWith("audio/"); }
    }

    public enum Severity { OK, WARN, BLOCK }

    /** A finding. The UI turns {@code code} + {@code args} into localized text. */
    public static final class Issue {
        public final Severity severity;
        public final String code;
        public final Object[] args;

        Issue(Severity severity, String code, Object... args) {
            this.severity = severity;
            this.code = code;
            this.args = args;
        }

        @Override public String toString() {
            StringBuilder b = new StringBuilder(severity + " " + code);
            for (Object a : args) b.append(' ').append(a);
            return b.toString();
        }
    }

    public static final class Verdict {
        public final List<Issue> issues = new ArrayList<>();
        /** Index among the file's audio tracks (0-based) to select, or -1 to keep the default. */
        public int preferredAudioIndex = -1;

        public Severity severity() {
            Severity s = Severity.OK;
            for (Issue i : issues) if (i.severity.ordinal() > s.ordinal()) s = i.severity;
            return s;
        }

        public boolean has(String code) {
            for (Issue i : issues) if (i.code.equals(code)) return true;
            return false;
        }
    }

    // Issue codes (mapped to strings in PlaybackCheckDialog)
    public static final String CONTAINER_UNREADABLE = "CONTAINER_UNREADABLE";
    public static final String PROBE_FAILED = "PROBE_FAILED";
    public static final String NO_VIDEO_TRACK = "NO_VIDEO_TRACK";
    public static final String VIDEO_NO_DECODER = "VIDEO_NO_DECODER";
    public static final String VIDEO_UNSUPPORTED_PROFILE = "VIDEO_UNSUPPORTED_PROFILE";
    public static final String VIDEO_TOO_LARGE = "VIDEO_TOO_LARGE";
    public static final String VIDEO_LEVEL_HIGH = "VIDEO_LEVEL_HIGH";
    public static final String VIDEO_SOFTWARE_ONLY = "VIDEO_SOFTWARE_ONLY";
    public static final String NO_AUDIO_TRACK = "NO_AUDIO_TRACK";
    public static final String AUDIO_NO_DECODER = "AUDIO_NO_DECODER";
    public static final String AUDIO_SWITCHED = "AUDIO_SWITCHED";
    public static final String HIGH_BITRATE = "HIGH_BITRATE";

    // ------------------------------------------------- MediaCodecInfo constants (values fixed by the Android API)

    static final int AVC_PROFILE_HIGH10 = 0x10;
    static final int AVC_PROFILE_HIGH422 = 0x20;
    static final int AVC_PROFILE_HIGH444 = 0x40;
    static final int HEVC_PROFILE_MAIN10 = 0x2;
    static final int HEVC_PROFILE_MAIN10_HDR10 = 0x1000;

    /** AVC level constants in ascending order with their level_idc, max frame size (macroblocks) and max MB/s. */
    private static final int[][] AVC_LEVELS = {
            // constant, level_idc*10 (e.g. 41 = 4.1), maxFS, maxMBPS
            {0x1, 10, 99, 1485}, {0x2, 9, 99, 1485}, {0x4, 11, 396, 3000}, {0x8, 12, 396, 6000},
            {0x10, 13, 396, 11880}, {0x20, 20, 396, 11880}, {0x40, 21, 792, 19800}, {0x80, 22, 1620, 20250},
            {0x100, 30, 1620, 40500}, {0x200, 31, 3600, 108000}, {0x400, 32, 5120, 216000},
            {0x800, 40, 8192, 245760}, {0x1000, 41, 8192, 245760}, {0x2000, 42, 8704, 522240},
            {0x4000, 50, 22080, 589824}, {0x8000, 51, 36864, 983040}, {0x10000, 52, 36864, 2073600},
            {0x20000, 60, 139264, 4177920}, {0x40000, 61, 139264, 8355840}, {0x80000, 62, 139264, 16711680},
    };

    /** HEVC main-tier level constants (high tier = constant << 1) with level_idc (30 x level) and max luma picture size. */
    private static final int[][] HEVC_LEVELS = {
            {0x1, 30, 36864}, {0x4, 60, 122880}, {0x10, 63, 245760}, {0x40, 90, 552960}, {0x100, 93, 983040},
            {0x400, 120, 2228224}, {0x1000, 123, 2228224}, {0x4000, 150, 8912896}, {0x10000, 153, 8912896},
            {0x40000, 156, 8912896}, {0x100000, 180, 35651584}, {0x400000, 183, 35651584}, {0x1000000, 186, 35651584},
    };

    // ---------------------------------------------------------------- helpers

    public static String normalizeMime(String mime) {
        if (mime == null) return "";
        String m = mime.trim().toLowerCase(Locale.ROOT);
        switch (m) {
            case "audio/x-ac3": case "audio/ac-3": return "audio/ac3";
            case "audio/x-eac3": case "audio/e-ac3": case "audio/ec3": return "audio/eac3";
            case "audio/x-dts": case "audio/dts": return "audio/vnd.dts";
            case "audio/dts-hd": case "audio/x-dts-hd": return "audio/vnd.dts.hd";
            case "audio/truehd": case "audio/x-truehd": return "audio/true-hd";
            case "audio/aac": case "audio/x-aac": return "audio/mp4a-latm";
            case "audio/mp3": case "audio/x-mp3": return "audio/mpeg";
            case "video/h264": case "video/x-h264": return "video/avc";
            case "video/h265": case "video/x-hevc": return "video/hevc";
            case "video/vp8": return "video/x-vnd.on2.vp8";
            case "video/vp9": return "video/x-vnd.on2.vp9";
            case "video/mpeg2v": case "video/mpeg-2": return "video/mpeg2";
            default: return m;
        }
    }

    /** Friendly codec name for messages. */
    public static String codecName(String mime) {
        switch (normalizeMime(mime)) {
            case "video/avc": return "H.264";
            case "video/hevc": return "H.265/HEVC";
            case "video/x-vnd.on2.vp8": return "VP8";
            case "video/x-vnd.on2.vp9": return "VP9";
            case "video/av01": return "AV1";
            case "video/mp4v-es": return "MPEG-4";
            case "video/3gpp": return "H.263";
            case "video/mpeg2": return "MPEG-2";
            case "video/x-ms-wmv": case "video/wvc1": case "video/vc1": return "VC-1/WMV";
            case "audio/mp4a-latm": return "AAC";
            case "audio/mpeg": return "MP3";
            case "audio/ac3": return "Dolby AC3";
            case "audio/eac3": return "Dolby E-AC3";
            case "audio/eac3-joc": return "Dolby Atmos (E-AC3)";
            case "audio/vnd.dts": return "DTS";
            case "audio/vnd.dts.hd": return "DTS-HD";
            case "audio/true-hd": return "Dolby TrueHD";
            case "audio/vorbis": return "Vorbis";
            case "audio/opus": return "Opus";
            case "audio/flac": return "FLAC";
            case "audio/raw": return "PCM";
            default: return mime;
        }
    }

    /** H.264 profile_idc / level_idc from an SPS (Annex B or raw). Returns {profileIdc, levelIdc} or null. */
    public static int[] parseAvcSps(byte[] csd) {
        if (csd == null) return null;
        int i = skipStartCode(csd, 0);
        if (i + 3 >= csd.length) return null;
        if ((csd[i] & 0x1F) != 7) return null;          // not an SPS NAL
        return new int[]{csd[i + 1] & 0xFF, csd[i + 3] & 0xFF};
    }

    /** H.265 general_profile_idc / general_level_idc from the first VPS or SPS in csd-0. Returns {profile, level} or null. */
    public static int[] parseHevcProfile(byte[] csd) {
        if (csd == null) return null;
        if (csd.length >= 13 && csd[0] == 1) {
            // ISO/IEC 14496-15 hvcC record: byte 1 = profile_space/tier/profile_idc, byte 12 = level_idc
            return new int[]{csd[1] & 0x1F, csd[12] & 0xFF};
        }
        int i = skipStartCode(csd, 0);
        if (i + 2 >= csd.length) return null;
        int nalType = (csd[i] >> 1) & 0x3F;
        int ptl;
        if (nalType == 32) ptl = i + 2 + 4;       // VPS: 2-byte NAL header, 4 bytes of VPS fields
        else if (nalType == 33) ptl = i + 2 + 1;  // SPS: 2-byte NAL header, 1 byte of SPS fields
        else return null;
        if (ptl + 11 >= csd.length) return null;
        int profile = csd[ptl] & 0x1F;
        int level = csd[ptl + 11] & 0xFF;
        return new int[]{profile, level};
    }

    private static int skipStartCode(byte[] b, int from) {
        if (b.length >= from + 4 && b[from] == 0 && b[from + 1] == 0 && b[from + 2] == 0 && b[from + 3] == 1) return from + 4;
        if (b.length >= from + 3 && b[from] == 0 && b[from + 1] == 0 && b[from + 2] == 1) return from + 3;
        return from;
    }

    /** Max frame size in macroblocks for the best H.264 level a decoder reports, or 0 if unknown. */
    static int avcMaxFrameMbs(int levelConstant) {
        if (levelConstant == 0) return 0;
        int best = 0;
        for (int[] l : AVC_LEVELS) if (l[0] <= levelConstant) best = l[2];   // table is ascending
        return best;
    }

    /** level_idc (e.g. 41) of a decoder level constant, 0 if unknown. */
    static int avcLevelIdc(int levelConstant) {
        for (int[] l : AVC_LEVELS) if (l[0] == levelConstant) return l[1];
        return 0;
    }

    static int avcMaxFrameMbsForIdc(int levelIdc) {
        for (int[] l : AVC_LEVELS) if (l[1] == levelIdc) return l[2];
        return 0;
    }

    /** Max luma samples for an HEVC decoder level constant (either tier), 0 if unknown. */
    static int hevcMaxLumaPs(int levelConstant) {
        for (int[] l : HEVC_LEVELS) if (l[0] == levelConstant || (l[0] << 1) == levelConstant) return l[2];
        return 0;
    }

    static int hevcLevelIdc(int levelConstant) {
        for (int[] l : HEVC_LEVELS) if (l[0] == levelConstant || (l[0] << 1) == levelConstant) return l[1];
        return 0;
    }

    /** "4.1" from 41 (H.264) or "4.1" from 123 (H.265). */
    public static String levelText(String mime, int levelIdc) {
        if (levelIdc <= 0) return "?";
        int tenths = "video/hevc".equals(normalizeMime(mime)) ? levelIdc / 3 : levelIdc;
        return (tenths / 10) + "." + (tenths % 10);
    }

    /** Largest 16:9 frame (e.g. "1920x1080") that fits a macroblock budget. */
    public static String frameForMbs(int mbs) {
        if (mbs <= 0) return "?";
        int[][] common = {{3840, 2160}, {2560, 1440}, {1920, 1080}, {1280, 720}, {854, 480}, {640, 360}};
        for (int[] c : common) {
            int need = ((c[0] + 15) / 16) * ((c[1] + 15) / 16);
            if (need <= mbs) return c[0] + "x" + c[1];
        }
        return "<640x360";
    }

    // ---------------------------------------------------------------- the check

    /**
     * @param tracks     tracks MediaExtractor could read (unsupported tracks are often silently dropped on Android 4.4)
     * @param fileSize   bytes, or 0 if unknown
     * @param durationUs microseconds, or 0 if unknown
     */
    public static Verdict evaluate(List<Track> tracks, DeviceProfile dev, long fileSize, long durationUs) {
        Verdict v = new Verdict();
        Track video = null;
        List<Track> audio = new ArrayList<>();
        for (Track t : tracks) {
            if (t.isVideo() && video == null) video = t;
            else if (t.isAudio()) audio.add(t);
        }

        // ---- video
        if (video == null) {
            v.issues.add(new Issue(Severity.BLOCK, NO_VIDEO_TRACK));
        } else if (!dev.has(video.mime)) {
            v.issues.add(new Issue(Severity.BLOCK, VIDEO_NO_DECODER, codecName(video.mime)));
        } else {
            checkVideo(video, dev, v);
        }

        // ---- audio
        if (audio.isEmpty()) {
            v.issues.add(new Issue(Severity.WARN, NO_AUDIO_TRACK));
        } else {
            int firstPlayable = -1;
            List<String> unsupported = new ArrayList<>();
            for (int i = 0; i < audio.size(); i++) {
                String m = audio.get(i).mime;
                if (dev.has(m) || "audio/raw".equals(m)) {
                    if (firstPlayable < 0) firstPlayable = i;
                } else {
                    String n = codecName(m);
                    if (!unsupported.contains(n)) unsupported.add(n);
                }
            }
            if (firstPlayable < 0) {
                v.issues.add(new Issue(Severity.WARN, AUDIO_NO_DECODER, join(unsupported)));
            } else if (firstPlayable > 0) {
                v.preferredAudioIndex = firstPlayable;
                Track t = audio.get(firstPlayable);
                v.issues.add(new Issue(Severity.OK, AUDIO_SWITCHED, codecName(audio.get(0).mime),
                        firstPlayable + 1, codecName(t.mime) + (t.language != null && !t.language.isEmpty() && !"und".equals(t.language) ? " (" + t.language + ")" : "")));
            }
        }

        // ---- bitrate (network / SMB throughput on old TV Wi-Fi)
        if (fileSize > 0 && durationUs > 10_000_000L) {
            double mbps = fileSize * 8.0 / (durationUs / 1_000_000.0) / 1_000_000.0;
            if (mbps > 40) {
                v.issues.add(new Issue(Severity.WARN, HIGH_BITRATE, (int) Math.round(mbps)));
            }
        }
        return v;
    }

    private static void checkVideo(Track video, DeviceProfile dev, Verdict v) {
        String name = codecName(video.mime);
        List<Decoder> decs = dev.get(video.mime);
        int pixels = video.width * video.height;
        int mbs = ((video.width + 15) / 16) * ((video.height + 15) / 16);

        int bestProfileMask = 0;
        int bestLevel = 0;
        for (Decoder d : decs) {
            bestProfileMask |= d.profileMask;
            if (d.maxLevel > bestLevel) bestLevel = d.maxLevel;
        }

        if ("video/avc".equals(video.mime)) {
            int[] sps = parseAvcSps(video.csd0);
            if (sps != null) {
                int profileIdc = sps[0];
                boolean tenBitOrHigher = profileIdc == 110 || profileIdc == 122 || profileIdc == 244;
                int needed = profileIdc == 110 ? AVC_PROFILE_HIGH10 : profileIdc == 122 ? AVC_PROFILE_HIGH422 : AVC_PROFILE_HIGH444;
                if (tenBitOrHigher && (bestProfileMask & needed) == 0) {
                    v.issues.add(new Issue(Severity.BLOCK, VIDEO_UNSUPPORTED_PROFILE, name,
                            profileIdc == 110 ? "High 10 (10-bit)" : profileIdc == 122 ? "High 4:2:2" : "High 4:4:4"));
                }
                int decIdc = avcLevelIdc(bestLevel);
                if (decIdc > 0 && sps[1] > decIdc && sps[1] != 9) {
                    v.issues.add(new Issue(Severity.WARN, VIDEO_LEVEL_HIGH, name,
                            levelText(video.mime, sps[1]), levelText(video.mime, decIdc)));
                }
            }
            int maxMbs = avcMaxFrameMbs(bestLevel);
            if (maxMbs > 0 && mbs > maxMbs) {
                v.issues.add(new Issue(Severity.WARN, VIDEO_TOO_LARGE, name,
                        video.width + "x" + video.height, frameForMbs(maxMbs)));
            }
        } else if ("video/hevc".equals(video.mime)) {
            int[] ptl = parseHevcProfile(video.csd0);
            if (ptl != null && ptl[0] == 2
                    && (bestProfileMask & (HEVC_PROFILE_MAIN10 | HEVC_PROFILE_MAIN10_HDR10)) == 0) {
                v.issues.add(new Issue(Severity.BLOCK, VIDEO_UNSUPPORTED_PROFILE, name, "Main 10 (10-bit / HDR)"));
            }
            int maxPs = hevcMaxLumaPs(bestLevel);
            if (maxPs > 0 && pixels > maxPs) {
                v.issues.add(new Issue(Severity.WARN, VIDEO_TOO_LARGE, name,
                        video.width + "x" + video.height, frameForMbs(maxPs / 256)));
            } else if (maxPs > 0 && ptl != null && ptl[1] > hevcLevelIdc(bestLevel)) {
                v.issues.add(new Issue(Severity.WARN, VIDEO_LEVEL_HIGH, name,
                        levelText(video.mime, ptl[1]), levelText(video.mime, hevcLevelIdc(bestLevel))));
            }
        }

        // No level info (common on old vendor ROMs): fall back to a resolution sanity check.
        boolean levelKnown = bestLevel != 0 && ("video/avc".equals(video.mime) || "video/hevc".equals(video.mime));
        if (!levelKnown && pixels > 1920 * 1088 && !v.has(VIDEO_TOO_LARGE)) {
            v.issues.add(new Issue(Severity.WARN, VIDEO_TOO_LARGE, name, video.width + "x" + video.height, "?"));
        }

        if (!dev.hasHardware(video.mime) && pixels > 1280 * 720) {
            v.issues.add(new Issue(Severity.WARN, VIDEO_SOFTWARE_ONLY, name, video.width + "x" + video.height));
        }
    }

    private static String join(List<String> items) {
        StringBuilder b = new StringBuilder();
        for (String s : items) {
            if (b.length() > 0) b.append(", ");
            b.append(s);
        }
        return b.toString();
    }
}

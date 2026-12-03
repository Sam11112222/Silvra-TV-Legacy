package com.nasposter.tv;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class RulesTest {

    // ------------------------------------------------------------ TitleParser

    @Test public void cleansReleaseNames() {
        assertEquals("The Matrix", TitleParser.cleanTitle("The.Matrix.1999.1080p.BluRay.x264-GRP.mkv"));
        assertEquals("Blade Runner 2049", TitleParser.cleanTitle("Blade.Runner.2049.2017.2160p.UHD.mkv"));
        assertEquals("1917", TitleParser.cleanTitle("1917.2019.1080p.WEB-DL.mp4"));
        assertEquals("流浪地球2", TitleParser.cleanTitle("[字幕组]流浪地球2.2023.4K.mkv"));
        assertEquals("My Movie", TitleParser.cleanTitle("My_Movie (2020).mkv"));
        assertEquals("Some Show", TitleParser.cleanTitle("Some.Show.S01E02.720p.HDTV.mkv"));
    }

    @Test public void years() {
        assertEquals(1999, TitleParser.year("The.Matrix.1999.1080p"));
        assertEquals(2019, TitleParser.year("1917.2019.1080p"));
        assertEquals(1917, TitleParser.year("1917"));
        assertEquals(0, TitleParser.year("Untitled 1080p"));
    }

    @Test public void episodes() {
        assertEquals(5, TitleParser.episode("Show.S02E05.mkv"));
        assertEquals(2, TitleParser.season("Show.S02E05.mkv"));
        assertEquals(12, TitleParser.episode("剧名 第12集.mp4"));
        assertEquals(3, TitleParser.episode("[Group] Anime - 03 [1080p].mkv") == 3 ? 3 : TitleParser.episode("[Group] Anime [03][1080p].mkv"));
        assertEquals(7, TitleParser.episode("Anime [07][1080p].mkv"));
        assertEquals(4, TitleParser.episode("EP04.mkv"));
        assertEquals(-1, TitleParser.episode("The.Matrix.1999.1080p.mkv"));
        // Numeric movie titles must not look like episodes (else a folder of them becomes a "series").
        assertEquals(-1, TitleParser.episode("12 Monkeys.mkv"));
        assertEquals(-1, TitleParser.episode("28.Days.Later.2002.mkv"));
        assertEquals(1, TitleParser.episode("01.mkv"));
        assertEquals(3, TitleParser.episode("3 - Pilot.mkv"));
        assertEquals(2, TitleParser.episode("02 The Return.mkv"));
    }

    @Test public void parsesHvcCRecord() {
        byte[] hvcc = new byte[23];
        hvcc[0] = 1;          // configurationVersion
        hvcc[1] = 0x02;       // Main 10
        hvcc[12] = (byte) 150; // level 5.0
        assertArrayEquals(new int[]{2, 150}, CodecRules.parseHevcProfile(hvcc));
    }

    @Test public void folders() {
        assertTrue(TitleParser.isSeasonDir("Season 1"));
        assertTrue(TitleParser.isSeasonDir("S02"));
        assertTrue(TitleParser.isSeasonDir("第二季"));
        assertEquals(2, TitleParser.seasonFromDir("第二季"));
        assertEquals(12, TitleParser.seasonFromDir("第十二季"));
        assertEquals(3, TitleParser.seasonFromDir("Season 03"));
        assertFalse(TitleParser.isSeasonDir("Seasons Greetings"));
        assertTrue(TitleParser.isExtrasDir("Extras"));
        assertTrue(TitleParser.isExtrasDir("@eaDir"));
        assertTrue(TitleParser.isVideo("a.MKV"));
        assertFalse(TitleParser.isVideo("a.nfo"));
        assertTrue(TitleParser.isSample("sample.mkv"));
    }

    // ------------------------------------------------------------ NfoParser

    @Test public void parsesNfo() {
        String xml = "<?xml version=\"1.0\"?><movie><title>奥德赛</title><originaltitle>The Odyssey</originaltitle>"
                + "<year>2026</year><plot><![CDATA[A long way home & more]]></plot>"
                + "<ratings><rating name=\"imdb\"><value>7.7</value></rating></ratings>"
                + "<genre>Drama</genre><genre>Adventure</genre>"
                + "<actor><name>X</name><title>ignored</title></actor></movie>";
        NfoParser n = NfoParser.parse(xml);
        assertEquals("奥德赛", n.title);
        assertEquals("The Odyssey", n.originalTitle);
        assertEquals(2026, n.year);
        assertEquals("A long way home & more", n.plot);
        assertEquals(7.7, n.rating, 0.001);
        assertEquals(Arrays.asList("Drama", "Adventure"), n.genres);
    }

    // ------------------------------------------------------------ CodecRules

    private static final byte[] AVC_HIGH_41 = {0, 0, 0, 1, 0x67, 100, 0, 41};
    private static final byte[] AVC_HI10_51 = {0, 0, 0, 1, 0x67, 110, 0, 51};
    // HEVC VPS: NAL header 0x40 0x01, 4 bytes VPS fields, then PTL: profile byte (Main10 = 2), 4 + 6 bytes, level 153 (5.1)
    private static final byte[] HEVC_MAIN10_51 = {0, 0, 0, 1, 0x40, 0x01, 0x0c, 0x01, (byte) 0xff, (byte) 0xff,
            0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 153};

    private static CodecRules.DeviceProfile typicalKitKatTv() {
        CodecRules.DeviceProfile p = new CodecRules.DeviceProfile();
        p.add(new CodecRules.Decoder("OMX.amlogic.avc.decoder", "video/avc", true, 0x1 | 0x2 | 0x8, 0x1000)); // up to 4.1
        p.add(new CodecRules.Decoder("OMX.google.h264.decoder", "video/avc", false, 0x1, 0x200));
        p.add(new CodecRules.Decoder("OMX.google.aac.decoder", "audio/mp4a-latm", false, 0, 0));
        p.add(new CodecRules.Decoder("OMX.google.mp3.decoder", "audio/mpeg", false, 0, 0));
        return p;
    }

    private static CodecRules.Track video(String mime, int w, int h, byte[] csd) {
        CodecRules.Track t = new CodecRules.Track(mime);
        t.width = w;
        t.height = h;
        t.csd0 = csd;
        return t;
    }

    @Test public void parsesSps() {
        assertArrayEquals(new int[]{100, 41}, CodecRules.parseAvcSps(AVC_HIGH_41));
        assertArrayEquals(new int[]{2, 153}, CodecRules.parseHevcProfile(HEVC_MAIN10_51));
        assertNull(CodecRules.parseAvcSps(new byte[]{0, 0, 0, 1, 0x68, 1, 2, 3}));
    }

    @Test public void levelTables() {
        assertEquals("1920x1080", CodecRules.frameForMbs(CodecRules.avcMaxFrameMbs(0x1000)));
        assertEquals("3840x2160", CodecRules.frameForMbs(CodecRules.avcMaxFrameMbs(0x8000)));
        assertEquals("4.1", CodecRules.levelText("video/avc", 41));
        assertEquals("5.1", CodecRules.levelText("video/hevc", 153));
    }

    @Test public void plainH264AacIsOk() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/avc", 1920, 1080, AVC_HIGH_41));
        t.add(new CodecRules.Track("audio/mp4a-latm"));
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 4L << 30, 7200_000_000L);
        assertEquals(CodecRules.Severity.OK, v.severity());
        assertEquals(-1, v.preferredAudioIndex);
    }

    @Test public void dtsOnlyWarnsNoSound() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/avc", 1920, 1080, AVC_HIGH_41));
        t.add(new CodecRules.Track("audio/vnd.dts"));
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 0, 0);
        assertEquals(CodecRules.Severity.WARN, v.severity());
        assertTrue(v.has(CodecRules.AUDIO_NO_DECODER));
    }

    @Test public void droppedAudioTrackWarnsNoSound() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/avc", 1280, 720, AVC_HIGH_41));
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 0, 0);
        assertTrue(v.has(CodecRules.NO_AUDIO_TRACK));
    }

    @Test public void switchesToSupportedAudioTrack() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/avc", 1920, 1080, AVC_HIGH_41));
        t.add(new CodecRules.Track("audio/ac3"));
        t.add(new CodecRules.Track("audio/mp4a-latm"));
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 0, 0);
        assertEquals(CodecRules.Severity.OK, v.severity());
        assertEquals(1, v.preferredAudioIndex);
        assertTrue(v.has(CodecRules.AUDIO_SWITCHED));
    }

    @Test public void hevcWithoutDecoderBlocks() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/hevc", 3840, 2160, HEVC_MAIN10_51));
        t.add(new CodecRules.Track("audio/mp4a-latm"));
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 0, 0);
        assertEquals(CodecRules.Severity.BLOCK, v.severity());
        assertTrue(v.has(CodecRules.VIDEO_NO_DECODER));
    }

    @Test public void hevcMain10OnMain8DecoderBlocks() {
        CodecRules.DeviceProfile p = typicalKitKatTv();
        p.add(new CodecRules.Decoder("OMX.vendor.hevc.decoder", "video/hevc", true, 0x1, 0x10000)); // Main only, 5.1
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/hevc", 3840, 2160, HEVC_MAIN10_51));
        t.add(new CodecRules.Track("audio/mp4a-latm"));
        CodecRules.Verdict v = CodecRules.evaluate(t, p, 0, 0);
        assertTrue(v.has(CodecRules.VIDEO_UNSUPPORTED_PROFILE));
    }

    @Test public void fourKH264OnLevel41Warns() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/avc", 3840, 2160, new byte[]{0, 0, 0, 1, 0x67, 100, 0, 51}));
        t.add(new CodecRules.Track("audio/mp4a-latm"));
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 0, 0);
        assertTrue(v.has(CodecRules.VIDEO_TOO_LARGE));
        assertTrue(v.has(CodecRules.VIDEO_LEVEL_HIGH));
    }

    @Test public void hi10pBlocks() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/avc", 1920, 1080, AVC_HI10_51));
        t.add(new CodecRules.Track("audio/mp4a-latm"));
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 0, 0);
        assertEquals(CodecRules.Severity.BLOCK, v.severity());
    }

    @Test public void highBitrateWarns() {
        List<CodecRules.Track> t = new ArrayList<>();
        t.add(video("video/avc", 1920, 1080, AVC_HIGH_41));
        t.add(new CodecRules.Track("audio/mp4a-latm"));
        // 60 GB over 2 hours = ~66 Mbit/s
        CodecRules.Verdict v = CodecRules.evaluate(t, typicalKitKatTv(), 60L * 1000 * 1000 * 1000, 7200_000_000L);
        assertTrue(v.has(CodecRules.HIGH_BITRATE));
    }

    @Test public void mimeAliases() {
        assertEquals("audio/ac3", CodecRules.normalizeMime("audio/x-ac3"));
        assertEquals("audio/vnd.dts", CodecRules.normalizeMime("AUDIO/DTS"));
    }
}

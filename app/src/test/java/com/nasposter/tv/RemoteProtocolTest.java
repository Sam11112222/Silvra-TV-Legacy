package com.nasposter.tv;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.Charset;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** JSON-RPC parameter parsing, subtitles and AList helpers used by the remote and AList modules. */
public class RemoteProtocolTest {

    @Test public void seekShapes() throws Exception {
        long pos = 60_000, dur = 600_000;
        assertEquals(300_000, RpcParams.seekTarget(new JSONObject().put("percentage", 50), pos, dur));
        assertEquals(300_000, RpcParams.seekTarget(50.0, pos, dur));                                 // legacy bare number
        assertEquals(90_000, RpcParams.seekTarget(new JSONObject().put("seconds", 30), pos, dur));
        assertEquals(0, RpcParams.seekTarget(new JSONObject().put("seconds", -300), pos, dur));
        assertEquals(70_000, RpcParams.seekTarget(new JSONObject().put("step", "smallforward"), pos, dur));
        assertEquals(0, RpcParams.seekTarget("bigbackward", pos, dur));
        assertEquals(3_723_004L, RpcParams.seekTarget(new JSONObject().put("time",
                new JSONObject().put("hours", 1).put("minutes", 2).put("seconds", 3).put("milliseconds", 4)), pos, 0));
        assertEquals(599_000, RpcParams.seekTarget(new JSONObject().put("percentage", 100), pos, dur));   // stays inside
        try {
            RpcParams.seekTarget(new JSONObject().put("step", "sideways"), pos, dur);
            fail();
        } catch (RpcParams.RpcException e) {
            assertEquals(RpcParams.INVALID_PARAMS, e.code);
        }
    }

    @Test public void timeObjectsRoundTrip() throws Exception {
        JSONObject t = RpcParams.time(3_723_004);
        assertEquals(1, t.getInt("hours"));
        assertEquals(2, t.getInt("minutes"));
        assertEquals(3, t.getInt("seconds"));
        assertEquals(4, t.getInt("milliseconds"));
        assertEquals(3_723_004, RpcParams.timeToMs(t));
    }

    @Test public void goToIndexes() throws Exception {
        assertEquals(3, RpcParams.resolveIndex("next", 2, 5, "x"));
        assertEquals(1, RpcParams.resolveIndex("previous", 2, 5, "x"));
        assertEquals(4, RpcParams.resolveIndex(4, 2, 5, "x"));
        try {
            RpcParams.resolveIndex("next", 4, 5, "x");
            fail();
        } catch (RpcParams.RpcException e) {
            assertEquals(RpcParams.INVALID_PARAMS, e.code);
        }
    }

    @Test public void parsesPlayerOpen() throws Exception {
        JSONObject p = new JSONObject("{\"item\":{\"queue\":["
                + "{\"stream\":{\"url\":\"http://192.168.1.10:5244/d/a.mkv?sign=x\",\"headers\":{\"User-Agent\":\"Silvra/1.0\",\"Bad\\nName\":\"x\",\"X-Evil\":\"a\\r\\nInjected: 1\"}},"
                + " \"title\":\"漫长的季节\",\"episodeLabel\":\"S01E01\","
                + " \"subtitles\":[{\"url\":\"http://h/a.ass\",\"format\":\"ass\",\"lang\":\"zh-Hans\",\"default\":true},"
                + "               {\"data\":\"1\\n00:00:01,000 --> 00:00:02,000\\nHi\\n\",\"format\":\"srt\"},"
                + "               {\"url\":\"file:///etc/passwd\"}]},"
                + "{\"stream\":{\"url\":\"smb://nas/Media/E02.mkv\",\"auth\":{\"user\":\"u\",\"password\":\"p\"}}}"
                + "],\"position\":1},\"options\":{\"resume\":false,\"subtitle\":\"off\",\"preferredAudioLanguage\":\"zh\"}}");
        RemoteSession s = RpcParams.parseOpen(p);
        assertEquals(2, s.queue.size());
        assertEquals(1, s.position);
        assertEquals(RemoteSession.RESUME_START, s.firstResume);
        assertEquals("off", s.subtitleOption);
        assertEquals("zh", s.preferredAudioLanguage);
        RemoteSession.Item a = s.queue.get(0);
        assertEquals(1, a.headers.size());                           // injected / invalid headers dropped
        assertEquals("Silvra/1.0", a.headers.get("User-Agent"));
        assertEquals(2, a.subtitles.size());                         // file:// subtitle rejected
        assertTrue(a.subtitles.get(0).isDefault);
        assertEquals("remote:http://192.168.1.10:5244/d/a.mkv", a.positionKey());
        assertEquals("漫长的季节 · S01E01", a.displayTitle());
        assertEquals("u", s.queue.get(1).smbUser);
    }

    @Test public void rejectsBadOpen() throws Exception {
        for (String bad : new String[]{"{}", "{\"item\":{\"queue\":[]}}", "{\"item\":{\"queue\":[{\"stream\":{}}]}}",
                "{\"item\":{\"queue\":[{\"stream\":{\"url\":\"http://a/b\"}}],\"position\":3}}"}) {
            try {
                RpcParams.parseOpen(new JSONObject(bad));
                fail(bad);
            } catch (RpcParams.RpcException e) {
                assertEquals(RpcParams.INVALID_PARAMS, e.code);
            }
        }
    }

    @Test public void smbHostAndShare() {
        assertArrayEquals(new String[]{"nas", "Media"}, RemotePlayback.hostAndShare("smb://nas/Media/Shows/漫长的季节/E01.mkv"));
        assertArrayEquals(new String[]{"192.168.1.20", "video"}, RemotePlayback.hostAndShare("smb://user@192.168.1.20/video/"));
        assertNull(RemotePlayback.hostAndShare("http://nas/Media/a.mkv"));
        assertNull(RemotePlayback.hostAndShare("smb://nas"));
    }

    @Test public void decodesPhoneSmbUrls() {
        assertEquals("smb://nas/电影/盗梦空间 (2010)/a+b.mkv",
                RpcParams.decodeSmbUrl("smb://nas/%E7%94%B5%E5%BD%B1/%E7%9B%97%E6%A2%A6%E7%A9%BA%E9%97%B4%20(2010)/a+b.mkv"));
        assertEquals("smb://nas/Media/100%.mkv", RpcParams.decodeSmbUrl("smb://nas/Media/100%.mkv"));   // stray % kept
        assertEquals("smb://nas/Media/x%zz.mkv", RpcParams.decodeSmbUrl("smb://nas/Media/x%zz.mkv"));
        assertArrayEquals(new String[]{"nas", "电影"}, RemotePlayback.hostAndShare(RpcParams.decodeSmbUrl("smb://nas/%E7%94%B5%E5%BD%B1/a.mkv")));
    }

    @Test public void localAddressesOnly() {
        assertTrue(RemoteServer.isLocal("192.168.1.5"));
        assertTrue(RemoteServer.isLocal("10.0.0.2"));
        assertTrue(RemoteServer.isLocal("127.0.0.1"));
        assertTrue(RemoteServer.isLocal("fd00::1"));
        assertFalse(RemoteServer.isLocal("8.8.8.8"));
        assertFalse(RemoteServer.isLocal(null));
    }

    // ------------------------------------------------------------------ subtitles

    @Test public void parsesSrtVttAndAss() {
        List<SubtitleParser.Cue> srt = SubtitleParser.parse("1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\nWorld\r\n\r\n2\r\n00:01:00,000 --> 00:01:02,000\r\n第二句\r\n", "srt");
        assertEquals(2, srt.size());
        assertEquals(1500, srt.get(0).start);
        assertEquals("Hello\nWorld", srt.get(0).text);
        assertEquals("第二句", srt.get(1).text);

        List<SubtitleParser.Cue> vtt = SubtitleParser.parse("WEBVTT\n\n00:01.000 --> 00:02.500\nHi\n", null);
        assertEquals(1, vtt.size());
        assertEquals(2500, vtt.get(0).end);

        String ass = "[Script Info]\nTitle: x\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                + "Dialogue: 0,0:00:05.00,0:00:07.50,Default,,0,0,0,,{\\an8}上面,还有逗号\\N第二行\n";
        List<SubtitleParser.Cue> a = SubtitleParser.parse(ass, "ass");
        assertEquals(1, a.size());
        assertEquals(5000, a.get(0).start);
        assertEquals(7500, a.get(0).end);
        assertEquals("上面,还有逗号\n第二行", a.get(0).text);

        assertEquals(0, SubtitleParser.find(srt, 2000));
        assertEquals(-1, SubtitleParser.find(srt, 10_000));
        assertEquals(1, SubtitleParser.find(srt, 61_000));
        assertEquals(0, SubtitleParser.parse("garbage", "srt").size());
    }

    @Test public void decodesChineseCharsets() {
        String text = "你好，世界";
        assertEquals(text, SubtitleParser.decode(text.getBytes(Charset.forName("UTF-8"))));
        assertEquals(text, SubtitleParser.decode(text.getBytes(Charset.forName("GB18030"))));
    }

    // ------------------------------------------------------------------ AList

    @Test public void alistEnvelopeAndErrors() throws Exception {
        JSONObject d = AListClient.parseEnvelope("{\"code\":200,\"message\":\"success\",\"data\":{\"token\":\"t\"}}");
        assertEquals("t", d.getString("token"));
        assertKind(AListException.Kind.NOT_FOUND, "{\"code\":500,\"message\":\"failed get storage: object not found\",\"data\":null}");
        assertKind(AListException.Kind.RATE_LIMIT, "{\"code\":500,\"message\":\"123pan: request too many, rate limit\"}");
        assertKind(AListException.Kind.FORBIDDEN, "{\"code\":403,\"message\":\"permission denied\"}");
        assertKind(AListException.Kind.AUTH, "{\"code\":401,\"message\":\"token is expired\"}");
        assertKind(AListException.Kind.BAD_RESPONSE, "<html>proxy error</html>");
    }

    private static void assertKind(AListException.Kind kind, String body) {
        try {
            AListClient.parseEnvelope(body);
            fail(body);
        } catch (AListException e) {
            assertEquals(body, kind, e.kind);
        }
    }

    @Test public void alistPathsAndTimes() {
        assertEquals("/Movies/%E7%9B%97%E6%A2%A6%E7%A9%BA%E9%97%B4%20%282010%29/a%2Bb.mkv",
                AListClient.encodePath("/Movies/盗梦空间 (2010)/a+b.mkv"));
        assertEquals("/", AListClient.encodePath("/"));
        assertEquals("/Movies/Film", AListSource.pathOf("alist:/Movies/Film/"));
        assertEquals("/", AListSource.pathOf("alist:/"));
        assertEquals("/Movies", AListConfig.normalizePath(" Movies/ "));
        assertEquals("/", AListConfig.normalizePath(""));
        assertEquals(1730512800000L, AListClient.parseTime("2024-11-02T10:00:00+08:00"));
        assertEquals(1730512800123L, AListClient.parseTime("2024-11-02T02:00:00.123Z"));
        assertEquals(0, AListClient.parseTime("not a time"));
    }

    @Test public void episodeLabels() {
        MediaItem.VideoFile f = new MediaItem.VideoFile();
        f.name = "x.mkv";
        f.episode = -1;
        assertEquals("x.mkv", f.label());
        f.season = 1;
        f.episode = 1;
        f.episodeEnd = 2;
        assertEquals("S01E01-E02", f.label());
        f.special = true;
        f.specialLabel = null;
        assertEquals("SP01", f.label());
        f.episode = -1;
        f.special = false;
        f.airDate = "2024-11-02";
        assertEquals("2024-11-02", f.label());
    }
}

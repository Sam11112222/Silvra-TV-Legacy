package com.nasposter.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;

/** Pure parsing helpers for the remote JSON-RPC protocol (PROTOCOL.md §2.6), unit-tested on the PC. */
public final class RpcParams {

    /** A JSON-RPC error with its code (PROTOCOL.md §2.8). */
    public static final class RpcException extends Exception {
        public final int code;
        public final String reason;

        public RpcException(int code, String message) {
            super(message);
            this.code = code;
            this.reason = message;
        }
    }

    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;
    public static final int NOT_PAIRED = -32000;
    public static final int NO_ACTIVE_PLAYER = -32002;
    public static final int SOURCE_NOT_CONFIGURED = -32003;
    public static final int UNSUPPORTED_URL = -32004;
    public static final int APP_NOT_FOREGROUND = -32005;
    public static final int FEATURE_DISABLED = -32006;
    public static final int STREAM_FAILED = -32007;
    public static final int BUSY = -32008;
    /** Input.SendText while no text field on the TV has focus. */
    public static final int NO_INPUT_FOCUSED = -32010;
    /** Longest text Input.SendText accepts. */
    public static final int MAX_SEND_TEXT = 4096;

    private static final int MAX_QUEUE = 500;
    private static final int MAX_INLINE_SUBTITLE = 1024 * 1024;

    private RpcParams() {}

    /** Kodi time object {hours, minutes, seconds, milliseconds}. */
    public static JSONObject time(long ms) {
        JSONObject t = new JSONObject();
        long v = Math.max(0, ms);
        try {
            t.put("hours", v / 3_600_000);
            t.put("minutes", (v / 60_000) % 60);
            t.put("seconds", (v / 1000) % 60);
            t.put("milliseconds", v % 1000);
        } catch (Throwable ignored) {
            // cannot fail for numbers
        }
        return t;
    }

    public static long timeToMs(JSONObject t) {
        return ((t.optLong("hours") * 60 + t.optLong("minutes")) * 60 + t.optLong("seconds")) * 1000 + t.optLong("milliseconds");
    }

    /**
     * Target position for {@code Player.Seek}. Accepts the Kodi 18+ object forms {time}, {percentage}, {seconds},
     * {step}, plus a bare number (percentage) and a bare step string for older clients.
     */
    public static long seekTarget(Object value, long position, long duration) throws RpcException {
        if (value instanceof Number) return clamp(Math.round(((Number) value).doubleValue() / 100.0 * duration), duration);
        if (value instanceof String) return step((String) value, position, duration);
        if (value instanceof JSONObject) {
            JSONObject v = (JSONObject) value;
            if (v.optJSONObject("time") != null) return clamp(timeToMs(v.optJSONObject("time")), duration);
            if (v.has("percentage")) return clamp(Math.round(v.optDouble("percentage", 0) / 100.0 * duration), duration);
            if (v.has("seconds")) return clamp(position + v.optLong("seconds") * 1000, duration);
            if (v.has("step")) return step(v.optString("step"), position, duration);
            if (v.has("hours") || v.has("minutes") || v.has("seconds") || v.has("milliseconds")) return clamp(timeToMs(v), duration);
        }
        throw new RpcException(INVALID_PARAMS, "Invalid seek value");
    }

    private static long step(String s, long position, long duration) throws RpcException {
        switch (s) {
            case "smallforward": return clamp(position + 10_000, duration);
            case "smallbackward": return clamp(position - 10_000, duration);
            case "bigforward": return clamp(position + 60_000, duration);
            case "bigbackward": return clamp(position - 60_000, duration);
            default: throw new RpcException(INVALID_PARAMS, "Invalid seek step");
        }
    }

    private static long clamp(long v, long duration) {
        if (v < 0) return 0;
        return duration > 0 ? Math.min(v, Math.max(0, duration - 1000)) : v;
    }

    /** "next" / "previous" / index → new index within [0, length); throws if out of range. */
    public static int resolveIndex(Object to, int current, int length, String what) throws RpcException {
        int target;
        if ("next".equals(to)) target = current + 1;
        else if ("previous".equals(to)) target = current - 1;
        else if (to instanceof Number) target = ((Number) to).intValue();
        else throw new RpcException(INVALID_PARAMS, "Invalid " + what);
        if (target < 0 || target >= length) throw new RpcException(INVALID_PARAMS, "No such " + what);
        return target;
    }

    /** Parses {@code Player.Open} params into a session (addresses are validated separately). */
    public static RemoteSession parseOpen(JSONObject params) throws RpcException {
        JSONObject item = params == null ? null : params.optJSONObject("item");
        JSONArray queue = item == null ? null : item.optJSONArray("queue");
        if (queue == null || queue.length() == 0) throw new RpcException(INVALID_PARAMS, "item.queue is required");
        if (queue.length() > MAX_QUEUE) throw new RpcException(INVALID_PARAMS, "Queue too long");
        List<RemoteSession.Item> items = new ArrayList<>();
        for (int i = 0; i < queue.length(); i++) {
            JSONObject q = queue.optJSONObject(i);
            if (q == null) throw new RpcException(INVALID_PARAMS, "Invalid queue entry " + i);
            items.add(parseItem(q, i));
        }
        int position = item.optInt("position", 0);
        if (position < 0 || position >= items.size()) throw new RpcException(INVALID_PARAMS, "Invalid position");

        JSONObject options = params.optJSONObject("options");
        long resume = RemoteSession.RESUME_SAVED;
        String lang = null;
        String subtitle = "default";
        if (options != null) {
            Object r = options.opt("resume");
            if (Boolean.FALSE.equals(r)) resume = RemoteSession.RESUME_START;
            else if (r instanceof Number) resume = Math.max(0, ((Number) r).longValue());
            String l = options.optString("preferredAudioLanguage", "");
            lang = l.isEmpty() ? null : l;
            Object s = options.opt("subtitle");
            if (s instanceof Number) subtitle = String.valueOf(((Number) s).intValue());
            else if ("off".equals(s)) subtitle = "off";
        }
        return new RemoteSession(items, position, resume, lang, subtitle);
    }

    private static RemoteSession.Item parseItem(JSONObject q, int i) throws RpcException {
        JSONObject stream = q.optJSONObject("stream");
        String url = stream == null ? "" : stream.optString("url", "");
        if (url.isEmpty()) throw new RpcException(INVALID_PARAMS, "queue[" + i + "].stream.url is required");
        RemoteSession.Item it = new RemoteSession.Item();
        it.url = url.regionMatches(true, 0, "smb://", 0, 6) ? decodeSmbUrl(url) : url;
        JSONObject headers = stream.optJSONObject("headers");
        if (headers != null) {
            Map<String, String> h = new LinkedHashMap<>();
            Iterator<String> keys = headers.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String v = headers.optString(k, null);
                // Header names/values must not carry line breaks (header injection into the upstream request).
                if (v != null && k.matches("[A-Za-z0-9-]{1,64}") && v.indexOf('\r') < 0 && v.indexOf('\n') < 0) h.put(k, v);
            }
            it.headers = h;
        }
        JSONObject auth = stream.optJSONObject("auth");
        if (auth != null) {
            it.smbDomain = auth.optString("domain", "");
            it.smbUser = auth.optString("user", "");
            it.smbPassword = auth.optString("password", "");
        }
        it.title = optString(q, "title");
        it.episodeLabel = optString(q, "episodeLabel");
        it.posterUrl = optString(q, "posterUrl");
        it.durationMs = q.optLong("durationMs", 0);
        JSONArray subs = q.optJSONArray("subtitles");
        if (subs != null) {
            for (int j = 0; j < subs.length() && j < 32; j++) {
                JSONObject s = subs.optJSONObject(j);
                if (s == null) continue;
                RemoteSession.Subtitle sub = parseSubtitle(s);
                if (sub != null) it.subtitles.add(sub);
            }
        }
        return it;
    }

    /** One subtitle object: {url | data, format, lang, label, default}; null if neither url nor data is usable. */
    public static RemoteSession.Subtitle parseSubtitle(JSONObject s) {
        RemoteSession.Subtitle sub = new RemoteSession.Subtitle();
        sub.url = optString(s, "url");
        sub.data = optString(s, "data");
        if (sub.data != null && sub.data.length() > MAX_INLINE_SUBTITLE) sub.data = null;
        if (sub.url == null && sub.data == null) return null;
        if (sub.url != null) {
            String l = sub.url.toLowerCase(java.util.Locale.ROOT);
            if (!l.startsWith("http://") && !l.startsWith("https://") && !l.startsWith("smb://")) {
                if (sub.data == null) return null;
                sub.url = null;
            } else if (l.startsWith("smb://")) {
                sub.url = decodeSmbUrl(sub.url);          // percent-encoded on the wire, raw for jcifs-ng
            }
        }
        sub.format = optString(s, "format");
        sub.lang = optString(s, "lang");
        sub.label = optString(s, "label");
        sub.isDefault = s.optBoolean("default");
        return sub;
    }

    /**
     * Decodes RFC 3986 percent escapes (UTF-8) in an smb:// URL so it matches the raw form jcifs-ng and the library
     * use. '+' stays '+'. Malformed escapes are kept as they are.
     */
    public static String decodeSmbUrl(String url) {
        if (url.indexOf('%') < 0) return url;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        StringBuilder b = new StringBuilder();
        int i = 0;
        while (i < url.length()) {
            char ch = url.charAt(i);
            if (ch == '%' && i + 2 < url.length() && isHex(url.charAt(i + 1)) && isHex(url.charAt(i + 2))) {
                out.write(Integer.parseInt(url.substring(i + 1, i + 3), 16));
                i += 3;
                continue;
            }
            if (out.size() > 0) {
                b.append(new String(out.toByteArray(), java.nio.charset.Charset.forName("UTF-8")));
                out.reset();
            }
            b.append(ch);
            i++;
        }
        if (out.size() > 0) b.append(new String(out.toByteArray(), java.nio.charset.Charset.forName("UTF-8")));
        return b.toString();
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static String optString(JSONObject o, String k) {
        Object v = o.opt(k);
        if (!(v instanceof String)) return null;
        String s = (String) v;
        return s.isEmpty() ? null : s;
    }
}

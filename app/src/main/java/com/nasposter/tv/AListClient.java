package com.nasposter.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Minimal read-only client for the AList v3 HTTP API: login, list, get and download through {@code /d/}.
 * The TV never calls any AList write endpoint.
 */
public final class AListClient {

    public static final class Item {
        public String name;
        public boolean dir;
        public long size;
        public long modified;
        public String sign;
    }

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final int MAX_JSON_BYTES = 8 * 1024 * 1024;

    private final OkHttpClient http;
    private final String base;          // http(s)://host:port, no trailing '/'
    private final String user;
    private final String password;
    private volatile String token;

    public AListClient(OkHttpClient http, AListConfig cfg) {
        this.http = http;
        this.base = cfg.baseUrl();
        this.user = cfg.user == null ? "" : cfg.user.trim();
        this.password = cfg.password == null ? "" : cfg.password;
    }

    public String base() {
        return base;
    }

    // ------------------------------------------------------------------ API

    public List<Item> list(String path) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("path", path).put("password", "").put("page", 1).put("per_page", 0).put("refresh", false);
        } catch (org.json.JSONException e) {
            throw new AListException(AListException.Kind.BAD_RESPONSE, 0, e.getMessage());
        }
        JSONObject data = call("/api/fs/list", body);
        List<Item> out = new ArrayList<>();
        JSONArray content = data == null ? null : data.optJSONArray("content");
        if (content == null) return out;                     // empty folder: AList sends null
        for (int i = 0; i < content.length(); i++) {
            JSONObject o = content.optJSONObject(i);
            if (o == null) continue;
            Item it = new Item();
            it.name = o.optString("name", "");
            if (it.name.isEmpty() || it.name.contains("/")) continue;
            it.dir = o.optBoolean("is_dir");
            it.size = o.optLong("size");
            it.modified = parseTime(o.optString("modified", ""));
            it.sign = o.optString("sign", "");
            out.add(it);
        }
        return out;
    }

    /** File info; throws {@link AListException} with kind NOT_FOUND if the path does not exist. */
    public Item get(String path) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("path", path).put("password", "");
        } catch (org.json.JSONException e) {
            throw new AListException(AListException.Kind.BAD_RESPONSE, 0, e.getMessage());
        }
        JSONObject data = call("/api/fs/get", body);
        if (data == null) throw new AListException(AListException.Kind.BAD_RESPONSE, 0, "empty response");
        Item it = new Item();
        it.name = data.optString("name", "");
        it.dir = data.optBoolean("is_dir");
        it.size = data.optLong("size");
        it.modified = parseTime(data.optString("modified", ""));
        it.sign = data.optString("sign", "");
        return it;
    }

    /**
     * Playable link through AList's own {@code /d/} path (never a cloud drive's short-lived raw_url).
     * {@code sign} may be empty when the server does not sign links.
     */
    public String downloadUrl(String path, String sign) {
        StringBuilder b = new StringBuilder(base).append("/d").append(encodePath(path));
        if (sign != null && !sign.isEmpty()) b.append("?sign=").append(enc(sign));
        return b.toString();
    }

    /** Reads a small file through {@code /d/}. */
    public byte[] download(String path, String sign, int maxBytes) throws IOException {
        Request req = new Request.Builder().url(downloadUrl(path, sign)).header("User-Agent", Net.userAgent()).build();
        try (Response r = http.newCall(req).execute()) {
            if (r.code() == 404) throw new AListException(AListException.Kind.NOT_FOUND, 404, "not found");
            if (r.code() == 401 || r.code() == 403) {
                throw new AListException(AListException.classify(r.code(), r.message()), r.code(), r.message());
            }
            if (r.code() == 429) throw new AListException(AListException.Kind.RATE_LIMIT, 429, r.message());
            if (!r.isSuccessful()) throw new AListException(AListException.Kind.SERVER, r.code(), "HTTP " + r.code());
            ResponseBody body = r.body();
            if (body == null) throw new AListException(AListException.Kind.BAD_RESPONSE, r.code(), "empty body");
            return readLimited(body.byteStream(), maxBytes);
        }
    }

    // ------------------------------------------------------------------ plumbing

    private JSONObject call(String endpoint, JSONObject body) throws IOException {
        try {
            return callOnce(endpoint, body);
        } catch (AListException e) {
            if (e.kind == AListException.Kind.AUTH && !user.isEmpty()) {
                token = null;                                     // expired token: log in again once
                return callOnce(endpoint, body);
            }
            throw e;
        }
    }

    private JSONObject callOnce(String endpoint, JSONObject body) throws IOException {
        Request.Builder rb = new Request.Builder()
                .url(base + endpoint)
                .header("User-Agent", Net.userAgent())
                .post(RequestBody.create(JSON, body.toString()));
        String t = authToken();
        if (t != null) rb.header("Authorization", t);
        return parseEnvelope(execute(rb.build()));
    }

    private synchronized String authToken() throws IOException {
        if (user.isEmpty()) return null;
        if (token != null) return token;
        JSONObject body = new JSONObject();
        try {
            body.put("username", user).put("password", password);
        } catch (org.json.JSONException e) {
            throw new AListException(AListException.Kind.BAD_RESPONSE, 0, e.getMessage());
        }
        Request req = new Request.Builder()
                .url(base + "/api/auth/login")
                .header("User-Agent", Net.userAgent())
                .post(RequestBody.create(JSON, body.toString()))
                .build();
        JSONObject data;
        try {
            data = parseEnvelope(execute(req));
        } catch (AListException e) {
            if (e.kind == AListException.Kind.SERVER || e.kind == AListException.Kind.FORBIDDEN
                    || e.kind == AListException.Kind.NOT_FOUND) {
                throw new AListException(AListException.Kind.AUTH, e.code, e.getMessage());
            }
            throw e;
        }
        String tk = data == null ? "" : data.optString("token", "");
        if (tk.isEmpty()) throw new AListException(AListException.Kind.AUTH, 401, "no token");
        token = tk;
        return tk;
    }

    private String execute(Request req) throws IOException {
        try (Response r = http.newCall(req).execute()) {
            ResponseBody b = r.body();
            String text = b == null ? "" : new String(readLimited(b.byteStream(), MAX_JSON_BYTES), "UTF-8");
            if (!r.isSuccessful() && !text.trim().startsWith("{")) {
                throw new AListException(AListException.classify(r.code(), r.message()), r.code(), "HTTP " + r.code());
            }
            return text;
        } catch (AListException e) {
            throw e;
        } catch (IOException e) {
            throw new AListException(AListException.Kind.NETWORK, 0, String.valueOf(e.getMessage()));
        }
    }

    /** Parses AList's {@code {code, message, data}} envelope; non-200 codes become {@link AListException}. */
    static JSONObject parseEnvelope(String text) throws AListException {
        JSONObject o;
        try {
            o = new JSONObject(text);
        } catch (Throwable t) {
            throw new AListException(AListException.Kind.BAD_RESPONSE, 0, "not JSON");
        }
        int code = o.optInt("code", -1);
        if (code != 200) {
            String msg = o.optString("message", "");
            throw new AListException(AListException.classify(code, msg), code, msg);
        }
        return o.optJSONObject("data");
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[32 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new AListException(AListException.Kind.BAD_RESPONSE, 0, "too large");
        }
        return out.toByteArray();
    }

    /** Parses AList's ISO-8601 time ("2024-11-02T10:00:00+08:00", fraction optional). 0 if unknown. */
    static long parseTime(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Percent-encodes each path segment as UTF-8, keeping the '/' separators. */
    static String encodePath(String path) {
        StringBuilder b = new StringBuilder();
        for (String seg : path.split("/")) {
            if (seg.isEmpty()) continue;
            b.append('/').append(enc(seg));
        }
        return b.length() == 0 ? "/" : b.toString();
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }
}

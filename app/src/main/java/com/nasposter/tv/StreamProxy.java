package com.nasposter.tv;

import android.content.Context;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jcifs.CIFSContext;
import jcifs.smb.SmbFile;
import jcifs.smb.SmbRandomAccessFile;

/**
 * Tiny HTTP server on 127.0.0.1 that streams library files with byte-range support.
 * Android 4.4's MediaPlayer, MediaExtractor and MediaMetadataRetriever cannot read SMB directly,
 * but they all read HTTP; this bridges the two without copying the file to the TV.
 * <p>
 * Besides {@code smb://} files (v1) it can relay {@code alist:} files and plain http(s) streams pushed from the phone.
 * Those go through OkHttp with TLS 1.2 and keep any required request headers, which {@code VideoView} cannot send
 * on Android 4.4. That code runs only when such a URL is actually played.
 * <p>
 * With 多线程下载加速 on, those online streams are fetched over several connections by {@link MultiRangeFetcher}
 * (falling back to the plain relay when the server cannot serve ranges); SMB is never touched by it.
 */
public final class StreamProxy {

    private static final String TAG = "StreamProxy";
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");
    private static final int BUF = 128 * 1024;

    private static StreamProxy instance;

    private final ServerSocket server;
    private final ExecutorService pool;
    /** What a token streams. */
    private static final class Target {
        final String url;                    // smb://, alist: or http(s)://
        final Map<String, String> headers;   // extra upstream headers (http only)
        final CIFSContext smbContext;        // credentials pushed with a remote request, memory only; null = configured NAS
        /** AList only: resolved /d/ link, reused for every Range request and refreshed once on 401/403. */
        volatile String resolved;

        Target(String url, Map<String, String> headers, CIFSContext smbContext) {
            this.url = url;
            this.headers = headers == null ? Collections.<String, String>emptyMap() : headers;
            this.smbContext = smbContext;
        }
    }

    private static Context appContext;

    private final Map<String, Target> tokens = new ConcurrentHashMap<>();   // token -> target
    private final Map<String, String> byUrl = new ConcurrentHashMap<>();    // url -> token (no headers / own credentials)
    private final Map<String, Long> lengths = new ConcurrentHashMap<>();
    private final AtomicInteger nextToken = new AtomicInteger(1);
    /** Tokens of streams pushed from the phone; only the most recent ones are kept (they may carry credentials). */
    private final java.util.LinkedList<String> pushedTokens = new java.util.LinkedList<>();
    private static final int MAX_PUSHED = 8;
    /** Multi-connection engine, created the first time an accelerated stream is played. */
    private MultiRangeFetcher accel;

    public static synchronized StreamProxy get() throws IOException {
        if (instance == null) instance = new StreamProxy();
        return instance;
    }

    /** Same as {@link #get()}, remembering the app context for http(s) / AList relaying. */
    public static synchronized StreamProxy get(Context c) throws IOException {
        if (c != null) appContext = c.getApplicationContext();
        return get();
    }

    private StreamProxy() throws IOException {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        pool = Executors.newCachedThreadPool(new ThreadFactory() {
            private final AtomicInteger n = new AtomicInteger();
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "proxy-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
        Thread accept = new Thread(new Runnable() {
            @Override public void run() { acceptLoop(); }
        }, "proxy-accept");
        accept.setDaemon(true);
        accept.start();
    }

    /** Local http:// URL that streams the given library file ({@code smb://} or {@code alist:}). */
    public String urlFor(String url) {
        String token = byUrl.get(url);
        if (token == null) {
            token = Integer.toString(nextToken.getAndIncrement());
            tokens.put(token, new Target(url, null, null));
            byUrl.put(url, token);
        }
        return localUrl(token, url);
    }

    /** Local URL for a stream pushed from the phone: http(s) with optional headers, or smb with optional credentials. */
    public String urlFor(String url, Map<String, String> headers, CIFSContext smbContext) {
        if ((headers == null || headers.isEmpty()) && smbContext == null) return urlFor(url);
        String token = Integer.toString(nextToken.getAndIncrement());
        tokens.put(token, new Target(url, headers, smbContext));
        synchronized (pushedTokens) {
            pushedTokens.addLast(token);
            while (pushedTokens.size() > MAX_PUSHED) tokens.remove(pushedTokens.removeFirst());
        }
        return localUrl(token, url);
    }

    private String localUrl(String token, String url) {
        String path = url;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (name.isEmpty()) name = "video";
        String enc;
        try {
            enc = URLEncoder.encode(name, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            enc = "video." + TitleParser.extension(name);
        }
        return "http://127.0.0.1:" + server.getLocalPort() + "/v/" + token + "/" + enc;
    }

    private synchronized MultiRangeFetcher accel(Context c) {
        if (accel == null) accel = new MultiRangeFetcher(HttpClients.get(c), Net.userAgent());
        return accel;
    }

    /**
     * The player of {@code localUrl} closed: its accelerated download window (if any) is cancelled and its buffer freed
     * as soon as its connection is quiet. Returns at once; does nothing if the proxy or the engine never started.
     */
    public static void stopAccel(String localUrl) {
        final StreamProxy p;
        synchronized (StreamProxy.class) { p = instance; }
        if (p == null || localUrl == null) return;
        final MultiRangeFetcher engine;
        synchronized (p) { engine = p.accel; }
        if (engine == null) return;
        int at = localUrl.indexOf("/v/");
        if (at < 0) return;
        int end = localUrl.indexOf('/', at + 3);
        final String token = end > 0 ? localUrl.substring(at + 3, end) : localUrl.substring(at + 3);
        Target t = p.tokens.get(token);
        final String key = t == null ? null : t.url;
        try {
            p.pool.execute(new Runnable() {
                @Override public void run() { engine.release(token, key, 60000); }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    /** Forget cached file lengths (after a rescan). */
    public void clearCache() {
        lengths.clear();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                final Socket s = server.accept();
                pool.execute(new Runnable() {
                    @Override public void run() { handle(s); }
                });
            } catch (IOException e) {
                if (!server.isClosed()) Log.w(TAG, "accept failed", e);
            }
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(30000);
            s.setSendBufferSize(BUF);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null) return;
            String rangeHeader = null;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("range")) {
                    rangeHeader = line.substring(c + 1).trim();
                }
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                send(s.getOutputStream(), "400 Bad Request");
                return;
            }
            boolean head = parts[0].equalsIgnoreCase("HEAD");
            String path = parts[1];
            Target target = null;
            String token = null;
            if (path.startsWith("/v/")) {
                int end = path.indexOf('/', 3);
                token = end > 0 ? path.substring(3, end) : path.substring(3);
                target = tokens.get(token);
            }
            if (target == null) {
                send(s.getOutputStream(), "404 Not Found");
                return;
            }
            if (target.url.regionMatches(true, 0, "smb://", 0, 6)) {
                serve(s.getOutputStream(), target, rangeHeader, head);
            } else {
                relayHttp(s.getOutputStream(), token, target, rangeHeader, head);
            }
        } catch (SocketException e) {
            // Player closed the connection (seek or stop): normal.
        } catch (Throwable e) {
            Log.w(TAG, "stream error: " + e.getMessage());
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private void serve(OutputStream out, Target target, String range, boolean head) throws IOException {
        String smbUrl = target.url;
        try (SmbFile f = target.smbContext != null ? new SmbFile(smbUrl, target.smbContext) : SmbSource.file(smbUrl)) {
            Long cached = lengths.get(smbUrl);
            long length = cached != null ? cached : f.length();
            lengths.put(smbUrl, length);

            long start = 0;
            long end = length - 1;
            boolean partial = false;
            if (range != null) {
                Matcher m = RANGE.matcher(range);
                if (m.find()) {
                    String a = m.group(1);
                    String b = m.group(2);
                    if (a.isEmpty() && !b.isEmpty()) {           // suffix range: last N bytes
                        start = Math.max(0, length - Long.parseLong(b));
                    } else if (!a.isEmpty()) {
                        start = Long.parseLong(a);
                        if (!b.isEmpty()) end = Math.min(end, Long.parseLong(b));
                    }
                    partial = true;
                }
            }
            if (partial && (start >= length || start > end)) {
                String h = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + length
                        + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(h.getBytes(ASCII));
                out.flush();
                return;
            }
            long count = length == 0 ? 0 : end - start + 1;
            StringBuilder h = new StringBuilder();
            h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            h.append("Content-Type: ").append(contentType(smbUrl)).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            h.append("Content-Length: ").append(count).append("\r\n");
            if (partial) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(length).append("\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes(ASCII));
            if (head) {
                out.flush();
                return;
            }
            try (SmbRandomAccessFile raf = new SmbRandomAccessFile(f, "r")) {
                raf.seek(start);
                byte[] buf = new byte[BUF];
                long left = count;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
                out.flush();
            }
        }
    }

    /** Relays an http(s) or AList stream, passing the player's Range header through (or accelerated, see class doc). */
    private void relayHttp(OutputStream out, String token, final Target target, String range, boolean head) throws IOException {
        Context c = appContext;
        if (c == null) {
            send(out, "503 Service Unavailable");
            return;
        }
        boolean alist = Sources.isAList(target.url);
        String upstream = target.url;
        if (alist) {
            // Resolve the /d/ link once per file, not for every Range request (AList and cloud drives rate-limit).
            if (target.resolved == null) target.resolved = AListSource.get().playUrl(target.url);
            upstream = target.resolved;
        }
        int threads = Features.accelThreadCount(c);
        if (threads > 0 && MultiRangeFetcher.eligible(upstream)) {
            MultiRangeFetcher.Refresh refresh = !alist ? null : new MultiRangeFetcher.Refresh() {
                @Override public String renew() throws IOException {
                    String fresh = AListSource.get().playUrl(target.url);
                    target.resolved = fresh;
                    return fresh;
                }
            };
            if (accel(c).serve(out, token, target.url, upstream, target.headers, range, head, contentType(target.url), threads, refresh)) return;
        }
        okhttp3.Response r = HttpClients.get(c).newCall(upstreamRequest(upstream, target, range)).execute();
        if (alist && (r.code() == 401 || r.code() == 403)) {
            // The signed link may have expired during a long pause: refresh it once and retry.
            r.close();
            target.resolved = AListSource.get().playUrl(target.url);
            r = HttpClients.get(c).newCall(upstreamRequest(target.resolved, target, range)).execute();
        }
        try {
            int code = r.code();
            StringBuilder h = new StringBuilder();
            if (code == 206) h.append("HTTP/1.1 206 Partial Content\r\n");
            else if (code == 200) h.append("HTTP/1.1 200 OK\r\n");
            else if (code == 416) h.append("HTTP/1.1 416 Range Not Satisfiable\r\n");
            else {
                Log.w(TAG, "upstream answered HTTP " + code);
                send(out, code == 404 ? "404 Not Found" : "502 Bad Gateway");
                return;
            }
            String type = r.header("Content-Type");
            if (type == null || type.startsWith("application/octet-stream") || type.startsWith("text/")) type = contentType(target.url);
            h.append("Content-Type: ").append(type).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            String len = r.header("Content-Length");
            if (len != null) h.append("Content-Length: ").append(len).append("\r\n");
            String cr = r.header("Content-Range");
            if (cr != null) h.append("Content-Range: ").append(cr).append("\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes(ASCII));
            okhttp3.ResponseBody body = r.body();
            if (head || body == null || code == 416) {
                out.flush();
                return;
            }
            InputStream in = body.byteStream();
            byte[] buf = new byte[BUF];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            r.close();
        }
    }

    private static okhttp3.Request upstreamRequest(String url, Target target, String range) {
        okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(url).header("User-Agent", Net.userAgent());
        for (Map.Entry<String, String> h : target.headers.entrySet()) {
            if (h.getKey() != null && h.getValue() != null) rb.header(h.getKey(), h.getValue());
        }
        if (range != null) rb.header("Range", range);
        rb.header("Accept-Encoding", "identity");
        return rb.build();
    }

    private static void send(OutputStream out, String status) throws IOException {
        String h = "HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(ASCII));
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.append((char) c);
            if (b.length() > 8192) throw new IOException("header too long");
        }
        if (c < 0 && b.length() == 0) return null;
        return b.toString();
    }

    static String contentType(String name) {
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        switch (TitleParser.extension(name).toLowerCase(Locale.ROOT)) {
            case "mkv": return "video/x-matroska";
            case "mp4": case "m4v": return "video/mp4";
            case "avi": return "video/x-msvideo";
            case "ts": case "m2ts": case "mts": return "video/mp2t";
            case "mov": return "video/quicktime";
            case "webm": return "video/webm";
            case "wmv": return "video/x-ms-wmv";
            case "flv": return "video/x-flv";
            case "mpg": case "mpeg": case "vob": return "video/mpeg";
            case "3gp": return "video/3gpp";
            case "rmvb": case "rm": return "application/vnd.rn-realmedia-vbr";
            default: return "application/octet-stream";
        }
    }
}

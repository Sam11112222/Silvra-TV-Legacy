package com.nasposter.tv;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 多线程下载加速 for Android 4.4: an IDM-style multi-connection reader for one http(s) / AList video, used by
 * {@link StreamProxy} when the toggle is on. Same design as the modern apps' engine, sized for old TV boxes.
 * <ul>
 * <li>A {@code Range: bytes=0-0} probe decides first: without {@code 206}, a total length or a video-sized file the proxy
 *     relays one stream as before.</li>
 * <li>The file is split into fixed chunks aligned to absolute offsets (1 MB, or 512 KB above 8 threads). For the
 *     player's request a window of chunks is fetched concurrently, each on its own HTTP/1.1 connection (TLS 1.2 through
 *     {@link HttpClients}), into an ordered in-memory buffer; a chunk is released as soon as the player has it.</li>
 * <li>The first chunk of a new window streams straight to the player while workers fetch the following ones; small reads
 *     (container headers / trailers) pass through as one request.</li>
 * <li>A seek inside the window keeps fetched chunks; outside it the old window's requests are cancelled.</li>
 * <li>Memory is capped (8-16 MB): new chunks are dispatched only while buffered + in-flight chunks fit the window.</li>
 * <li>429 / 408 / 5xx / timeouts back off exponentially (Retry-After honoured); expired links (401 / 403 / 410) are
 *     renewed once; a chunk that still fails is streamed by the player's own connection, and after two failures the
 *     request continues as a single stream.</li>
 * </ul>
 * Only Java 7 APIs and OkHttp 3.12 (no API 21+ classes): safe on API 19.
 */
public final class MultiRangeFetcher {

    public static final int MIN_THREADS = 1;
    public static final int MAX_THREADS = 32;
    public static final int DEFAULT_THREADS = 8;
    public static final int[] PRESETS = {2, 4, 8, 12, 16, 32};

    private static final int MAX_RETRIES = 5;
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");

    /** One window: chunk size, chunks buffered or in flight at most, and parallel connections. */
    public static final class Plan {
        public final int chunkBytes;
        public final int windowChunks;
        public final int parallel;

        Plan(int chunkBytes, int windowChunks, int parallel) {
            this.chunkBytes = chunkBytes;
            this.windowChunks = windowChunks;
            this.parallel = parallel;
        }

        public long windowBytes() {
            return (long) chunkBytes * windowChunks;
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof Plan)) return false;
            Plan p = (Plan) o;
            return p.chunkBytes == chunkBytes && p.windowChunks == windowChunks && p.parallel == parallel;
        }

        @Override public int hashCode() {
            return (chunkBytes * 31 + windowChunks) * 31 + parallel;
        }
    }

    /** 1 MB chunks up to 8 threads (512 KB above); two chunks per thread (at least four) within [capBytes]. */
    public static Plan plan(int threads, long capBytes) {
        int n = Math.max(MIN_THREADS, Math.min(MAX_THREADS, threads));
        int chunk = n <= 8 ? 1 << 20 : 512 << 10;
        int window = (int) Math.max(2, Math.min(capBytes / chunk, Math.max(4, n * 2)));
        return new Plan(chunk, window, Math.min(n, window));
    }

    /** RAM for buffered chunks: an eighth of the heap, between 8 MB and 16 MB. */
    public static long memoryCap(long maxHeap) {
        return Math.max(8L << 20, Math.min(16L << 20, maxHeap / 8));
    }

    /**
     * http(s) links only: not the loopback proxy, the phone's relay of SMB files ({@code /v/} on a private address) or
     * HLS / DASH playlists. An AList server on the LAN qualifies (its /d/ link usually redirects to a cloud drive); the
     * range probe decides the rest.
     */
    public static boolean eligible(String url) {
        HttpUrl u = url == null ? null : HttpUrl.parse(url);
        if (u == null) return false;
        String path = u.encodedPath().toLowerCase(Locale.ROOT);
        if (path.endsWith(".m3u8") || path.endsWith(".m3u") || path.endsWith(".mpd") || path.endsWith(".ism") || path.endsWith("/manifest")) return false;
        String host = u.host().toLowerCase(Locale.ROOT);
        if (host.equals("localhost")) return false;
        if (host.matches("[0-9.]+") || host.indexOf(':') >= 0) {
            try {
                InetAddress a = InetAddress.getByName(host);   // a literal: no DNS lookup
                if (a.isLoopbackAddress() || a.isAnyLocalAddress()) return false;
                byte[] b = a.getAddress();
                boolean lan = a.isSiteLocalAddress() || a.isLinkLocalAddress() || (b.length == 16 && (b[0] & 0xFE) == 0xFC);
                if (lan && path.startsWith("/v/")) return false;
            } catch (Exception e) {
                return false;
            }
        }
        return true;
    }

    static boolean isPlaylistType(String type) {
        if (type == null) return false;
        String t = type.toLowerCase(Locale.ROOT);
        return t.contains("mpegurl") || t.contains("dash+xml") || t.contains("json") || t.startsWith("text/html");
    }

    /** {start, endInclusive} of a {@code bytes=} header; the whole file without one; null if unsatisfiable. */
    public static long[] parseRange(String range, long length) {
        if (length <= 0) return null;
        if (range == null) return new long[]{0, length - 1};
        Matcher m = RANGE.matcher(range);
        if (!m.find()) return new long[]{0, length - 1};
        String a = m.group(1);
        String b = m.group(2);
        long start;
        long end;
        if (a.isEmpty() && !b.isEmpty()) {
            start = Math.max(0, length - Long.parseLong(b));
            end = length - 1;
        } else if (!a.isEmpty()) {
            start = Long.parseLong(a);
            end = b.isEmpty() ? length - 1 : Math.min(length - 1, Long.parseLong(b));
        } else {
            start = 0;
            end = length - 1;
        }
        return start >= length || start > end ? null : new long[]{start, end};
    }

    /** New signed link after it expired (AList); may do network I/O. */
    public interface Refresh {
        String renew() throws IOException;
    }

    private interface Alive {
        boolean alive();
    }

    private interface CallSink {
        void set(Call c);
    }

    private static final Alive ALWAYS = new Alive() {
        @Override public boolean alive() { return true; }
    };
    private static final CallSink NOWHERE = new CallSink() {
        @Override public void set(Call c) { }
    };

    private static final class Probe {
        final boolean ranges;
        final long length;
        final String type;
        final String url;

        Probe(boolean ranges, long length, String type, String url) {
            this.ranges = ranges;
            this.length = length;
            this.type = type;
            this.url = url;
        }
    }

    /** Ends a response at once, without retries: the player hung up, or the server gave a final error. */
    private static final class Abort extends IOException {
        Abort(IOException cause) { super(cause); }
    }

    private final OkHttpClient http;
    private final String userAgent;
    private final long memoryCap;
    private final long passthroughBytes;
    private final long minLength;
    private final long stallMs;
    private final long retryBaseMs;
    private final Map<String, Probe> probes = new ConcurrentHashMap<>();
    private final Map<String, Window> windows = new HashMap<>();

    public MultiRangeFetcher(OkHttpClient client, String userAgent) {
        this(client, userAgent, memoryCap(Runtime.getRuntime().maxMemory()), 512 << 10, 4L << 20, 45000, 250);
    }

    MultiRangeFetcher(OkHttpClient client, String userAgent, long memoryCap, long passthroughBytes, long minLength, long stallMs, long retryBaseMs) {
        this.http = client.newBuilder()
                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                .connectionPool(new ConnectionPool(MAX_THREADS + 4, 30, TimeUnit.SECONDS))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build();
        this.userAgent = userAgent;
        this.memoryCap = memoryCap;
        this.passthroughBytes = passthroughBytes;
        this.minLength = minLength;
        this.stallMs = stallMs;
        this.retryBaseMs = retryBaseMs;
    }

    /**
     * Serves the player's request for {@code url} with {@code threads} connections. {@code key} names the player's
     * stream (its proxy token: one window each), {@code probeKey} the library URL. Returns false, before writing
     * anything, when acceleration does not apply; the caller then relays a single stream.
     */
    public boolean serve(OutputStream out, String key, String probeKey, String url, Map<String, String> headers, String range,
                         boolean head, String fallbackType, int threads, Refresh refresh) throws IOException {
        if (threads <= 0) return false;
        Probe p = probes.get(probeKey);
        if (p == null) {
            p = probeNow(url, headers, refresh);
            if (p == null) return false;
            probes.put(probeKey, p);
        }
        if (!p.ranges) return false;
        long len = p.length;
        long[] r = parseRange(range, len);
        if (r == null) {
            out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + len
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(ASCII));
            out.flush();
            return true;
        }
        long start = r[0];
        long end = r[1];
        long count = end - start + 1;
        String type = p.type;
        if (type == null || type.startsWith("application/octet-stream") || type.startsWith("text/")) type = fallbackType;
        StringBuilder h = new StringBuilder(range != null ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Accept-Ranges: bytes\r\nContent-Length: ").append(count).append("\r\n");
        if (range != null) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(ASCII));
        out.flush();
        if (head) return true;
        Source source = new Source(url, p.url, headers, refresh);
        if (count <= passthroughBytes) {
            // Header / trailer read (MP4 moov, MKV cues ...): one request, the main window keeps running.
            source.stream(out, start, end, ALWAYS, NOWHERE);
        } else {
            Window w;
            int gen;
            Plan plan = plan(threads, memoryCap);
            Window stale = null;
            synchronized (windows) {
                Window existing = windows.get(key);
                Integer reused = existing != null && existing.plan.equals(plan) && existing.covers(start) ? existing.retarget(start, end) : null;
                if (reused != null) {
                    w = existing;
                    gen = reused;
                } else {
                    stale = existing;
                    w = new Window(source, len, plan);
                    windows.put(key, w);
                    gen = -1;
                }
                // Counted under the same lock as release(), so it never frees a window a request is joining.
                w.consumers.incrementAndGet();
            }
            if (stale != null) stale.close();          // a seek outside the window: drop its requests
            if (gen < 0) {
                Integer g = w.retarget(start, end);
                gen = g == null ? 0 : g;
            }
            w.consume(out, start, end, gen);
        }
        out.flush();
        return true;
    }

    /** Stops {@code key}'s window at once: in-flight requests cancelled, buffer freed. */
    public void cancel(String key) {
        Window w;
        boolean empty;
        synchronized (windows) {
            w = windows.remove(key);
            empty = windows.isEmpty();
        }
        if (w != null) w.close();
        if (empty) http.connectionPool().evictAll();
    }

    /**
     * The player of stream {@code key} closed: once no request of it is being served (its socket is gone; at most
     * {@code waitMs}), the window is cancelled and the probe of {@code probeKey} forgotten. Blocks: background thread only.
     */
    public void release(String key, String probeKey, long waitMs) {
        long deadline = System.currentTimeMillis() + waitMs;
        while (true) {
            Window gone = null;
            boolean done;
            boolean empty = false;
            synchronized (windows) {
                Window w = windows.get(key);
                done = w == null || w.idle();
                if (done) {
                    if (w != null) gone = windows.remove(key);
                    empty = windows.isEmpty();
                }
            }
            if (done) {
                if (gone != null) gone.close();
                if (probeKey != null) probes.remove(probeKey);
                if (empty) http.connectionPool().evictAll();
                return;
            }
            if (System.currentTimeMillis() >= deadline) return;   // busy: a new player on the same stream owns it now
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Stops every window and closes idle upstream connections. */
    public void cancelAll() {
        ArrayList<Window> all;
        synchronized (windows) {
            all = new ArrayList<>(windows.values());
            windows.clear();
        }
        for (Window w : all) w.close();
        probes.clear();
        http.connectionPool().evictAll();
    }

    int windowCount() {
        synchronized (windows) { return windows.size(); }
    }

    // ------------------------------------------------------------------ probe and plain requests

    private Probe probeNow(String url, Map<String, String> headers, Refresh refresh) {
        String target = url;
        for (int attempt = 0; attempt < 2; attempt++) {
            Response r;
            try {
                r = http.newCall(request(target, headers, 0, 0)).execute();
            } catch (IOException e) {
                return null;           // network trouble: not a verdict about ranges
            }
            try {
                int code = r.code();
                if ((code == 401 || code == 403 || code == 410) && refresh != null && attempt == 0) {
                    try {
                        target = refresh.renew();
                    } catch (IOException | RuntimeException e) {
                        return null;
                    }
                    continue;
                }
                long total = -1;
                String cr = r.header("Content-Range");
                if (cr != null) {
                    try {
                        total = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                    } catch (NumberFormatException ignored) { }
                }
                String type = r.header("Content-Type");
                String finalUrl = r.request().url().toString();
                // Custom headers never follow a redirect to another host: keep the original URL then.
                String direct = headers == null || headers.isEmpty() || sameHost(target, finalUrl) ? finalUrl : target;
                return new Probe(code == 206 && total >= minLength && !isPlaylistType(type), total, type, direct);
            } finally {
                r.close();
            }
        }
        return null;
    }

    private static boolean sameHost(String a, String b) {
        HttpUrl x = HttpUrl.parse(a);
        HttpUrl y = HttpUrl.parse(b);
        return x != null && y != null && x.host().equalsIgnoreCase(y.host());
    }

    private Request request(String url, Map<String, String> headers, long from, long to) {
        Request.Builder b = new Request.Builder().url(url).header("User-Agent", userAgent).header("Accept-Encoding", "identity");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) b.header(e.getKey(), e.getValue());
            }
        }
        return b.header("Range", "bytes=" + from + "-" + to).build();
    }

    private long backoff(int attempt, long retryAfterMs) {
        if (retryAfterMs >= 0) return Math.min(retryAfterMs, 5000L);
        return Math.min(4000L, retryBaseMs << Math.max(0, Math.min(6, attempt - 1)));
    }

    private static long retryAfter(Response r) {
        String v = r.header("Retry-After");
        if (v == null) return -1;
        try {
            return Long.parseLong(v.trim()) * 1000;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static boolean expired(int code) {
        return code == 401 || code == 403 || code == 410;
    }

    private static boolean busy(int code) {
        return code == 429 || code == 408 || code >= 500;
    }

    /** Where a window reads from: the resolved URL, renewed after an expired link. */
    private final class Source {
        private final String origin;
        final Map<String, String> headers;
        private final Refresh refresh;
        volatile String url;
        private final Object renewLock = new Object();

        Source(String origin, String resolved, Map<String, String> headers, Refresh refresh) {
            this.origin = origin;
            this.url = resolved;
            this.headers = headers;
            this.refresh = refresh;
        }

        /** New link after 401 / 403 / 410: the re-sign callback (AList), else the original address (redirects again). */
        void renew(String seenUrl) {
            synchronized (renewLock) {
                if (!url.equals(seenUrl)) return;      // another worker already renewed it
                String fresh = null;
                try {
                    if (refresh != null) fresh = refresh.renew();
                } catch (IOException | RuntimeException ignored) { }
                url = fresh != null ? fresh : origin;
            }
        }

        Call call(long from, long to) {
            return http.newCall(request(url, headers, from, to));
        }

        /** Streams from..to to the player on one connection, resuming after errors; returns early once not alive. */
        void stream(OutputStream out, long from, long to, Alive alive, CallSink sink) throws IOException {
            long pos = from;
            int attempt = 0;
            boolean renewed = false;
            byte[] buf = new byte[64 * 1024];
            while (pos <= to) {
                if (!alive.alive()) return;
                String seen = url;
                long wait = -1;
                boolean renewNow = false;
                long before = pos;
                Call c = call(pos, to);
                sink.set(c);
                try {
                    if (!alive.alive()) {
                        c.cancel();
                        return;
                    }
                    Response r = c.execute();
                    try {
                        int code = r.code();
                        if (code == 206 || (code == 200 && pos == 0)) {
                            ResponseBody body = r.body();
                            if (body == null) throw new IOException("empty body");
                            InputStream in = body.byteStream();
                            while (pos <= to) {
                                int n = in.read(buf, 0, (int) Math.min(buf.length, to - pos + 1));
                                if (n < 0) throw new IOException("upstream ended early");
                                try {
                                    out.write(buf, 0, n);
                                } catch (IOException e) {
                                    throw new Abort(e);
                                }
                                pos += n;
                            }
                        } else if (expired(code) && !renewed) {
                            renewed = true;
                            renew(seen);
                            renewNow = true;
                        } else if (busy(code)) {
                            wait = retryAfter(r);
                        } else {
                            throw new Abort(new IOException("HTTP " + code));
                        }
                    } finally {
                        r.close();
                    }
                } catch (Abort e) {
                    throw e;
                } catch (IOException e) {
                    if (!alive.alive()) return;
                } finally {
                    sink.set(null);
                }
                if (pos > to) return;
                if (pos > before) attempt = 0;
                if (renewNow) continue;
                attempt++;
                if (attempt > MAX_RETRIES) throw new IOException("upstream keeps failing");
                try {
                    Thread.sleep(backoff(attempt, wait));
                } catch (InterruptedException e) {
                    // Never end quietly short of 'to': the caller would carry on after a gap.
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("stopped");
                }
            }
        }
    }

    // ------------------------------------------------------------------ windows

    private static final class Chunk {
        final long index;
        volatile byte[] data;
        volatile boolean failed;
        volatile boolean loading = true;
        volatile Call call;
        Future<?> future;

        Chunk(long index) { this.index = index; }
    }

    private static final int STOP = 0, LEAD = 1, SINGLE = 2, REST = 3, DATA = 4;

    private static final class Step {
        final int kind;
        final byte[] data;

        Step(int kind, byte[] data) {
            this.kind = kind;
            this.data = data;
        }
    }

    private final class Window {
        final Source source;
        final long length;
        final Plan plan;
        final long chunk;
        final ReentrantLock lock = new ReentrantLock();
        final Condition changed = lock.newCondition();
        final ExecutorService pool;
        final HashMap<Long, Chunk> chunks = new HashMap<>();
        final long lastIndex;
        final AtomicInteger consumers = new AtomicInteger();
        long next;
        long last;
        long lead = -1;
        int generation;
        int failures;
        volatile Call leadCall;
        volatile boolean closed;

        Window(Source source, long length, Plan plan) {
            this.source = source;
            this.length = length;
            this.plan = plan;
            this.chunk = plan.chunkBytes;
            this.lastIndex = (length - 1) / chunk;
            final AtomicInteger n = new AtomicInteger();
            this.pool = Executors.newFixedThreadPool(plan.parallel, new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "accel-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            });
        }

        boolean idle() {
            return consumers.get() == 0;
        }

        boolean covers(long offset) {
            lock.lock();
            try {
                long i = offset / chunk;
                return !closed && i >= next && i < next + plan.windowChunks;
            } finally {
                lock.unlock();
            }
        }

        /** Points the window at a new request; returns the consumer's generation token, or null if closed. */
        Integer retarget(long start, long end) {
            lock.lock();
            try {
                if (closed) return null;
                long first = start / chunk;
                long lastWanted = Math.min(lastIndex, end / chunk);
                ArrayList<Long> gone = new ArrayList<>();
                for (Long k : chunks.keySet()) if (k < first || k > lastWanted) gone.add(k);
                for (Long k : gone) drop(k);
                next = first;
                last = lastWanted;
                // Fast start: the request's own connection streams the first chunk unless a worker already has it.
                lead = chunks.containsKey(first) ? -1 : first;
                generation++;
                pump();
                changed.signalAll();
                return generation;
            } finally {
                lock.unlock();
            }
        }

        private void drop(long i) {
            Chunk c = chunks.remove(i);
            if (c == null) return;
            Call call = c.call;
            if (call != null) call.cancel();
            if (c.future != null) c.future.cancel(true);
        }

        /** Dispatches workers for missing chunks while connections and memory allow. Holds the lock. */
        private void pump() {
            if (closed || failures >= 2) return;
            long limit = Math.min(last, next + plan.windowChunks - 1);
            int loading = 0;
            for (Chunk c : chunks.values()) if (c.loading) loading++;
            for (long i = next; i <= limit && loading < plan.parallel; i++) {
                if (i == lead || chunks.containsKey(i)) continue;
                final Chunk c = new Chunk(i);
                chunks.put(i, c);
                try {
                    c.future = pool.submit(new Runnable() {
                        @Override public void run() { work(c); }
                    });
                } catch (RejectedExecutionException e) {
                    chunks.remove(i);
                    return;
                }
                loading++;
            }
        }

        private boolean wanted(Chunk c) {
            lock.lock();
            try {
                return !closed && chunks.get(c.index) == c;
            } finally {
                lock.unlock();
            }
        }

        private void work(Chunk c) {
            try {
                fetch(c);
            } catch (Throwable t) {
                fail(c);           // out of memory, bad renewed URL ...: the consumer streams this chunk itself
            }
        }

        private void fetch(Chunk c) {
            long from = c.index * chunk;
            long to = Math.min(length, from + chunk) - 1;
            int attempt = 0;
            boolean renewed = false;
            while (wanted(c)) {
                String seen = source.url;
                long wait = -1;
                boolean renewNow = false;
                try {
                    Call call = source.call(from, to);
                    c.call = call;
                    if (!wanted(c)) {
                        call.cancel();
                        return;
                    }
                    Response r = call.execute();
                    try {
                        int code = r.code();
                        if (code == 206 && startsAt(r, from)) {
                            deliver(c, readExactly(r, (int) (to - from + 1)));
                            return;
                        } else if (expired(code) && !renewed) {
                            renewed = true;
                            source.renew(seen);
                            renewNow = true;
                        } else if (busy(code)) {
                            wait = retryAfter(r);
                        } else {
                            fail(c);          // 200 (range ignored), 404, 416 ...
                            return;
                        }
                    } finally {
                        r.close();
                    }
                } catch (IOException e) {
                    if (!wanted(c)) return;
                } finally {
                    c.call = null;
                }
                if (renewNow) continue;
                attempt++;
                if (attempt > MAX_RETRIES) {
                    fail(c);
                    return;
                }
                try {
                    Thread.sleep(backoff(attempt, wait));
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        private boolean startsAt(Response r, long from) {
            String cr = r.header("Content-Range");
            if (cr == null) return true;
            int b = cr.indexOf("bytes");
            int dash = cr.indexOf('-');
            if (b < 0 || dash < 0 || dash < b) return false;
            try {
                return Long.parseLong(cr.substring(b + 5, dash).trim()) == from;
            } catch (NumberFormatException e) {
                return false;
            }
        }

        private byte[] readExactly(Response r, int size) throws IOException {
            ResponseBody body = r.body();
            if (body == null) throw new IOException("empty body");
            InputStream in = body.byteStream();
            byte[] out = new byte[size];
            int read = 0;
            while (read < size) {
                int n = in.read(out, read, size - read);
                if (n < 0) throw new IOException("chunk ended early");
                read += n;
            }
            return out;
        }

        private void deliver(Chunk c, byte[] bytes) {
            lock.lock();
            try {
                if (chunks.get(c.index) != c) return;
                c.data = bytes;
                c.loading = false;
                pump();
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }

        private void fail(Chunk c) {
            lock.lock();
            try {
                if (chunks.get(c.index) != c) return;
                c.failed = true;
                c.loading = false;
                failures++;
                pump();
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }

        boolean current(int gen) {
            lock.lock();
            try {
                return generation == gen && !closed;
            } finally {
                lock.unlock();
            }
        }

        /** What the consumer does for chunk i: take it from the buffer once fetched, stream it itself, or stop. */
        private Step step(long i, int gen) {
            lock.lock();
            try {
                long waitedNs = 0;
                while (true) {
                    if (generation != gen || closed) return new Step(STOP, null);
                    if (failures >= 2) return new Step(REST, null);
                    if (lead == i) return new Step(LEAD, null);
                    Chunk c = chunks.get(i);
                    if (c == null) return new Step(SINGLE, null);
                    byte[] d = c.data;
                    if (d != null) return new Step(DATA, d);
                    if (c.failed || waitedNs > stallMs * 1000000L) {
                        drop(i);
                        return new Step(SINGLE, null);
                    }
                    long t0 = System.nanoTime();
                    try {
                        changed.await(250, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        return new Step(STOP, null);
                    }
                    waitedNs += System.nanoTime() - t0;
                }
            } finally {
                lock.unlock();
            }
        }

        private void advance(long i, int gen) {
            lock.lock();
            try {
                if (generation != gen) return;
                chunks.remove(i);
                if (lead == i) lead = -1;
                next = i + 1;
                pump();
            } finally {
                lock.unlock();
            }
        }

        /** Writes start..end to the player in order; returns when done, superseded by a newer request, or closed. */
        /** Paired with the increment done when the request joined the window (under the windows lock). */
        void consume(OutputStream out, long start, long end, final int gen) throws IOException {
            try {
                Alive alive = new Alive() {
                    @Override public boolean alive() { return current(gen); }
                };
                CallSink track = new CallSink() {
                    @Override public void set(Call c) { leadCall = c; }
                };
                long pos = start;
                while (pos <= end) {
                    long i = pos / chunk;
                    long to = Math.min(end, Math.min((i + 1) * chunk - 1, length - 1));
                    Step s = step(i, gen);
                    if (s.kind == STOP) return;
                    if (s.kind == REST) {
                        source.stream(out, pos, end, alive, track);
                        return;
                    }
                    if (s.kind == LEAD || s.kind == SINGLE) {
                        source.stream(out, pos, to, alive, track);
                    } else {
                        try {
                            out.write(s.data, (int) (pos - i * chunk), (int) (to - pos + 1));
                        } catch (IOException e) {
                            throw new Abort(e);
                        }
                    }
                    if (!current(gen)) return;
                    advance(i, gen);
                    pos = to + 1;
                }
            } finally {
                consumers.decrementAndGet();
            }
        }

        void close() {
            lock.lock();
            try {
                if (closed) return;
                closed = true;
                ArrayList<Long> all = new ArrayList<>(chunks.keySet());
                for (Long k : all) drop(k);
                changed.signalAll();
            } finally {
                lock.unlock();
            }
            Call c = leadCall;
            if (c != null) c.cancel();
            pool.shutdownNow();
        }
    }
}

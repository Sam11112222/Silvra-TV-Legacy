package com.nasposter.tv;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;

/** 多线程下载加速 engine for Android 4.4, against a local byte-range server. */
public class AcceleratorTest {

    private static final int MB = 1 << 20;
    private static final Charset LATIN1 = Charset.forName("ISO-8859-1");
    private final byte[] data = new byte[9 * MB + 123457];
    private final List<RangeServer> servers = new ArrayList<>();
    private final OkHttpClient client = new OkHttpClient();
    private static final Map<String, String> NONE = Collections.emptyMap();

    public AcceleratorTest() {
        for (int i = 0; i < data.length; i++) data[i] = (byte) ((i * 31) ^ (i >>> 9));
    }

    @After public void tearDown() throws IOException {
        for (RangeServer s : servers) s.close();
    }

    private RangeServer server(boolean ranges, long delayMs, Map<Long, Integer> failFirst) throws IOException {
        RangeServer s = new RangeServer(data, ranges, delayMs, failFirst);
        servers.add(s);
        return s;
    }

    private RangeServer server() throws IOException {
        return server(true, 0, Collections.<Long, Integer>emptyMap());
    }

    private MultiRangeFetcher fetcher(long cap) {
        return new MultiRangeFetcher(client, "SilvraLegacyTest", cap, 512 << 10, 4L << 20, 45000, 5);
    }

    private byte[] body(MultiRangeFetcher f, RangeServer s, int threads, String range) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(f.serve(out, s.url, s.url, s.url, NONE, range, false, "video/x-matroska", threads, null));
        byte[] b = out.toByteArray();
        for (int i = 0; i + 3 < b.length; i++) {
            if (b[i] == '\r' && b[i + 1] == '\n' && b[i + 2] == '\r' && b[i + 3] == '\n') return Arrays.copyOfRange(b, i + 4, b.length);
        }
        throw new AssertionError("no header end");
    }

    @Test public void deliversTheExactBytesForAnyThreadCount() throws IOException {
        for (int threads : new int[]{1, 4, 8, 16, 32}) {
            RangeServer s = server();
            MultiRangeFetcher f = fetcher(16L * MB);
            assertArrayEquals("threads=" + threads, data, body(f, s, threads, null));
            int from = 3 * MB + 777;
            assertArrayEquals("threads=" + threads + " from=" + from, Arrays.copyOfRange(data, from, data.length), body(f, s, threads, "bytes=" + from + "-"));
            f.cancelAll();
        }
    }

    @Test public void smallMemoryCapStillDeliversEverything() throws IOException {
        RangeServer s = server(true, 20, Collections.<Long, Integer>emptyMap());
        MultiRangeFetcher f = fetcher(8L * MB);
        assertArrayEquals(data, body(f, s, 32, null));
    }

    @Test public void serversWithoutRangesAreLeftToThePlainRelay() throws IOException {
        RangeServer s = server(false, 0, Collections.<Long, Integer>emptyMap());
        MultiRangeFetcher f = fetcher(16L * MB);
        assertFalse(f.serve(new ByteArrayOutputStream(), s.url, s.url, s.url, NONE, null, false, "video/mp4", 8, null));
        assertFalse(f.serve(new ByteArrayOutputStream(), s.url, s.url, s.url, NONE, null, false, "video/mp4", 0, null));
    }

    @Test public void busyAnswersAreRetriedAndFailingChunksFallBack() throws IOException {
        Map<Long, Integer> fails = new HashMap<>();
        fails.put(2L * MB, 2);                 // retried by the worker
        fails.put(4L * MB, 6);                 // all worker attempts fail: streamed by the player's own connection
        fails.put(5L * MB, 6);
        RangeServer s = server(true, 0, fails);
        assertArrayEquals(data, body(fetcher(16L * MB), s, 4, null));
        assertTrue(s.busy.get() >= 14);
    }

    @Test public void smallReadsPassThroughAsOneRequest() throws IOException {
        RangeServer s = server();
        MultiRangeFetcher f = fetcher(16L * MB);
        body(f, s, 8, "bytes=0-0");
        int before = s.requests.get();
        assertArrayEquals(Arrays.copyOfRange(data, data.length - 65536, data.length), body(f, s, 8, "bytes=-65536"));
        assertEquals(1, s.requests.get() - before);
        assertEquals(0, f.windowCount());
    }

    @Test public void releaseWaitsForThePlayerThenFreesTheWindow() throws Exception {
        final RangeServer s = server(true, 5, Collections.<Long, Integer>emptyMap());
        final MultiRangeFetcher f = fetcher(16L * MB);
        final CountDownLatch hangUp = new CountDownLatch(1);
        final OutputStream stuck = new OutputStream() {
            boolean header;
            @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                if (!header) { header = true; return; }
                try { hangUp.await(); } catch (InterruptedException ignored) { }
                throw new SocketException("Broken pipe");
            }
        };
        Thread player = new Thread(new Runnable() {
            @Override public void run() {
                try { f.serve(stuck, "7", s.url, s.url, NONE, "bytes=0-", false, "video/mp4", 8, null); } catch (IOException ignored) { }
            }
        });
        player.start();
        Thread.sleep(200);
        f.release("7", s.url, 300);
        assertEquals("busy stream kept", 1, f.windowCount());
        Thread releaser = new Thread(new Runnable() {
            @Override public void run() { f.release("7", s.url, 10000); }
        });
        releaser.start();
        Thread.sleep(300);
        assertEquals(1, f.windowCount());
        hangUp.countDown();
        player.join(5000);
        releaser.join(5000);
        assertEquals(0, f.windowCount());
    }

    @Test public void seekAfterTheEndOfTheWindowStartsANewOne() throws IOException {
        RangeServer s = server(true, 5, Collections.<Long, Integer>emptyMap());
        MultiRangeFetcher f = fetcher(8L * MB);
        OutputStream hungUp = new OutputStream() {
            int n;
            @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                n += len;
                if (n > MB) throw new SocketException("Broken pipe");
            }
        };
        try {
            f.serve(hungUp, s.url, s.url, s.url, NONE, "bytes=0-", false, "video/mp4", 8, null);
            fail("the player hung up");
        } catch (IOException expected) {
            // like a player that seeks away
        }
        int from = 8 * MB + 5;
        assertArrayEquals(Arrays.copyOfRange(data, from, data.length), body(f, s, 8, "bytes=" + from + "-"));
        assertEquals(1, f.windowCount());
        f.cancel(s.url);
        assertEquals(0, f.windowCount());
    }

    @Test public void threadCountMapsToChunksWindowAndMemory() {
        long cap = 16L * MB;
        assertEquals(new MultiRangeFetcher.Plan(MB, 4, 2), MultiRangeFetcher.plan(2, cap));
        assertEquals(new MultiRangeFetcher.Plan(MB, 8, 4), MultiRangeFetcher.plan(4, cap));
        assertEquals(new MultiRangeFetcher.Plan(MB, 16, 8), MultiRangeFetcher.plan(8, cap));
        assertEquals(new MultiRangeFetcher.Plan(512 << 10, 24, 12), MultiRangeFetcher.plan(12, cap));
        assertEquals(new MultiRangeFetcher.Plan(512 << 10, 32, 16), MultiRangeFetcher.plan(16, cap));
        assertEquals(new MultiRangeFetcher.Plan(512 << 10, 32, 32), MultiRangeFetcher.plan(32, cap));
        assertEquals(new MultiRangeFetcher.Plan(512 << 10, 16, 16), MultiRangeFetcher.plan(32, 8L * MB));
        assertEquals(new MultiRangeFetcher.Plan(512 << 10, 32, 32), MultiRangeFetcher.plan(64, cap));
        assertEquals(8L * MB, MultiRangeFetcher.memoryCap(48L * MB));
        assertEquals(12L * MB, MultiRangeFetcher.memoryCap(96L * MB));
        assertEquals(16L * MB, MultiRangeFetcher.memoryCap(256L * MB));
    }

    @Test public void onlyOnlineHttpLinksAreEligible() {
        assertTrue(MultiRangeFetcher.eligible("https://cdn.example.com/a.mkv?sign=1"));
        assertFalse(MultiRangeFetcher.eligible("http://127.0.0.1:8080/v/1/a.mkv"));
        assertTrue("AList on the LAN redirects to the cloud", MultiRangeFetcher.eligible("http://10.0.0.2:5244/d/a.mp4"));
        assertFalse("the phone's SMB relay", MultiRangeFetcher.eligible("http://192.168.1.20:38123/v/3/a.mkv"));
        assertFalse(MultiRangeFetcher.eligible("https://cdn.example.com/live/index.m3u8"));
        assertFalse(MultiRangeFetcher.eligible("smb://nas/share/a.mkv"));
        assertFalse(MultiRangeFetcher.eligible(null));
    }

    @Test public void parsesRanges() {
        assertArrayEquals(new long[]{0, 99}, MultiRangeFetcher.parseRange(null, 100));
        assertArrayEquals(new long[]{10, 99}, MultiRangeFetcher.parseRange("bytes=10-", 100));
        assertArrayEquals(new long[]{90, 99}, MultiRangeFetcher.parseRange("bytes=-10", 100));
        assertArrayEquals(new long[]{50, 99}, MultiRangeFetcher.parseRange("bytes=50-1000", 100));
        assertNull(MultiRangeFetcher.parseRange("bytes=100-", 100));
        assertNull(MultiRangeFetcher.parseRange("bytes=20-10", 100));
    }

    /** Minimal HTTP/1.1 file server: byte ranges, optional latency and scripted 503s per range start. */
    private static final class RangeServer implements Closeable {
        final ServerSocket server;
        final byte[] data;
        final boolean ranges;
        final long delayMs;
        final Map<Long, Integer> failFirst;
        final Map<Long, AtomicInteger> failures = new ConcurrentHashMap<>();
        final AtomicInteger requests = new AtomicInteger();
        final AtomicInteger busy = new AtomicInteger();
        final String url;

        RangeServer(byte[] data, boolean ranges, long delayMs, Map<Long, Integer> failFirst) throws IOException {
            this.data = data;
            this.ranges = ranges;
            this.delayMs = delayMs;
            this.failFirst = failFirst;
            server = new ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"));
            url = "http://127.0.0.1:" + server.getLocalPort() + "/movie.mkv";
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    while (!server.isClosed()) {
                        final Socket s;
                        try { s = server.accept(); } catch (IOException e) { return; }
                        Thread h = new Thread(new Runnable() { @Override public void run() { handle(s); } });
                        h.setDaemon(true);
                        h.start();
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void handle(Socket s) {
            try {
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), LATIN1));
                if (in.readLine() == null) return;
                String range = null;
                String line;
                while ((line = in.readLine()) != null && !line.isEmpty()) {
                    if (line.toLowerCase().startsWith("range:")) range = line.substring(6).trim();
                }
                requests.incrementAndGet();
                respond(s.getOutputStream(), range);
            } catch (IOException | InterruptedException ignored) {
                // client cancelled
            } finally {
                try { s.close(); } catch (IOException ignored) { }
            }
        }

        private void respond(OutputStream out, String range) throws IOException, InterruptedException {
            if (delayMs > 0) Thread.sleep(delayMs);
            if (!ranges || range == null) {
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/x-matroska\r\nContent-Length: " + data.length + "\r\nConnection: close\r\n\r\n").getBytes(LATIN1));
                out.write(data);
                return;
            }
            long[] r = MultiRangeFetcher.parseRange(range, data.length);
            if (r == null) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(LATIN1));
                return;
            }
            Integer limit = failFirst.get(r[0]);
            if (limit != null) {
                AtomicInteger n = failures.get(r[0]);
                if (n == null) {
                    failures.put(r[0], new AtomicInteger());
                    n = failures.get(r[0]);
                }
                if (n.incrementAndGet() <= limit) {
                    busy.incrementAndGet();
                    out.write("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 0\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(LATIN1));
                    return;
                }
            }
            out.write(("HTTP/1.1 206 Partial Content\r\nContent-Type: video/x-matroska\r\nAccept-Ranges: bytes\r\nContent-Range: bytes "
                    + r[0] + "-" + r[1] + "/" + data.length + "\r\nContent-Length: " + (r[1] - r[0] + 1) + "\r\nConnection: close\r\n\r\n").getBytes(LATIN1));
            out.write(data, (int) r[0], (int) (r[1] - r[0] + 1));
        }

        @Override public void close() throws IOException {
            server.close();
        }
    }
}

package com.nasposter.tv;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Opens a file with the TV's own MediaExtractor and lists the tracks the TV can actually read. */
public final class MediaProbe {

    private static final String TAG = "MediaProbe";
    private static final ExecutorService EXEC = Executors.newCachedThreadPool();

    public static final class Result {
        public final List<CodecRules.Track> tracks = new ArrayList<>();
        public long durationUs;
        /** True when the TV's media framework could not open the container at all. */
        public boolean unreadable;
        /** True when analysis did not finish in time (slow NAS or Wi-Fi). */
        public boolean timedOut;
        public String error;
    }

    private MediaProbe() {}

    /** Blocking; call off the main thread. */
    public static Result probe(final String httpUrl, long timeoutMs) {
        Future<Result> f = EXEC.submit(new Callable<Result>() {
            @Override public Result call() { return probeNow(httpUrl); }
        });
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // MediaExtractor cannot be interrupted; let it finish in the background and report the timeout.
            Result r = new Result();
            r.timedOut = true;
            return r;
        } catch (Exception e) {
            Result r = new Result();
            r.unreadable = true;
            r.error = String.valueOf(e.getMessage());
            return r;
        }
    }

    private static Result probeNow(String url) {
        Result r = new Result();
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(url);
            int n = ex.getTrackCount();
            for (int i = 0; i < n; i++) {
                MediaFormat fmt = ex.getTrackFormat(i);
                String mime = fmt.containsKey(MediaFormat.KEY_MIME) ? fmt.getString(MediaFormat.KEY_MIME) : null;
                if (mime == null) continue;
                CodecRules.Track t = new CodecRules.Track(mime);
                if (fmt.containsKey(MediaFormat.KEY_WIDTH)) t.width = fmt.getInteger(MediaFormat.KEY_WIDTH);
                if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) t.height = fmt.getInteger(MediaFormat.KEY_HEIGHT);
                if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) t.channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) t.sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                if (fmt.containsKey("language")) t.language = fmt.getString("language");
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) r.durationUs = Math.max(r.durationUs, fmt.getLong(MediaFormat.KEY_DURATION));
                ByteBuffer csd = fmt.getByteBuffer("csd-0");
                if (csd != null) {
                    ByteBuffer dup = csd.duplicate();
                    dup.rewind();
                    byte[] b = new byte[Math.min(dup.remaining(), 512)];
                    dup.get(b);
                    t.csd0 = b;
                }
                r.tracks.add(t);
            }
        } catch (Exception e) {
            Log.w(TAG, "probe failed for " + url, e);
            r.unreadable = true;
            r.error = String.valueOf(e.getMessage());
        } finally {
            ex.release();
        }
        return r;
    }
}

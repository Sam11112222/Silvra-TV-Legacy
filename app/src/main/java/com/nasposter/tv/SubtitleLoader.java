package com.nasposter.tv;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Locale;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Fetches an external subtitle pushed from the phone (URL or inline text). Worker thread only. */
public final class SubtitleLoader {

    public static final int MAX_BYTES = 4 * 1024 * 1024;

    private SubtitleLoader() {}

    /** Returns the subtitle text, decoded to a Java string. Throws on network or size problems. */
    public static String text(Context c, RemoteSession.Subtitle s) throws IOException {
        if (s.data != null) {
            if (s.data.length() > MAX_BYTES) throw new IOException("subtitle too large");
            return s.data;
        }
        if (s.url == null) throw new IOException("no subtitle source");
        String lower = s.url.toLowerCase(Locale.ROOT);
        byte[] bytes;
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            Request req = new Request.Builder().url(s.url).header("User-Agent", Net.userAgent()).build();
            try (Response r = HttpClients.get(c).newCall(req).execute()) {
                if (!r.isSuccessful()) throw new IOException("HTTP " + r.code());
                ResponseBody body = r.body();
                if (body == null) throw new IOException("empty subtitle");
                bytes = readLimited(body.byteStream());
            }
        } else if (lower.startsWith("smb://")) {
            bytes = SmbSource.readAll(s.url, MAX_BYTES);
        } else {
            throw new IOException("unsupported subtitle address");
        }
        return SubtitleParser.decode(bytes);
    }

    /** Writes the subtitle as a UTF-8 file in the app cache (for the software engine) and returns it. */
    public static File toCacheFile(Context c, RemoteSession.Subtitle s, int index) throws IOException {
        String text = text(c, s);
        File dir = new File(c.getCacheDir(), "subs");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String ext = s.format == null ? guessExt(s.url) : s.format.toLowerCase(Locale.ROOT);
        if (!ext.matches("srt|ass|ssa|vtt")) ext = "srt";
        File f = new File(dir, "remote-" + index + "." + ext);
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(Charset.forName("UTF-8")));
        }
        return f;
    }

    private static String guessExt(String url) {
        if (url == null) return "srt";
        String p = url;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        return TitleParser.extension(p).toLowerCase(Locale.ROOT);
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("subtitle too large");
        }
        return out.toByteArray();
    }
}

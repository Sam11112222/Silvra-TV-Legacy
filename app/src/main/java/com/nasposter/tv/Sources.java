package com.nasposter.tv;

import java.io.IOException;

/**
 * Picks the {@link Vfs} for a library URL: {@code smb://…} is the NAS share, {@code alist:/…} the AList server.
 * The AList side is registered only by {@link AListSource} when the AList toggle is on; until then, AList URLs
 * simply fail with an IOException (and callers fall back to placeholders).
 */
public final class Sources {

    public static final String ALIST_PREFIX = "alist:";

    private static volatile Vfs alist;

    private Sources() {}

    static void registerAList(Vfs vfs) {
        alist = vfs;
    }

    public static boolean isAList(String url) {
        return url != null && url.startsWith(ALIST_PREFIX);
    }

    public static Vfs forUrl(String url) throws IOException {
        if (url == null) throw new IOException("No address");
        if (url.regionMatches(true, 0, "smb://", 0, 6)) return SmbVfs.INSTANCE;
        if (isAList(url)) {
            Vfs v = alist;
            if (v == null) throw new IOException("AList is turned off");
            return v;
        }
        throw new IOException("Unsupported address");
    }

    public static byte[] readAll(String url, int maxBytes) throws IOException {
        try {
            return forUrl(url).readAll(url, maxBytes);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException(t.getClass().getSimpleName() + ": " + t.getMessage(), t);
        }
    }

    public static boolean exists(String url) throws IOException {
        try {
            return forUrl(url).exists(url);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException(t.getClass().getSimpleName() + ": " + t.getMessage(), t);
        }
    }
}

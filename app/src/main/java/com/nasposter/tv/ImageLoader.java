package com.nasposter.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loads poster images (read only) from the NAS or AList with a memory cache and a disk cache in app storage.
 * A missing or unreadable image leaves the placeholder in place.
 * Bitmaps are down-sampled to the poster size and stored as RGB_565 to stay small on low-RAM TVs.
 */
public final class ImageLoader {

    private static final int MAX_POSTER_BYTES = 8 * 1024 * 1024;
    private static ImageLoader instance;

    private final LruCache<String, Bitmap> memory;
    private final File diskDir;
    private final ExecutorService exec = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> failed = Collections.synchronizedSet(new HashSet<String>());

    public static synchronized ImageLoader get(Context c) {
        if (instance == null) instance = new ImageLoader(c.getApplicationContext());
        return instance;
    }

    private ImageLoader(Context c) {
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 6);
        memory = new LruCache<String, Bitmap>(maxKb) {
            @Override protected int sizeOf(String key, Bitmap b) {
                return b.getRowBytes() * b.getHeight() / 1024;
            }
        };
        diskDir = new File(c.getCacheDir(), "posters");
        //noinspection ResultOfMethodCallIgnored
        diskDir.mkdirs();
    }

    /** Shows {@code url} in {@code view} (or the placeholder if url is null / unreadable). */
    public void load(final String url, final ImageView view, final int targetWidth, final int placeholderRes) {
        view.setTag(R.id.tag_image_url, url);
        if (url == null || failed.contains(url)) {
            view.setImageResource(placeholderRes);
            return;
        }
        Bitmap b = memory.get(url + "@" + targetWidth);
        if (b != null) {
            view.setImageBitmap(b);
            return;
        }
        view.setImageResource(placeholderRes);
        exec.execute(new Runnable() {
            @Override public void run() {
                final Bitmap bmp = fetch(url, targetWidth);
                if (bmp == null) {
                    failed.add(url);
                    return;
                }
                memory.put(url + "@" + targetWidth, bmp);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (url.equals(view.getTag(R.id.tag_image_url))) view.setImageBitmap(bmp);
                    }
                });
            }
        });
    }

    private Bitmap fetch(String url, int targetWidth) {
        boolean local = url.startsWith("file://");
        File cached = local ? new File(url.substring(7)) : new File(diskDir, md5(url));
        try {
            if (!local && !cached.exists()) {
                byte[] data = Sources.readAll(url, MAX_POSTER_BYTES);
                File tmp = new File(diskDir, cached.getName() + ".tmp");
                try (OutputStream out = new FileOutputStream(tmp)) {
                    out.write(data);
                }
                if (!tmp.renameTo(cached)) return decode(data, targetWidth);
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(cached.getPath(), o);
            o.inSampleSize = sample(o.outWidth, targetWidth);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(cached.getPath(), o);
        } catch (Throwable e) {
            return null;
        }
    }

    private static Bitmap decode(byte[] data, int targetWidth) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        o.inSampleSize = sample(o.outWidth, targetWidth);
        o.inJustDecodeBounds = false;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    private static int sample(int width, int target) {
        int s = 1;
        while (width / (s * 2) >= target) s *= 2;
        return s;
    }

    public void clear() {
        memory.evictAll();
        failed.clear();
        File[] files = diskDir.listFiles();
        if (files != null) for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x & 0xFF));
            return b.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}

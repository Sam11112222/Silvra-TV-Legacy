package com.nasposter.tv;

import java.io.IOException;
import java.util.List;

/**
 * Read-only view of a library source (SMB share or AList server). The scanner, image loader and metadata
 * readers go through this, so they work the same way for both sources. There are no write methods:
 * the TV never writes to a library source.
 */
public interface Vfs {

    /** One directory entry. Directory URLs end with '/'. Size and time are filled for video files only. */
    final class Entry {
        public final String name;   // without trailing '/'
        public final String url;
        public final boolean dir;
        public final long size;
        public final long modified;

        public Entry(String name, String url, boolean dir, long size, long modified) {
            this.name = name;
            this.url = url;
            this.dir = dir;
            this.size = size;
            this.modified = modified;
        }
    }

    /** Lists a directory URL (ending with '/'). Throws if the directory cannot be read. */
    List<Entry> list(String dirUrl) throws IOException;

    /** Reads a small file completely; throws if it is larger than {@code maxBytes}. */
    byte[] readAll(String url, int maxBytes) throws IOException;

    /** True if the file or directory exists; throws if the source cannot be reached. */
    boolean exists(String url) throws IOException;
}

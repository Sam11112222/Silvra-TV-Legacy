package com.nasposter.tv;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import jcifs.smb.SmbFile;

/** {@link Vfs} over the configured SMB share (jcifs-ng). Every SmbFile handle is closed before returning. */
public final class SmbVfs implements Vfs {

    public static final SmbVfs INSTANCE = new SmbVfs();

    private SmbVfs() {}

    @Override public List<Entry> list(String dirUrl) throws IOException {
        List<Entry> out = new ArrayList<>();
        try (SmbFile dir = SmbSource.file(dirUrl)) {
            SmbFile[] children = dir.listFiles();
            for (SmbFile c : children) {
                try {
                    String name = c.getName();
                    boolean isDir = name.endsWith("/");
                    String clean = isDir ? name.substring(0, name.length() - 1) : name;
                    long size = 0, modified = 0;
                    if (!isDir && TitleParser.isVideo(clean)) {
                        // Attributes come with the directory listing, so these do not cost extra round trips.
                        size = c.length();
                        modified = c.lastModified();
                    }
                    out.add(new Entry(clean, c.getPath(), isDir, size, modified));
                } finally {
                    c.close();
                }
            }
        }
        return out;
    }

    @Override public byte[] readAll(String url, int maxBytes) throws IOException {
        return SmbSource.readAll(url, maxBytes);
    }

    @Override public boolean exists(String url) throws IOException {
        try (SmbFile f = SmbSource.file(url)) {
            return f.exists();
        }
    }
}

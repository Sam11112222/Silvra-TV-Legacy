package com.nasposter.tv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.util.Properties;

import jcifs.CIFSContext;
import jcifs.CIFSException;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbFile;

/** Shared SMB (Windows file sharing) client for the configured NAS. Thread-safe. */
public final class SmbSource {

    private static CIFSContext context;

    private SmbSource() {}

    /** (Re)builds the SMB context from the saved settings. Call after the settings change. */
    public static synchronized void configure(NasConfig cfg) throws CIFSException {
        context = build(cfg);
    }

    private static CIFSContext build(NasConfig cfg) throws CIFSException {
        Properties p = new Properties();
        // Negotiate the best dialect the NAS offers; SMB1 is kept only as a fallback for very old NAS boxes.
        p.setProperty("jcifs.smb.client.minVersion", "SMB1");
        p.setProperty("jcifs.smb.client.maxVersion", "SMB311");
        p.setProperty("jcifs.smb.client.connTimeout", "10000");
        p.setProperty("jcifs.smb.client.responseTimeout", "30000");
        p.setProperty("jcifs.smb.client.soTimeout", "60000");
        p.setProperty("jcifs.smb.client.dfs.disabled", "true");
        p.setProperty("jcifs.resolveOrder", "DNS,BCAST");
        p.setProperty("jcifs.netbios.cachePolicy", "600");
        BaseContext base = new BaseContext(new PropertyConfiguration(p));
        String user = cfg.user == null ? "" : cfg.user.trim();
        if (user.isEmpty()) {
            return base.withGuestCrendentials();
        }
        return base.withCredentials(new NtlmPasswordAuthenticator(
                cfg.domain == null ? "" : cfg.domain.trim(), user, cfg.password == null ? "" : cfg.password));
    }

    /**
     * A separate SMB context for credentials pushed from the phone with one playback request. It is never stored and
     * does not replace the configured NAS connection.
     */
    public static CIFSContext contextFor(String domain, String user, String password) throws CIFSException {
        NasConfig c = new NasConfig();
        c.domain = domain == null ? "" : domain;
        c.user = user == null ? "" : user;
        c.password = password == null ? "" : password;
        return build(c);
    }

    public static synchronized CIFSContext context() {
        if (context == null) throw new IllegalStateException("NAS not configured");
        return context;
    }

    public static boolean isConfigured() {
        synchronized (SmbSource.class) {
            return context != null;
        }
    }

    public static SmbFile file(String url) throws MalformedURLException {
        return new SmbFile(url, context());
    }

    /** Reads a small file (NFO, poster) completely, up to {@code maxBytes}. */
    public static byte[] readAll(String url, int maxBytes) throws IOException {
        try (SmbFile f = file(url); InputStream in = f.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > maxBytes) throw new IOException("File too large: " + url);
            }
            return out.toByteArray();
        }
    }
}

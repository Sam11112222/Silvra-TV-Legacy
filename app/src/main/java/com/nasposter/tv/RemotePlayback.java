package com.nasposter.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import java.io.IOException;
import java.net.URI;
import java.util.Locale;

/** Starting players: the TV's own player (v1) or the LibVLC software engine, for library files or phone queues. */
public final class RemotePlayback {

    /** The phone sent an smb:// address this TV has no credentials for (JSON-RPC -32003). */
    public static final class SourceNotConfiguredException extends IOException {
        public SourceNotConfiguredException() { super("SMB share not configured on this TV"); }
    }

    /** Scheme other than http, https or smb (JSON-RPC -32004). */
    public static final class UnsupportedUrlException extends IOException {
        public UnsupportedUrlException(String msg) { super(msg); }
    }

    private RemotePlayback() {}

    /** Player class for the current toggles. Checking does not load the engine. */
    public static Class<? extends Activity> playerClass(Context c) {
        return Features.softwareEngine(c) ? VlcPlayerActivity.class : PlayerActivity.class;
    }

    /** Throws if the item's address cannot be played on this TV; nothing is opened. */
    public static void validate(Context c, RemoteSession.Item it) throws IOException {
        String lower = it.url == null ? "" : it.url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            parse(it.url);
            return;
        }
        if (lower.startsWith("smb://")) {
            parse(it.url);
            if (!matchesConfiguredNas(c, it.url) && (it.smbUser == null || it.smbUser.isEmpty())) {
                throw new SourceNotConfiguredException();
            }
            return;
        }
        throw new UnsupportedUrlException("Only http, https and smb addresses can be played");
    }

    /** Local proxy URL the player opens for a phone-queue item. */
    public static String localUrl(Context c, RemoteSession.Item it) throws IOException {
        validate(c, it);
        String lower = it.url.toLowerCase(Locale.ROOT);
        StreamProxy proxy = StreamProxy.get(c);
        if (lower.startsWith("http")) return proxy.urlFor(it.url, it.headers, null);
        if (matchesConfiguredNas(c, it.url)) {
            if (!SmbSource.isConfigured()) SmbSource.configure(NasConfig.load(c));
            return proxy.urlFor(it.url);
        }
        return proxy.urlFor(it.url, null, SmbSource.contextFor(it.smbDomain, it.smbUser, it.smbPassword));
    }

    /** True if an smb:// URL is on the host and share this TV is set up for. */
    static boolean matchesConfiguredNas(Context c, String smbUrl) {
        NasConfig cfg = NasConfig.load(c);
        if (!cfg.isComplete()) return false;
        try {
            String[] a = hostAndShare(cfg.rootUrl());
            String[] b = hostAndShare(smbUrl);
            return a != null && b != null && a[0].equalsIgnoreCase(b[0]) && a[1].equalsIgnoreCase(b[1]);
        } catch (Throwable t) {
            return false;
        }
    }

    /** {host, share} of an smb:// URL, or null. Works on raw (non-encoded) UTF-8 paths. */
    static String[] hostAndShare(String smbUrl) {
        if (smbUrl == null || !smbUrl.regionMatches(true, 0, "smb://", 0, 6)) return null;
        String rest = smbUrl.substring(6);
        int slash = rest.indexOf('/');
        if (slash <= 0) return null;
        String host = rest.substring(0, slash);
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        String after = rest.substring(slash + 1);
        int s2 = after.indexOf('/');
        String share = s2 >= 0 ? after.substring(0, s2) : after;
        if (host.isEmpty() || share.isEmpty()) return null;
        return new String[]{host, share};
    }

    private static void parse(String url) throws UnsupportedUrlException {
        try {
            String u = url.replace(" ", "%20");
            if (!url.regionMatches(true, 0, "smb://", 0, 6)) URI.create(u);
            if (url.length() > 8192) throw new UnsupportedUrlException("Address too long");
        } catch (IllegalArgumentException e) {
            throw new UnsupportedUrlException("Malformed address");
        }
    }

    /** Opens the phone's queue at its current position in a fresh player. */
    public static void startRemote(Context c) {
        Intent i = new Intent(c, playerClass(c));
        i.putExtra(PlayerActivity.EXTRA_REMOTE, true);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }
}

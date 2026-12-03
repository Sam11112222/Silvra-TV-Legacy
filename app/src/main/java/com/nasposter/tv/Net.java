package com.nasposter.tv;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS for old TVs. Android 4.4 ships TLS 1.2 switched off and lacks newer root certificates
 * (ISRG Root X1 used by image.tmdb.org, Amazon Root CA 1 used by api.themoviedb.org).
 * This enables TLS 1.2 and trusts the system roots plus a few bundled, well-known roots.
 * Certificate and host-name checks stay fully on.
 * Initialised lazily, only by modules that need HTTPS (poster API, AList, remote streams), never at app start.
 */
public final class Net {

    public static final class HttpException extends IOException {
        public final int code;
        HttpException(int code, String msg) {
            super("HTTP " + code + (msg == null ? "" : ": " + msg));
            this.code = code;
        }
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int[] BUNDLED_ROOTS = {R.raw.isrg_root_x1, R.raw.amazon_root_ca1, R.raw.sfs_root_g2};
    private static SSLSocketFactory factory;
    private static X509TrustManager trustManager;

    private Net() {}

    public static synchronized void init(Context c) {
        if (factory != null) return;
        try {
            X509TrustManager system = defaultTrustManager(null);
            KeyStore extra = KeyStore.getInstance(KeyStore.getDefaultType());
            extra.load(null, null);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            for (int id : BUNDLED_ROOTS) {
                try (InputStream in = c.getResources().openRawResource(id)) {
                    X509Certificate cert = (X509Certificate) cf.generateCertificate(in);
                    extra.setCertificateEntry("bundled-" + id, cert);
                }
            }
            X509TrustManager bundled = defaultTrustManager(extra);
            X509TrustManager either = new EitherTrustManager(system, bundled);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{either}, null);
            factory = new Tls12SocketFactory(ctx.getSocketFactory());
            trustManager = either;
        } catch (Throwable e) {
            // Fall back to the platform defaults; requests to sites with new roots may then fail.
            factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try {
                trustManager = defaultTrustManager(null);
            } catch (Throwable ignored) {
                trustManager = null;
            }
        }
    }

    /** TLS 1.2-enabled socket factory (after {@link #init}); null before. */
    public static synchronized SSLSocketFactory socketFactory() {
        return factory;
    }

    /** Trust manager matching {@link #socketFactory()}; null before {@link #init} or if unavailable. */
    public static synchronized X509TrustManager trustManager() {
        return trustManager;
    }

    private static X509TrustManager defaultTrustManager(KeyStore ks) throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
        }
        throw new IllegalStateException("no X509TrustManager");
    }

    /** GET a URL and return the body. Non-2xx responses throw {@link HttpException}. */
    public static byte[] get(String url, Map<String, String> headers, int maxBytes) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        if (conn instanceof HttpsURLConnection && factory != null) {
            ((HttpsURLConnection) conn).setSSLSocketFactory(factory);
        }
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", userAgent());
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (headers != null) {
            for (Map.Entry<String, String> h : headers.entrySet()) conn.setRequestProperty(h.getKey(), h.getValue());
        }
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String msg = null;
                InputStream err = conn.getErrorStream();
                if (err != null) {
                    try {
                        msg = new String(readAll(err, 4096, true), UTF8);
                    } finally {
                        err.close();
                    }
                }
                throw new HttpException(code, msg);
            }
            try (InputStream in = conn.getInputStream()) {
                return readAll(in, maxBytes, false);
            }
        } finally {
            conn.disconnect();
        }
    }

    public static String userAgent() {
        return "SilvraTVLegacy/" + BuildConfig.VERSION_NAME + " (Android " + Build.VERSION.RELEASE + ")";
    }

    public static String getString(String url, Map<String, String> headers) throws IOException {
        return new String(get(url, headers, 4 * 1024 * 1024), UTF8);
    }

    private static byte[] readAll(InputStream in, int max, boolean truncate) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            int room = max - out.size();
            if (n > room) {
                if (truncate) {
                    out.write(buf, 0, room);
                    break;
                }
                throw new IOException("Response too large");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** Accepts a chain if either the system store or the bundled roots validate it. */
    private static final class EitherTrustManager implements X509TrustManager {
        private final X509TrustManager a;
        private final X509TrustManager b;

        EitherTrustManager(X509TrustManager a, X509TrustManager b) {
            this.a = a;
            this.b = b;
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            a.checkClientTrusted(chain, authType);
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                a.checkServerTrusted(chain, authType);
            } catch (CertificateException first) {
                b.checkServerTrusted(chain, authType);   // throws if neither trusts the chain
            }
        }

        @Override public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> all = new ArrayList<>(Arrays.asList(a.getAcceptedIssuers()));
            all.addAll(Arrays.asList(b.getAcceptedIssuers()));
            return all.toArray(new X509Certificate[0]);
        }
    }

    /** Turns on TLS 1.1/1.2 on every socket (they exist but are disabled by default on Android 4.4). */
    private static final class Tls12SocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory d;

        Tls12SocketFactory(SSLSocketFactory d) { this.d = d; }

        private Socket patch(Socket s) {
            if (s instanceof SSLSocket) {
                SSLSocket ss = (SSLSocket) s;
                List<String> want = new ArrayList<>();
                for (String p : ss.getSupportedProtocols()) {
                    if (p.equals("TLSv1.2") || p.equals("TLSv1.3") || p.equals("TLSv1.1")) want.add(p);
                }
                if (!want.isEmpty()) ss.setEnabledProtocols(want.toArray(new String[0]));
                // Add supported-but-disabled GCM / ChaCha20 suites in front of the defaults.
                List<String> suites = new ArrayList<>();
                for (String c : ss.getSupportedCipherSuites()) {
                    if ((c.contains("_GCM_") || c.contains("CHACHA20")) && (c.contains("ECDHE") || c.startsWith("TLS_AES") || c.startsWith("TLS_CHACHA")))
                        suites.add(c);
                }
                for (String c : ss.getEnabledCipherSuites()) if (!suites.contains(c)) suites.add(c);
                ss.setEnabledCipherSuites(suites.toArray(new String[0]));
            }
            return s;
        }

        @Override public String[] getDefaultCipherSuites() { return d.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return d.getSupportedCipherSuites(); }
        @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return patch(d.createSocket(s, host, port, autoClose));
        }
        @Override public Socket createSocket(String host, int port) throws IOException {
            return patch(d.createSocket(host, port));
        }
        @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return patch(d.createSocket(host, port, localHost, localPort));
        }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException {
            return patch(d.createSocket(host, port));
        }
        @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return patch(d.createSocket(address, port, localAddress, localPort));
        }
    }
}

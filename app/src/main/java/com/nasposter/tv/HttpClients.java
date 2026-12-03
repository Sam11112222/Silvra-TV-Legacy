package com.nasposter.tv;

import android.content.Context;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;

import okhttp3.ConnectionSpec;
import okhttp3.OkHttpClient;

/**
 * Shared OkHttp 3.12 client (the OkHttp line that supports Android 4.x) with TLS 1.2 and current root certificates
 * from {@link Net}. Created on first use by the AList module or remote streams only.
 */
public final class HttpClients {

    private static OkHttpClient client;

    private HttpClients() {}

    public static synchronized OkHttpClient get(Context c) {
        if (client == null) {
            Net.init(c.getApplicationContext());
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .connectionSpecs(Arrays.asList(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT));
            SSLSocketFactory f = Net.socketFactory();
            X509TrustManager tm = Net.trustManager();
            if (f != null && tm != null) b.sslSocketFactory(f, tm);
            client = b.build();
        }
        return client;
    }
}

package com.nasposter.tv;

import android.content.Context;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * An AList error with a kind, so the UI can show a short, friendly message instead of a stack trace.
 * AList reports errors as JSON {@code {code, message}}, often with HTTP 200; the underlying cloud drive's
 * rate limits and permission errors arrive the same way.
 */
public final class AListException extends IOException {

    public enum Kind { NOT_FOUND, RATE_LIMIT, FORBIDDEN, AUTH, SERVER, NETWORK, BAD_RESPONSE }

    public final Kind kind;
    public final int code;

    public AListException(Kind kind, int code, String message) {
        super(message);
        this.kind = kind;
        this.code = code;
    }

    /** Classifies an AList response code and message (PROJECT_SPEC §3). */
    public static Kind classify(int code, String message) {
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (m.contains("object not found") || m.contains("not found") || m.contains("not exist") || code == 404) {
            return Kind.NOT_FOUND;
        }
        if (code == 429 || m.contains("rate limit") || m.contains("too many") || m.contains("频繁") || m.contains("限流")
                || m.contains("frequent") || m.contains("throttl")) {
            return Kind.RATE_LIMIT;
        }
        if (code == 401 || (m.contains("token") && (m.contains("invalid") || m.contains("expired")))
                || m.contains("password is incorrect") || m.contains("unauthorized")) {
            return Kind.AUTH;
        }
        if (code == 403 || m.contains("permission") || m.contains("not allowed") || m.contains("read only")
                || m.contains("read-only") || m.contains("forbidden") || m.contains("denied")) {
            return Kind.FORBIDDEN;
        }
        return Kind.SERVER;
    }

    /** A short localized sentence for any AList / network failure. Never throws. */
    public static String friendly(Context c, Throwable t) {
        try {
            if (t instanceof AListException) {
                AListException e = (AListException) t;
                switch (e.kind) {
                    case NOT_FOUND: return c.getString(R.string.alist_err_not_found);
                    case RATE_LIMIT: return c.getString(R.string.alist_err_rate_limit);
                    case FORBIDDEN: return c.getString(R.string.alist_err_forbidden);
                    case AUTH: return c.getString(R.string.alist_err_auth);
                    case BAD_RESPONSE: return c.getString(R.string.alist_err_bad_response);
                    case NETWORK: return c.getString(R.string.alist_err_network);
                    default: return c.getString(R.string.alist_err_server, String.valueOf(e.getMessage()));
                }
            }
            if (t instanceof UnknownHostException || t instanceof ConnectException || t instanceof InterruptedIOException) {
                return c.getString(R.string.alist_err_network);
            }
            return c.getString(R.string.alist_err_server, String.valueOf(t.getMessage()));
        } catch (Throwable ignored) {
            return String.valueOf(t.getMessage());
        }
    }
}

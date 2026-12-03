package com.nasposter.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONObject;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.UUID;

/**
 * One-time pairing for the remote receiver (PROTOCOL.md §2.3): the TV shows a 6-digit code, the phone sends it back
 * and receives a random token. Only a SHA-256 hash of each token is stored. This is not an account.
 */
public final class RemotePairing {

    public static final class PairingException extends Exception {
        public final int code;

        PairingException(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    private static final String PREFS = "remote_pairing";
    private static final long CODE_TTL_MS = 120_000;
    private static final long LOCKOUT_MS = 60_000;
    private static final int MAX_FAILURES = 5;

    private final SharedPreferences prefs;
    private final SecureRandom random = new SecureRandom();

    private String pendingCode;
    private String pendingClient;
    private long pendingExpires;
    private int failures;
    private long lockedUntil;

    public RemotePairing(Context c) {
        prefs = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Stable random id of this TV, created on first use. */
    public synchronized String deviceId() {
        String id = prefs.getString("device_id", null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            prefs.edit().putString("device_id", id).apply();
        }
        return id;
    }

    /** Starts pairing for a phone; returns the code to show on the TV. */
    public synchronized String startPairing(String clientId) throws PairingException {
        long now = System.currentTimeMillis();
        if (now < lockedUntil) throw new PairingException(-32009, "Too many wrong codes, try again in a minute");
        if (pendingCode != null && now <= pendingExpires) {
            // A code is on screen: the same phone sees it again; another phone must wait (no hijacking).
            if (clientId.equals(pendingClient)) return pendingCode;
            throw new PairingException(-32008, "Another phone is pairing right now");
        }
        pendingCode = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        pendingClient = clientId;
        pendingExpires = now + CODE_TTL_MS;
        return pendingCode;
    }

    /** Checks the code; returns a new token on success. */
    public synchronized String finishPairing(String clientId, String clientName, String code) throws PairingException {
        long now = System.currentTimeMillis();
        if (now < lockedUntil) throw new PairingException(-32009, "Too many wrong codes, try again in a minute");
        if (pendingCode == null || now > pendingExpires || !pendingCode.equals(code) || !clientId.equals(pendingClient)) {
            if (++failures >= MAX_FAILURES) {
                lockedUntil = now + LOCKOUT_MS;
                failures = 0;
                pendingCode = null;
            }
            throw new PairingException(-32001, "Wrong or expired code");
        }
        failures = 0;
        pendingCode = null;
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        try {
            JSONObject all = new JSONObject(prefs.getString("tokens", "{}"));
            all.put(hash(token), new JSONObject().put("clientId", clientId).put("name", clientName == null ? "" : clientName));
            prefs.edit().putString("tokens", all.toString()).apply();
        } catch (Throwable t) {
            throw new PairingException(-32603, "Could not store pairing");
        }
        return token;
    }

    /** True while a code is being shown. */
    public synchronized boolean isPairingPending() {
        return pendingCode != null && System.currentTimeMillis() <= pendingExpires;
    }

    public boolean isValid(String token) {
        if (token == null || token.isEmpty()) return false;
        try {
            return new JSONObject(prefs.getString("tokens", "{}")).has(hash(token));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Settings → "Forget paired phones". */
    public static void forgetAll(Context c) {
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("tokens").apply();
    }

    public static int pairedCount(Context c) {
        try {
            return new JSONObject(c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString("tokens", "{}")).length();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String hash(String token) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(token.getBytes("UTF-8"));
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format(Locale.ROOT, "%02x", x & 0xFF));
        return b.toString();
    }
}

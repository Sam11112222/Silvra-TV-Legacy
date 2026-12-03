package com.nasposter.tv;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.io.IOException;

/**
 * The Kore-style remote receiver (PROTOCOL.md §2). Runs only while the "Mobile remote control service" toggle is on:
 * it is started from Settings or at app start when the toggle is on, and stops itself otherwise. While stopped there
 * is no socket, thread, mDNS registration or lifecycle callback.
 */
public final class RemoteService extends Service {

    private static final String TAG = "RemoteService";
    public static final String SERVICE_TYPE = "_silvra-remote._tcp";
    public static final int DEFAULT_PORT = 47800;
    private static final int PORT_TRIES = 10;

    private static volatile int runningPort = -1;

    private RemoteServer server;
    private NsdManager nsd;
    private NsdManager.RegistrationListener registration;

    /** Starts or stops the receiver to match the toggle. */
    public static void sync(Context c) {
        Intent i = new Intent(c.getApplicationContext(), RemoteService.class);
        try {
            if (Features.isOn(c, Features.REMOTE)) c.getApplicationContext().startService(i);
            else c.getApplicationContext().stopService(i);
        } catch (Throwable t) {
            Log.w(TAG, "cannot change remote service state: " + t.getMessage());
        }
    }

    /** Port the receiver listens on, or -1 when it is not running. */
    public static int port() {
        return runningPort;
    }

    static String deviceName(Context c) {
        String model = Build.MODEL == null ? "TV" : Build.MODEL.trim();
        return c.getString(R.string.app_name) + " (" + model + ")";
    }

    @Override public void onCreate() {
        super.onCreate();
        if (!Features.isOn(this, Features.REMOTE)) {
            stopSelf();
            return;
        }
        RemotePairing pairing = new RemotePairing(this);
        for (int i = 0; i < PORT_TRIES && server == null; i++) {
            RemoteServer s = new RemoteServer(getApplicationContext(), pairing, DEFAULT_PORT + i);
            try {
                s.startServer();
                server = s;
                runningPort = DEFAULT_PORT + i;
            } catch (IOException e) {
                Log.w(TAG, "port " + (DEFAULT_PORT + i) + " busy: " + e.getMessage());
            } catch (Throwable t) {
                Log.w(TAG, "remote server failed: " + t.getMessage());
                break;
            }
        }
        if (server == null) {
            stopSelf();
            return;
        }
        RemoteBridge.setListener(server);
        RemoteForeground.install(getApplication(), null);
        register(runningPort);
    }

    /** mDNS / DNS-SD announcement. Android 4.4 cannot publish TXT records, so the phone asks Silvra.GetInfo instead. */
    private void register(int port) {
        try {
            nsd = (NsdManager) getSystemService(Context.NSD_SERVICE);
            if (nsd == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName(deviceName(this));
            info.setServiceType(SERVICE_TYPE);
            info.setPort(port);
            registration = new NsdManager.RegistrationListener() {
                @Override public void onRegistrationFailed(NsdServiceInfo s, int err) { Log.w(TAG, "mDNS registration failed: " + err); }
                @Override public void onUnregistrationFailed(NsdServiceInfo s, int err) { }
                @Override public void onServiceRegistered(NsdServiceInfo s) { }
                @Override public void onServiceUnregistered(NsdServiceInfo s) { }
            };
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
        } catch (Throwable t) {
            registration = null;
            Log.w(TAG, "mDNS unavailable: " + t.getMessage());
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Features.isOn(this, Features.REMOTE)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        runningPort = -1;
        RemoteBridge.setListener(null);
        if (!Features.isOn(this, Features.REMOTE)) RemoteForeground.uninstall(getApplication());
        if (nsd != null && registration != null) {
            try {
                nsd.unregisterService(registration);
            } catch (Throwable ignored) {
                // already gone
            }
        }
        registration = null;
        final RemoteServer s = server;
        server = null;
        if (s != null) {
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        s.stopServer();
                    } catch (Throwable ignored) {
                        // stopping anyway
                    }
                }
            }, "remote-stop").start();
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}

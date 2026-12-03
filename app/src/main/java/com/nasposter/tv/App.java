package com.nasposter.tv;

import android.util.Log;

import androidx.multidex.MultiDexApplication;

/**
 * Application: restores the NAS connection and detects the TV hardware as soon as the app starts (v1 baseline).
 * Optional modules start only when their toggle is on; with every toggle off (the fresh-install default) nothing
 * else is initialised: no AList client, no remote server or mDNS, no TLS setup, no native libraries.
 */
public final class App extends MultiDexApplication {

    @Override public void onCreate() {
        super.onCreate();
        NasConfig cfg = NasConfig.load(this);
        if (cfg.isComplete()) {
            try {
                SmbSource.configure(cfg);
            } catch (Throwable e) {
                Log.w("App", "SMB configuration failed", e);
            }
        }
        // Hardware detection runs once at startup, off the main thread; later calls reuse the result.
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    DeviceCaps.get(App.this);
                } catch (Throwable t) {
                    Log.w("App", "device detection failed", t);
                }
            }
        }, "device-caps").start();

        if (Features.isOn(this, Features.ALIST)) AListSource.configure(this);
        if (Features.isOn(this, Features.REMOTE)) {
            RemoteForeground.install(this, null);
            RemoteService.sync(this);
        }
    }
}

package com.nasposter.tv;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

import java.lang.ref.WeakReference;

/**
 * Which Silvra screen is on top, so the phone's arrow keys ({@code Input.*}) reach it. Installed only while the remote
 * toggle is on: from {@link App} at start-up (before any screen opens) or from Settings when the toggle is switched on.
 */
public final class RemoteForeground {

    private static WeakReference<Activity> current = new WeakReference<>(null);
    private static Application.ActivityLifecycleCallbacks callbacks;

    private RemoteForeground() {}

    public static synchronized void install(Application app, Activity onTopNow) {
        if (onTopNow != null) current = new WeakReference<>(onTopNow);
        if (callbacks != null) return;
        callbacks = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { set(a); }
            @Override public void onActivityPaused(Activity a) { clear(a); }
            @Override public void onActivityDestroyed(Activity a) { clear(a); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        };
        app.registerActivityLifecycleCallbacks(callbacks);
    }

    public static synchronized void uninstall(Application app) {
        if (callbacks != null) app.unregisterActivityLifecycleCallbacks(callbacks);
        callbacks = null;
        current = new WeakReference<>(null);
    }

    static synchronized Activity get() {
        Activity a = current.get();
        return a == null || a.isFinishing() ? null : a;
    }

    private static synchronized void set(Activity a) {
        current = new WeakReference<>(a);
    }

    private static synchronized void clear(Activity a) {
        if (current.get() == a) current = new WeakReference<>(null);
    }
}

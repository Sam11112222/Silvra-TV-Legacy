package com.nasposter.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/** Shows the 6-digit pairing code for a phone (PROTOCOL.md §2.3). Closes itself after 120 s or once paired. */
public final class PairCodeActivity extends Activity {

    private static final String EXTRA_CODE = "code";
    private static final String EXTRA_NAME = "name";
    private static final long SHOW_MS = 120_000;

    private static WeakReference<PairCodeActivity> current = new WeakReference<>(null);
    private final Handler h = new Handler();

    static void show(Context c, String code, String clientName) {
        try {
            Intent i = new Intent(c, PairCodeActivity.class);
            i.putExtra(EXTRA_CODE, code);
            i.putExtra(EXTRA_NAME, clientName);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            c.startActivity(i);
        } catch (Throwable ignored) {
            // the phone will report that pairing did not complete
        }
    }

    static void dismiss() {
        PairCodeActivity a = current.get();
        if (a != null && !a.isFinishing()) a.finish();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_pair_code);
        current = new WeakReference<>(this);
        bind(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        bind(intent);
    }

    private void bind(Intent i) {
        String name = i.getStringExtra(EXTRA_NAME);
        ((TextView) findViewById(R.id.pair_code)).setText(i.getStringExtra(EXTRA_CODE));
        ((TextView) findViewById(R.id.pair_message)).setText(getString(R.string.remote_pair_message,
                name == null || name.isEmpty() ? getString(R.string.remote_pair_unknown_phone) : name));
        h.removeCallbacksAndMessages(null);
        h.postDelayed(new Runnable() {
            @Override public void run() { finish(); }
        }, SHOW_MS);
    }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        if (current.get() == this) current = new WeakReference<>(null);
        super.onDestroy();
    }
}

package com.nasposter.tv;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Locale;

import jcifs.smb.SmbFile;

/**
 * Settings: the NAS connection (v1), the AList server (only while its toggle is on), the movie poster API section with
 * the "Read directory config" toggle, the feature and compatibility toggles, and About. "Test and save" connects and
 * lists the folder before anything is stored. Toggles apply immediately; all of them are off on a fresh install.
 */
public final class SetupActivity extends Activity {

    static final String BLOG_URL = "https://blog.sam1112220.xyz";
    static final String BILIBILI_URL = "https://b23.tv/TxObfuq";

    private EditText host, share, folder, user, password, domain, tmdbKey;
    private EditText alistUrl, alistRoot, alistUser, alistPassword;
    private CheckBox posterApi, readConfig, alist, remote, ffmpeg, swVideo;
    private View alistSection;
    private TextView result, remoteStatus;
    private Button save, forgetPaired;
    private boolean testing;
    /** A toggle that changes what the wall shows was flipped: the wall rescans when Settings closes. */
    private boolean libraryChanged;
    private final Handler h = new Handler();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_setup);
        host = (EditText) findViewById(R.id.host);
        share = (EditText) findViewById(R.id.share);
        folder = (EditText) findViewById(R.id.folder);
        user = (EditText) findViewById(R.id.user);
        password = (EditText) findViewById(R.id.password);
        domain = (EditText) findViewById(R.id.domain);
        result = (TextView) findViewById(R.id.result);
        save = (Button) findViewById(R.id.save);
        tmdbKey = (EditText) findViewById(R.id.tmdb_key);
        ((TvEditText) tmdbKey).setOnCommitListener(new TvEditText.OnCommitListener() {
            @Override public void onCommit(TvEditText field, String text) {
                NasConfig saved = NasConfig.load(SetupActivity.this);
                if (text.trim().equals(saved.tmdbKey)) return;
                saved.tmdbKey = text.trim();
                saved.save(SetupActivity.this);
                Toast.makeText(SetupActivity.this, R.string.input_saved, Toast.LENGTH_SHORT).show();
            }
        });
        alistSection = findViewById(R.id.alist_section);
        alistUrl = (EditText) findViewById(R.id.alist_url);
        alistRoot = (EditText) findViewById(R.id.alist_root);
        alistUser = (EditText) findViewById(R.id.alist_user);
        alistPassword = (EditText) findViewById(R.id.alist_password);
        posterApi = (CheckBox) findViewById(R.id.t_poster_api);
        readConfig = (CheckBox) findViewById(R.id.t_read_config);
        alist = (CheckBox) findViewById(R.id.t_alist);
        remote = (CheckBox) findViewById(R.id.t_remote);
        ffmpeg = (CheckBox) findViewById(R.id.t_ffmpeg);
        swVideo = (CheckBox) findViewById(R.id.t_swvideo);
        remoteStatus = (TextView) findViewById(R.id.remote_status);
        forgetPaired = (Button) findViewById(R.id.forget_paired);

        NasConfig c = NasConfig.load(this);
        host.setText(c.host);
        share.setText(c.share);
        folder.setText(c.folder);
        user.setText(c.user);
        password.setText(c.password);
        domain.setText(c.domain);
        tmdbKey.setText(c.tmdbKey);
        AListConfig a = AListConfig.load(this);
        alistUrl.setText(a.url);
        alistRoot.setText(a.root);
        alistUser.setText(a.user);
        alistPassword.setText(a.password);
        ((TextView) findViewById(R.id.tmdb_help)).setText(
                getString(R.string.setup_tmdb_help, MetadataStore.FOLDER) + "\n\n" + Tmdb.ATTRIBUTION);

        bindToggles();
        bindAccel();
        bindAbout();

        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { test(); }
        });
        findViewById(R.id.cancel).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { close(); }
        });
        forgetPaired.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                RemotePairing.forgetAll(SetupActivity.this);
                updateRemoteStatus();
                Toast.makeText(SetupActivity.this, R.string.remote_forgotten, Toast.LENGTH_SHORT).show();
            }
        });
        (c.isComplete() ? save : host).requestFocus();
    }

    @Override public void onBackPressed() {
        close();
    }

    private void close() {
        setResult(libraryChanged ? RESULT_OK : RESULT_CANCELED);
        finish();
    }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ toggles

    private void bindToggles() {
        posterApi.setChecked(Features.isOn(this, Features.POSTER_API));
        readConfig.setChecked(Features.isOn(this, Features.READ_DIR_CONFIG));
        alist.setChecked(Features.isOn(this, Features.ALIST));
        remote.setChecked(Features.isOn(this, Features.REMOTE));
        ffmpeg.setChecked(Features.isOn(this, Features.FFMPEG_AUDIO));
        swVideo.setChecked(Features.isOn(this, Features.SOFTWARE_VIDEO));
        alistSection.setVisibility(alist.isChecked() ? View.VISIBLE : View.GONE);
        updateRemoteStatus();

        CompoundButton.OnCheckedChangeListener l = new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                if (b == posterApi) {
                    Features.set(SetupActivity.this, Features.POSTER_API, on);
                    libraryChanged = true;
                } else if (b == readConfig) {
                    Features.set(SetupActivity.this, Features.READ_DIR_CONFIG, on);
                    libraryChanged = true;
                } else if (b == alist) {
                    Features.set(SetupActivity.this, Features.ALIST, on);
                    alistSection.setVisibility(on ? View.VISIBLE : View.GONE);
                    if (on) AListSource.configure(SetupActivity.this);
                    else AListSource.disable();
                    libraryChanged = true;
                } else if (b == remote) {
                    Features.set(SetupActivity.this, Features.REMOTE, on);
                    if (on) RemoteForeground.install(getApplication(), SetupActivity.this);
                    else RemoteForeground.uninstall(getApplication());
                    RemoteService.sync(SetupActivity.this);
                    updateRemoteStatus();
                    h.postDelayed(new Runnable() {
                        @Override public void run() { updateRemoteStatus(); }
                    }, 800);
                } else if (b == ffmpeg) {
                    Features.set(SetupActivity.this, Features.FFMPEG_AUDIO, on);
                } else if (b == swVideo) {
                    Features.set(SetupActivity.this, Features.SOFTWARE_VIDEO, on);
                }
            }
        };
        posterApi.setOnCheckedChangeListener(l);
        readConfig.setOnCheckedChangeListener(l);
        alist.setOnCheckedChangeListener(l);
        remote.setOnCheckedChangeListener(l);
        ffmpeg.setOnCheckedChangeListener(l);
        swVideo.setOnCheckedChangeListener(l);
    }

    // ------------------------------------------------------------------ 多线程播放加速

    /** Master toggle, then (when on) a − / + stepper (1-32) and preset buttons; every change is saved at once. */
    private void bindAccel() {
        final CheckBox toggle = (CheckBox) findViewById(R.id.t_accel);
        final View options = findViewById(R.id.accel_options);
        final ViewGroup presets = (ViewGroup) findViewById(R.id.accel_presets);
        toggle.setChecked(Features.isOn(this, Features.ACCEL));
        options.setVisibility(toggle.isChecked() ? View.VISIBLE : View.GONE);
        toggle.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Features.set(SetupActivity.this, Features.ACCEL, on);
                options.setVisibility(on ? View.VISIBLE : View.GONE);
            }
        });
        View.OnClickListener step = new View.OnClickListener() {
            @Override public void onClick(View v) {
                int n = Features.accelThreads(SetupActivity.this) + (v.getId() == R.id.accel_plus ? 1 : -1);
                Features.setAccelThreads(SetupActivity.this, n);
                showAccel(presets);
            }
        };
        findViewById(R.id.accel_minus).setOnClickListener(step);
        findViewById(R.id.accel_plus).setOnClickListener(step);
        View.OnClickListener pick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                Features.setAccelThreads(SetupActivity.this, Integer.parseInt(String.valueOf(v.getTag())));
                showAccel(presets);
            }
        };
        for (int i = 0; i < presets.getChildCount(); i++) presets.getChildAt(i).setOnClickListener(pick);
        showAccel(presets);
    }

    private void showAccel(ViewGroup presets) {
        int n = Features.accelThreads(this);
        ((TextView) findViewById(R.id.accel_value)).setText(getString(R.string.accel_threads_value, n));
        MultiRangeFetcher.Plan plan = MultiRangeFetcher.plan(n, MultiRangeFetcher.memoryCap(Runtime.getRuntime().maxMemory()));
        String chunk = plan.chunkBytes >= (1 << 20) ? (plan.chunkBytes >> 20) + " MB" : (plan.chunkBytes >> 10) + " KB";
        ((TextView) findViewById(R.id.accel_plan)).setText(getString(R.string.accel_plan, chunk, plan.parallel, (int) (plan.windowBytes() >> 20)));
        for (int i = 0; i < presets.getChildCount(); i++) {
            Button b = (Button) presets.getChildAt(i);
            String value = String.valueOf(b.getTag());
            boolean selected = value.equals(String.valueOf(n));
            b.setText(selected ? getString(R.string.accel_preset_selected, value) : value);
            b.setSelected(selected);
        }
    }

    private void updateRemoteStatus() {
        if (!Features.isOn(this, Features.REMOTE)) {
            remoteStatus.setVisibility(View.GONE);
            forgetPaired.setVisibility(View.GONE);
            return;
        }
        int port = RemoteService.port();
        String ip = localIp();
        String where = (ip == null ? "?" : ip) + ":" + (port > 0 ? port : RemoteService.DEFAULT_PORT);
        remoteStatus.setText(getString(R.string.remote_status, where, RemotePairing.pairedCount(this)));
        remoteStatus.setVisibility(View.VISIBLE);
        forgetPaired.setVisibility(RemotePairing.pairedCount(this) > 0 ? View.VISIBLE : View.GONE);
    }

    /** First private IPv4 address of this TV, for manual entry on the phone. */
    private static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
                }
            }
        } catch (Throwable ignored) {
            // no network
        }
        return null;
    }

    // ------------------------------------------------------------------ About (plain text)

    private void bindAbout() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
            version = BuildConfig.VERSION_NAME;
        }
        ((TextView) findViewById(R.id.about_name)).setText(getString(R.string.app_name) + "  " + version);
        TextView blog = (TextView) findViewById(R.id.about_blog);
        blog.setText(getString(R.string.about_blog, BLOG_URL));
        blog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openLink(BLOG_URL); }
        });
        TextView bili = (TextView) findViewById(R.id.about_bilibili);
        bili.setText(getString(R.string.about_bilibili, getString(R.string.about_bilibili_label), BILIBILI_URL));
        bili.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openLink(BILIBILI_URL); }
        });
        // 检查更新 / 当前版本: vX.X.X — GitHub Releases of this app (UpdateConfig).
        TextView update = (TextView) findViewById(R.id.about_update);
        update.setText(getString(R.string.update_check) + "\n" + getString(R.string.update_current, version));
        update.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { UpdateDialog.checkManually(SetupActivity.this); }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        UpdateDialog.onResume(this);   // back from "install unknown apps"
    }

    /** Opens a link; a TV without a browser just shows a short message. */
    private void openLink(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            try {
                Toast.makeText(this, getString(R.string.about_no_browser, url), Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
                // nothing else to do
            }
        }
    }

    // ------------------------------------------------------------------ test and save

    private NasConfig fromFields() {
        NasConfig c = new NasConfig();
        c.host = host.getText().toString();
        c.share = share.getText().toString();
        c.folder = folder.getText().toString();
        c.user = user.getText().toString();
        c.password = password.getText().toString();
        c.domain = domain.getText().toString();
        c.tmdbKey = tmdbKey.getText().toString().trim();
        return c;
    }

    private AListConfig alistFromFields() {
        AListConfig a = new AListConfig();
        a.url = alistUrl.getText().toString();
        a.root = alistRoot.getText().toString();
        a.user = alistUser.getText().toString();
        a.password = alistPassword.getText().toString();
        return a;
    }

    private void test() {
        if (testing) return;
        final NasConfig c = fromFields();
        final AListConfig a = alistFromFields();
        final boolean useSmb = c.isComplete();
        final boolean useAList = alist.isChecked() && a.isComplete();
        final boolean checkKey = posterApi.isChecked() && !c.tmdbKey.isEmpty();
        if (!useSmb && !useAList) {
            result.setTextColor(getResources().getColor(R.color.bad));
            result.setText(alist.isChecked() ? R.string.setup_missing_any : R.string.setup_missing);
            return;
        }
        testing = true;
        result.setTextColor(getResources().getColor(R.color.text_secondary));
        result.setText(getString(R.string.setup_testing, useSmb ? c.rootUrl() : a.baseUrl()));

        new AsyncTask<Void, Void, String>() {
            private int entries;
            private String tmdbWarning;

            @Override protected String doInBackground(Void... v) {
                if (useSmb) {
                    try {
                        SmbSource.configure(c);
                        try (SmbFile root = SmbSource.file(c.rootUrl())) {
                            if (!root.exists()) return getString(R.string.setup_not_found);
                            if (!root.isDirectory()) return getString(R.string.setup_not_folder);
                            entries = root.list().length;
                        }
                    } catch (Throwable e) {
                        return explain(e);
                    }
                }
                if (useAList) {
                    try {
                        entries += AListSource.testClient(SetupActivity.this, a).list(a.rootPath()).size();
                    } catch (Throwable e) {
                        return getString(R.string.alist_test_failed, AListException.friendly(SetupActivity.this, e));
                    }
                }
                if (checkKey) {
                    // Check the key now, so a typo is caught here and not silently at the next start.
                    try {
                        Net.init(getApplicationContext());
                        new Tmdb(c.tmdbKey, Tmdb.languageFor(Locale.getDefault())).search("Inception", 2010, false);
                    } catch (Tmdb.AuthException e) {
                        return getString(R.string.setup_tmdb_bad_key);
                    } catch (Throwable e) {
                        tmdbWarning = getString(R.string.setup_tmdb_unreachable, String.valueOf(e.getMessage()));
                    }
                }
                return null;
            }

            @Override protected void onPostExecute(String error) {
                testing = false;
                if (isFinishing()) return;
                if (error == null) {
                    c.save(SetupActivity.this);
                    a.save(SetupActivity.this);
                    if (alist.isChecked()) AListSource.configure(SetupActivity.this);
                    result.setTextColor(getResources().getColor(R.color.ok));
                    result.setText(getString(R.string.setup_ok, entries));
                    if (tmdbWarning != null) Toast.makeText(SetupActivity.this, tmdbWarning, Toast.LENGTH_LONG).show();
                    setResult(RESULT_OK);
                    finish();
                } else {
                    // Restore the previous working connection, if there was one.
                    NasConfig old = NasConfig.load(SetupActivity.this);
                    if (old.isComplete()) {
                        try { SmbSource.configure(old); } catch (Throwable ignored) { }
                    }
                    result.setTextColor(getResources().getColor(R.color.bad));
                    result.setText(error);
                }
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /** Turns jcifs exceptions into advice a person can act on. */
    private String explain(Throwable e) {
        String m = String.valueOf(e.getMessage());
        String lower = m.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("logon failure") || lower.contains("access denied") || lower.contains("account")) {
            return getString(R.string.setup_err_login, m);
        }
        if (lower.contains("bad network name") || lower.contains("network name")) {
            return getString(R.string.setup_err_share, m);
        }
        if (lower.contains("unknownhost") || lower.contains("failed to connect") || lower.contains("timed out")
                || lower.contains("timeout") || e instanceof java.net.UnknownHostException) {
            return getString(R.string.setup_err_host, m);
        }
        return getString(R.string.setup_err_generic, m);
    }
}

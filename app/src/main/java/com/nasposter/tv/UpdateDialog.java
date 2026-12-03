package com.nasposter.tv;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

import okhttp3.Call;

/**
 * Update dialog for the remote (plain Views, works on Android 4.4): new version with scrollable release notes,
 * download with live percentage, size and speed, cancel, permission hint and clear failure messages. The first
 * button has focus whenever the content changes.
 */
final class UpdateDialog {

    /** The dialog currently waiting for "install unknown apps" (resumed from the activity's onResume). */
    private static UpdateDialog waiting;

    private final Activity a;
    private final Dialog d;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextView title, notesLabel, notes, message, progressText, progressDetail;
    private final ScrollView notesScroll;
    private final ProgressBar progress;
    private final Button primary, secondary;
    private final Call[] call = new Call[1];
    private volatile boolean cancelled;
    private Updater.Release release;
    private File file;

    private UpdateDialog(Activity a) {
        this.a = a;
        d = new Dialog(a, R.style.UpdateDialogTheme);
        d.setContentView(R.layout.dialog_update);
        title = (TextView) d.findViewById(R.id.update_title);
        notesLabel = (TextView) d.findViewById(R.id.update_notes_label);
        notes = (TextView) d.findViewById(R.id.update_notes);
        notesScroll = (ScrollView) d.findViewById(R.id.update_notes_scroll);
        message = (TextView) d.findViewById(R.id.update_message);
        progress = (ProgressBar) d.findViewById(R.id.update_progress);
        progressText = (TextView) d.findViewById(R.id.update_progress_text);
        progressDetail = (TextView) d.findViewById(R.id.update_progress_detail);
        primary = (Button) d.findViewById(R.id.update_primary);
        secondary = (Button) d.findViewById(R.id.update_secondary);
        d.setOnKeyListener(new android.content.DialogInterface.OnKeyListener() {
            @Override public boolean onKey(android.content.DialogInterface di, int keyCode, KeyEvent e) {
                // Back during a download cancels it instead of hiding a running transfer.
                if (keyCode == KeyEvent.KEYCODE_BACK && e.getAction() == KeyEvent.ACTION_UP && progress.getVisibility() == View.VISIBLE) {
                    cancel();
                    return true;
                }
                return false;
            }
        });
    }

    // ------------------------------------------------------------------ entry points

    /** A newer release was found (start-up check). */
    static void showAvailable(Activity a, Updater.Release r) {
        UpdateDialog u = new UpdateDialog(a);
        u.available(r);
        u.d.show();
    }

    /** Settings → 检查更新: shows every outcome. */
    static void checkManually(final Activity a) {
        Updater.markChecked();
        final UpdateDialog u = new UpdateDialog(a);
        u.checking();
        u.d.show();
        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final Updater.Release r = Updater.latest(app);
                    final String current = Updater.currentVersion(app);
                    u.main.post(new Runnable() {
                        @Override public void run() {
                            if (Updater.isNewer(r.version, current)) u.available(r);
                            else u.upToDate(current);
                        }
                    });
                } catch (final Updater.UpdateException e) {
                    u.main.post(new Runnable() {
                        @Override public void run() { u.failed(e, false); }
                    });
                }
            }
        }, "update-check").start();
    }

    /** Call from Activity.onResume: continues the install once "install unknown apps" has been allowed. */
    static void onResume(Activity a) {
        UpdateDialog u = waiting;
        if (u != null && u.a == a && Updater.canInstall(a)) {
            waiting = null;
            u.install();
        }
    }

    // ------------------------------------------------------------------ states

    private void reset() {
        notesLabel.setVisibility(View.GONE);
        notesScroll.setVisibility(View.GONE);
        message.setVisibility(View.GONE);
        progress.setVisibility(View.GONE);
        progressText.setVisibility(View.GONE);
        progressDetail.setVisibility(View.GONE);
        secondary.setVisibility(View.GONE);
        primary.setVisibility(View.VISIBLE);
        d.setCancelable(true);
    }

    private void focusPrimary() {
        primary.post(new Runnable() {
            @Override public void run() { primary.requestFocus(); }
        });
    }

    private void checking() {
        reset();
        title.setText(R.string.update_check);
        showMessage(a.getString(R.string.update_checking));
        primary.setText(R.string.update_cancel);
        primary.setOnClickListener(dismiss());
        focusPrimary();
    }

    private void upToDate(String current) {
        reset();
        title.setText(R.string.update_up_to_date_title);
        showMessage(a.getString(R.string.update_up_to_date, current));
        primary.setText(R.string.update_ok);
        primary.setOnClickListener(dismiss());
        focusPrimary();
    }

    private void available(final Updater.Release r) {
        release = r;
        reset();
        title.setText(a.getString(R.string.update_found_title, r.version));
        notesLabel.setVisibility(View.VISIBLE);
        notesScroll.setVisibility(View.VISIBLE);
        String text = r.notes.isEmpty() ? a.getString(R.string.update_no_notes) : r.notes;
        if (r.apkSize > 0) text += "\n\n" + Updater.size(r.apkSize);
        notes.setText(text);
        primary.setText(R.string.update_now);
        primary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { download(); }
        });
        secondary.setVisibility(View.VISIBLE);
        secondary.setText(R.string.update_later);
        secondary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Updater.dismissedVersion = r.version;
                d.dismiss();
            }
        });
        focusPrimary();
    }

    private void download() {
        final Updater.Release r = release;
        reset();
        cancelled = false;
        d.setCancelable(false);
        title.setText(a.getString(R.string.update_found_title, r.version));
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(r.apkSize <= 0);
        progress.setProgress(0);
        progressText.setVisibility(View.VISIBLE);
        progressText.setText(a.getString(R.string.update_downloading_plain));
        progressDetail.setVisibility(View.VISIBLE);
        progressDetail.setText("");
        primary.setText(R.string.update_cancel);
        primary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cancel(); }
        });
        focusPrimary();
        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final File f = Updater.download(app, r, new Updater.Progress() {
                        @Override public void onProgress(final long done, final long total, final long speed) {
                            main.post(new Runnable() {
                                @Override public void run() { showProgress(done, total, speed); }
                            });
                        }
                    }, call);
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (!cancelled) {
                                file = f;
                                ready();
                            }
                        }
                    });
                } catch (final Updater.UpdateException e) {
                    main.post(new Runnable() {
                        @Override public void run() { if (!cancelled) failed(e, true); }
                    });
                }
            }
        }, "update-download").start();
    }

    private void showProgress(long done, long total, long speed) {
        if (cancelled || progress.getVisibility() != View.VISIBLE) return;
        if (total > 0) {
            int pct = (int) Math.max(0, Math.min(100, done * 100 / total));
            progress.setIndeterminate(false);
            progress.setProgress(pct);
            progressText.setText(a.getString(R.string.update_downloading, pct));
        } else {
            progressText.setText(a.getString(R.string.update_downloading_plain));
        }
        progressDetail.setText(a.getString(R.string.update_progress_detail, Updater.size(done), total > 0 ? Updater.size(total) : "?", Updater.size(speed)));
    }

    private void cancel() {
        cancelled = true;
        Call c = call[0];
        if (c != null) c.cancel();
        d.dismiss();
    }

    private void ready() {
        reset();
        title.setText(R.string.update_ready_title);
        showMessage(a.getString(R.string.update_ready_text, release.version));
        primary.setText(R.string.update_install);
        primary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { install(); }
        });
        secondary.setVisibility(View.VISIBLE);
        secondary.setText(R.string.update_later);
        secondary.setOnClickListener(dismiss());
        focusPrimary();
        install();
    }

    private void install() {
        switch (Updater.install(a, file)) {
            case STARTED:
                waiting = null;
                break;
            case NEEDS_PERMISSION:
                waiting = this;
                permission(false);
                break;
            case SETTINGS_MISSING:
                waiting = this;
                permission(true);
                break;
            default:
                failed(new Updater.UpdateException(Updater.Kind.INSTALL_FAILED), true);
        }
    }

    private void permission(boolean settingsMissing) {
        reset();
        title.setText(R.string.update_permission_title);
        String app = a.getString(R.string.app_name);
        showMessage(a.getString(settingsMissing ? R.string.update_permission_missing : R.string.update_permission_text, app));
        primary.setText(R.string.update_permission_open);
        primary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { install(); }
        });
        secondary.setVisibility(View.VISIBLE);
        secondary.setText(R.string.update_cancel);
        secondary.setOnClickListener(dismiss());
        focusPrimary();
    }

    private void failed(Updater.UpdateException e, final boolean retryDownload) {
        reset();
        title.setText(R.string.update_failed_title);
        showMessage(message(a, e));
        primary.setText(R.string.update_retry);
        primary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (retryDownload && release != null) download();
                else {
                    d.dismiss();
                    checkManually(a);
                }
            }
        });
        secondary.setVisibility(View.VISIBLE);
        secondary.setText(R.string.update_close);
        secondary.setOnClickListener(dismiss());
        focusPrimary();
    }

    private void showMessage(String text) {
        message.setVisibility(View.VISIBLE);
        message.setText(text);
    }

    private View.OnClickListener dismiss() {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (waiting == UpdateDialog.this) waiting = null;
                d.dismiss();
            }
        };
    }

    static String message(Context c, Updater.UpdateException e) {
        switch (e.kind) {
            case NETWORK: return c.getString(R.string.update_err_network);
            case TIMEOUT: return c.getString(R.string.update_err_timeout);
            case NOT_FOUND: return c.getString(R.string.update_err_not_found);
            case RATE_LIMITED: return c.getString(R.string.update_err_rate_limit);
            case NO_APK: return c.getString(R.string.update_err_no_apk);
            case HTTP: return c.getString(R.string.update_err_http, e.code);
            case STORAGE: return c.getString(R.string.update_err_storage);
            case INCOMPLETE: return c.getString(R.string.update_err_incomplete);
            case WRONG_PACKAGE: return c.getString(R.string.update_err_wrong_package);
            case NOT_NEWER: return c.getString(R.string.update_err_not_newer);
            default: return c.getString(R.string.update_err_install);
        }
    }

    /** ScrollView with a height cap, so long release notes scroll (▲ ▼ when focused) instead of growing the dialog. */
    public static final class MaxHeightScrollView extends ScrollView {
        private final int max;

        public MaxHeightScrollView(Context c, AttributeSet attrs) {
            super(c, attrs);
            max = (int) (230 * c.getResources().getDisplayMetrics().density);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
        }
    }
}

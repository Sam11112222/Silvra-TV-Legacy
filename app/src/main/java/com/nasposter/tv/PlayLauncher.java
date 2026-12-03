package com.nasposter.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.AsyncTask;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Click on a poster or episode -> check the file against the TV's decoders -> play, or warn first.
 * The check uses the TV's own MediaExtractor, so it sees exactly what the TV's player will see.
 * With a software-decoding toggle on, the file goes straight to the LibVLC engine, which decodes what the TV cannot.
 */
public final class PlayLauncher {

    private static final long PROBE_TIMEOUT_MS = 25000;
    /** Verdicts already shown in this session, keyed by file URL, so re-playing does not re-probe. */
    private static final Map<String, CodecRules.Verdict> CACHE = new HashMap<>();

    private PlayLauncher() {}

    public static void play(Activity a, MediaItem item, MediaItem.VideoFile file) {
        play(a, item, file, false);
    }

    /** @param finishCaller close {@code a} once the user has decided (used by the player for the next episode). */
    public static void play(final Activity a, final MediaItem item, final MediaItem.VideoFile file, final boolean finishCaller) {
        final String httpUrl;
        try {
            httpUrl = StreamProxy.get(a).urlFor(file.url);
        } catch (IOException | RuntimeException e) {
            new AlertDialog.Builder(a).setTitle(R.string.play_failed_title)
                    .setMessage(a.getString(R.string.proxy_failed, e.getMessage()))
                    .setPositiveButton(android.R.string.ok, null).show();
            if (finishCaller) a.finish();
            return;
        }
        if (Features.softwareEngine(a)) {
            startPlayer(a, item, file, httpUrl, -1);
            if (finishCaller) a.finish();
            return;
        }
        CodecRules.Verdict cached;
        synchronized (CACHE) { cached = CACHE.get(file.url); }
        if (cached != null) {
            decide(a, item, file, httpUrl, cached, false, finishCaller);
            return;
        }

        final ProgressDialog pd = new ProgressDialog(a);
        pd.setMessage(a.getString(R.string.checking));
        pd.setCancelable(true);
        if (finishCaller) {
            pd.setOnCancelListener(new DialogInterface.OnCancelListener() {
                @Override public void onCancel(DialogInterface d) { a.finish(); }
            });
        }
        pd.show();

        new AsyncTask<Void, Void, Object[]>() {
            @Override protected Object[] doInBackground(Void... v) {
                MediaProbe.Result r = MediaProbe.probe(httpUrl, PROBE_TIMEOUT_MS);
                CodecRules.Verdict verdict = null;
                if (!r.unreadable && !r.timedOut) {
                    verdict = CodecRules.evaluate(r.tracks, DeviceCaps.get(a).profile, file.size, r.durationUs);
                }
                return new Object[]{r, verdict};
            }

            @Override protected void onPostExecute(Object[] res) {
                if (!pd.isShowing() || a.isFinishing()) return;   // user cancelled
                pd.dismiss();
                MediaProbe.Result r = (MediaProbe.Result) res[0];
                CodecRules.Verdict verdict = (CodecRules.Verdict) res[1];
                if (verdict != null) {
                    synchronized (CACHE) { CACHE.put(file.url, verdict); }
                }
                decide(a, item, file, httpUrl, verdict, r.unreadable, finishCaller);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private static void decide(final Activity a, final MediaItem item, final MediaItem.VideoFile file,
                               final String httpUrl, final CodecRules.Verdict verdict, boolean unreadable,
                               final boolean finishCaller) {
        if (a.isFinishing()) return;
        final int audioIndex = verdict == null ? -1 : verdict.preferredAudioIndex;
        String title;
        StringBuilder msg = new StringBuilder();
        boolean blocking;

        if (unreadable) {
            title = a.getString(R.string.verdict_block_title);
            msg.append("• ").append(a.getString(R.string.issue_container_unreadable, TitleParser.extension(file.name).toUpperCase(java.util.Locale.ROOT)));
            blocking = true;
        } else if (verdict == null) {
            title = a.getString(R.string.verdict_unknown_title);
            msg.append("• ").append(a.getString(R.string.issue_probe_failed));
            blocking = false;
        } else {
            CodecRules.Severity s = verdict.severity();
            if (s == CodecRules.Severity.OK) {
                for (CodecRules.Issue i : verdict.issues) {
                    if (CodecRules.AUDIO_SWITCHED.equals(i.code)) {
                        android.widget.Toast.makeText(a, describe(a, i), android.widget.Toast.LENGTH_LONG).show();
                    }
                }
                startPlayer(a, item, file, httpUrl, audioIndex);
                if (finishCaller) a.finish();
                return;
            }
            blocking = s == CodecRules.Severity.BLOCK;
            title = a.getString(blocking ? R.string.verdict_block_title : R.string.verdict_warn_title);
            for (CodecRules.Issue i : verdict.issues) {
                if (msg.length() > 0) msg.append("\n\n");
                msg.append("• ").append(describe(a, i));
            }
        }

        new AlertDialog.Builder(a)
                .setTitle(title)
                .setMessage(msg.toString())
                .setPositiveButton(blocking ? R.string.try_anyway : R.string.play_anyway, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        startPlayer(a, item, file, httpUrl, audioIndex);
                        if (finishCaller) a.finish();
                    }
                })
                .setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (finishCaller) a.finish();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) {
                        if (finishCaller) a.finish();
                    }
                })
                .show()
                .getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus();   // safe default on a remote
    }

    @android.annotation.SuppressLint("StringFormatMatches")   // args is an Object[] spread into the varargs
    static String describe(Activity a, CodecRules.Issue i) {
        Object[] x = i.args;
        switch (i.code) {
            case CodecRules.NO_VIDEO_TRACK: return a.getString(R.string.issue_no_video);
            case CodecRules.VIDEO_NO_DECODER: return a.getString(R.string.issue_video_no_decoder, x);
            case CodecRules.VIDEO_UNSUPPORTED_PROFILE: return a.getString(R.string.issue_video_profile, x);
            case CodecRules.VIDEO_TOO_LARGE:
                return "?".equals(x[2]) ? a.getString(R.string.issue_video_too_large_unknown, x[0], x[1])
                        : a.getString(R.string.issue_video_too_large, x);
            case CodecRules.VIDEO_LEVEL_HIGH: return a.getString(R.string.issue_video_level, x);
            case CodecRules.VIDEO_SOFTWARE_ONLY: return a.getString(R.string.issue_video_software, x);
            case CodecRules.NO_AUDIO_TRACK: return a.getString(R.string.issue_no_audio);
            case CodecRules.AUDIO_NO_DECODER: return a.getString(R.string.issue_audio_no_decoder, x);
            case CodecRules.AUDIO_SWITCHED: return a.getString(R.string.issue_audio_switched, x);
            case CodecRules.HIGH_BITRATE: return a.getString(R.string.issue_high_bitrate, x);
            default: return i.toString();
        }
    }

    private static void startPlayer(Activity a, MediaItem item, MediaItem.VideoFile file, String httpUrl, int audioIndex) {
        Intent i = new Intent(a, RemotePlayback.playerClass(a));
        i.putExtra(PlayerActivity.EXTRA_URL, httpUrl);
        i.putExtra(PlayerActivity.EXTRA_KEY, file.url);
        i.putExtra(PlayerActivity.EXTRA_ITEM_ID, item.id);
        i.putExtra(PlayerActivity.EXTRA_TITLE, item.type == MediaItem.TYPE_SERIES ? item.title + " · " + file.label() : item.title);
        i.putExtra(PlayerActivity.EXTRA_AUDIO_INDEX, audioIndex);
        a.startActivity(i);
    }
}

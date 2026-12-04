package com.nasposter.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Handler;
import android.view.KeyEvent;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen player driven by the TV remote: the v1 overlay, keys, seeking, resume positions and next-episode flow,
 * shared by the TV's own player ({@link PlayerActivity}) and the optional software engine ({@link VlcPlayerActivity}).
 * Also plays a queue pushed from the phone ({@link RemoteSession}) and answers the remote receiver through
 * {@link RemoteBridge} (a no-op while the remote toggle is off).
 */
public abstract class BasePlayerActivity extends Activity implements RemoteBridge.Player {

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_KEY = "key";
    public static final String EXTRA_ITEM_ID = "item";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_AUDIO_INDEX = "audio";
    public static final String EXTRA_REMOTE = "remote";

    private static final int OVERLAY_MS = 4000;
    private static final int SEEK_APPLY_DELAY_MS = 700;
    private static final int SUBTITLE_TICK_MS = 120;

    protected View loading;
    protected View overlay;
    protected TextView centerMsg;
    protected TextView time;
    protected TextView info;
    protected SeekBar seek;
    protected TextView subtitleView;
    protected final Handler h = new Handler();

    protected String fileKey;
    /** Local proxy address being played (its accelerated download is released when the player closes). */
    private String playUrl;
    protected String itemId;
    protected int audioIndex;
    protected boolean prepared;
    protected long resumeAt;
    private long pendingSeek = -1;
    private int seekRepeat;
    protected String audioLabel = "";
    private String title;

    // Phone queue (remote mode)
    protected RemoteSession session;
    protected RemoteSession.Item remoteItem;
    private MediaItem libraryItem;

    // External subtitles drawn by the overlay (the software engine renders its own instead)
    private final List<RemoteSession.Subtitle> extSubs = new ArrayList<>();
    private final List<List<SubtitleParser.Cue>> extCues = new ArrayList<>();
    private int extIndex = -1;
    private boolean subsOn = true;
    protected long subDelay;

    private final Runnable hideOverlay = new Runnable() {
        @Override public void run() { overlay.setVisibility(View.GONE); }
    };
    private final Runnable hideCenter = new Runnable() {
        @Override public void run() { centerMsg.setVisibility(View.GONE); }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateTime();
            h.postDelayed(this, 500);
        }
    };
    private final Runnable subtitleTick = new Runnable() {
        @Override public void run() {
            drawOverlaySubtitle();
            h.postDelayed(this, SUBTITLE_TICK_MS);
        }
    };
    private final Runnable applySeek = new Runnable() {
        @Override public void run() {
            if (pendingSeek >= 0 && prepared) {
                engineSeek(pendingSeek);
                loading.setVisibility(View.VISIBLE);
                RemoteBridge.seek(pendingSeek);
            }
            pendingSeek = -1;
            seekRepeat = 0;
        }
    };

    // ------------------------------------------------------------------ engine hooks

    protected abstract int layoutRes();
    /** Binds the engine's video view after {@link #setContentView}. */
    protected abstract void bindEngine();
    /** Opens and starts playing the local http:// URL; calls {@link #onEnginePrepared()} when ready. */
    protected abstract void engineOpen(String url);
    protected abstract boolean engineIsPlaying();
    protected abstract void enginePlay();
    protected abstract void enginePause();
    protected abstract long enginePosition();
    protected abstract long engineDuration();
    protected abstract void engineSeek(long ms);
    protected abstract int engineBufferPercent();
    /** Stops and releases the decoder (many TV chips have only one). */
    protected abstract void engineStop();
    protected abstract String engineVideoSize();

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(layoutRes());
        loading = findViewById(R.id.loading);
        overlay = findViewById(R.id.overlay);
        centerMsg = (TextView) findViewById(R.id.center_msg);
        time = (TextView) findViewById(R.id.time);
        info = (TextView) findViewById(R.id.pinfo);
        seek = (SeekBar) findViewById(R.id.seek);
        subtitleView = (TextView) findViewById(R.id.subtitle);
        bindEngine();

        String url;
        if (getIntent().getBooleanExtra(EXTRA_REMOTE, false)) {
            session = RemoteSession.current();
            remoteItem = session == null ? null : session.item();
            if (remoteItem == null) {
                finish();
                return;
            }
            try {
                url = RemotePlayback.localUrl(this, remoteItem);
            } catch (Throwable t) {
                showErrorMessage(getString(R.string.remote_open_failed, String.valueOf(t.getMessage())));
                return;
            }
            fileKey = remoteItem.positionKey();
            title = remoteItem.displayTitle();
            audioIndex = -1;
            long r = session.firstResume;
            session.firstResume = RemoteSession.RESUME_SAVED;
            resumeAt = r == RemoteSession.RESUME_START ? 0 : r == RemoteSession.RESUME_SAVED ? Positions.get(this, fileKey) : r;
            extSubs.addAll(remoteItem.subtitles);
        } else {
            url = getIntent().getStringExtra(EXTRA_URL);
            fileKey = getIntent().getStringExtra(EXTRA_KEY);
            itemId = getIntent().getStringExtra(EXTRA_ITEM_ID);
            title = getIntent().getStringExtra(EXTRA_TITLE);
            audioIndex = getIntent().getIntExtra(EXTRA_AUDIO_INDEX, -1);
            resumeAt = Positions.get(this, fileKey);
            if (itemId != null) {
                getSharedPreferences("last_played", MODE_PRIVATE).edit().putString(itemId, fileKey).apply();
            }
        }
        ((TextView) findViewById(R.id.ptitle)).setText(title);
        RemoteBridge.attach(this);
        loadExternalSubtitles();
        playUrl = url;
        engineOpen(url);
        showOverlay();
    }

    /** Called by the engine once the media is ready. */
    protected void onEnginePrepared() {
        prepared = true;
        if (audioIndex >= 0) {
            selectAudioOrdinal(audioIndex);
        } else if (session != null && session.preferredAudioLanguage != null) {
            selectAudioByLanguage(session.preferredAudioLanguage);
        } else {
            audioLabel = describeCurrentAudio();
        }
        long dur = engineDuration();
        if (resumeAt > 0 && (dur <= 0 || resumeAt < dur - 5000)) {
            engineSeek(resumeAt);
            flash(getString(R.string.resumed_from, Positions.format(resumeAt)));
        }
        resumeAt = 0;
        loading.setVisibility(View.GONE);
        updateInfo();
        enginePlay();
        h.removeCallbacks(tick);
        h.post(tick);
        RemoteBridge.play();
        RemoteBridge.avChange();
    }

    @Override protected void onPause() {
        super.onPause();
        if (prepared) {
            long pos = enginePosition();
            // 0 means the player is re-preparing after a surface change: keep the last known position.
            if (pos <= 0) pos = resumeAt;
            long dur = engineDuration();
            if (pos > 0) Positions.save(this, fileKey, pos, dur);
            resumeAt = pos;
            enginePause();
        }
        h.removeCallbacks(tick);
        h.removeCallbacks(subtitleTick);
    }

    @Override protected void onResume() {
        super.onResume();
        if (prepared && resumeAt > 0) {
            // The surface may have been recreated; return to where we were.
            engineSeek(resumeAt);
            enginePlay();
            h.post(tick);
        }
        if (extIndex >= 0) h.post(subtitleTick);
    }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        RemoteBridge.detach(this);
        try {
            engineStop();
        } catch (Throwable ignored) {
            // releasing a broken player must never crash the app
        }
        StreamProxy.stopAccel(playUrl);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ audio tracks (engine specific)

    public abstract List<RemoteBridge.Track> audioTracks();
    @Override public abstract int currentAudio();
    protected abstract boolean engineSelectAudio(int index);

    @Override public boolean selectAudio(int index) {
        boolean ok = engineSelectAudio(index);
        if (ok) {
            audioLabel = describeCurrentAudio();
            updateInfo();
            RemoteBridge.avChange();
        } else {
            flash(getString(R.string.audio_switch_failed));
        }
        return ok;
    }

    private void selectAudioOrdinal(int ordinal) {
        List<RemoteBridge.Track> t = audioTracks();
        if (ordinal >= 0 && ordinal < t.size()) selectAudio(t.get(ordinal).index);
        else audioLabel = describeCurrentAudio();
    }

    private void selectAudioByLanguage(String lang) {
        String want = lang.toLowerCase(Locale.ROOT);
        for (RemoteBridge.Track t : audioTracks()) {
            String l = t.language == null ? "" : t.language.toLowerCase(Locale.ROOT);
            if (!l.isEmpty() && (l.startsWith(want) || want.startsWith(l))) {
                selectAudio(t.index);
                return;
            }
        }
        audioLabel = describeCurrentAudio();
    }

    private String describeCurrentAudio() {
        int cur = currentAudio();
        for (RemoteBridge.Track t : audioTracks()) if (t.index == cur) return t.name;
        return "";
    }

    private void pickAudio() {
        final List<RemoteBridge.Track> tracks = audioTracks();
        if (tracks.size() < 2) {
            flash(getString(tracks.isEmpty() ? R.string.audio_none : R.string.audio_only_one));
            return;
        }
        String[] labels = new String[tracks.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = tracks.get(i).name;
        new AlertDialog.Builder(this)
                .setTitle(R.string.audio_pick)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { selectAudio(tracks.get(which).index); }
                })
                .show();
    }

    // ------------------------------------------------------------------ subtitles (overlay; the software engine overrides)

    /** Loads phone-pushed subtitles for the overlay. The software engine overrides this and loads them itself. */
    protected void loadExternalSubtitles() {
        if (extSubs.isEmpty()) return;
        final android.content.Context app = getApplicationContext();
        final List<RemoteSession.Subtitle> subs = new ArrayList<>(extSubs);
        for (int i = 0; i < subs.size(); i++) extCues.add(null);
        new Thread(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < subs.size(); i++) {
                    final int idx = i;
                    List<SubtitleParser.Cue> cues = null;
                    try {
                        RemoteSession.Subtitle s = subs.get(i);
                        cues = SubtitleParser.parse(SubtitleLoader.text(app, s), s.format);
                    } catch (Throwable ignored) {
                        // A subtitle that cannot be loaded is simply not offered.
                    }
                    final List<SubtitleParser.Cue> result = cues;
                    h.post(new Runnable() {
                        @Override public void run() { onExternalSubtitleLoaded(idx, result); }
                    });
                }
            }
        }, "subtitle-load").start();
    }

    /** Index of the subtitle the phone asked for ("default", "off" or a number). */
    protected int requestedSubtitle() {
        if (session == null) return -1;
        String opt = session.subtitleOption;
        if ("off".equals(opt)) return -1;
        if ("default".equals(opt)) {
            for (int i = 0; i < extSubs.size(); i++) if (extSubs.get(i).isDefault) return i;
            return -1;
        }
        try {
            return Integer.parseInt(opt);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Overlay path: called on the main thread when an external subtitle finished loading. */
    protected void onExternalSubtitleLoaded(int idx, List<SubtitleParser.Cue> cues) {
        if (isFinishing() || idx >= extCues.size()) return;
        extCues.set(idx, cues);
        if (cues != null && idx == requestedSubtitle()) overlaySelect(idx);
        RemoteBridge.avChange();
    }

    protected List<RemoteSession.Subtitle> externalSubtitles() {
        return extSubs;
    }

    private void overlaySelect(int idx) {
        extIndex = idx;
        subsOn = idx >= 0;
        h.removeCallbacks(subtitleTick);
        if (idx >= 0) h.post(subtitleTick);
        else subtitleView.setVisibility(View.GONE);
    }

    private void drawOverlaySubtitle() {
        if (!subsOn || extIndex < 0 || extIndex >= extCues.size()) {
            subtitleView.setVisibility(View.GONE);
            return;
        }
        List<SubtitleParser.Cue> cues = extCues.get(extIndex);
        if (cues == null || !prepared) {
            subtitleView.setVisibility(View.GONE);
            return;
        }
        int i = SubtitleParser.find(cues, enginePosition() - subDelay);
        if (i < 0) {
            subtitleView.setVisibility(View.GONE);
        } else {
            String text = cues.get(i).text;
            if (!text.contentEquals(subtitleView.getText())) subtitleView.setText(text);
            subtitleView.setVisibility(View.VISIBLE);
        }
    }

    @Override public List<RemoteBridge.Track> subtitleTracks() {
        List<RemoteBridge.Track> out = new ArrayList<>();
        for (int i = 0; i < extSubs.size(); i++) {
            if (extCues.get(i) == null) continue;
            RemoteSession.Subtitle s = extSubs.get(i);
            out.add(new RemoteBridge.Track(i, s.label != null ? s.label : (s.lang != null ? s.lang : "#" + (i + 1)), s.lang, true));
        }
        return out;
    }

    @Override public int currentSubtitle() {
        return extIndex;
    }

    @Override public boolean subtitlesEnabled() {
        return subsOn && extIndex >= 0;
    }

    @Override public boolean selectSubtitle(int index) {
        if (index < 0 || index >= extCues.size() || extCues.get(index) == null) return false;
        overlaySelect(index);
        RemoteBridge.avChange();
        return true;
    }

    @Override public void setSubtitlesEnabled(boolean on) {
        if (on && extIndex < 0) {
            for (RemoteBridge.Track t : subtitleTracks()) {
                selectSubtitle(t.index);
                return;
            }
            return;
        }
        subsOn = on;
        if (!on) subtitleView.setVisibility(View.GONE);
        RemoteBridge.avChange();
    }

    @Override public int addSubtitle(final RemoteSession.Subtitle s, final boolean select) {
        final int idx = extSubs.size();
        extSubs.add(s);
        extCues.add(null);
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                List<SubtitleParser.Cue> cues = null;
                try {
                    cues = SubtitleParser.parse(SubtitleLoader.text(app, s), s.format);
                } catch (Throwable ignored) {
                    // not offered
                }
                final List<SubtitleParser.Cue> result = cues;
                h.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        extCues.set(idx, result);
                        if (result != null && select) overlaySelect(idx);
                        RemoteBridge.avChange();
                    }
                });
            }
        }, "subtitle-add").start();
        return idx;
    }

    @Override public long subtitleDelay() {
        return subDelay;
    }

    @Override public void setSubtitleDelay(long ms) {
        subDelay = Math.max(-600000, Math.min(600000, ms));
    }

    private void pickSubtitle() {
        final List<RemoteBridge.Track> tracks = subtitleTracks();
        if (tracks.isEmpty()) {
            pickAudio();
            return;
        }
        String[] labels = new String[tracks.size() + 1];
        labels[0] = getString(R.string.subtitle_off);
        for (int i = 0; i < tracks.size(); i++) labels[i + 1] = tracks.get(i).name;
        new AlertDialog.Builder(this)
                .setTitle(R.string.subtitle_pick)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) setSubtitlesEnabled(false);
                        else selectSubtitle(tracks.get(which - 1).index);
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ remote control (TV remote keys)

    @Override public boolean onKeyDown(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                if (e.getRepeatCount() == 0) togglePause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (!engineIsPlaying()) togglePause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
                if (engineIsPlaying()) togglePause();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                stepSeek(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                stepSeek(+1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_INFO:
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (e.getRepeatCount() == 0) pickAudio();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (e.getRepeatCount() == 0) {
                    if (subtitleTracks().isEmpty()) pickAudio();
                    else pickSubtitle();
                }
                return true;
            default:
                return super.onKeyDown(keyCode, e);
        }
    }

    private void togglePause() {
        if (!prepared) return;
        if (engineIsPlaying()) {
            enginePause();
            flash(getString(R.string.paused));
            h.removeCallbacks(hideOverlay);
            overlay.setVisibility(View.VISIBLE);
            RemoteBridge.pause();
        } else {
            enginePlay();
            centerMsg.setVisibility(View.GONE);
            showOverlay();
            RemoteBridge.resume();
        }
    }

    /** Each press jumps 10 s; holding the key accelerates to 30 s and then 60 s steps. Applied once the key settles. */
    private void stepSeek(int dir) {
        if (!prepared) return;
        long duration = engineDuration();
        long base = pendingSeek >= 0 ? pendingSeek : enginePosition();
        seekRepeat++;
        long step = seekRepeat > 12 ? 60_000 : seekRepeat > 4 ? 30_000 : 10_000;
        long target = Math.max(0, base + dir * step);
        if (duration > 0) target = Math.min(target, duration - 1000);
        pendingSeek = target;
        h.removeCallbacks(applySeek);
        h.postDelayed(applySeek, SEEK_APPLY_DELAY_MS);
        showOverlay();
        updateTime();
    }

    // ------------------------------------------------------------------ UI

    protected void showOverlay() {
        overlay.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideOverlay);
        if (engineIsPlaying() || !prepared) h.postDelayed(hideOverlay, OVERLAY_MS);
        updateTime();
    }

    protected void flash(String text) {
        centerMsg.setText(text);
        centerMsg.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideCenter);
        if (!getString(R.string.paused).equals(text)) h.postDelayed(hideCenter, 2500);
    }

    private void updateTime() {
        if (!prepared) {
            time.setText(R.string.loading);
            return;
        }
        long dur = engineDuration();
        long pos = pendingSeek >= 0 ? pendingSeek : enginePosition();
        time.setText(Positions.format(pos) + " / " + (dur > 0 ? Positions.format(dur) : "--:--"));
        seek.setProgress(dur > 0 ? (int) (pos * 1000 / dur) : 0);
        seek.setSecondaryProgress(engineBufferPercent() * 10);
    }

    protected void updateInfo() {
        StringBuilder b = new StringBuilder();
        String size = engineVideoSize();
        if (size != null && !size.isEmpty()) b.append(size);
        if (!audioLabel.isEmpty()) {
            if (b.length() > 0) b.append("  ·  ");
            b.append(audioLabel);
        }
        if (audioTracks().size() > 1) b.append("  ·  ").append(getString(R.string.audio_hint));
        info.setText(b.toString());
    }

    /** Shows a playback error; OK closes the player. */
    protected void showErrorMessage(String message) {
        loading.setVisibility(View.GONE);
        if (isFinishing()) return;
        RemoteBridge.stop(false);
        new AlertDialog.Builder(this)
                .setTitle(R.string.play_failed_title)
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { finish(); }
                })
                .show();
    }

    /** Called by the engine at the end of the file: next episode (library or phone queue), else close. */
    protected void onFinished() {
        Positions.clear(this, fileKey);
        prepared = false;
        resumeAt = 0;
        // Release the decoder now: many TV chips have only one, and the next episode needs it.
        engineStop();
        if (session != null) {
            if (session.position + 1 < session.queue.size()) {
                session.position = session.position + 1;
                RemotePlayback.startRemote(this);
                finish();
                return;
            }
            RemoteBridge.stop(true);
            finish();
            return;
        }
        MediaItem item = libraryItem();
        if (item != null && item.type == MediaItem.TYPE_SERIES) {
            for (int i = 0; i < item.files.size() - 1; i++) {
                if (item.files.get(i).url.equals(fileKey)) {
                    // Next episode goes through the same compatibility check.
                    PlayLauncher.play(this, item, item.files.get(i + 1), true);
                    return;
                }
            }
        }
        RemoteBridge.stop(true);
        finish();
    }

    private MediaItem libraryItem() {
        if (libraryItem == null && itemId != null) libraryItem = MainActivity.findById(LibraryStore.load(this), itemId);
        return libraryItem;
    }

    // ------------------------------------------------------------------ RemoteBridge.Player

    @Override public boolean isPrepared() { return prepared; }

    @Override public boolean isPlaying() { return prepared && engineIsPlaying(); }

    @Override public long position() { return prepared ? enginePosition() : 0; }

    @Override public long duration() { return prepared ? engineDuration() : 0; }

    @Override public void setPlaying(boolean play) {
        if (!prepared || play == engineIsPlaying()) return;
        togglePause();
    }

    @Override public void seekTo(long ms) {
        if (!prepared) return;
        long dur = engineDuration();
        long target = Math.max(0, dur > 0 ? Math.min(ms, dur - 1000) : ms);
        engineSeek(target);
        loading.setVisibility(View.VISIBLE);
        showOverlay();
        RemoteBridge.seek(target);
    }

    @Override public void stopPlayback() {
        if (prepared) {
            long pos = enginePosition();
            if (pos > 0) Positions.save(this, fileKey, pos, engineDuration());
        }
        prepared = false;
        engineStop();
        RemoteBridge.stop(false);
        finish();
    }

    @Override public int queuePosition() {
        if (session != null) return session.position;
        MediaItem item = libraryItem();
        if (item == null) return -1;
        for (int i = 0; i < item.files.size(); i++) if (item.files.get(i).url.equals(fileKey)) return i;
        return -1;
    }

    @Override public int queueLength() {
        if (session != null) return session.queue.size();
        MediaItem item = libraryItem();
        return item == null ? 1 : item.files.size();
    }

    @Override public boolean goTo(int index) {
        if (index < 0 || index >= queueLength()) return false;
        if (prepared) {
            long pos = enginePosition();
            if (pos > 0) Positions.save(this, fileKey, pos, engineDuration());
        }
        prepared = false;
        engineStop();
        if (session != null) {
            session.position = index;
            RemotePlayback.startRemote(this);
            finish();
            return true;
        }
        MediaItem item = libraryItem();
        if (item == null) return false;
        PlayLauncher.play(this, item, item.files.get(index), true);
        return true;
    }

    @Override public String title() {
        if (remoteItem != null) return remoteItem.title != null ? remoteItem.title : remoteItem.fileName();
        MediaItem item = libraryItem();
        return item != null ? item.title : title;
    }

    @Override public String episodeLabel() {
        if (remoteItem != null) return remoteItem.episodeLabel;
        MediaItem item = libraryItem();
        if (item == null || item.type != MediaItem.TYPE_SERIES) return null;
        for (MediaItem.VideoFile f : item.files) if (f.url.equals(fileKey)) return f.label();
        return null;
    }

    @Override public String posterUrl() {
        if (remoteItem != null) return remoteItem.posterUrl;
        return null;   // library posters live on the NAS; the phone shows its own artwork
    }

    @Override public boolean isEpisode() {
        if (remoteItem != null) return remoteItem.episodeLabel != null || (session != null && session.queue.size() > 1);
        MediaItem item = libraryItem();
        return item != null && item.type == MediaItem.TYPE_SERIES;
    }
}
